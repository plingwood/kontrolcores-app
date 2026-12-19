package com.kontrolcore.mobile

import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Times are kept in UTC (the messages' own unix seconds) and shown in the phone's local time, with the zone where it could be misread (FD "Time semantics"). */
object Fmt {
    fun ago(seconds: Long, now: Long = System.currentTimeMillis() / 1000): String {
        if (seconds <= 0) return "never"
        val d = now - seconds
        return when {
            d < 45 -> "just now"
            d < 3600 -> "${maxOf(1, d / 60)} min ago"
            d < 86400 -> "${d / 3600} h ago"
            d < 7 * 86400 -> "${d / 86400} d ago"
            else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(seconds * 1000))
        }
    }

    /** "09:37", or "18 Dec 09:37" when it is not today. */
    fun clock(seconds: Long, now: Long = System.currentTimeMillis() / 1000): String {
        if (seconds <= 0) return "—"
        val same = SimpleDateFormat("yyyyMMdd", Locale.US)
        val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(seconds * 1000))
        return if (same.format(Date(seconds * 1000)) == same.format(Date(now * 1000))) time else SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(seconds * 1000)) + " " + time
    }

    /** Full local date and time with the zone, for details where ambiguity matters. */
    fun full(seconds: Long): String = if (seconds <= 0) "—" else SimpleDateFormat("d MMM yyyy HH:mm:ss z", Locale.getDefault()).apply { timeZone = TimeZone.getDefault() }.format(Date(seconds * 1000))

    fun duration(seconds: Long): String {
        val s = maxOf(0, seconds)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
    }

    fun count(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"
}
