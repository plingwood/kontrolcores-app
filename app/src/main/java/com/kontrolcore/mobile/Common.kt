package com.kontrolcore.mobile

import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.kontrolcore.mobile.core.Health
import com.kontrolcore.mobile.core.Link

/** A bottom sheet with a title and content built by [build]; [build] gets a way to close it. Used for every confirmation and chooser (state the target, keep the choice in reach). */
object Sheets {
    fun show(activity: AppCompatActivity, title: String, build: LinearLayout.(dismiss: () -> Unit) -> Unit): BottomSheetDialog {
        val d = BottomSheetDialog(activity)
        val col = LinearLayout(activity); col.orientation = LinearLayout.VERTICAL
        col.setPadding(activity.dp(16), activity.dp(16), activity.dp(16), activity.dp(24))
        col.setBackgroundColor(activity.c(R.color.kc_card))
        col.text(title, T.HEAD) { heading() }
        col.space(12)
        col.build { d.dismiss() }
        d.setContentView(col)
        d.show()
        return d
    }
}

/** What an action turned into, in words. Nothing says "done" until the computer says so (CMD-06): Sent means "waiting for your computer". */
object Acts {
    fun say(host: MainActivity, o: CommandCenter.Outcome) {
        when (o) {
            is CommandCenter.Outcome.Started -> {}
            is CommandCenter.Outcome.Sent -> host.toast("Sent. Waiting for your computer to answer (${CommandCenter.ref(o.record)}).")
            is CommandCenter.Outcome.Blocked -> host.toast(o.why)
            is CommandCenter.Outcome.Duplicate -> host.toast("That is already waiting for an answer (${o.view.reference}). It was not sent again.")
            is CommandCenter.Outcome.NotSent -> host.toast("Not sent: ${o.why}. Nothing reached your computer.")
            is CommandCenter.Outcome.Uncertain -> host.toast("The answer was lost, so this is being checked. It will not be sent again.")
        }
    }

    fun submit(host: MainActivity, ws: Workspace, type: String, target: String, kind: String = "", hours: Int = 1, about: String = "", freshUnlock: Boolean = false) =
        CommandCenter.submit(host, ws, type, target, kind, hours, about, freshUnlock) { say(host, it) }
}

fun ViewGroup.workspaceRow(host: MainActivity) {
    val all = Store.workspaces()
    val ws = Store.active() ?: return
    if (all.size < 2) return
    hstack {
        isClickable = true; isFocusable = true; minimumHeight = context.dp(48)
        contentDescription = "Workspace: ${ws.name}. Change workspace"
        text("Workspace", T.META) { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
        text("  ${ws.name}", T.SECOND_STRONG) { weight(1f) }
        text("Change", T.LINK) { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
        setOnClickListener { chooseWorkspace(host) }
    }
}

fun chooseWorkspace(host: MainActivity) {
    Sheets.show(host, "Workspace") { close ->
        for (w in Store.workspaces()) {
            val active = w.id == Store.active()?.id
            val h = Store.health(w.id)
            card({ Store.setActive(w.id); close() }) {
                hstack {
                    text(w.name, T.STRONG) { weight(1f) }
                    if (active) pill("Current", R.color.kc_accent)
                }
                text(Look.linkWord(h, Fmt.ago(h.lastSync)), T.META)
            }.also { (it.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = context.dp(8) }
        }
    }
}

/** The honest line about whether the screen is current (SYNC-01 to SYNC-04): hidden when live, otherwise what is true and what to do. */
fun ViewGroup.connectionBanner(host: MainActivity, ws: Workspace) {
    val h = Store.health(ws.id)
    if (h.link == Link.LIVE) return
    card(pad = 12) {
        hstack {
            pill(when (h.link) { Link.OFFLINE -> "Offline"; Link.STALE -> "Not live"; Link.AUTH_REQUIRED -> "Sign-in needed"; Link.SERVICE_UNAVAILABLE -> "Server unavailable"; else -> "Connecting" }, Look.link(h.link))
            text("  " + if (h.lastSync > 0) "Last sync ${Fmt.ago(h.lastSync)}" else "Not synced yet", T.META) { weight(1f) }
        }
        space(6)
        text(h.note, T.SECOND)
        space(8)
        button("Try again", BtnKind.SECONDARY) { Sync.refresh(context, ws.id, false) { ok -> if (!ok) host.toast("Still not reachable.") } }
    }.also { (it.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = context.dp(12) }
}

fun ViewGroup.empty(title: String, body: String, action: String? = null, onAction: (() -> Unit)? = null) {
    vstack(24) {
        gravity = Gravity.CENTER_HORIZONTAL
        text(title, T.STRONG) { gravity = Gravity.CENTER; heading() }
        space(6)
        text(body, T.SECOND) { gravity = Gravity.CENTER }
        if (action != null && onAction != null) { space(12); button(action, BtnKind.SECONDARY) { onAction() } }
    }
}

fun ViewGroup.section(title: String) { text(title, T.LABEL) { heading(); setPadding(0, context.dp(16), 0, context.dp(8)) } }

fun ViewGroup.toggle(label: String, sub: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val ctx = context
    card(pad = 12) {
        hstack {
            vstack { weight(1f); text(label, T.STRONG); if (sub.isNotEmpty()) text(sub, T.META) }
            val s = com.google.android.material.materialswitch.MaterialSwitch(ctx)
            s.isChecked = checked; s.isEnabled = enabled; s.contentDescription = label
            s.setOnCheckedChangeListener { v, on -> if (v.isPressed) onChange(on) }
            addView(s, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ctx.dp(48)))
        }
    }.also { (it.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = ctx.dp(8) }
}

fun ViewGroup.navRow(label: String, sub: String = "", onClick: () -> Unit) {
    card(onClick, pad = 14) {
        hstack {
            vstack { weight(1f); text(label, T.STRONG); if (sub.isNotEmpty()) text(sub, T.META) }
            text("›", T.HEAD) { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
        }
    }.also { it.contentDescription = label; (it.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = context.dp(8) }
}
