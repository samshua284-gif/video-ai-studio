package com.hilalsameer.videoaistudio.media

/**
 * The processing queue model (0.13.0, TD-039): the one engine
 * behind both remaining M8 dashboard cards. The agreed
 * semantics (owner, 2026-11-28): the Queue is the work order
 * of upcoming jobs; Batch is one operation applied to several
 * files, and each file becomes one queued job. Pure Kotlin
 * with hand-rolled JSON, no Android dependencies, so the
 * whole store is host-testable exactly as it ships (the
 * ProjectStore discipline, TD-016).
 *
 * A job is one of the three M2 operations — compress, trim,
 * extract audio — with the operation's own settings captured
 * at enqueue time, so a queued job never depends on whatever
 * a tool screen happens to show later. The store keeps jobs
 * in strict insertion (FIFO) order: the queue IS the order.
 *
 * State machine: WAITING → RUNNING → DONE / FAILED /
 * CANCELLED, and WAITING → CANCELLED. A job left RUNNING by
 * a dead process is returned to WAITING by
 * [JobQueueStore.requeueRunning] when the drain next starts
 * — the work was never finished, so it is never shown as
 * anything but unfinished.
 */
enum class QueueOp { COMPRESS, TRIM, EXTRACT }

enum class QueueJobState { WAITING, RUNNING, DONE, FAILED, CANCELLED }

data class QueueJob(
    val id: String,
    val op: QueueOp,
    val uri: String,
    val name: String,
    val durationMs: Long,
    val sourceHeight: Int,
    /** COMPRESS: quality preset index (0 high, 1 balanced, 2 small). */
    val quality: Int = 1,
    /** TRIM: the cut window in seconds. */
    val startSec: Double = 0.0,
    val endSec: Double = 0.0,
    /** EXTRACT: MP3 (with bitrate) or WAV. */
    val mp3: Boolean = true,
    val bitrateKbps: Int = 192,
    val state: QueueJobState = QueueJobState.WAITING,
    val outputPath: String = "",
    val errorExcerpt: String = "",
    /** Where the output was published on Save; empty until then. */
    val savedLocator: String = "",
    val createdAt: Long = 0L
)

/** The compress quality presets, exactly the M2 tool's
 *  (MediaToolScreen): (CRF, max output height). */
fun compressPreset(quality: Int): Pair<Int, Int> = when (quality) {
    0 -> 20 to 1080
    2 -> 32 to 480
    else -> 26 to 720
}

/** The export file name a job's output gets — the same
 *  suffixes the single-file tools use. */
fun queueOutputName(job: QueueJob): String {
    val base = job.name.substringBeforeLast('.', job.name)
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
    return when (job.op) {
        QueueOp.COMPRESS -> base + "_compressed.mp4"
        QueueOp.TRIM -> base + "_trim.mp4"
        QueueOp.EXTRACT -> base + if (job.mp3) "_audio.mp3" else "_audio.wav"
    }
}

/** The FFmpeg arguments a job runs — built by the same pure
 *  [MediaCommands] builders the single-file tools use, so a
 *  queued job and a hand-run job are the same operation. */
fun queueArgsFor(job: QueueJob, inputPath: String, outputPath: String): Array<String> =
    when (job.op) {
        QueueOp.COMPRESS -> {
            val (crf, maxH) = compressPreset(job.quality)
            MediaCommands.compress(inputPath, outputPath, crf, maxH, job.sourceHeight)
        }
        QueueOp.TRIM ->
            MediaCommands.trim(inputPath, outputPath, job.startSec, job.endSec)
        QueueOp.EXTRACT ->
            MediaCommands.extractAudio(inputPath, outputPath, job.mp3, job.bitrateKbps)
    }

/** The Projects kind a job's saved output registers as. */
fun queueProjectKind(op: QueueOp): ProjectKind = when (op) {
    QueueOp.COMPRESS -> ProjectKind.COMPRESS
    QueueOp.TRIM -> ProjectKind.TRIM
    QueueOp.EXTRACT -> ProjectKind.MP3
}

class JobQueueStore {
    private val jobs = ArrayList<QueueJob>()

    /** Append (or replace by id) keeping FIFO order. */
    fun add(job: QueueJob) {
        val idx = jobs.indexOfFirst { it.id == job.id }
        if (idx >= 0) jobs[idx] = job else jobs.add(job)
    }

    /** All jobs in queue order (oldest first). */
    fun all(): List<QueueJob> = ArrayList(jobs)

    fun find(id: String): QueueJob? = jobs.firstOrNull { it.id == id }

    fun size(): Int = jobs.size

    /** The next job to run: the oldest WAITING one. */
    fun nextWaiting(): QueueJob? = jobs.firstOrNull { it.state == QueueJobState.WAITING }

    /** Remove a job; a RUNNING job cannot be removed (it is
     *  being worked on — cancel it instead). */
    fun remove(id: String): QueueJob? {
        val idx = jobs.indexOfFirst { it.id == id }
        if (idx < 0 || jobs[idx].state == QueueJobState.RUNNING) return null
        return jobs.removeAt(idx)
    }

    /** Remove every WAITING job; returns how many were removed. */
    fun clearWaiting(): Int {
        val n = jobs.count { it.state == QueueJobState.WAITING }
        jobs.removeAll { it.state == QueueJobState.WAITING }
        return n
    }

    fun markRunning(id: String): Boolean =
        transition(id, setOf(QueueJobState.WAITING)) { it.copy(state = QueueJobState.RUNNING) }

    fun markDone(id: String, outputPath: String): Boolean =
        transition(id, setOf(QueueJobState.RUNNING)) {
            it.copy(state = QueueJobState.DONE, outputPath = outputPath, errorExcerpt = "")
        }

    fun markFailed(id: String, excerpt: String): Boolean =
        transition(id, setOf(QueueJobState.RUNNING)) {
            it.copy(state = QueueJobState.FAILED, errorExcerpt = excerpt)
        }

    fun markCancelled(id: String): Boolean =
        transition(id, setOf(QueueJobState.WAITING, QueueJobState.RUNNING)) {
            it.copy(state = QueueJobState.CANCELLED)
        }

    fun markSaved(id: String, locator: String): Boolean =
        transition(id, setOf(QueueJobState.DONE)) { it.copy(savedLocator = locator) }

    /** Jobs a dead process left RUNNING go back to WAITING. */
    fun requeueRunning(): Int {
        var n = 0
        for (i in jobs.indices) {
            if (jobs[i].state == QueueJobState.RUNNING) {
                jobs[i] = jobs[i].copy(state = QueueJobState.WAITING)
                n++
            }
        }
        return n
    }

    private fun transition(
        id: String, from: Set<QueueJobState>, change: (QueueJob) -> QueueJob
    ): Boolean {
        val idx = jobs.indexOfFirst { it.id == id }
        if (idx < 0 || jobs[idx].state !in from) return false
        jobs[idx] = change(jobs[idx])
        return true
    }

    /** Serialize the whole queue as a JSON array, in order. */
    fun encode(): String {
        val sb = StringBuilder()
        sb.append('[')
        jobs.forEachIndexed { i, j ->
            if (i > 0) sb.append(',')
            sb.append('{')
            strField(sb, "id", j.id, true)
            strField(sb, "op", j.op.name, false)
            strField(sb, "uri", j.uri, false)
            strField(sb, "name", j.name, false)
            sb.append(",\"durationMs\":").append(j.durationMs)
            sb.append(",\"sourceHeight\":").append(j.sourceHeight)
            sb.append(",\"quality\":").append(j.quality)
            sb.append(",\"startSec\":").append(j.startSec)
            sb.append(",\"endSec\":").append(j.endSec)
            strField(sb, "mp3", if (j.mp3) "1" else "0", false)
            sb.append(",\"bitrate\":").append(j.bitrateKbps)
            strField(sb, "state", j.state.name, false)
            strField(sb, "output", j.outputPath, false)
            strField(sb, "error", j.errorExcerpt, false)
            strField(sb, "saved", j.savedLocator, false)
            sb.append(",\"createdAt\":").append(j.createdAt)
            sb.append('}')
        }
        sb.append(']')
        return sb.toString()
    }

    private fun strField(sb: StringBuilder, name: String, value: String, first: Boolean) {
        if (!first) sb.append(',')
        sb.append('"').append(name).append("\":")
        appendQueueJsonString(sb, value)
    }

    companion object {
        /**
         * Parse a queue written by [encode]. Any malformation
         * yields whatever valid jobs could be read, or an
         * empty store; a corrupt queue file must never crash
         * the app (the ProjectStore rule).
         */
        fun decode(json: String): JobQueueStore {
            val store = JobQueueStore()
            try {
                val p = QueueJsonParser(json)
                p.skipWs()
                p.expect('[')
                p.skipWs()
                if (p.tryConsume(']')) return store
                while (true) {
                    val j = parseJob(p)
                    if (j != null) store.add(j)
                    p.skipWs()
                    if (p.tryConsume(']')) break
                    p.expect(',')
                }
            } catch (e: Exception) {
                // Keep whatever was read so far.
            }
            return store
        }

        private fun parseJob(p: QueueJsonParser): QueueJob? {
            p.skipWs()
            p.expect('{')
            var id: String? = null
            var op: QueueOp? = null
            var uri = ""
            var name = ""
            var durationMs = 0L
            var sourceHeight = 0
            var quality = 1
            var startSec = 0.0
            var endSec = 0.0
            var mp3 = true
            var bitrate = 192
            var state = QueueJobState.WAITING
            var output = ""
            var error = ""
            var saved = ""
            var createdAt = 0L
            p.skipWs()
            if (p.tryConsume('}')) return null
            while (true) {
                p.skipWs()
                val key = p.parseString()
                p.skipWs()
                p.expect(':')
                p.skipWs()
                when (key) {
                    "id" -> id = p.parseString()
                    "op" -> op = try {
                        QueueOp.valueOf(p.parseString())
                    } catch (e: Exception) {
                        null
                    }
                    "uri" -> uri = p.parseString()
                    "name" -> name = p.parseString()
                    "durationMs" -> durationMs = p.parseNumber().toLong()
                    "sourceHeight" -> sourceHeight = p.parseNumber().toInt()
                    "quality" -> quality = p.parseNumber().toInt()
                    "startSec" -> startSec = p.parseNumber().toDouble()
                    "endSec" -> endSec = p.parseNumber().toDouble()
                    "mp3" -> mp3 = p.parseString() == "1"
                    "bitrate" -> bitrate = p.parseNumber().toInt()
                    "state" -> state = try {
                        QueueJobState.valueOf(p.parseString())
                    } catch (e: Exception) {
                        QueueJobState.WAITING
                    }
                    "output" -> output = p.parseString()
                    "error" -> error = p.parseString()
                    "saved" -> saved = p.parseString()
                    "createdAt" -> createdAt = p.parseNumber().toLong()
                    else -> p.skipValue()
                }
                p.skipWs()
                if (p.tryConsume('}')) break
                p.expect(',')
            }
            val i = id ?: return null
            val o = op ?: return null
            if (i.isEmpty()) return null
            return QueueJob(
                id = i, op = o, uri = uri, name = name,
                durationMs = durationMs, sourceHeight = sourceHeight,
                quality = quality, startSec = startSec, endSec = endSec,
                mp3 = mp3, bitrateKbps = bitrate, state = state,
                outputPath = output, errorExcerpt = error,
                savedLocator = saved, createdAt = createdAt
            )
        }
    }
}

private fun appendQueueJsonString(sb: StringBuilder, v: String) {
    sb.append('"')
    for (ch in v) {
        when (ch) {
            '"' -> sb.append("\\\"")
            '\\' -> sb.append("\\\\")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            '\b' -> sb.append("\\b")
            '\u000C' -> sb.append("\\f")
            else -> {
                if (ch < ' ') {
                    sb.append("\\u")
                    sb.append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(ch)
                }
            }
        }
    }
    sb.append('"')
}

/** Minimal JSON reader for the fixed queue schema. */
private class QueueJsonParser(private val s: String) {
    private var pos = 0

    fun skipWs() {
        while (pos < s.length && (s[pos] == ' ' || s[pos] == '\t' ||
                s[pos] == '\n' || s[pos] == '\r')
        ) pos++
    }

    fun expect(c: Char) {
        if (pos >= s.length || s[pos] != c) {
            throw IllegalArgumentException("expected $c at $pos")
        }
        pos++
    }

    fun tryConsume(c: Char): Boolean {
        if (pos < s.length && s[pos] == c) {
            pos++
            return true
        }
        return false
    }

    fun parseString(): String {
        expect('"')
        val sb = StringBuilder()
        while (pos < s.length) {
            val ch = s[pos++]
            when (ch) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= s.length) break
                    when (val esc = s[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'u' -> {
                            if (pos + 4 > s.length) {
                                throw IllegalArgumentException("bad unicode escape")
                            }
                            val hex = s.substring(pos, pos + 4)
                            pos += 4
                            sb.append(hex.toInt(16).toChar())
                        }
                        else -> throw IllegalArgumentException("bad escape $esc")
                    }
                }
                else -> sb.append(ch)
            }
        }
        throw IllegalArgumentException("unterminated string")
    }

    /** Read a JSON number token and hand it back as text. */
    fun parseNumber(): String {
        val start = pos
        while (pos < s.length && (s[pos].isDigit() || s[pos] == '-' ||
                s[pos] == '+' || s[pos] == '.' || s[pos] == 'e' || s[pos] == 'E')
        ) pos++
        if (pos == start) throw IllegalArgumentException("expected number at $pos")
        return s.substring(start, pos)
    }

    /** Skip any JSON value (used for unknown keys). */
    fun skipValue() {
        skipWs()
        if (pos >= s.length) throw IllegalArgumentException("eof in value")
        when (s[pos]) {
            '"' -> parseString()
            '{' -> {
                pos++
                skipWs()
                if (tryConsume('}')) return
                while (true) {
                    skipWs()
                    parseString()
                    skipWs()
                    expect(':')
                    skipValue()
                    skipWs()
                    if (tryConsume('}')) return
                    expect(',')
                }
            }
            '[' -> {
                pos++
                skipWs()
                if (tryConsume(']')) return
                while (true) {
                    skipValue()
                    skipWs()
                    if (tryConsume(']')) return
                    expect(',')
                }
            }
            else -> {
                while (pos < s.length && s[pos] != ',' && s[pos] != '}' &&
                    s[pos] != ']' && s[pos] != ' ' && s[pos] != '\n'
                ) pos++
            }
        }
    }
}
