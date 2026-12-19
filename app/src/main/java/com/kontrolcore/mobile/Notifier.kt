package com.kontrolcore.mobile

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.kontrolcore.mobile.core.Category
import com.kontrolcore.mobile.core.IncidentBook
import com.kontrolcore.mobile.core.NtfyMessage
import com.kontrolcore.mobile.core.NotifyPolicy
import com.kontrolcore.mobile.core.ReplyKind
import com.kontrolcore.mobile.core.Replies
import com.kontrolcore.mobile.core.SafeAction
import com.kontrolcore.mobile.core.AlertKind
import com.kontrolcore.mobile.core.Alerts
import java.util.Calendar

/**
 * Android notifications done the way the FD asks (NOT-01 to NOT-05): one channel per kind of thing so the person controls importance in Android's own settings,
 * one notification per incident (a repeat updates it instead of adding another), grouped by workspace, generic text on the lock screen, "View incident" as the
 * tap, and Acknowledge/Snooze only where the extension supplied a single-use ticket. Nothing starts, stops or re-runs from a notification: those open the app.
 */
object Notifier {
    const val CH_SERVICE = "service"
    const val EXTRA_WS = "ws"

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        for (c in Category.entries) {
            val importance = when (c) { Category.CRITICAL -> NotificationManager.IMPORTANCE_HIGH; Category.COMPLETIONS -> NotificationManager.IMPORTANCE_LOW; else -> NotificationManager.IMPORTANCE_DEFAULT }
            nm.createNotificationChannel(NotificationChannel(c.channelId, c.title, importance).apply { description = c.blurb })
        }
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, context.getString(R.string.channel_service), NotificationManager.IMPORTANCE_MIN))
    }

    fun canNotify(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED && NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun channelEnabled(context: Context, c: Category): Boolean {
        val ch = context.getSystemService(NotificationManager::class.java).getNotificationChannel(c.channelId) ?: return true
        return ch.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun idFor(key: String): Int = 1000 + (key.lowercase().hashCode() and 0x0fffffff)

    fun serviceNotification(context: Context, text: String) =
        NotificationCompat.Builder(context, CH_SERVICE).setSmallIcon(R.drawable.ic_stat_k).setContentTitle(context.getString(R.string.app_name)).setContentText(text)
            .setOngoing(true).setContentIntent(PendingIntent.getActivity(context, 1, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)).build()

    /** The deep link for something: opens exactly that, in the right workspace, after unlock (NAV-01). */
    fun link(context: Context, kind: String, id: String, ws: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("kontrolcore://$kind/${Uri.encode(id)}?ws=${Uri.encode(ws)}"), context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    private fun pending(context: Context, key: String, n: Int, i: Intent) = PendingIntent.getActivity(context, (key.hashCode() and 0x0ffffff) * 8 + n, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun minutesNow(): Int = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }

    /** Announces a message that has just arrived (and takes down what it settles). */
    fun announce(context: Context, ws: Workspace, m: NtfyMessage) {
        val nm = NotificationManagerCompat.from(context)
        val alert = Alerts.classify(m)
        // What the computer settled takes its notification down: a recovery, an acknowledgement.
        val reply = Replies.parse(m)
        if (alert != null && alert.name.isNotEmpty() && (alert.kind == AlertKind.RECOVERED || reply?.kind == ReplyKind.ACKNOWLEDGED || reply?.kind == ReplyKind.SNOOZED)) nm.cancel(idFor(IncidentBook.idFor(alert.name)))
        if (reply != null && reply.name.isNotEmpty() && (reply.kind == ReplyKind.ACKNOWLEDGED || reply.kind == ReplyKind.SNOOZED)) nm.cancel(idFor(IncidentBook.idFor(reply.name)))
        if (!canNotify(context)) return
        val d = Store.derived(ws.id)
        val prefs = Settings.notify()
        val now = System.currentTimeMillis() / 1000
        val n = NotifyPolicy.plan(m, d.incidents, prefs, minutesNow(), d.views.any { it.pending }, now) ?: return
        if (!channelEnabled(context, n.category)) return // the person turned the channel off in Android: the inbox still has it
        val id = idFor(n.groupKey)
        val b = NotificationCompat.Builder(context, n.category.channelId)
            .setSmallIcon(R.drawable.ic_stat_k)
            .setContentTitle(n.title).setContentText(n.text).setStyle(NotificationCompat.BigTextStyle().bigText(n.text))
            .setAutoCancel(true).setOnlyAlertOnce(true).setSilent(n.silent)
            .setGroup(ws.id).setCategory(if (n.category == Category.COMMANDS) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_ERROR)
            .setWhen(m.time * 1000).setShowWhen(true)
        if (prefs.hideOnLockScreen) {
            b.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            b.setPublicVersion(NotificationCompat.Builder(context, n.category.channelId).setSmallIcon(R.drawable.ic_stat_k).setContentTitle(n.publicTitle).setContentText(n.publicText).build())
        }
        val open = when {
            n.incidentId.isNotEmpty() -> link(context, "incident", n.incidentId, ws.id)
            n.category == Category.COMMANDS -> link(context, "activity", "all", ws.id)
            else -> link(context, "runs", "all", ws.id)
        }
        b.setContentIntent(pending(context, n.groupKey, 0, open))
        if (n.incidentId.isNotEmpty()) {
            // The extension's own buttons: each carries a single-use ticket, so a tap sends it straight back without a code. Only ours (to this topic) are shown.
            for ((i, a) in SafeAction.accepted(m, ws.topicUrl, now).withIndex()) {
                val intent = Intent(context, ActionReceiver::class.java).putExtra(ActionReceiver.EXTRA_MESSAGE, a.ticket.message).putExtra(ActionReceiver.EXTRA_NOTIFICATION, id).putExtra(ActionReceiver.EXTRA_LABEL, a.label).putExtra(EXTRA_WS, ws.id)
                b.addAction(0, a.label, PendingIntent.getBroadcast(context, (n.groupKey.hashCode() and 0x0ffffff) * 8 + 1 + i, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            // Re-running opens the review screen: it never runs from a notification (NOT-03).
            val name = d.incidents.firstOrNull { it.id == n.incidentId }?.name ?: ""
            if (name.isNotEmpty()) b.addAction(0, context.getString(R.string.review_rerun), pending(context, n.groupKey, 3, link(context, "launch", name, ws.id)))
        }
        try {
            nm.notify(id, b.build())
            if (Store.workspaces().size > 1) nm.notify(idFor("summary-" + ws.id), NotificationCompat.Builder(context, n.category.channelId).setSmallIcon(R.drawable.ic_stat_k).setContentTitle(ws.name).setGroup(ws.id).setGroupSummary(true).setSilent(true).setAutoCancel(true).build())
        } catch (e: SecurityException) { /* permission taken away while we were building it */ }
    }
}
