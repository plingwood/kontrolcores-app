package com.kontrolcore.mobile

import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import com.kontrolcore.mobile.core.Freshness
import com.kontrolcore.mobile.core.Link
import com.kontrolcore.mobile.core.RunBook
import com.kontrolcore.mobile.core.IncidentState

/** Home (HOM-01 to HOM-04): what needs attention, a small operations snapshot, what is running, and whether the connection can be trusted. Never says "all clear" it cannot stand behind. */
class HomeScreen : Screen() {
    override val title = "KontrolCore"

    override fun build(parent: LinearLayout) {
        val ws = ws ?: return
        val now = System.currentTimeMillis() / 1000
        val d = Store.derived(ws.id)
        val h = Store.health(ws.id)
        val first = !Store.everSynced(ws.id) && h.link == Link.CONNECTING

        parent.workspaceRow(host)
        parent.connectionBanner(host, ws)

        // ---- attention ----
        val open = d.incidents.filter { it.state == IncidentState.OPEN }.sortedWith(compareByDescending<com.kontrolcore.mobile.core.Incident> { it.severity }.thenByDescending { it.lastSeen })
        if (first) {
            parent.card { text("Checking your workspace…", T.STRONG); space(8); progress(null) }
        } else if (open.isNotEmpty()) {
            val top = open.first()
            parent.card({ if (open.size == 1) host.openIncident(top.id) else host.showTab("alerts", true) }) {
                hstack { pill(Look.severityWord(d.counts.worst ?: top.severity), Look.severity(d.counts.worst ?: top.severity)); text("  Needs attention", T.LABEL) { weight(1f) } }
                space(8)
                text(Fmt.count(open.size, "alert") + " need" + (if (open.size == 1) "s" else "") + " attention", T.HEAD) { heading() }
                space(4)
                text(top.name, T.STRONG)
                text(top.summary + " · " + Fmt.ago(top.lastSeen, now), T.SECOND)
                space(12)
                hstack {
                    button("View alerts") { host.showTab("alerts", true) }.also { it.weight(1f) }
                    if (open.size == 1) { space(8); button("Acknowledge", BtnKind.SECONDARY, CommandCenter.blocker(ws, "ack", top.name) == null) { Acts.submit(host, ws, "ack", top.name, about = top.id) }.also { it.weight(1f) } }
                }
            }
        } else if (Freshness.mayClaimAllClear(h, Store.everSynced(ws.id))) {
            parent.card {
                pill("Clear", R.color.kc_success)
                space(8)
                text("Nothing needs attention", T.HEAD) { heading() }
                text("Checked ${Fmt.ago(h.lastSync, now)}. ${Fmt.count(d.counts.acknowledged, "alert")} acknowledged.", T.SECOND)
            }
        } else {
            parent.card {
                pill("Unconfirmed", R.color.kc_warning)
                space(8)
                text("Cannot confirm the current state", T.HEAD) { heading() }
                text(if (d.counts.open + d.counts.acknowledged == 0) "No open alerts were seen the last time this phone was connected, but that is not up to date." else "Showing what was last known.", T.SECOND)
            }
        }
        parent.space(12)

        // ---- operations snapshot ----
        val snap = RunBook.snapshot(d.runs, now)
        parent.section("Last 24 hours")
        parent.hstack(Gravity.TOP) {
            tile("Running", snap.running.toString(), R.color.kc_success) { host.showTab("runs", true) }
            space(8)
            tile("Queued", "—", R.color.kc_dim, null)
            space(8)
            tile("Passed", snap.passed.toString(), R.color.kc_success) { Settings.runsTab = RunBook.Tab.HISTORY; host.showTab("runs", true) }
            space(8)
            tile("Failed", snap.failed.toString(), if (snap.failed > 0) R.color.kc_critical else R.color.kc_dim) { Settings.runsTab = RunBook.Tab.FAILED; host.showTab("runs", true) }
        }
        parent.space(4)
        parent.text("Counts are runs reported by your computer. Passed runs are only counted when a result was reported, and the queue is not available over this connection.", T.META)

        // ---- active runs ----
        val active = d.runs.filter { it.active }
        parent.section("Running now")
        if (active.isEmpty()) parent.text("Nothing is running that this phone knows about.", T.SECOND)
        else {
            for (r in active.take(2)) parent.card({ host.openRun(r.id) }) {
                hstack { text(r.name, T.STRONG) { weight(1f) }; pill(Look.runWord(r.state), Look.run(r.state)) }
                text("Started ${Fmt.ago(r.startedAt, now)} · ${r.reference}", T.META)
                if (r.state == com.kontrolcore.mobile.core.RunState.RUNNING || r.state == com.kontrolcore.mobile.core.RunState.UNKNOWN) { space(8); progress(null) }
            }.also { (it.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = parent.context.dp(8) }
            if (active.size > 2) parent.button("View all ${active.size} active runs", BtnKind.TEXT) { Settings.runsTab = RunBook.Tab.ACTIVE; host.showTab("runs", true) }
        }

        // ---- connection ----
        parent.section("Connection")
        parent.card({ host.openConnections() }) {
            hstack { text(ws.name, T.STRONG) { weight(1f) }; pill(when (h.link) { Link.LIVE -> "Live"; Link.STALE -> "Not live"; Link.OFFLINE -> "Offline"; Link.AUTH_REQUIRED -> "Sign-in"; Link.SERVICE_UNAVAILABLE -> "Unavailable"; Link.CONNECTING -> "Connecting" }, Look.link(h.link)) }
            text(Look.linkWord(h, Fmt.ago(h.lastSync)), T.SECOND)
            if (h.lastHeard > 0) text("Last heard from your computer ${Fmt.ago(h.lastHeard, now)}", T.META)
        }
    }

    private fun LinearLayout.tile(label: String, value: String, color: Int, onClick: (() -> Unit)?) {
        val c = card(onClick, pad = 12) {
            text(value, T.TITLE) { setTextColor(context.c(color)); gravity = Gravity.CENTER }
            text(label, T.META) { gravity = Gravity.CENTER }
        }
        c.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        c.contentDescription = "$label: $value"
    }
}
