package com.kontrolcore.mobile.core

/**
 * Runs (FD RUN-01 to RUN-08). The computer reports a run only when it fails, when a suite finishes, when a scenario recovers, and when it was started from the
 * phone (a RESULT line). So the list is what the computer has said, not a live view of its runner: nothing here is invented, progress is never extrapolated, and a
 * run started from the phone stays "waiting for your computer" until it says otherwise.
 */
enum class RunState { QUEUED, RUNNING, STOP_REQUESTED, PASSED, FAILED, CANCELLED, TIMED_OUT, UNKNOWN }
enum class RunKind { SCENARIO, SUITE }
enum class RunSource { THIS_PHONE, COMPUTER }

data class RunEntry(
    /** "r-<command id>" for a run started here, "a-<ntfy id>" for one the computer reported. */
    val id: String,
    val name: String,
    val kind: RunKind,
    val state: RunState,
    val startedAt: Long,
    val endedAt: Long,
    val source: RunSource,
    val commandId: String,
    val incidentId: String,
    val step: String,
    val detail: String,
    val url: String,
    /** The one line the computer wrote about the outcome. */
    val line: String,
    val messageId: String,
) {
    val active: Boolean get() = state == RunState.QUEUED || state == RunState.RUNNING || state == RunState.STOP_REQUESTED || state == RunState.UNKNOWN
    val terminal: Boolean get() = !active
    /** A reference to quote or paste: stable for the run. */
    val reference: String get() = "R-" + id.substringAfter('-').take(6).uppercase()
    val seconds: Long get() = if (endedAt > 0 && startedAt > 0) endedAt - startedAt else 0L
}

object RunBook {
    private const val DUPLICATE_WINDOW = 180L

    fun build(messages: List<NtfyMessage>, views: List<CommandView>, now: Long): List<RunEntry> {
        val phone = ArrayList<RunEntry>()
        for (v in views) {
            val r = v.record
            if (r.type != "run" && r.type != "start") continue
            val start = if (r.publishedAt > 0) r.publishedAt else r.submittedAt
            val stopping = views.any { it.record.type == "stop" && it.record.target.equals(r.target, true) && it.record.submittedAt >= r.submittedAt && it.pending }
            val kind = if (r.kind == "suite") RunKind.SUITE else RunKind.SCENARIO
            val state = when (v.state) {
                CommandState.REJECTED, CommandState.FAILED, CommandState.EXPIRED -> continue // a refused or never-read command is a command failure, not a failed run
                CommandState.COMPLETED -> when (v.verdict) { "passed" -> RunState.PASSED; "failed" -> RunState.FAILED; "cancelled" -> RunState.CANCELLED; else -> continue }
                else -> if (stopping) RunState.STOP_REQUESTED else RunState.UNKNOWN
            }
            val ended = if (state == RunState.PASSED || state == RunState.FAILED || state == RunState.CANCELLED) v.answeredAt else 0L
            phone.add(RunEntry("r-${r.id}", r.target, kind, state, start, ended, RunSource.THIS_PHONE, r.id, IncidentBook.idFor(r.target), "", "", "",
                if (ended > 0) v.note else "", v.ntfyId))
        }
        val reported = ArrayList<RunEntry>()
        val seen = HashSet<String>()
        for (m in messages.sortedBy { it.time }) {
            val key = m.id.ifEmpty { "${m.time}|${m.title}" }
            if (!seen.add(key)) continue
            val a = Alerts.classify(m) ?: continue
            if (a.kind == AlertKind.COMMAND || a.kind == AlertKind.REPLY) continue
            val suiteWord = Regex("""^Suite (passed|failed|stopped): (.+)$""").find(a.title)
            val reminder = a.title.startsWith("Still failing")
            val entry: RunEntry? = when {
                suiteWord != null -> {
                    val v = suiteWord.groupValues[1]
                    RunEntry("a-${m.id}", a.name, RunKind.SUITE, when (v) { "passed" -> RunState.PASSED; "failed" -> RunState.FAILED; else -> RunState.CANCELLED }, 0, m.time, RunSource.COMPUTER, "",
                        IncidentBook.idFor(a.name), "", "", "", a.body.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: "", m.id)
                }
                a.kind == AlertKind.RECOVERED -> RunEntry("a-${m.id}", a.name, RunKind.SCENARIO, RunState.PASSED, 0, m.time, RunSource.COMPUTER, "", IncidentBook.idFor(a.name), "", "", a.url,
                    a.body.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: "It is passing again.", m.id)
                (a.kind == AlertKind.FAILING || a.kind == AlertKind.NEEDS_LOOK) && !reminder && a.name.isNotEmpty() ->
                    RunEntry("a-${m.id}", a.name, RunKind.SCENARIO, RunState.FAILED, 0, m.time, RunSource.COMPUTER, "", IncidentBook.idFor(a.name), a.step, a.stepDetail, a.url,
                        if (a.kind == AlertKind.NEEDS_LOOK) "Every check passed, but something needs a look." else a.title, m.id)
                else -> null
            }
            if (entry != null) reported.add(entry)
        }
        // A run started here and the failure alert for the same run are one run: keep the one this phone started and carry the alert's detail onto it.
        val merged = ArrayList<RunEntry>(phone)
        for (e in reported) {
            val twin = if (e.state == RunState.FAILED) phone.indexOfFirst { it.state == RunState.FAILED && it.name.equals(e.name, true) && Math.abs(it.endedAt - e.endedAt) <= DUPLICATE_WINDOW } else -1
            if (twin >= 0) {
                val t = merged[merged.indexOfFirst { it.id == phone[twin].id }]
                merged[merged.indexOf(t)] = t.copy(step = e.step.ifEmpty { t.step }, detail = e.detail.ifEmpty { t.detail }, url = e.url.ifEmpty { t.url })
            } else merged.add(e)
        }
        // After an hour the computer has stopped waiting for a run it never reported.
        return merged.map { if (it.active && it.startedAt > 0 && now - it.startedAt > CommandLedger.RUN_FORGOTTEN) it.copy(state = RunState.TIMED_OUT) else it }
            .sortedWith(compareByDescending<RunEntry> { it.active }.thenByDescending { maxOf(it.endedAt, it.startedAt) }.thenBy { it.id })
    }

    /** Home's operational snapshot: what is current, and the outcomes of completed runs in a stated window (cancelled runs are neither passed nor failed). */
    data class Snapshot(val running: Int, val queued: Int?, val passed: Int, val failed: Int, val windowSeconds: Long)

    fun snapshot(runs: List<RunEntry>, now: Long, windowSeconds: Long = 86400L): Snapshot {
        val inWindow = runs.filter { it.terminal && it.endedAt >= now - windowSeconds }
        return Snapshot(runs.count { it.active && it.state != RunState.QUEUED }, if (runs.any { it.state == RunState.QUEUED }) runs.count { it.state == RunState.QUEUED } else null,
            inWindow.count { it.state == RunState.PASSED }, inWindow.count { it.state == RunState.FAILED }, windowSeconds)
    }

    enum class Tab { ACTIVE, HISTORY, FAILED }

    fun filter(runs: List<RunEntry>, tab: Tab, query: String = "", automation: String = ""): List<RunEntry> {
        val q = query.trim().lowercase()
        return runs.filter { r ->
            when (tab) { Tab.ACTIVE -> r.active; Tab.HISTORY -> r.terminal; Tab.FAILED -> r.state == RunState.FAILED || r.state == RunState.TIMED_OUT } &&
                (automation.isEmpty() || r.name.equals(automation, true)) &&
                (q.isEmpty() || r.name.lowercase().contains(q) || r.reference.lowercase().contains(q) || r.step.lowercase().contains(q) || r.line.lowercase().contains(q))
        }
    }
}
