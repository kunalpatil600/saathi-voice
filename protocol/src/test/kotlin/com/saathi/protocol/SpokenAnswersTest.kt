package com.saathi.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpokenAnswersTest {

    @Test
    fun yesAndNoInAnyScript() {
        for (yes in listOf("हाँ", "हां जी", "haan bhejo", "Yes.", "ठीक है भेज दो")) assertEquals(true, SpokenAnswers.yesOrNo(yes), yes)
        for (no in listOf("नहीं", "nahi", "mat bhejo", "No!", "नहीं, मत भेजो")) assertEquals(false, SpokenAnswers.yesOrNo(no), no)
    }

    @Test
    fun anyNoWinsAndOtherTalkIsNeither() {
        assertEquals(false, SpokenAnswers.yesOrNo("haan nahi"), "saying no is the safe reading")
        assertNull(SpokenAnswers.yesOrNo("मौसम कैसा है"))
    }

    @Test
    fun onlyAPlainYesConfirmsATap() {
        for (yes in listOf("हाँ", "haan ji", "haan bhej do", "theek hai", "Yes.", "ok", "हाँ जी")) {
            assertTrue(SpokenAnswers.isPlainYes(yes), yes)
        }
        for (other in listOf("ji, pehle wala kholo", "haan aur pehle wala bhi kholo", "ok google search karo", "nahi", "haan nahi", "", "मौसम कैसा है")) {
            assertFalse(SpokenAnswers.isPlainYes(other), other)
        }
    }

    @Test
    fun stopWords() {
        assertTrue(SpokenAnswers.isStop("रुको"))
        assertTrue(SpokenAnswers.isStop("band karo"))
        assertFalse(SpokenAnswers.isStop("हाँ"))
    }

    @Test
    fun followUpsPointBack() {
        for (said in listOf("isko full screen karo", "इसे फुल स्क्रीन करो", "dusra wala chalao", "थोड़ी आवाज़ बढ़ाओ", "video roko", "agla gaana"))
            assertTrue(FollowUp.refersBack(said), said)
        for (said in listOf("YouTube par Hanuman Chalisa chalao", "Ramesh ko call karo", "WhatsApp kholo"))
            assertFalse(FollowUp.refersBack(said), said)
    }
}
