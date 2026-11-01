package com.mediaguardian.core.common.util

import java.util.Locale
import kotlin.math.abs

object ByteFormat {

    private val UNITS = arrayOf("B", "KB", "MB", "GB", "TB", "PB")

    fun human(bytes: Long, locale: Locale = Locale.getDefault()): String {
        if (bytes < 0) return "-" + human(-bytes, locale)
        if (bytes < 1024) return "$bytes B"
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < UNITS.size - 1) {
            value /= 1024.0
            unit++
        }
        val decimals = if (value < 10 && unit > 0) 2 else 1
        return String.format(locale, "%,.${decimals}f %s", value, UNITS[unit])
    }

    /** Short form for treemap cells, where "1.24 GB" does not fit. */
    fun compact(bytes: Long): String {
        if (bytes < 1024) return "${bytes}B"
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < UNITS.size - 1) {
            value /= 1024.0
            unit++
        }
        return String.format(Locale.US, "%.1f%s", value, UNITS[unit][0])
    }

    fun percent(part: Long, total: Long): Float =
        if (total <= 0L) 0f else (part.toFloat() / total.toFloat()).coerceIn(0f, 1f)

    fun percentText(part: Long, total: Long): String =
        String.format(Locale.US, "%.1f%%", abs(percent(part, total) * 100f))

    fun duration(millis: Long): String {
        if (millis <= 0) return "00:00"
        val totalSeconds = millis / 1000
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }
}
