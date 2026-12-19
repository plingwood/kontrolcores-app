package com.kontrolcore.mobile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import com.kontrolcore.mobile.core.CommandState
import com.kontrolcore.mobile.core.CommandView
import com.kontrolcore.mobile.core.Delivery
import com.kontrolcore.mobile.core.EventType
import com.kontrolcore.mobile.core.EvidenceState
import com.kontrolcore.mobile.core.Failure
import com.kontrolcore.mobile.core.Incident
import com.kontrolcore.mobile.core.IncidentState
import com.kontrolcore.mobile.core.RunEntry
import com.kontrolcore.mobile.core.RunKind
import com.kontrolcore.mobile.core.RunSource
import com.kontrolcore.mobile.core.RunState

fun Context.copy(label: String, text: String) { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text)) }
fun Context.share(subject: String, text: String) { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, text), subject)) }

object CommandWords {
    fun state(v: CommandView): Pair<String, Int> = when (v.state) {
        CommandState.SUBMITTING -> (if (v.record.delivery == Delivery.NOT_SENT) "Not sent" else "Sending") to (if (v.record.delivery == Delivery.NOT_SENT) R.color.kc_critical else R.color.kc_warning)
        CommandState.ACCEPTED -> "Accepted" to R.color.kc_success
        CommandState.REJECTED -> "Refused" to R.color.kc_critical
        CommandState.UNKNOWN -> "Checking" to R.color.kc_warning
        CommandState.COMPLETED -> "Done" to R.color.kc_success
        CommandState.FAILED -> "Failed" to R.color.kc_critical
        CommandState.EXPIRED -> "No answer" to R.color.kc_neutral
    }
    fun type(r: com.kontrolcore.mobile.core.CommandRecord) = when (r.type) { "run", "start" -> "Run"; "stop" -> "Stop"; "ack" -> "Acknowledge"; "snooze" -> "Mute"; "pause" -> "Pause"; "status" -> "Status"; else -> r.type.replaceFirstChar { it.uppercase() } }
}

/** One command, as the ledger knows it: what, to what, in what state, and the computer's words (CMD-06, CMD-08). */
fun ViewGroup.commandRow(v: CommandView, onClick: (() -> Unit)? = null) {
    val (word, color) = CommandWords.state(v)
    card(onClick, pad = 12) {
        hstack { text(CommandWords.type(v.record) + if (v.record.target.isNotEmpty()) " · " + v.record.target else "", T.SECOND_STRONG) { weight(1f) }; pill(word, color) }
        text(v.note, T.SECOND)
        text("${v.reference} · ${Fmt.clock(v.record.submittedAt)}", T.META)
    }.also { (it.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = context.dp(8) }
}

class IncidentScreen : Screen() {
    override val title = "Alert"
    override val isChild = true
    private val id get() = requireArguments().getString("id") ?: ""
    override fun toolbarActions(bar: com.google.android.material.appbar.MaterialToolbar) {}

    override fun build(parent: LinearLayout) {
        val ws = ws ?: return
        val now = System.currentTimeMillis() / 1000
        val d = Store.derived(ws.id)
        val i = d.incidents.firstOrNull { it.id == id }
        if (i == null) { parent.empty("This alert is no longer here", "It was removed from this phone after it had been resolved for a while.", "Back") { host.back() }; return }
        parent.connectionBanner(host, ws)
        parent.hstack { pill(Look.severityWord(i.severity), Look.severity(i.severity)); space(8); pill(Look.stateWord(i.state), Look.state(i.state)); if (i.muted(now)) { space(8); pill("Muted until ${Fmt.clock(i.mutedUntil)}", R.color.kc_neutral) } }
        parent.space(8)
        parent.text(i.name, T.TITLE) { heading() }
        parent.text(i.summary, T.SECOND)
        parent.space(12)

        // ---- actions ----
        val ackBlock = if (i.state != IncidentState.OPEN) "Already ${i.state.name.lowercase()}." else CommandCenter.blocker(ws, "ack", i.name)
        val pending = d.views.filter { it.pending && (it.record.type == "ack" || it.record.type == "snooze") && it.record.target.equals(i.name, true) }
        parent.hstack {
            button("Acknowledge", BtnKind.PRIMARY, ackBlock == null && pending.isEmpty()) { Acts.submit(host, ws, "ack", i.name, about = i.id) }.also { it.weight(1f) }
            space(8)
            button("Mute", BtnKind.SECONDARY, CommandCenter.blocker(ws, "snooze", i.name) == null && pending.isEmpty()) { muteSheet(ws, i) }.also { it.weight(1f) }
        }
        if (ackBlock != null && i.state == IncidentState.OPEN) parent.text(ackBlock, T.META)
        for (p in pending) parent.commandRow(p)
        if (Store.capabilities(ws.id).resolve.not()) parent.text("Resolving or assigning an alert is not available over this connection. An alert resolves when the automation recovers.", T.META)
        parent.space(8)

        // ---- latest failure ----
        val f = Failure.summarise(i)
        parent.section("Latest failure")
        parent.card({ host.openFailure(i.id) }) {
            pill(f.kind.label, R.color.kc_warning)
            space(8)
            if (f.step.isNotEmpty()) text("Step: ${f.step}", T.STRONG)
            if (f.message.isNotEmpty()) text(f.message, T.SECOND)
            if (f.expected.isNotEmpty() || f.actual.isNotEmpty()) { space(8); fact("Expected", f.expected.ifEmpty { "—" }); fact("Actual", f.actual.ifEmpty { "—" }, R.color.kc_critical) }
            space(8)
            text("View failure details", T.LINK)
        }
        parent.space(8)
        val run = d.runs.firstOrNull { it.id == i.runRef }
        if (run != null) parent.button("View failed run", BtnKind.SECONDARY) { host.openRun(run.id) }
        if (i.kind != com.kontrolcore.mobile.core.AlertKind.QUIET || true) parent.button("Review rerun", BtnKind.SECONDARY) { host.openReview(i.name, if (i.suite) "suite" else "") }

        // ---- facts ----
        parent.section("Details")
        parent.card {
            fact("Reference", i.id)
            fact("First seen", Fmt.full(i.firstSeen)); fact("Last seen", Fmt.full(i.lastSeen))
            fact("Occurrences", i.occurrences.toString()); if (i.failingRuns > 0) fact("Failing runs in a row", i.failingRuns.toString())
            if (i.acknowledgedAt > 0) fact("Acknowledged", Fmt.full(i.acknowledgedAt) + if (i.acknowledgedBy.isNotEmpty()) " by ${i.acknowledgedBy}" else "")
            if (i.resolvedAt > 0) fact("Resolved", Fmt.full(i.resolvedAt))
            if (i.url.isNotEmpty()) fact("Page", i.url)
        }

        // ---- audit trail ----
        parent.section("Activity")
        parent.card {
            if (i.activity.isEmpty()) text("No activity yet.", T.SECOND)
            for ((n, e) in i.activity.sortedByDescending { it.time }.withIndex()) {
                if (n > 0) divider()
                hstack(android.view.Gravity.TOP) {
                    text(when (e.type) { EventType.OPENED -> "Opened"; EventType.OCCURRENCE -> "Failed again"; EventType.REMINDER -> "Reminder"; EventType.ACKNOWLEDGED -> "Acknowledged"; EventType.MUTED -> "Muted"; EventType.RESOLVED -> "Recovered"; EventType.REOPENED -> "Reopened" }, T.SECOND_STRONG) { weight(1f) }
                    text(Fmt.clock(e.time), T.META) { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
                }
                if (e.text.isNotEmpty()) text(e.text, T.SECOND)
            }
        }
        parent.space(8)
        parent.hstack {
            button("Copy details", BtnKind.TEXT) { context.copy("Alert", i.shareText()); host.toast("Copied.") }.also { it.weight(1f) }
            button("Share", BtnKind.TEXT) { context.share(i.name, i.shareText()) }.also { it.weight(1f) }
        }
    }

    private fun muteSheet(ws: Workspace, i: Incident) {
        Sheets.show(host, "Mute \"${i.name}\"?") { close ->
            text("Your computer stops sending notifications for this alert for the time you choose. It keeps running and the alert stays on the list.", T.SECOND)
            space(12)
            for ((h, label) in listOf(1 to "1 hour", 4 to "4 hours", 8 to "8 hours", 24 to "24 hours")) button("Mute for $label", BtnKind.SECONDARY) { close(); Acts.submit(host, ws, "snooze", i.name, hours = h, about = i.id) }.also { (it.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = context.dp(8) }
            button("Cancel", BtnKind.TEXT) { close() }
        }
    }

    companion object { fun of(id: String) = IncidentScreen().apply { arguments = Bundle().apply { putString("id", id) } } }
}

class FailureScreen : Screen() {
    override val title = "Failure details"
    override val isChild = true
    private val id get() = requireArguments().getString("id") ?: ""
    private var query = ""

    override fun build(parent: LinearLayout) {
        val ws = ws ?: return
        val i = Store.derived(ws.id).incidents.firstOrNull { it.id == id }
        if (i == null) { parent.empty("This alert is no longer here", "Nothing to show.", "Back") { host.back() }; return }
        val f = Failure.summarise(i)
        parent.text(i.name, T.HEAD) { heading() }
        parent.text(f.kind.label + " · " + Fmt.full(i.lastSeen), T.SECOND)
        parent.space(12)
        parent.card {
            if (f.step.isNotEmpty()) fact("Step", f.step)
            fact("Expected", f.expected.ifEmpty { "Not reported" }); fact("Actual", f.actual.ifEmpty { "Not reported" })
            if (i.url.isNotEmpty()) fact("Page", i.url)
        }
        val ev = Failure.evidence(i, Store.capabilities(ws.id), Store.health(ws.id).link != com.kontrolcore.mobile.core.Link.OFFLINE)
        for (e in ev) {
            parent.section(e.title)
            parent.card {
                pill(when (e.state) { EvidenceState.AVAILABLE -> "Available"; EvidenceState.LOADING -> "Loading"; EvidenceState.REDACTED -> "Text only"; EvidenceState.EXPIRED -> "Expired"; EvidenceState.MISSING -> "Not captured"; EvidenceState.DENIED -> "No permission"; EvidenceState.OFFLINE -> "Offline"; EvidenceState.FETCH_ERROR -> "Could not load" },
                    if (e.state == EvidenceState.AVAILABLE) R.color.kc_success else R.color.kc_neutral)
                space(8)
                text(e.detail, T.SECOND)
                if (e.text.isNotEmpty()) {
                    space(12)
                    val lines = Failure.search(e.text, query)
                    text(if (lines.isEmpty()) "No lines match." else lines.joinToString("\n"), T.SECOND) { typeface = android.graphics.Typeface.MONOSPACE; setTextIsSelectable(true) }
                    space(12)
                    hstack {
                        button("Copy", BtnKind.TEXT) { context.copy("Error text", e.text); host.toast("Copied.") }.also { it.weight(1f) }
                        button("Share", BtnKind.TEXT) { context.share(i.name, i.shareText()) }.also { it.weight(1f) }
                    }
                }
            }
        }
        parent.section("Search the error text")
        val box = android.widget.EditText(parent.context).apply {
            hint = "Find a word"; setText(query); setSingleLine(); minHeight = context.dp(48)
            setTextColor(context.c(R.color.kc_text)); setHintTextColor(context.c(R.color.kc_dim))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { v, _, _ -> query = v.text.toString(); render(); true }
        }
        parent.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    companion object { fun of(id: String) = FailureScreen().apply { arguments = Bundle().apply { putString("id", id) } } }
}

class RunScreen : Screen() {
    override val title = "Run"
    override val isChild = true
    private val id get() = requireArguments().getString("id") ?: ""

    override fun build(parent: LinearLayout) {
        val ws = ws ?: return
        val now = System.currentTimeMillis() / 1000
        val d = Store.derived(ws.id)
        val r = d.runs.firstOrNull { it.id == id }
        if (r == null) { parent.empty("This run is no longer here", "It is older than this phone keeps.", "Back") { host.back() }; return }
        parent.connectionBanner(host, ws)
        parent.hstack { pill(Look.runWord(r.state), Look.run(r.state)); space(8); pill(if (r.kind == RunKind.SUITE) "Suite" else "Scenario", R.color.kc_neutral) }
        parent.space(8)
        parent.text(r.name, T.TITLE) { heading() }
        if (r.line.isNotEmpty()) parent.text(r.line, T.SECOND)
        if (r.active && r.state != RunState.UNKNOWN) { parent.space(8); parent.progress(null) }
        parent.space(12)

        if (r.active) {
            val block = CommandCenter.blocker(ws, "stop", r.name)
            val stopping = r.state == RunState.STOP_REQUESTED
            parent.button(if (stopping) "Stop requested" else "Stop run", BtnKind.DANGER, block == null && !stopping) { stopSheet(ws, r) }
            if (block != null && !stopping) parent.text(block, T.META)
            parent.space(8)
        }
        if (r.state == RunState.FAILED || r.state == RunState.TIMED_OUT) {
            if (r.incidentId.isNotEmpty()) parent.button("View alert", BtnKind.SECONDARY) { host.openIncident(r.incidentId) }
            parent.button("Review rerun", BtnKind.SECONDARY) { host.openReview(r.name, if (r.kind == RunKind.SUITE) "suite" else "") }
        }

        parent.section("Details")
        parent.card {
            fact("Reference", r.reference)
            fact("Source", if (r.source == RunSource.THIS_PHONE) "Started from this phone" else "Reported by your computer")
            fact("Started", if (r.startedAt > 0) Fmt.full(r.startedAt) else "—")
            if (r.endedAt > 0) { fact("Ended", Fmt.full(r.endedAt)); if (r.seconds > 0) fact("Duration", Fmt.duration(r.seconds)) }
            if (r.step.isNotEmpty()) fact("Failed step", r.step)
            if (r.url.isNotEmpty()) fact("Page", r.url)
        }

        parent.section("Timeline")
        val view = d.views.firstOrNull { it.record.id == r.commandId }
        parent.card {
            fun line(label: String, time: Long, note: String = "") { hstack { text(label, T.SECOND_STRONG) { weight(1f) }; text(if (time > 0) Fmt.clock(time, now) else "", T.META) { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) } }; if (note.isNotEmpty()) text(note, T.SECOND); divider() }
            if (view != null) {
                line("Requested on this phone", view.record.submittedAt, "${view.reference}, ${if (view.record.delivery == Delivery.SENT) "sent" else view.record.delivery.name.lowercase().replace('_', ' ')}")
                if (view.answeredAt > 0 || view.state != CommandState.SUBMITTING) line("Computer answered", view.answeredAt, view.note)
            }
            when (r.state) {
                RunState.PASSED -> line("Passed", r.endedAt)
                RunState.FAILED -> line("Failed", r.endedAt, r.line)
                RunState.CANCELLED -> line("Stopped", r.endedAt)
                RunState.TIMED_OUT -> line("Timed out", r.endedAt, "No result arrived. Your computer forgets a run after an hour.")
                RunState.UNKNOWN -> line("Waiting for a result", 0, "Your computer has not reported an outcome yet.")
                RunState.STOP_REQUESTED -> line("Stop requested", 0, "Waiting for your computer to confirm.")
                else -> line(Look.runWord(r.state), 0)
            }
            if (!Store.capabilities(ws.id).progress) text("Step-by-step progress is not available over this connection.", T.META)
        }
        for (v in d.views.filter { it.record.type == "stop" && it.record.target.equals(r.name, true) && it.record.submittedAt >= r.startedAt }) parent.commandRow(v)
    }

    private fun stopSheet(ws: Workspace, r: RunEntry) {
        Sheets.show(host, "Stop \"${r.name}\"?") { close ->
            text("Your computer will be asked to stop this ${if (r.kind == RunKind.SUITE) "suite" else "scenario"} now. A run that is stopped is marked cancelled and cannot be resumed. You will see Stop requested until your computer confirms.", T.SECOND)
            space(12)
            button("Stop run", BtnKind.DANGER) { close(); Acts.submit(host, ws, "stop", r.name, kind = if (r.kind == RunKind.SUITE) "suite" else "", about = r.id) }
            space(4)
            button("Keep running", BtnKind.TEXT) { close() }
        }
    }

    companion object { fun of(id: String) = RunScreen().apply { arguments = Bundle().apply { putString("id", id) } } }
}
