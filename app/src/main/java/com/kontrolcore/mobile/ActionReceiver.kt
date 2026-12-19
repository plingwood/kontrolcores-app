package com.kontrolcore.mobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import com.kontrolcore.mobile.core.CommandLedger
import com.kontrolcore.mobile.core.CommandRecord
import com.kontrolcore.mobile.core.Delivery
import com.kontrolcore.mobile.core.NtfyClient
import com.kontrolcore.mobile.core.Ticket

/**
 * The Acknowledge and Snooze buttons on a notification: posts "ACK <name> ~<ticket>" to the paired topic. A ticket replaces the one-time code (a button cannot hold a
 * fresh one), works once on that one scenario, and is checked again by the computer. The message is checked here too: it must be a ticket command, not past its end,
 * and it goes only to the topic of the workspace the notification came from. It is written to the command history like any other command, and is only "done"
 * when the computer's reply arrives; the notification says "sent", never "acknowledged".
 */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Store.init(context)
        val message = intent.getStringExtra(EXTRA_MESSAGE) ?: return
        val label = intent.getStringExtra(EXTRA_LABEL) ?: "Sent"
        val notification = intent.getIntExtra(EXTRA_NOTIFICATION, 0)
        val ws = Store.get(intent.getStringExtra(Notifier.EXTRA_WS)) ?: return
        val t = Ticket.parseCommand(message)
        if (t == null || t.expiry < System.currentTimeMillis() / 1000) { toast(context, "That button has expired. Open the app to ${t?.command ?: "send it"}."); return }
        if (Settings.readOnly) { toast(context, "This phone is read-only."); return }
        val rec = CommandRecord.create(ws.id, t.command, t.name, "", 1, "ticket", System.currentTimeMillis() / 1000).copy(delivery = Delivery.UNCERTAIN, messageHash = CommandLedger.hash(t.message))
        Store.putCommand(rec) // written down before it is sent, like every command
        val pending = goAsync()
        Thread {
            try {
                val published = NtfyClient(ws.topicUrl).publish(t.message)
                Store.putCommand(rec.copy(delivery = Delivery.SENT, ntfyId = published?.id ?: "", publishedAt = published?.time ?: rec.submittedAt))
                NotificationManagerCompat.from(context).cancel(notification)
                toast(context, "$label: sent. Waiting for your computer to confirm.")
            } catch (e: NtfyClient.HttpError) {
                Store.putCommand(rec.copy(delivery = Delivery.NOT_SENT, error = "The alert server refused it (${e.code})"))
                toast(context, "Could not send ($label). The alert server refused it.")
            } catch (e: java.io.IOException) {
                Store.putCommand(rec.copy(delivery = Delivery.UNCERTAIN))
                toast(context, "Could not confirm sending ($label). Check the connection.")
            } finally {
                pending.finish()
            }
        }.start()
    }

    private fun toast(context: Context, text: String) = Handler(Looper.getMainLooper()).post { Toast.makeText(context.applicationContext, text, Toast.LENGTH_LONG).show() }

    companion object {
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_NOTIFICATION = "notification"
        const val EXTRA_LABEL = "label"
    }
}
