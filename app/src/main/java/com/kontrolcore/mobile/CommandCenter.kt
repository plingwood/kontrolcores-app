package com.kontrolcore.mobile

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.fragment.app.FragmentActivity
import com.kontrolcore.mobile.core.Access
import com.kontrolcore.mobile.core.Action
import com.kontrolcore.mobile.core.CommandLedger
import com.kontrolcore.mobile.core.CommandRecord
import com.kontrolcore.mobile.core.CommandSender
import com.kontrolcore.mobile.core.CommandView
import com.kontrolcore.mobile.core.Delivery
import com.kontrolcore.mobile.core.NtfyClient
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.Executors

/**
 * Sends the phone's commands (FD section 24, CMD-05 to CMD-12). The rules it keeps:
 *  - one confirmed action is one command: its key is made once, and a second tap, a recreated screen or a retry finds it still waiting instead of sending again;
 *  - nothing is sent unless the link is verified live, this phone is not read-only and the computer allows the command;
 *  - what was sent is written down BEFORE the network call (its hash), so a lost answer is found on the topic later and never sent a second time;
 *  - a send is never retried by itself; "sent" is not "accepted": the outcome comes only from the computer's reply, worked out by the ledger.
 */
object CommandCenter {
    fun ref(r: CommandRecord): String = "C-" + r.id.take(6).uppercase()

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val senders = HashMap<String, Pair<CommandSender, Long>>()
    private val lastCounters = HashMap<String, Long>()

    sealed class Outcome {
        /** Written down and on its way; follow it by [CommandRecord.id] in the ledger. */
        data class Started(val record: CommandRecord) : Outcome()
        /** Not allowed or not possible right now, with the reason in words. Nothing was sent. */
        data class Blocked(val why: String) : Outcome()
        /** The same action already waits for an answer: it is not sent again. */
        data class Duplicate(val view: CommandView) : Outcome()
        /** It did not leave this phone. */
        data class NotSent(val why: String, val record: CommandRecord) : Outcome()
        /** It left, but the answer was lost: it will be looked for on the topic. */
        data class Uncertain(val record: CommandRecord) : Outcome()
        /** It reached the alert server: now waiting for the computer. */
        data class Sent(val record: CommandRecord) : Outcome()
    }

    /** Why a command cannot be started now, or null. Shared with the screens so a disabled button can say why. */
    fun blocker(ws: Workspace, type: String, target: String): String? {
        val caps = Store.capabilities(ws.id)
        val role = Access.role(Settings.readOnly)
        val action = when (type) { "run", "start" -> Action.RUN; "stop" -> Action.STOP; "ack" -> Action.ACKNOWLEDGE; "snooze" -> Action.MUTE; else -> Action.VIEW_COMMANDS }
        if (type != "status") Access.reason(role, action, caps)?.let { return it }
        if (type == "status" && Settings.readOnly) return "This phone is read-only. Turn that off in More, Security."
        if (type != "status") {
            val h = Store.health(ws.id)
            if (!h.canCommand) return "The connection cannot be verified right now, so nothing is sent. ${h.note}"
        } else if (!Store.networkOnline) return "This phone is offline."
        return null
    }

    fun submit(activity: FragmentActivity, ws: Workspace, type: String, target: String, kind: String = "", hours: Int = 1, about: String = "", freshUnlock: Boolean = false, report: (Outcome) -> Unit) {
        val t = type.lowercase()
        blocker(ws, t, target)?.let { report(Outcome.Blocked(it)); return }
        CommandLedger.inFlight(Store.derived(ws.id).views, t, target)?.let { report(Outcome.Duplicate(it)); return }
        val rec = CommandRecord.create(ws.id, t, target, kind, hours, "app", System.currentTimeMillis() / 1000, about)
        Store.putCommand(rec)
        report(Outcome.Started(rec))
        val app = activity.applicationContext
        fun attempt(force: Boolean) {
            Gate.require(activity, "Send ${t.uppercase()} to KontrolCore", force = force || freshUnlock, onFail = { why -> notSent(rec, why.ifEmpty { "Unlocking was cancelled" }, report) }) {
                io.execute { work(app, ws, rec, force, report) { attempt(true) } }
            }
        }
        attempt(false)
    }

    private fun notSent(rec: CommandRecord, why: String, report: (Outcome) -> Unit) {
        val r = rec.copy(delivery = Delivery.NOT_SENT, error = why)
        Store.putCommand(r); Diag.log("command", "${rec.type} not sent: $why")
        main.post { report(Outcome.NotSent(why, r)) }
    }

    private fun senderFor(ws: Workspace, secret: String): CommandSender {
        val now = System.currentTimeMillis()
        val cur = senders[ws.id]
        // The sender holds the key in memory; it is let go as soon as the unlock would have run out.
        if (cur == null || now - cur.second > Vault.AUTH_SECONDS * 1000L) {
            val client = NtfyClient(ws.topicUrl)
            senders[ws.id] = CommandSender(secret, { text -> publishing(text); client.publish(text) }, lastCounter = lastCounters[ws.id] ?: Long.MIN_VALUE) to now
        }
        return senders[ws.id]!!.first
    }

    @Volatile private var onPublishing: ((String) -> Unit)? = null
    private fun publishing(text: String) { onPublishing?.invoke(text) }

    private fun work(app: Context, ws: Workspace, rec: CommandRecord, forced: Boolean, report: (Outcome) -> Unit, askUnlockAgain: () -> Unit) {
        var hash = ""
        try {
            val secret = Vault.secret(app, ws.id)
            val sender = synchronized(senders) { senderFor(ws, secret) }
            // Written down before the network call: if the answer is lost, the message is found on the topic by this hash and never sent again.
            onPublishing = { text -> hash = CommandLedger.hash(text); Store.putCommand(rec.copy(delivery = Delivery.UNCERTAIN, messageHash = hash)) }
            val sent = sender.send(rec.type, rec.target, rec.hours)
            lastCounters[ws.id] = sender.lastCounter
            val done = rec.copy(delivery = Delivery.SENT, messageHash = hash, ntfyId = sent.published?.id ?: "", publishedAt = sent.published?.time ?: sent.at)
            Store.putCommand(done); Diag.log("command", "${rec.type} sent (${rec.id.take(6)})")
            main.post { report(Outcome.Sent(done)) }
        } catch (e: Vault.NeedsUnlock) {
            synchronized(senders) { senders.remove(ws.id) }
            if (!forced) main.post { askUnlockAgain() } else notSent(rec, "Could not unlock. Try again", report)
        } catch (e: Vault.Lost) {
            notSent(rec, "The key on this phone can no longer be read. Pair again", report)
        } catch (e: NtfyClient.HttpError) {
            notSent(rec, "The alert server refused it (${e.code})", report)
        } catch (e: UnknownHostException) {
            notSent(rec, "No connection", report)
        } catch (e: ConnectException) {
            notSent(rec, "No connection", report)
        } catch (e: IOException) {
            // Something went wrong after the request started: it may have arrived. Never send it again; look for it on the topic.
            val u = rec.copy(delivery = Delivery.UNCERTAIN, messageHash = hash)
            Store.putCommand(u); Diag.log("command", "${rec.type} uncertain: ${e.javaClass.simpleName}")
            main.post { report(Outcome.Uncertain(u)) }
        } catch (e: Exception) {
            notSent(rec, "Could not send: ${e.message ?: e.javaClass.simpleName}", report)
        } finally {
            onPublishing = null
        }
    }
}
