package com.kontrolcore.mobile

import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import com.kontrolcore.mobile.core.Access
import com.kontrolcore.mobile.core.Action
import com.kontrolcore.mobile.core.Category
import com.kontrolcore.mobile.core.CommandState
import com.kontrolcore.mobile.core.Link

/** More (SET-05 to SET-09): the account, the connection, notifications, security, activity, appearance and help. */
class MoreScreen : Screen() {
    override val title = "More"
    override fun build(parent: LinearLayout) {
        val ws = ws ?: return
        val d = Store.derived(ws.id)
        val role = Access.role(Settings.readOnly)
        parent.card {
            text("This phone", T.LABEL)
            text(Settings.deviceName, T.STRONG)
            text("Workspace: ${ws.name} · ${ws.host}", T.SECOND)
            hstack { pill(role.label, if (Settings.readOnly) R.color.kc_neutral else R.color.kc_accent); space(8); text(if (Settings.readOnly) "Read-only: this phone can look but not act." else "Can acknowledge, mute, run and stop.", T.META) { weight(1f) } }
        }
        parent.space(12)
        parent.navRow("Connections", "${Fmt.count(Store.workspaces().size, "workspace")} · ${Look.linkWord(Store.health(ws.id), Fmt.ago(Store.health(ws.id).lastSync))}") { host.openConnections() }
        parent.navRow("Notifications", "Channels, quiet hours, lock screen") { host.openNotifications() }
        parent.navRow("Security", "App lock, read-only, access on this phone") { host.openSecurity() }
        parent.navRow("Activity", "${Fmt.count(d.views.size, "command")} from this phone") { host.openActivity() }
        parent.navRow("Appearance", "Light, dark or follow the system") { host.openAppearance() }
        parent.navRow("Help and diagnostics", "How it works, support information") { host.openHelp() }
    }
}

class ActivityScreen : Screen() {
    override val title = "Activity"
    override val isChild = true
    private var onlyPending = false
    override fun build(parent: LinearLayout) {
        val ws = ws ?: return
        val views = Store.derived(ws.id).views.sortedByDescending { it.record.submittedAt }
        parent.chipRow(listOf("All" to !onlyPending, "Waiting ${views.count { it.pending }}" to onlyPending)) { onlyPending = it == 1; render() }
        parent.space(8)
        val list = if (onlyPending) views.filter { it.pending } else views
        if (list.isEmpty()) { parent.empty("No commands yet", "Everything you ask your computer to do from this phone is listed here, with what it answered."); return }
        for (v in list) parent.commandRow(v) { if (v.record.type == "run" || v.record.type == "start") Store.derived(ws.id).runs.firstOrNull { it.commandId == v.record.id }?.let { host.openRun(it.id) } }
        parent.text("Kept on this phone for the last 8 days. Your computer keeps its own record.", T.META)
    }
}

class ConnectionsScreen : Screen() {
    override val title = "Connections"
    override val isChild = true
    override fun build(parent: LinearLayout) {
        val now = System.currentTimeMillis() / 1000
        for (w in Store.workspaces()) {
            val h = Store.health(w.id)
            val active = w.id == Store.active()?.id
            parent.card {
                hstack { text(w.name, T.STRONG) { weight(1f) }; pill(when (h.link) { Link.LIVE -> "Live"; Link.STALE -> "Not live"; Link.OFFLINE -> "Offline"; Link.AUTH_REQUIRED -> "Sign-in"; Link.SERVICE_UNAVAILABLE -> "Unavailable"; Link.CONNECTING -> "Connecting" }, Look.link(h.link)) }
                text(Look.linkWord(h, Fmt.ago(h.lastSync, now)), T.SECOND)
                text("Alert server: ${w.host} · topic ${w.shortTopic}", T.META)
                if (h.lastHeard > 0) text("Last heard from your computer ${Fmt.ago(h.lastHeard, now)}", T.META)
                if (!h.fresh) text(h.note, T.META)
                space(8)
                hstack {
                    if (!active) { button("Switch to this", BtnKind.SECONDARY) { Store.setActive(w.id) }.also { it.weight(1f) }; space(8) }
                    button("Test connection", BtnKind.SECONDARY) { Sync.refresh(context, w.id) { ok -> host.toast(if (ok) "Connected to ${w.host}." else "Could not reach ${w.host}.") } }.also { it.weight(1f) }
                }
                button("Ask your computer for status", BtnKind.TEXT, CommandCenter.blocker(w, "status", "") == null) { Acts.submit(host, w, "status", "") }
                hstack {
                    button("Rename", BtnKind.TEXT) { rename(w) }.also { it.weight(1f) }
                    button("Disconnect", BtnKind.TEXT) { disconnect(w) }.also { it.weight(1f) }
                }
            }.also { (it.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = parent.context.dp(8) }
        }
        parent.button("Add a workspace", BtnKind.SECONDARY) { startActivity(Intent(requireContext(), PairActivity::class.java)) }
        val caps = ws?.let { Store.capabilities(it.id) }
        parent.section("Runners and machines")
        parent.card {
            text("Runners, machine health and queues are not available over this connection.", T.SECOND)
            text("This phone talks to your KontrolCore through an alert topic. It can say what your computer reports, but it cannot see other machines. A future KontrolCore Hub or Server connection can add this.", T.META)
            if (caps != null) { space(8); fact("Connection type", "Alert topic (ntfy)") }
        }
        parent.section("This device")
        parent.card { fact("Name", Settings.deviceName); fact("Paired", Store.active()?.pairedAt?.let { Fmt.full(it) } ?: "—") }
    }

    private fun rename(w: Workspace) {
        Sheets.show(host, "Rename workspace") { close ->
            val e = EditText(context).apply { setText(w.name); setSingleLine(); minHeight = context.dp(48); setTextColor(context.c(R.color.kc_text)) }
            addView(e, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            space(8)
            button("Save") { Store.rename(w.id, e.text.toString()); close() }
        }
    }

    private fun disconnect(w: Workspace) {
        Sheets.show(host, "Disconnect \"${w.name}\"?") { close ->
            text("This phone will forget this workspace: its saved alerts, run and command history, favourites and the setup key. Your computer is not changed, and the setup key there still works on any phone that has it. To cut off access completely, change the setup key in KontrolCore.", T.SECOND)
            space(12)
            button("Disconnect", BtnKind.DANGER) { close(); Store.remove(w.id); Background.apply(host); Diag.log("workspace", "disconnected"); if (!Store.hasWorkspace()) host.recreate() }
            space(4)
            button("Cancel", BtnKind.TEXT) { close() }
        }
    }
}

class NotificationSettingsScreen : Screen() {
    override val title = "Notifications"
    override val isChild = true
    override fun build(parent: LinearLayout) {
        var n = Settings.notify()
        val ctx = parent.context
        val granted = androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        if (!granted) parent.card {
            pill("Off in Android", R.color.kc_warning); space(8)
            text("Android is blocking notifications for KontrolCore, so alerts cannot reach you when the app is closed.", T.SECOND); space(8)
            button("Open Android settings", BtnKind.SECONDARY) { startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, ctx.packageName)) }
        }.also { (it.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = ctx.dp(8) }
        parent.toggle("Live alerts", "Keeps a connection open so alerts arrive at once. Shows a quiet notification while on. Off: this phone checks about every 15 minutes.", Settings.liveListening) { Settings.liveListening = it; Background.apply(ctx) }
        parent.section("Channels")
        for (c in Category.entries) parent.toggle(c.title, when (c) { Category.CRITICAL -> "Failing for a long time or repeatedly. Makes a sound."; Category.FAILURES -> "An automation started failing or needs a look."; Category.COMPLETIONS -> "Finished runs. Off by default."; Category.INFRASTRUCTURE -> "Quiet, missed or stalled automations."; Category.COMMANDS -> "Answers to what you asked your computer to do." }, n.on(c)) { on -> n = Settings.notify(); Settings.setNotify(n.copy(enabled = n.enabled + (c to on))) }
        parent.section("Quiet hours")
        val qOn = n.quietStart >= 0 && n.quietEnd >= 0
        parent.toggle("Quiet hours", if (qOn) "${hm(n.quietStart)} to ${hm(n.quietEnd)}. Alerts arrive without sound." else "Off", qOn) { on -> val cur = Settings.notify(); Settings.setNotify(if (on) cur.copy(quietStart = 22 * 60, quietEnd = 7 * 60) else cur.copy(quietStart = -1, quietEnd = -1)); render() }
        if (qOn) {
            parent.hstack {
                button("From ${hm(n.quietStart)}", BtnKind.SECONDARY) { pick(n.quietStart) { m -> Settings.setNotify(Settings.notify().copy(quietStart = m)); render() } }.also { it.weight(1f) }
                space(8)
                button("To ${hm(n.quietEnd)}", BtnKind.SECONDARY) { pick(n.quietEnd) { m -> Settings.setNotify(Settings.notify().copy(quietEnd = m)); render() } }.also { it.weight(1f) }
            }
            parent.space(8)
            parent.toggle("Critical alerts still sound", "Does not override Do Not Disturb.", n.criticalBreaksQuiet) { Settings.setNotify(Settings.notify().copy(criticalBreaksQuiet = it)) }
        }
        parent.section("Lock screen")
        parent.toggle("Hide details on the lock screen", "Shows \"KontrolCore: an alert needs attention\" instead of names and steps until the phone is unlocked.", n.hideOnLockScreen) { Settings.setNotify(Settings.notify().copy(hideOnLockScreen = it)) }
        parent.text("One notification is kept per alert: a repeat updates it instead of adding another. Reminders are silent.", T.META)
    }
    private fun hm(m: Int) = "%02d:%02d".format(m / 60, m % 60)
    private fun pick(m: Int, done: (Int) -> Unit) { TimePickerDialog(requireContext(), { _, h, min -> done(h * 60 + min) }, m / 60, m % 60, true).show() }
}

class SecurityScreen : Screen() {
    override val title = "Security"
    override val isChild = true
    override fun build(parent: LinearLayout) {
        val ws = ws ?: return
        val caps = Store.capabilities(ws.id)
        val role = Access.role(Settings.readOnly)
        parent.toggle("App lock", "Ask for your fingerprint, face or screen lock when the app opens.", Settings.appLock) { on ->
            if (on) Settings.appLock = true
            else Gate.require(host, "Turn off app lock", force = true, onFail = { render() }) { Settings.appLock = false }
        }
        parent.toggle("Read-only", "Look at alerts and runs, but never send a command from this phone.", Settings.readOnly) { Settings.readOnly = it; Store.changed() }
        parent.section("What this phone can do here")
        parent.card {
            fact("Role", role.label)
            for ((label, a) in listOf("View alerts and runs" to Action.VIEW, "Acknowledge" to Action.ACKNOWLEDGE, "Mute" to Action.MUTE, "Run" to Action.RUN, "Stop" to Action.STOP)) {
                val r = Access.reason(role, a, caps)
                fact(label, if (r == null) "Allowed" else "Not allowed", if (r == null) R.color.kc_success else R.color.kc_dim)
            }
            fact("Resolve or assign", "Not available here")
        }
        parent.space(8)
        parent.text("What your computer lets phones do is decided in KontrolCore (Alerts, Channels, Phone commands). This phone only ever makes itself more careful.", T.META)
        parent.section("Access")
        parent.card {
            text("The setup key lives in this phone's secure hardware and needs your unlock to use. Every command carries a fresh one-time code that works once, and your computer refuses commands older than five minutes.", T.SECOND)
            space(8)
            text("Revoking this phone from afar is not available over this connection. If it is lost, change the setup key in KontrolCore: every phone paired with the old key stops working.", T.SECOND)
            if (!caps.remoteRevoke) { space(4); text("Disconnecting here removes the key from this phone only.", T.META) }
        }
        parent.space(8)
        parent.button("Lock now", BtnKind.SECONDARY) { Gate.lock(); host.recreate() }
        parent.section("Screen capture")
        parent.text("Screenshots and the recent-apps preview are blocked because alerts name private systems.", T.SECOND)
    }
}

class AppearanceScreen : Screen() {
    override val title = "Appearance"
    override val isChild = true
    override fun build(parent: LinearLayout) {
        val opts = listOf("system" to "Follow system", "light" to "Light", "dark" to "Dark")
        parent.chipRow(opts.map { it.second to (it.first == Settings.theme) }) { Settings.theme = opts[it].first }
        parent.space(8)
        parent.text("Text follows your system font size. Colours are never the only sign of a state: every status also says it in words.", T.META)
    }
}

class HelpScreen : Screen() {
    override val title = "Help and diagnostics"
    override val isChild = true
    override fun build(parent: LinearLayout) {
        val ctx = parent.context
        val v = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
        parent.section("How this app works")
        parent.card {
            text("KontrolCore Mobile is a companion for the KontrolCore browser extension on your computer. Your computer posts alerts to a private topic; this phone reads them and sends commands back with a one-time code.", T.SECOND)
            space(8)
            text("Because of that, the phone shows what your computer reports. It cannot see runners, queues, screenshots or progress, and it says so instead of guessing. Alerts and commands pass through the alert server (ntfy.sh unless you chose your own), a third party.", T.SECOND)
        }
        parent.section("When something looks wrong")
        parent.card {
            text("Not live: your phone cannot confirm things are current. Pull down to retry, or check your network.", T.SECOND); space(4)
            text("A command was refused: your computer decides. Check Phone commands in KontrolCore and that it is awake.", T.SECOND); space(4)
            text("No answer: your computer reads commands about once a minute, and ignores ones older than five minutes. Send it again if needed.", T.SECOND)
        }
        parent.section("Diagnostics")
        parent.card {
            fact("App version", v); fact("Android", android.os.Build.VERSION.RELEASE)
            text("Support information lists connection states and recent events. It never includes the setup key, topic, codes or alert text.", T.META)
            space(8)
            button("Share support information", BtnKind.SECONDARY) { context.share("KontrolCore support information", Diag.bundle(context)) }
            button("Copy support information", BtnKind.TEXT) { context.copy("Support", Diag.bundle(context)); host.toast("Copied.") }
        }
    }
}
