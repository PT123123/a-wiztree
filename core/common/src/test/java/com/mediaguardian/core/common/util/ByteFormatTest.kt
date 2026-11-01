package com.mediaguardian.core.common.util

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ByteFormatTest {

    private val us = Locale.US

    @Test
    fun `bytes below the first step stay exact`() {
        assertEquals("0 B", ByteFormat.human(0, us))
        assertEquals("1023 B", ByteFormat.human(1023, us))
    }

    @Test
    fun `scaled units get two decimals below ten and one above`() {
        assertEquals("1.00 KB", ByteFormat.human(1024, us))
        assertEquals("1.50 KB", ByteFormat.human(1536, us))
        assertEquals("10.0 MB", ByteFormat.human(10L * 1024 * 1024, us))
        assertEquals("1.40 GB", ByteFormat.human(1_500_000_000L, us))
    }

    @Test
    fun `a negative delta keeps its sign instead of falling back to bytes`() {
        assertEquals("-1.00 KB", ByteFormat.human(-1024, us))
    }

    @Test
    fun `the unit ladder stops at petabytes`() {
        val petabyte = 1024L * 1024 * 1024 * 1024 * 1024
        assertEquals("5.00 PB", ByteFormat.human(5L * petabyte, us))
        assertTrue(ByteFormat.human(Long.MAX_VALUE, us).endsWith(" PB"))
    }

    @Test
    fun `compact is single letter and fits a treemap cell`() {
        assertEquals("0B", ByteFormat.compact(0))
        assertEquals("1.0K", ByteFormat.compact(1024))
        assertEquals("1.4M", ByteFormat.compact(1_500_000))
        assertTrue(ByteFormat.compact(Long.MAX_VALUE).endsWith("P"))
    }

    @Test
    fun `percent is clamped so a rolled-up folder cannot read as 120 percent`() {
        assertEquals(0.5f, ByteFormat.percent(2, 4), 0.0001f)
        assertEquals(1f, ByteFormat.percent(20, 10), 0.0001f)
        assertEquals(0f, ByteFormat.percent(-5, 10), 0.0001f)
        assertEquals(0f, ByteFormat.percent(5, 0), 0.0001f)
        assertEquals("33.3%", ByteFormat.percentText(1, 3))
    }

    @Test
    fun `duration only grows an hour field when there is one`() {
        assertEquals("00:00", ByteFormat.duration(0))
        assertEquals("00:00", ByteFormat.duration(999))
        assertEquals("01:05", ByteFormat.duration(65_000))
        assertEquals("10:00", ByteFormat.duration(600_000))
        assertEquals("2:02:05", ByteFormat.duration(7_325_000))
        assertEquals("00:00", ByteFormat.duration(-1))
    }
}
