package com.mediaguardian.core.common.util

import java.text.SimpleDateFormat
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeFormatTest {

    private val day = 24L * 60 * 60 * 1000

    @Test
    fun zeroMeansUnknown() {
        assertEquals("—", TimeFormat.fullText(0L))
        assertEquals("—", TimeFormat.shortText(0L))
    }

    @Test
    fun fullTextCarriesTheYear() {
        val millis = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse("2024-03-05 08:09")!!.time
        assertEquals("2024-03-05 08:09", TimeFormat.fullText(millis))
    }

    @Test
    fun shortTextDropsYearOnlyInsideOneYear() {
        val now = System.currentTimeMillis()
        assertTrue(TimeFormat.shortText(now - 2 * day, now).matches(Regex("\\d{2}-\\d{2} \\d{2}:\\d{2}")))
        assertTrue(TimeFormat.shortText(now - 400 * day, now).matches(Regex("\\d{4}-\\d{2}-\\d{2}")))
    }

    @Test
    fun futureTimestampKeepsTheCompactForm() {
        val now = System.currentTimeMillis()
        assertTrue(TimeFormat.shortText(now + day, now).matches(Regex("\\d{2}-\\d{2} \\d{2}:\\d{2}")))
    }
}
