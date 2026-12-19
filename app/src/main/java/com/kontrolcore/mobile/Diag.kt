package com.kontrolcore.mobile

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * A small log of what the app did and what went wrong (FD NFR-08, SET-08): stays on this phone, is never sent anywhere (we run no telemetry service), and is
 * redacted when it is written: no topic, no one-time code, no key-like text, no address beyond its host. The person can read it and share it as a support bundle.
 */
object Diag {
    private const val MAX = 80
    private val lines = ArrayDeque<String>()
    private var file: File? = null
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    @Synchronized fun init(context: Context) {
        if (file != null) return
        file = File(context.applicationContext.filesDir, "diagnostics.log")
        file?.takeIf { it.exists() }?.readLines()?.takeLast(MAX)?.forEach { lines.addLast(it) }
    }

    fun redact(text: String): String {
        var t = text
        for (w in Store.workspaces()) if (w.topic.length >= 3) t = t.replace(w.topic, w.shortTopic)
        t = t.replace(Regex("""#\d{6}\b"""), "#······")
        t = t.replace(Regex("""\b[A-Z2-7]{16,}\b"""), "…")
        t = t.replace(Regex("""(https?://[^/\s?#]+)[^\s]*"""), "$1/…")
        return t.take(300)
    }

    @Synchronized fun log(tag: String, text: String) {
        lines.addLast("${stamp.format(Date())} [$tag] ${redact(text)}")
        while (lines.size > MAX) lines.removeFirst()
        runCatching { file?.writeText(lines.joinToString("\n")) }
    }

    @Synchronized fun recent(): List<String> = lines.toList()

    @Synchronized fun clear() { lines.clear(); runCatching { file?.delete() } }

    /** What the person may share with support: versions, counts and the redacted log. No topic, no key, no alert text. */
    fun bundle(context: Context): String = buildString {
        val v = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        appendLine("KontrolCore Mobile ${v?.versionName ?: "?"} (build ${if (Build.VERSION.SDK_INT >= 28) v?.longVersionCode else "?"})")
        appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Workspaces: ${Store.workspaces().size}; live listening: ${Settings.liveListening}; read-only: ${Settings.readOnly}; theme: ${Settings.theme}")
        for (w in Store.workspaces()) {
            val h = Store.health(w.id); val d = Store.derived(w.id)
            appendLine("- ${w.name} on ${w.host}: ${h.link}, ${d.incidents.size} incidents, ${d.runs.size} runs, ${d.views.size} commands")
        }
        appendLine("Recent events:")
        recent().takeLast(40).forEach { appendLine(it) }
    }
}
