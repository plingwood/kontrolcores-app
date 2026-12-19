package com.kontrolcore.mobile.core

/**
 * Which Android notification an alert earns and how loud (FD NOT-01 to NOT-05, section 19). Pure: the same input gives the same decision, so flood control,
 * grouping, quiet hours and lock-screen privacy can be tested without a phone. Android itself has the last word (channel settings, Do Not Disturb); nothing here
 * tries to override it.
 */
enum class Category(val channelId: String, val title: String, val blurb: String, val defaultOn: Boolean) {
    CRITICAL("critical", "Critical incidents", "On · high importance", true),
    FAILURES("failures", "Automation failures", "On · default importance", true),
    COMPLETIONS("completions", "Run completions", "Off", false),
    INFRASTRUCTURE("infrastructure", "Infrastructure", "On · default importance", true),
    COMMANDS("commands", "Command updates", "On · default importance", true),
}

data class NotifyPrefs(
    val enabled: Map<Category, Boolean> = Category.entries.associateWith { it.defaultOn },
    /** Quiet hours as minutes after midnight, local; both -1 means off. */
    val quietStart: Int = -1,
    val quietEnd: Int = -1,
    /** Whether a critical incident still alerts during quiet hours (off by default; it never overrides Do Not Disturb). */
    val criticalBreaksQuiet: Boolean = false,
    /** Hide details on the lock screen (on by default). */
    val hideOnLockScreen: Boolean = true,
) {
    fun on(c: Category): Boolean = enabled[c] ?: c.defaultOn
}

data class Notice(
    val category: Category,
    /** One notification per key: a repeat for the same incident updates the one on screen instead of adding another (NOT-04). */
    val groupKey: String,
    val title: String,
    val text: String,
    /** The text for the lock screen: no scenario name, no step, no address. */
    val publicTitle: String,
    val publicText: String,
    /** Make no sound or vibration: a reminder of something already announced, or quiet hours. */
    val silent: Boolean,
    /** Open the incident or the run, by id (deep link). */
    val incidentId: String,
    val runId: String,
)

object NotifyPolicy {
    fun quiet(prefs: NotifyPrefs, minutesNow: Int): Boolean {
        val s = prefs.quietStart; val e = prefs.quietEnd
        if (s < 0 || e < 0 || s == e) return false
        return if (s < e) minutesNow in s until e else minutesNow >= s || minutesNow < e
    }

    /**
     * The notification for a message that has just arrived, or null for none. [incidents] are worked out after the message was added, so severity and the
     * occurrence count include it. [waiting] is whether the phone has a command of its own still waiting (only then is a reply worth a notification).
     */
    fun plan(m: NtfyMessage, incidents: List<Incident>, prefs: NotifyPrefs, minutesNow: Int, waiting: Boolean, nowSeconds: Long, freshSeconds: Long = 600): Notice? {
        if (!m.isMessage || nowSeconds - m.time > freshSeconds) return null
        val a = Alerts.classify(m) ?: return null
        val quiet = quiet(prefs, minutesNow)
        val generic = "KontrolCore • "
        if (a.kind == AlertKind.COMMAND) return null
        val reply = Replies.parse(m)
        if (reply != null) {
            if (!waiting || !prefs.on(Category.COMMANDS)) return null
            val t = a.title.ifEmpty { "Command update" }
            return Notice(Category.COMMANDS, "command", "KontrolCore: $t", reply.text.lineSequence().firstOrNull { it.isNotBlank() } ?: "", generic + "Command update", "Your computer answered a command.", quiet, "", "")
        }
        val incident = incidents.firstOrNull { it.name.equals(a.name, true) }
        return when {
            a.needsYou && a.name.isNotEmpty() && incident != null -> {
                val critical = incident.severity == Severity.CRITICAL
                val cat = when { a.kind == AlertKind.QUIET || a.kind == AlertKind.ATTENTION -> Category.INFRASTRUCTURE; critical -> Category.CRITICAL; else -> Category.FAILURES }
                if (!prefs.on(cat)) return null
                val reminder = a.title.startsWith("Still failing")
                val silent = reminder || (quiet && !(critical && prefs.criticalBreaksQuiet))
                val summary = if (incident.failingRuns > 1) "${incident.failingRuns} failing runs" else incident.summary
                Notice(cat, incident.id, a.title, listOf(summary, a.step.ifEmpty { "" }).filter { it.isNotEmpty() }.joinToString(" · "), generic + "Automation needs attention",
                    "An incident requires review in your workspace.", silent, incident.id, incident.runRef)
            }
            a.kind == AlertKind.RECOVERED || a.title.startsWith("Suite ") -> {
                if (!prefs.on(Category.COMPLETIONS)) return null
                Notice(Category.COMPLETIONS, "completions", a.title, a.body.lineSequence().firstOrNull { it.isNotBlank() } ?: "", generic + "Run completed", "A run finished in your workspace.", true, "", "")
            }
            else -> null
        }
    }
}
