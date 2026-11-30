package com.saathi.protocol

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StopWordsTest {

    @Test
    fun aStopAndNothingMore() {
        for (said in listOf("ruko", "रुको", "bas karo", "ruko yaar", "stop", "Maya ruko abhi", "बस करो")) {
            assertTrue(SpokenAnswers.isOnlyStop(said), said)
        }
    }

    @Test
    fun aStopThatGoesOnWithANewRequest() {
        for (said in listOf("ruko, dusra wala kholo", "रुको, पहला वाला वीडियो चलाओ", "ruko display wala kholo")) {
            assertTrue(SpokenAnswers.isStop(said), said)
            assertFalse(SpokenAnswers.isOnlyStop(said), said)
        }
        assertFalse(SpokenAnswers.isOnlyStop("dusra wala kholo"), "no stop word at all")
    }
}
