package com.hilalsameer.videoaistudio

import com.hilalsameer.videoaistudio.media.MtLanguages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** TD-021 regression lock: the UI→FLORES map is part of the
 *  NLLB model's contract. The four codes below were verified
 *  against the model's own tokenizer (Xenova/
 *  nllb-200-distilled-600M): each is present in its
 *  vocabulary. 0.6.0–0.9.2 shipped a wrong Arabic code —
 *  one the model does not contain (its Arabic code is
 *  "arb_Arab"; the full story is TD-021) — so every Arabic
 *  request threw inside the worker and, until 0.9.2's
 *  diagnostics surfaced the real error, the failure was
 *  invisible. If this test fails, someone edited the map
 *  away from the model's codes: check the tokenizer, not
 *  this test.
 *
 *  TD-029 (0.10.4): Urdu ("ur" to "urd_Arab") was REMOVED
 *  from the map by the owner's order — transcription never
 *  offered Urdu, so the two tools now serve one language
 *  set: Arabic, English, Hindi, Turkish. The removal is
 *  part of the lock: a re-appearing "ur" entry fails here
 *  exactly like a wrong code would. */
class MtLanguagesTest {

    @Test
    fun mapEqualsTheModelVerifiedCodesExactly() {
        assertEquals(
            linkedMapOf(
                "ar" to "arb_Arab",
                "en" to "eng_Latn",
                "hi" to "hin_Deva",
                "tr" to "tur_Latn"
            ),
            MtLanguages.codes
        )
    }

    @Test
    fun arabicResolvesToArbArab() {
        assertEquals("arb_Arab", MtLanguages.flores("ar"))
    }

    @Test
    fun everyServedLanguageResolves() {
        assertEquals("eng_Latn", MtLanguages.flores("en"))
        assertEquals("hin_Deva", MtLanguages.flores("hi"))
        assertEquals("tur_Latn", MtLanguages.flores("tr"))
    }

    @Test
    fun urduNoLongerResolves() {
        assertNull(MtLanguages.flores("ur"))
    }

    @Test
    fun unknownLanguageResolvesToNull() {
        assertNull(MtLanguages.flores("xx"))
    }
}
