package com.saathi.app.actions

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NameMatcherTest {

    private val contacts = listOf("Ramesh Kumar", "Mummy", "Beta Rahul", "Sunita Didi", "Dr. Sharma", "Rameshwar")

    private fun pick(spoken: String) = NameMatcher.best(spoken, contacts) { it }

    @Test
    fun devanagariFindsLatinNames() {
        assertEquals("Ramesh Kumar", pick("रमेश"))
        assertEquals("Mummy", pick("मम्मी"))
        assertEquals("Sunita Didi", pick("सुनीता"))
        assertEquals("Dr. Sharma", pick("शर्मा"))
    }

    @Test
    fun latinAndCaseDontMatter() {
        assertEquals("Ramesh Kumar", pick("ramesh"))
        assertEquals("Beta Rahul", pick("Beta"))
        assertEquals("Rameshwar", pick("rameshwar"))
    }

    @Test
    fun wholeNameBeatsPrefix() {
        // "Ramesh" is a full word of "Ramesh Kumar" and only a prefix of "Rameshwar".
        assertEquals("Ramesh Kumar", NameMatcher.best("Ramesh", listOf("Rameshwar", "Ramesh Kumar")) { it })
    }

    @Test
    fun noMatchIsNull() {
        assertNull(pick("Gopal"))
        assertNull(pick(""))
    }

    @Test
    fun appLabelsMatchAcrossScripts() {
        val apps = listOf("Flipkart", "WhatsApp", "Amazon Shopping", "Ola")
        assertEquals("Flipkart", NameMatcher.best("फ्लिपकार्ट", apps) { it })
        assertEquals("WhatsApp", NameMatcher.best("व्हाट्सऐप", apps) { it })
        assertEquals("Amazon Shopping", NameMatcher.best("amazon", apps) { it })
    }
}
