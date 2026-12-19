package com.kontrolcore.mobile

import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import com.kontrolcore.mobile.core.Automation
import com.kontrolcore.mobile.core.Availability
import com.kontrolcore.mobile.core.Catalogue
import com.kontrolcore.mobile.core.CommandState
import com.kontrolcore.mobile.core.RunBook
import com.kontrolcore.mobile.core.RunEntry
import com.kontrolcore.mobile.core.RunKind
import com.kontrolcore.mobile.core.RunSource
import com.kontrolcore.mobile.core.RunState

/** Runs (RUN-01 to RUN-08): Active | History | Failed, searchable, each row opening the run. */
class RunsScreen : ListScreen() {
    override val title = "Runs"
    override val searchHint = "Search runs"
    override fun searchText() = Settings.runsQuery
    override fun onSearch(q: String) { Settings.runsQuery = q }

    override fun header(parent: LinearLayout) {
        val ws = ws ?: return
        val runs = Store.derived(ws.id).runs
        val tab = Settings.runsTab
        parent.workspaceRow(host)
        parent.connectionBanner(host, ws)
        val tabs = listOf(RunBook.Tab.ACTIVE to "Active ${runs.count { it.active }}", RunBook.Tab.HISTORY to "History", RunBook.Tab.FAILED to "Failed ${runs.count { it.state == RunState.FAILED || it.state == RunState.TIMED_OUT }}")
        parent.chipRow(tabs.map { it.second to (it.first == tab) }) { i -> Settings.runsTab = tabs[i].first; onRenderBody() }
        parent.searchField()
    }

    data class Cell(val r: RunEntry, val ago: String)

    override fun rows(): List<Row> {
        val ws = ws ?: return emptyList()
        val now = System.currentTimeMillis() / 1000
        val list = RunBook.filter(Store.derived(ws.id).runs, Settings.runsTab, Settings.runsQuery)
        return list.map { Row(it.id, 0, Cell(it, Fmt.ago(if (it.endedAt > 0) it.endedAt else it.startedAt, now))) }
    }

    override fun factories(): Map<Int, (Context) -> View> = mapOf(0 to { ctx -> RunView(ctx) { host.openRun(it) } })

    override fun emptyState(parent: LinearLayout) {
        val ws = ws ?: return
        val h = Store.health(ws.id)
        when {
            Settings.runsQuery.isNotEmpty() -> parent.empty("No runs match", "Nothing matches your search.", "Clear search") { Settings.runsQuery = ""; onRenderBody() }
            Settings.runsTab == RunBook.Tab.ACTIVE && !h.fresh -> parent.empty("Cannot confirm", "This phone is not live, so it cannot say nothing is running. ${h.note}")
            Settings.runsTab == RunBook.Tab.ACTIVE -> parent.empty("Nothing is running", "Runs you start from this phone, or that your computer reports, show here.", "Launch something") { host.showTab("launch", true) }
            Settings.runsTab == RunBook.Tab.FAILED -> parent.empty("No failed runs", "Failed runs from the last week show here.")
            else -> parent.empty("No runs yet", "Finished runs appear here. Only runs your computer reports are listed.")
        }
    }
}

class RunView(ctx: Context, private val open: (String) -> Unit) : LinearLayout(ctx), RowView {
    init { orientation = VERTICAL; setPadding(0, 0, 0, ctx.dp(8)) }
    override fun bind(data: Any) {
        removeAllViews()
        val cell = data as RunsScreen.Cell; val r = cell.r
        card({ open(r.id) }) {
            hstack { text(r.name, T.STRONG) { weight(1f) }; pill(Look.runWord(r.state), Look.run(r.state)) }
            text(listOfNotNull(if (r.kind == RunKind.SUITE) "Suite" else null, if (r.source == RunSource.THIS_PHONE) "Started here" else "Reported", cell.ago, r.reference).joinToString(" · "), T.META)
            if (r.line.isNotEmpty()) text(r.line, T.SECOND)
            if (r.state == RunState.RUNNING) { space(8); progress(null) }
        }
    }
}

/** Launch (CMD-01, CMD-02): the automations this connection knows by name, with what stops each one being started, then a review before anything is sent. */
class LaunchScreen : ListScreen() {
    override val title = "Launch"
    override val searchHint = "Search automations"
    override fun searchText() = Settings.launchQuery
    override fun onSearch(q: String) { Settings.launchQuery = q }

    override fun header(parent: LinearLayout) {
        val ws = ws ?: return
        parent.workspaceRow(host)
        parent.connectionBanner(host, ws)
        val types = listOf(Catalogue.Type.ALL to "All", Catalogue.Type.SCENARIOS to "Scenarios", Catalogue.Type.SUITES to "Suites")
        parent.chipRow(types.map { it.second to (it.first == Settings.launchType) }) { i -> Settings.launchType = types[i].first; onRenderBody() }
        parent.searchField()
        parent.button("Add by name", BtnKind.TEXT) { addSheet(ws) }
    }

    data class Cell(val a: Automation, val availability: Availability, val why: String?)

    override fun rows(): List<Row> {
        val ws = ws ?: return emptyList()
        val d = Store.derived(ws.id)
        val h = Store.health(ws.id); val caps = Store.capabilities(ws.id)
        return Catalogue.filter(Store.catalogue(ws.id), Settings.launchType, Settings.launchQuery).map {
            Row(it.id, 0, Cell(it, Catalogue.availability(it, d.runs, h, caps, Settings.readOnly), Catalogue.blocker(it, d.runs, h, caps, Settings.readOnly)))
        }
    }

    override fun factories(): Map<Int, (Context) -> View> = mapOf(0 to { ctx -> LaunchView(ctx, { a -> host.openReview(a.name, if (a.kind == RunKind.SUITE) "suite" else "") }, { a -> ws?.let { Settings.toggleFavourite(it.id, a.name); Store.changed() } }) })

    override fun emptyState(parent: LinearLayout) {
        if (Settings.launchQuery.isNotEmpty()) parent.empty("No automations match", "Nothing matches your search. You can add one by name.", "Clear search") { Settings.launchQuery = ""; onRenderBody() }
        else parent.empty("No automations known yet", "This connection does not publish a list of what can be run. Automations appear here once your computer has mentioned them in an alert, or you can add one by name.", "Add by name") { ws?.let { addSheet(it) } }
    }

    private fun addSheet(ws: Workspace) {
        Sheets.show(host, "Add an automation by name") { close ->
            text("Type the name exactly as it appears in KontrolCore. Your computer checks it when you run it; a name it does not know is refused.", T.SECOND)
            space(8)
            val e = EditText(context).apply { hint = "Name"; setSingleLine(); minHeight = context.dp(48); setTextColor(context.c(R.color.kc_text)); setHintTextColor(context.c(R.color.kc_dim)) }
            addView(e, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            space(8)
            button("Add scenario") { val n = e.text.toString().trim(); if (n.isNotEmpty()) { Settings.addManual(ws.id, n, RunKind.SCENARIO); close(); Store.changed() } }
            space(4)
            button("Add suite", BtnKind.SECONDARY) { val n = e.text.toString().trim(); if (n.isNotEmpty()) { Settings.addManual(ws.id, n, RunKind.SUITE); close(); Store.changed() } }
        }
    }
}

class LaunchView(ctx: Context, private val open: (Automation) -> Unit, private val star: (Automation) -> Unit) : LinearLayout(ctx), RowView {
    init { orientation = VERTICAL; setPadding(0, 0, 0, ctx.dp(8)) }
    override fun bind(data: Any) {
        removeAllViews()
        val c = data as LaunchScreen.Cell; val a = c.a
        card({ open(a) }) {
            hstack {
                text(a.name, T.STRONG) { weight(1f) }
                text(if (a.favourite) "★" else "☆", T.HEAD) { layoutParams = LayoutParams(context.dp(48), context.dp(48)); gravity = android.view.Gravity.CENTER; contentDescription = if (a.favourite) "Remove ${a.name} from favourites" else "Favourite ${a.name}"; isClickable = true; setOnClickListener { star(a) } }
            }
            hstack {
                pill(if (a.kind == RunKind.SUITE) "Suite" else "Scenario", R.color.kc_neutral); space(8)
                pill(when (c.availability) { Availability.READY -> "Ready"; Availability.RUNNING -> "Running"; Availability.RESTRICTED -> "Protected"; Availability.UNAVAILABLE -> "Unavailable" }, when (c.availability) { Availability.READY -> R.color.kc_success; Availability.RUNNING -> R.color.kc_success; Availability.RESTRICTED -> R.color.kc_warning; Availability.UNAVAILABLE -> R.color.kc_neutral })
            }
            val last = if (a.lastState != null) "Last: ${Look.runWord(a.lastState!!)} ${Fmt.ago(a.lastAt)}" else "No runs seen"
            text(last, T.META)
            if (c.why != null && c.availability == Availability.UNAVAILABLE) text(c.why, T.META)
        }
    }
}

/** Review before launch (CMD-03 to CMD-05, CMD-10): the exact target, what will happen, a stricter confirmation for protected things, and the state of the command afterwards. */
class ReviewScreen : Screen() {
    override val title = "Review launch"
    override val isChild = true
    private val name get() = requireArguments().getString("name") ?: ""
    private val kind get() = requireArguments().getString("kind") ?: ""
    private var cmdId: String? = null
    private var confirmed = false
    private val openedAt = System.currentTimeMillis() / 1000

    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); cmdId = savedInstanceState?.getString("cmd") }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putString("cmd", cmdId) }

    override fun build(parent: LinearLayout) {
        val ws = ws ?: return
        val d = Store.derived(ws.id)
        val a = Store.catalogue(ws.id).firstOrNull { it.name.equals(name, true) }
        val isSuite = (a?.kind == RunKind.SUITE) || kind == "suite"
        val protectedOne = a?.protected == true
        val tracked = cmdId?.let { id -> d.views.firstOrNull { it.record.id == id } }
        parent.connectionBanner(host, ws)
        parent.text(name, T.TITLE) { heading() }
        parent.space(4)
        parent.hstack { pill(if (isSuite) "Suite" else "Scenario", R.color.kc_neutral); if (protectedOne) { space(8); pill("Protected", R.color.kc_warning) } }
        parent.space(12)
        parent.card {
            fact("Workspace", ws.name)
            fact("Runs on", "Your computer, through ${ws.host}")
            fact("Starts", "As soon as your computer reads the command (about a minute)")
            if (a?.lastState != null) fact("Last run", "${Look.runWord(a.lastState!!)} ${Fmt.ago(a.lastAt)}")
        }
        parent.space(8)
        parent.text("Inputs and environments cannot be chosen from the phone. The run uses what is saved in KontrolCore. Nothing is sent until you confirm.", T.META)
        parent.space(12)

        if (tracked != null) {
            parent.section("Command")
            parent.commandRow(tracked)
            val run = d.runs.firstOrNull { it.commandId == tracked.record.id }
            if (run != null) parent.button("Open run", BtnKind.PRIMARY) { host.openRun(run.id) }
            if (tracked.settled) parent.button("Done", BtnKind.TEXT) { host.back() }
            return
        }
        val block = CommandCenter.blocker(ws, "run", name) ?: a?.let { Catalogue.blocker(it, d.runs, Store.health(ws.id), Store.capabilities(ws.id), Settings.readOnly) }
        if (protectedOne) {
            parent.card(onClick = { confirmed = !confirmed; render() }) {
                text((if (confirmed) "☑ " else "☐ ") + "I understand this is protected and want to run it now.", T.BODY)
            }.also { it.contentDescription = "Confirm protected launch. " + if (confirmed) "Checked." else "Not checked."; (it.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = parent.context.dp(8) }
        }
        if (block != null) parent.text(block, T.SECOND)
        parent.button("Start " + if (isSuite) "suite" else "run", BtnKind.PRIMARY, block == null && (!protectedOne || confirmed)) { start(ws, isSuite, protectedOne) }
        parent.button("Cancel", BtnKind.TEXT) { host.back() }
    }

    private fun start(ws: Workspace, isSuite: Boolean, protectedOne: Boolean) {
        // Looked at again at the moment of pressing: what was reviewed may have gone stale (CMD-04).
        val block = CommandCenter.blocker(ws, "run", name)
        if (block != null) { host.toast(block); render(); return }
        CommandCenter.submit(host, ws, "run", name, if (isSuite) "suite" else "", 1, "", freshUnlock = protectedOne) { o ->
            if (o is CommandCenter.Outcome.Started) { cmdId = o.record.id; render() } else if (o is CommandCenter.Outcome.Duplicate) { cmdId = o.view.record.id; render(); Acts.say(host, o) } else { Acts.say(host, o); render() }
        }
    }

    companion object { fun of(name: String, kind: String) = ReviewScreen().apply { arguments = Bundle().apply { putString("name", name); putString("kind", kind) } } }
}
