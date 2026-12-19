package com.kontrolcore.mobile.core

import java.util.zip.CRC32

/**
 * Incidents (FD ALT-01 to ALT-08, state model section 18). The computer does not number its incidents, so the phone derives them from the alerts it hears:
 * one incident per scenario or suite, repeated alerts update its occurrence count (the same message heard twice counts once), a "recovered" alert resolves it,
 * and a new failure after that reopens it. State changes come only from what the computer says (its replies), never from a button press on the phone.
 */
enum class Severity { LOW, MEDIUM, HIGH, CRITICAL }
enum class IncidentState { OPEN, ACKNOWLEDGED, RESOLVED }
enum class EventType { OPENED, OCCURRENCE, REMINDER, ACKNOWLEDGED, MUTED, RESOLVED, REOPENED }

data class IncidentEvent(val time: Long, val type: EventType, val text: String, val messageId: String)

data class Incident(
    /** Stable: made from the name, so the same scenario is the same incident each time it reopens. */
    val id: String,
    val name: String,
    val suite: Boolean,
    val kind: AlertKind,
    val severity: Severity,
    val state: IncidentState,
    val firstSeen: Long,
    val lastSeen: Long,
    /** Distinct alerts heard for this incident since it opened (reminders are not new occurrences). */
    val occurrences: Int,
    /** Runs known to have failed: the largest of the count of failure alerts and the streak the computer reported. */
    val failingRuns: Int,
    val title: String,
    val body: String,
    val step: String,
    val stepDetail: String,
    val url: String,
    /** The ntfy id of the newest failure alert: the run behind it is "a-<this>". */
    val latestFailureMessageId: String,
    val mutedUntil: Long,
    val acknowledgedAt: Long,
    /** "This phone", "A paired phone" or "Your computer"; empty if not acknowledged. */
    val acknowledgedBy: String,
    val resolvedAt: Long,
    val reopened: Int,
    val activity: List<IncidentEvent>,
) {
    val open: Boolean get() = state != IncidentState.RESOLVED
    /** Needs a person: open and not acknowledged. Muted is only a pause in notifications, so it still counts (FD: mute is not closure). */
    val needsAttention: Boolean get() = state == IncidentState.OPEN
    fun muted(now: Long): Boolean = mutedUntil > now
    val runRef: String get() = if (latestFailureMessageId.isEmpty()) "" else "a-$latestFailureMessageId"

    /** One line that says what is wrong, for lists. */
    val summary: String get() = when (kind) {
        AlertKind.QUIET -> "Has gone quiet"
        AlertKind.NEEDS_LOOK -> "Needs a look" + if (step.isNotEmpty()) " · $step" else ""
        AlertKind.ATTENTION -> title.removePrefix("\"$name\"").trim().replaceFirstChar { it.uppercase() }
        else -> (if (failingRuns > 1) "$failingRuns failing runs" else "Failing") + if (step.isNotEmpty()) " · $step" else ""
    }

    /** A plain-text summary for Android's share sheet: never a secret (alerts are already redacted by the extension). */
    fun shareText(): String = buildString {
        append(name).append(" (").append(id).append("): ").append(title).append('\n')
        append("State: ").append(state.name.lowercase()).append(", severity ").append(severity.name.lowercase()).append('\n')
        if (step.isNotEmpty()) append("Step: ").append(step).append('\n')
        if (stepDetail.isNotEmpty()) append(stepDetail).append('\n')
        if (url.isNotEmpty()) append(url).append('\n')
        append(occurrences).append(if (occurrences == 1) " occurrence" else " occurrences")
    }.trimEnd()
}

object IncidentBook {
    /** Resolved incidents are kept this long on the phone (FD section 25: seven days of authorised metadata). */
    const val RETENTION_SECONDS = 7L * 86400
    private val STREAK = Regex("""failed (\d+) times in a row""")
    private val REMINDER_RUNS = Regex("""failed (\d+) run""")

    fun idFor(name: String): String {
        val c = CRC32(); c.update(Ticket.cleanName(name).toByteArray(Charsets.UTF_8))
        return "INC-" + "%06X".format(c.value and 0xFFFFFF)
    }

    private class B(val name: String) {
        var suite = false; var kind = AlertKind.FAILING; var state = IncidentState.OPEN
        var firstSeen = 0L; var lastSeen = 0L; var occurrences = 0; var failingRuns = 0
        var title = ""; var body = ""; var step = ""; var detail = ""; var url = ""; var latestFailure = ""
        var mutedUntil = 0L; var ackAt = 0L; var ackBy = ""; var resolvedAt = 0L; var reopened = 0; var reminders = 0
        val activity = ArrayList<IncidentEvent>()
    }

    /** The incidents, newest and most severe first within the open ones, then the resolved. [own] are this phone's commands, used only to say who acknowledged. */
    fun build(messages: List<NtfyMessage>, now: Long, own: List<CommandView> = emptyList()): List<Incident> {
        val map = LinkedHashMap<String, B>()
        val seen = HashSet<String>()
        val lastAckCommand = HashMap<String, Long>()
        for (m in messages.sortedWith(compareBy<NtfyMessage> { it.time }.thenBy { it.id })) {
            if (!m.isMessage) continue
            // The same message heard twice (a reconnect, a retry) is one event.
            val dedupe = m.id.ifEmpty { "${m.time}|${m.title}|${m.message.hashCode()}" }
            if (!seen.add(dedupe)) continue
            val alert = Alerts.classify(m) ?: continue
            val reply = Replies.parse(m)
            if (alert.kind == AlertKind.COMMAND) {
                if (alert.title.lowercase() == "ack") lastAckCommand[Ticket.cleanName(alert.name)] = m.time
                continue
            }
            if (reply != null) {
                val b = map[Ticket.cleanName(reply.name)] ?: continue
                if (reply.kind == ReplyKind.ACKNOWLEDGED && b.state == IncidentState.OPEN) {
                    b.state = IncidentState.ACKNOWLEDGED; b.ackAt = m.time
                    val mine = own.any { it.record.type == "ack" && it.record.target.equals(b.name, true) && it.state == CommandState.COMPLETED && Math.abs(it.answeredAt - m.time) <= 600 }
                    val cmd = lastAckCommand[Ticket.cleanName(b.name)]
                    b.ackBy = if (mine) "This phone" else if (cmd != null && m.time - cmd <= 600) "A paired phone" else "Your computer"
                    b.activity.add(IncidentEvent(m.time, EventType.ACKNOWLEDGED, "Acknowledged by ${b.ackBy.lowercase()}", m.id))
                } else if (reply.kind == ReplyKind.NOTHING_OPEN && b.state != IncidentState.RESOLVED) {
                    // The computer says it has no open problem for this name (it recovered, or was acknowledged there, and this phone never heard): believe it, so a command
                    // the computer keeps refusing does not leave the alert open here for good. A later alert opens it again.
                    b.state = IncidentState.RESOLVED; b.resolvedAt = m.time; b.lastSeen = m.time; b.mutedUntil = 0
                    b.activity.add(IncidentEvent(m.time, EventType.RESOLVED, "No longer open on your computer", m.id))
                } else if (reply.kind == ReplyKind.SNOOZED && b.state != IncidentState.RESOLVED) {
                    b.mutedUntil = m.time + reply.hours * 3600L
                    b.activity.add(IncidentEvent(m.time, EventType.MUTED, "Muted for ${reply.hours} hour${if (reply.hours == 1) "" else "s"}", m.id))
                }
                continue
            }
            val key = Ticket.cleanName(alert.name)
            if (key.isEmpty()) continue
            if (alert.kind == AlertKind.RECOVERED) {
                val b = map[key] ?: continue
                if (b.state != IncidentState.RESOLVED) {
                    b.state = IncidentState.RESOLVED; b.resolvedAt = m.time; b.lastSeen = m.time; b.mutedUntil = 0
                    b.activity.add(IncidentEvent(m.time, EventType.RESOLVED, alert.body.lineSequence().firstOrNull()?.trim() ?: "Recovered", m.id))
                }
                continue
            }
            if (!alert.needsYou) continue
            val reminder = alert.title.startsWith("Still failing")
            var b = map[key]
            if (b == null || b.state == IncidentState.RESOLVED) {
                val old = b
                b = B(alert.name).also { map[key] = it }
                if (old != null) { b.reopened = old.reopened + 1; b.activity.addAll(old.activity) }
                b.firstSeen = m.time
                b.activity.add(IncidentEvent(m.time, if (old != null) EventType.REOPENED else EventType.OPENED, if (old != null) "Reopened: it failed again" else "Incident opened", m.id))
            }
            b.suite = alert.title.startsWith("Suite ")
            b.kind = alert.kind; b.lastSeen = m.time; b.title = alert.title; b.body = alert.body; b.url = alert.url.ifEmpty { b.url }
            if (alert.step.isNotEmpty()) { b.step = alert.step; b.detail = alert.stepDetail }
            val streak = STREAK.find(alert.title)?.groupValues?.get(1)?.toIntOrNull() ?: REMINDER_RUNS.find(alert.body)?.groupValues?.get(1)?.toIntOrNull()
            if (reminder) {
                b.reminders++
                b.activity.add(IncidentEvent(m.time, EventType.REMINDER, "Reminder: still failing", m.id))
                if (streak != null) b.failingRuns = maxOf(b.failingRuns, streak)
            } else {
                b.occurrences++
                if (alert.kind == AlertKind.FAILING) { b.failingRuns = maxOf(b.failingRuns + 1, streak ?: 0); b.latestFailure = m.id }
                if (b.occurrences > 1) b.activity.add(IncidentEvent(m.time, EventType.OCCURRENCE, ordinal(b.occurrences) + " occurrence", m.id))
            }
        }
        return map.values.map { b ->
            val severity = when {
                b.kind == AlertKind.FAILING && (b.failingRuns >= 5 || b.reminders > 0) -> Severity.CRITICAL
                b.kind == AlertKind.FAILING -> Severity.HIGH
                else -> Severity.MEDIUM
            }
            Incident(IncidentBook.idFor(b.name), b.name, b.suite, b.kind, severity, b.state, b.firstSeen, b.lastSeen, b.occurrences, b.failingRuns, b.title, b.body, b.step, b.detail, b.url,
                b.latestFailure, if (b.mutedUntil > now) b.mutedUntil else 0L, b.ackAt, b.ackBy, b.resolvedAt, b.reopened, b.activity.toList())
        }.filter { it.state != IncidentState.RESOLVED || it.resolvedAt >= now - RETENTION_SECONDS }
            .sortedWith(compareBy<Incident> { it.state == IncidentState.RESOLVED }.thenByDescending { it.severity.ordinal }.thenByDescending { it.lastSeen })
    }

    private fun ordinal(n: Int): String = "$n" + when { n % 100 in 11..13 -> "th"; n % 10 == 1 -> "st"; n % 10 == 2 -> "nd"; n % 10 == 3 -> "rd"; else -> "th" }

    /** Counts that Home and Alerts both use, so the two never disagree (AC-01). */
    data class Counts(val open: Int, val acknowledged: Int, val resolved: Int, val failingRuns: Int, val worst: Severity?)

    fun counts(incidents: List<Incident>): Counts {
        val open = incidents.filter { it.state == IncidentState.OPEN }
        return Counts(open.size, incidents.count { it.state == IncidentState.ACKNOWLEDGED }, incidents.count { it.state == IncidentState.RESOLVED },
            open.sumOf { it.failingRuns }, open.maxByOrNull { it.severity.ordinal }?.severity)
    }

    data class Filter(
        val state: IncidentState = IncidentState.OPEN,
        val severities: Set<Severity> = emptySet(),
        val automation: String = "",
        /** Only incidents last seen within this many seconds; 0 means any time. */
        val withinSeconds: Long = 0L,
        val query: String = "",
    ) {
        val active: Boolean get() = severities.isNotEmpty() || automation.isNotEmpty() || withinSeconds > 0
    }

    fun filter(incidents: List<Incident>, f: Filter, now: Long): List<Incident> {
        val q = f.query.trim().lowercase()
        return incidents.filter { i ->
            i.state == f.state &&
                (f.severities.isEmpty() || i.severity in f.severities) &&
                (f.automation.isEmpty() || i.name.equals(f.automation, true)) &&
                (f.withinSeconds <= 0 || now - i.lastSeen <= f.withinSeconds) &&
                (q.isEmpty() || i.name.lowercase().contains(q) || i.id.lowercase().contains(q) || i.title.lowercase().contains(q) || i.step.lowercase().contains(q) || i.stepDetail.lowercase().contains(q))
        }
    }
}
