package com.kontrolcore.mobile

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.kontrolcore.mobile.core.Incident
import com.kontrolcore.mobile.core.IncidentBook
import com.kontrolcore.mobile.core.IncidentState
import com.kontrolcore.mobile.core.Severity

/** Alerts (ALT-01 to ALT-04): an inbox of incidents, Open | Acknowledged | Resolved, most urgent first, with search and filters that survive leaving the screen. */
class AlertsScreen : ListScreen() {
    override val title = "Alerts"
    override val searchHint = "Search alerts"
    private var filter = Settings.alertsFilter()

    override fun searchText() = filter.query
    override fun onSearch(q: String) { filter = filter.copy(query = q); Settings.setAlertsFilter(filter) }

    private fun counts(ws: Workspace) = Store.derived(ws.id).counts

    override fun header(parent: LinearLayout) {
        val ws = ws ?: return
        filter = Settings.alertsFilter()
        val c = counts(ws)
        parent.workspaceRow(host)
        parent.connectionBanner(host, ws)
        val tabs = listOf(IncidentState.OPEN to "Open ${c.open}", IncidentState.ACKNOWLEDGED to "Acknowledged ${c.acknowledged}", IncidentState.RESOLVED to "Resolved ${c.resolved}")
        parent.chipRow(tabs.map { it.second to (it.first == filter.state) }) { i -> filter = filter.copy(state = tabs[i].first); Settings.setAlertsFilter(filter); onRenderBody() }
        parent.hstack {
            searchField()
            // The search field was added full width; the filter button sits under it so it keeps a 48 dp target on a narrow phone.
        }
        parent.button(if (filter.active) "Filters on · Clear" else "Filter", BtnKind.TEXT) { if (filter.active) { filter = filter.copy(severities = emptySet(), automation = "", withinSeconds = 0); Settings.setAlertsFilter(filter); onRenderBody() } else showFilters() }
        if (!filter.active) return
        parent.text(listOfNotNull(filter.severities.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.name.lowercase() }, filter.automation.takeIf { it.isNotEmpty() }, filter.withinSeconds.takeIf { it > 0 }?.let { "last ${Fmt.duration(it)}" }).joinToString(" · "), T.META)
    }

    private fun showFilters() {
        var sev = filter.severities
        var within = filter.withinSeconds
        Sheets.show(host, "Filter alerts") { close ->
            text("Severity", T.LABEL)
            val all = Severity.entries.reversed()
            lateinit var group: android.view.ViewGroup
            fun draw() {
                group.removeAllViews()
                group.chipRow(all.map { it.name.lowercase().replaceFirstChar { c -> c.uppercase() } to (it in sev) }) { i -> sev = if (all[i] in sev) sev - all[i] else sev + all[i]; draw() }
            }
            group = vstack { }
            draw()
            space(8)
            text("Last seen", T.LABEL)
            val times = listOf(0L to "Any time", 3600L to "1 hour", 86400L to "24 hours", 604800L to "7 days")
            lateinit var tg: android.view.ViewGroup
            fun drawT() { tg.removeAllViews(); tg.chipRow(times.map { it.second to (it.first == within) }) { i -> within = times[i].first; drawT() } }
            tg = vstack { }
            drawT()
            space(12)
            button("Apply") { filter = filter.copy(severities = sev, withinSeconds = within); Settings.setAlertsFilter(filter); close(); onRenderBody() }
            button("Clear filters", BtnKind.TEXT) { filter = filter.copy(severities = emptySet(), automation = "", withinSeconds = 0); Settings.setAlertsFilter(filter); close(); onRenderBody() }
        }
    }

    override fun rows(): List<Row> {
        val ws = ws ?: return emptyList()
        val now = System.currentTimeMillis() / 1000
        return IncidentBook.filter(Store.derived(ws.id).incidents, Settings.alertsFilter(), now).map { Row(it.id, 0, IncidentCell(it, it.muted(now), Fmt.ago(it.lastSeen, now))) }
    }

    data class IncidentCell(val i: Incident, val muted: Boolean, val ago: String)

    override fun factories(): Map<Int, (Context) -> View> = mapOf(0 to { ctx -> IncidentView(ctx) { host.openIncident(it) } })

    override fun emptyState(parent: LinearLayout) {
        val ws = ws ?: return
        val f = Settings.alertsFilter()
        val h = Store.health(ws.id)
        when {
            f.query.isNotEmpty() || f.active -> parent.empty("No alerts match", "Nothing matches your search or filters.", "Clear search and filters") { filter = IncidentBook.Filter(state = f.state); Settings.setAlertsFilter(filter); onRenderBody() }
            f.state == IncidentState.OPEN && com.kontrolcore.mobile.core.Freshness.mayClaimAllClear(h, Store.everSynced(ws.id)) -> parent.empty("No open alerts", "Nothing needs attention. Checked ${Fmt.ago(h.lastSync)}.")
            f.state == IncidentState.OPEN -> parent.empty("Cannot confirm", "This phone is not live, so it cannot say there are no open alerts. ${h.note}", "Try again") { Sync.refresh(requireContext(), ws.id) }
            f.state == IncidentState.ACKNOWLEDGED -> parent.empty("Nothing acknowledged", "Alerts you acknowledge are listed here until they recover.")
            else -> parent.empty("Nothing resolved recently", "Recovered alerts stay for 7 days.")
        }
    }
}

class IncidentView(ctx: Context, private val open: (String) -> Unit) : LinearLayout(ctx), RowView {
    init { orientation = VERTICAL; setPadding(0, 0, 0, ctx.dp(8)) }
    override fun bind(data: Any) {
        removeAllViews()
        val cell = data as AlertsScreen.IncidentCell
        val i = cell.i
        card({ open(i.id) }) {
            hstack {
                pill(Look.severityWord(i.severity), Look.severity(i.severity))
                space(8)
                pill(Look.stateWord(i.state), Look.state(i.state))
                if (cell.muted) { space(8); pill("Muted", R.color.kc_neutral) }
                text("", T.META) { weight(1f) }
                text(cell.ago, T.META) { layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
            }
            space(8)
            text(i.name, T.STRONG)
            text(i.summary, T.SECOND)
            if (i.occurrences > 1) text("${i.occurrences} occurrences · ${i.id}", T.META) else text(i.id, T.META)
        }
        contentDescription = "${i.name}. ${Look.severityWord(i.severity)}, ${Look.stateWord(i.state)}. ${i.summary}. ${cell.ago}."
    }
}


