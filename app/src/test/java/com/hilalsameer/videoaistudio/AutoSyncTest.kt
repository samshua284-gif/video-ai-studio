package com.hilalsameer.videoaistudio

import com.hilalsameer.videoaistudio.media.AsrSegment
import com.hilalsameer.videoaistudio.media.AutoSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/**
 * TD-035 (0.11.4): the auto-sync measurement, twin of the
 * mt114 host harness — normalization, the Dice similarity,
 * planted-shift recovery under ASR-like corruption, the
 * honest failures (different language, empty reference),
 * the zero clamps, and re-measure idempotence.
 */
class AutoSyncTest {

    private val sentences = listOf(
        "The river runs cold and clear under the old stone bridge",
        "We leave the village before the sun climbs over the hills",
        "A narrow path winds through the pine forest toward the lake",
        "The fishermen mend their nets beside the quiet harbour wall",
        "Dark clouds gather slowly above the mountain ridge at dusk",
        "She carries a lantern down the steps to the water gate",
        "The market opens early with bread and honey and dried figs",
        "Winter winds shake the shutters of the small blue house",
        "He reads the letter twice before folding it into his pocket",
        "Children chase the goats along the dusty road to school",
        "The train crosses the valley bridge as the bells ring out",
        "Fresh snow covers the orchard and the sleeping garden rows",
        "They built the watchtower from stones gathered in the river",
        "At midnight the lighthouse turns its beam across the bay"
    )

    private fun trueStart(i: Int) = 3.0 + i * 5.0

    private fun cues(offset: Double): List<AsrSegment> =
        sentences.indices.map { i ->
            AsrSegment(trueStart(i) + offset, trueStart(i) + 3.0 + offset, sentences[i])
        }

    private fun reference(): List<AsrSegment> {
        val rnd = Random(114)
        val junk = listOf("banana", "purple", "yesterday", "quickly")
        val refs = ArrayList<AsrSegment>()
        for (i in sentences.indices) {
            if (i == 4 || i == 10) continue
            val words = sentences[i].split(' ').map { w ->
                val r = rnd.nextDouble()
                when {
                    r < 0.05 -> null
                    r < 0.15 -> junk[rnd.nextInt(junk.size)]
                    else -> w
                }
            }.filterNotNull()
            refs += AsrSegment(
                trueStart(i) + rnd.nextDouble(-0.3, 0.3),
                trueStart(i) + 3.0 + rnd.nextDouble(-0.3, 0.3),
                words.joinToString(" ")
            )
        }
        return refs
    }

    @Test
    fun normalizeArabicUnifiesWrittenForms() {
        assertEquals(
            listOf("اهلا", "بالعالم"),
            AutoSync.normalize("أَهْلًا بِالْعَالَمِ!")
        )
        assertEquals(
            listOf("مدرسه", "كبيره", "علي"),
            AutoSync.normalize("مدرسة كبيرة على")
        )
    }

    @Test
    fun normalizeLatinCaseAndPunctuation() {
        assertEquals(
            listOf("hello", "world", "123"),
            AutoSync.normalize("Hello, World! 123")
        )
    }

    @Test
    fun similarityIsDiceOverMultisets() {
        assertEquals(1.0, AutoSync.similarity(listOf("a", "b"), listOf("a", "b")), 1e-9)
        assertEquals(0.5, AutoSync.similarity(listOf("a", "b"), listOf("a", "c")), 1e-9)
        assertEquals(0.0, AutoSync.similarity(emptyList(), listOf("a")), 1e-9)
    }

    @Test
    fun recoversPlantedLateOffset() {
        val r = AutoSync.align(cues(+2.5), reference())
        assertTrue(r.applied)
        assertTrue(abs(r.shiftMs / 1000.0 - (-2.5)) <= 0.35)
    }

    @Test
    fun recoversPlantedEarlyOffset() {
        val r = AutoSync.align(cues(-1.2), reference())
        assertTrue(r.applied)
        assertTrue(abs(r.shiftMs / 1000.0 - 1.2) <= 0.35)
    }

    @Test
    fun alignedFileMeasuresZeroAndDoesNotCompound() {
        val first = AutoSync.align(cues(+2.5), reference())
        assertTrue(first.applied)
        val second = AutoSync.align(first.shifted, reference())
        assertTrue(second.applied)
        assertTrue(abs(second.shiftMs) <= 350)
    }

    @Test
    fun differentLanguageAppliesNothing() {
        val arabic = cues(2.5).mapIndexed { i, c ->
            c.copy(text = "سطر عربي رقم $i لا يطابق كلام الفيلم أبدا")
        }
        val r = AutoSync.align(arabic, reference())
        assertFalse(r.applied)
        assertEquals(arabic, r.shifted)
    }

    @Test
    fun emptyReferenceAppliesNothing() {
        val c = cues(2.5)
        val r = AutoSync.align(c, emptyList())
        assertFalse(r.applied)
        assertEquals(c, r.shifted)
    }

    @Test
    fun applyShiftClampsAtZeroAndKeepsText() {
        val shifted = AutoSync.applyShift(listOf(AsrSegment(0.5, 1.5, "early line")), -2.0)
        assertEquals(0.0, shifted[0].startSec, 1e-9)
        assertTrue(shifted[0].endSec >= shifted[0].startSec + 0.1 - 1e-9)
        assertEquals("early line", shifted[0].text)
    }

    @Test
    fun formatShiftShowsSignAndOneDecimal() {
        assertEquals("+2.3", AutoSync.formatShift(2300))
        assertEquals("-1.2", AutoSync.formatShift(-1200))
        assertEquals("+0.0", AutoSync.formatShift(0))
    }
}
