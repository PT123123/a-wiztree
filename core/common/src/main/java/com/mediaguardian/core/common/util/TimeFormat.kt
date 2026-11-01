package com.mediaguardian.core.common.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Human-readable timestamps for the explorer's rows and detail pane; 0 means "unknown". */
object TimeFormat {

    private val full = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
    private val monthDay = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

    fun fullText(millis: Long): String =
        if (millis <= 0L) "—" else full.format(Date(millis))

    /** Compact form for list rows: drop the year for this year, and the minutes before that. */
    fun shortText(millis: Long, nowMillis: Long = System.currentTimeMillis()): String {
        if (millis <= 0L) return "—"
        val date = Date(millis)
        return if (withinYear(millis, nowMillis)) monthDay.format(date)
        else SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(date)
    }

    private fun withinYear(millis: Long, nowMillis: Long): Boolean =
        nowMillis - millis <= 365L * 24 * 60 * 60 * 1000
}
