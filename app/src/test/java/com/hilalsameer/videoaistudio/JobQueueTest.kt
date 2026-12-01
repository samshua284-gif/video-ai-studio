package com.hilalsameer.videoaistudio

import com.hilalsameer.videoaistudio.media.JobQueueStore
import com.hilalsameer.videoaistudio.media.ProjectKind
import com.hilalsameer.videoaistudio.media.QueueJob
import com.hilalsameer.videoaistudio.media.QueueJobState
import com.hilalsameer.videoaistudio.media.QueueOp
import com.hilalsameer.videoaistudio.media.compressPreset
import com.hilalsameer.videoaistudio.media.queueArgsFor
import com.hilalsameer.videoaistudio.media.queueOutputName
import com.hilalsameer.videoaistudio.media.queueProjectKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Host tests for the processing queue (0.13.0, TD-039):
 * FIFO order, the state machine's legal transitions, the
 * JSON round-trip (Arabic names included), the compress
 * preset mapping (identical to the M2 tool's), output
 * naming, and the FFmpeg arguments each operation builds.
 */
class JobQueueTest {

    private fun job(
        id: String,
        op: QueueOp = QueueOp.COMPRESS,
        name: String = "clip$id.mp4"
    ) = QueueJob(
        id = id, op = op, uri = "content://media/$id", name = name,
        durationMs = 60_000L, sourceHeight = 1080,
        quality = 1, startSec = 5.0, endSec = 25.0,
        mp3 = true, bitrateKbps = 192, createdAt = 1000L + id.toLong()
    )

    @Test
    fun fifoOrderIsInsertionOrder() {
        val s = JobQueueStore()
        s.add(job("3")); s.add(job("1")); s.add(job("2"))
        assertEquals(listOf("3", "1", "2"), s.all().map { it.id })
        assertEquals("3", s.nextWaiting()?.id)
    }

    @Test
    fun addReplacesSameIdInPlace() {
        val s = JobQueueStore()
        s.add(job("1")); s.add(job("2"))
        s.add(job("1").copy(name = "renamed.mp4"))
        assertEquals(2, s.size())
        assertEquals("renamed.mp4", s.all()[0].name)
    }

    @Test
    fun transitionsFollowTheStateMachine() {
        val s = JobQueueStore()
        s.add(job("1"))
        // DONE/FAILED are unreachable from WAITING.
        assertFalse(s.markDone("1", "/x.mp4"))
        assertFalse(s.markFailed("1", "boom"))
        assertTrue(s.markRunning("1"))
        // A second start is refused.
        assertFalse(s.markRunning("1"))
        assertTrue(s.markDone("1", "/out.mp4"))
        assertEquals(QueueJobState.DONE, s.find("1")?.state)
        assertEquals("/out.mp4", s.find("1")?.outputPath)
        // A finished job cannot be cancelled or re-run.
        assertFalse(s.markCancelled("1"))
        assertFalse(s.markRunning("1"))
    }

    @Test
    fun cancelWorksFromWaitingAndRunning() {
        val s = JobQueueStore()
        s.add(job("1")); s.add(job("2"))
        assertTrue(s.markCancelled("1"))
        assertTrue(s.markRunning("2"))
        assertTrue(s.markCancelled("2"))
        assertNull(s.nextWaiting())
    }

    @Test
    fun removeRefusesRunningJobs() {
        val s = JobQueueStore()
        s.add(job("1")); s.add(job("2"))
        assertTrue(s.markRunning("1"))
        assertNull(s.remove("1"))
        assertEquals("2", s.remove("2")?.id)
        assertEquals(1, s.size())
    }

    @Test
    fun clearWaitingKeepsEverythingElse() {
        val s = JobQueueStore()
        s.add(job("1")); s.add(job("2")); s.add(job("3"))
        assertTrue(s.markRunning("1"))
        assertTrue(s.markDone("1", "/o.mp4"))
        assertEquals(2, s.clearWaiting())
        assertEquals(listOf("1"), s.all().map { it.id })
    }

    @Test
    fun requeueRunningReturnsStuckJobsToWaiting() {
        val s = JobQueueStore()
        s.add(job("1")); s.add(job("2"))
        assertTrue(s.markRunning("1"))
        assertEquals(1, s.requeueRunning())
        assertEquals(QueueJobState.WAITING, s.find("1")?.state)
        assertEquals("1", s.nextWaiting()?.id)
    }

    @Test
    fun markSavedOnlyFromDone() {
        val s = JobQueueStore()
        s.add(job("1"))
        assertFalse(s.markSaved("1", "content://x"))
        assertTrue(s.markRunning("1"))
        assertTrue(s.markDone("1", "/o.mp4"))
        assertTrue(s.markSaved("1", "content://x"))
        assertEquals("content://x", s.find("1")?.savedLocator)
    }

    @Test
    fun encodeDecodeRoundTripsEverything() {
        val s = JobQueueStore()
        val arabic = job("7", QueueOp.TRIM, "مقطع العيد ٢٠٢٦.mp4")
            .copy(state = QueueJobState.FAILED, errorExcerpt = "end_beyond_duration")
        s.add(job("1"))
        s.add(arabic)
        s.add(job("9", QueueOp.EXTRACT).copy(mp3 = false))
        val back = JobQueueStore.decode(s.encode())
        assertEquals(s.all(), back.all())
    }

    @Test
    fun decodeOfGarbageIsAnEmptyStore() {
        assertEquals(0, JobQueueStore.decode("not json").size())
        assertEquals(0, JobQueueStore.decode("").size())
        assertEquals(0, JobQueueStore.decode("[{\"id\":").size())
    }

    @Test
    fun decodeSkipsUnknownOpsButKeepsValidJobs() {
        val json = "[{\"id\":\"a\",\"op\":\"FLY\",\"uri\":\"u\",\"name\":\"n\"}," +
            "{\"id\":\"b\",\"op\":\"TRIM\",\"uri\":\"u2\",\"name\":\"n2\"}]"
        val s = JobQueueStore.decode(json)
        assertEquals(listOf("b"), s.all().map { it.id })
    }

    @Test
    fun compressPresetsMatchTheM2Tool() {
        assertEquals(20 to 1080, compressPreset(0))
        assertEquals(26 to 720, compressPreset(1))
        assertEquals(32 to 480, compressPreset(2))
        assertEquals(26 to 720, compressPreset(99))
    }

    @Test
    fun outputNamesMirrorTheSingleFileTools() {
        assertEquals("clip1_compressed.mp4", queueOutputName(job("1")))
        assertEquals("clip1_trim.mp4", queueOutputName(job("1", QueueOp.TRIM)))
        assertEquals("clip1_audio.mp3", queueOutputName(job("1", QueueOp.EXTRACT)))
        assertEquals(
            "clip1_audio.wav",
            queueOutputName(job("1", QueueOp.EXTRACT).copy(mp3 = false))
        )
    }

    @Test
    fun projectKindsMatchTheTools() {
        assertEquals(ProjectKind.COMPRESS, queueProjectKind(QueueOp.COMPRESS))
        assertEquals(ProjectKind.TRIM, queueProjectKind(QueueOp.TRIM))
        assertEquals(ProjectKind.MP3, queueProjectKind(QueueOp.EXTRACT))
    }

    @Test
    fun trimArgsAreTheToolsOwnCommand() {
        val args = queueArgsFor(job("1", QueueOp.TRIM), "/in.mp4", "/out.mp4")
        // Input seeking first, then the window length, re-encode.
        assertEquals("-ss", args[1])
        assertEquals("5.000", args[2])
        assertEquals("-t", args[5])
        assertEquals("20.000", args[6])
        assertEquals("/out.mp4", args.last())
    }

    @Test
    fun compressArgsCarryPresetAndScaleDecision() {
        // 1080p source at the balanced preset (max 720) scales.
        val scaled = queueArgsFor(job("1"), "/in.mp4", "/out.mp4")
        val vf = scaled.indexOf("-vf")
        assertTrue(vf > 0)
        assertEquals("scale=-2:720", scaled[vf + 1])
        assertTrue(scaled.contains("26"))
        // A 480p source is never upscaled by the same preset.
        val plain = queueArgsFor(
            job("1").copy(sourceHeight = 480), "/in.mp4", "/out.mp4"
        )
        assertFalse(plain.contains("-vf"))
    }

    @Test
    fun extractArgsHonourFormatAndBitrate() {
        val mp3 = queueArgsFor(job("1", QueueOp.EXTRACT), "/in.mp4", "/out.mp3")
        assertTrue(mp3.contains("libmp3lame"))
        assertTrue(mp3.contains("192k"))
        val wav = queueArgsFor(
            job("1", QueueOp.EXTRACT).copy(mp3 = false), "/in.mp4", "/out.wav"
        )
        assertTrue(wav.contains("pcm_s16le"))
    }
}
