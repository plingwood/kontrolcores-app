package com.kontrolcore.mobile

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.kontrolcore.mobile.core.NtfyClient
import java.util.concurrent.Executors

/**
 * Catching up (FD SYNC-04): ask the topic for what came after the last message seen, merge it (a message already held is ignored by its id, so nothing is counted
 * twice), and record the server's own time as the last sync. Used by pull-to-refresh, when the app opens, after a reconnect and by the periodic background check.
 */
object Sync {
    private val io = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())

    fun refresh(context: Context, wsId: String, announce: Boolean = false, done: (Boolean) -> Unit = {}) {
        val app = context.applicationContext
        io.execute { val ok = refreshNow(app, wsId, announce); main.post { done(ok) } }
    }

    fun refreshAll(context: Context, announce: Boolean = false, done: () -> Unit = {}) {
        val ids = Store.workspaces().map { it.id }
        if (ids.isEmpty()) { done(); return }
        var left = ids.size
        for (id in ids) refresh(context, id, announce) { if (--left == 0) done() }
    }

    /** Blocking: for a worker thread. Returns whether the read succeeded. */
    fun refreshNow(context: Context, wsId: String, announce: Boolean): Boolean {
        if (Store.quiet) return true
        val ws = Store.get(wsId) ?: return false
        val client = NtfyClient(ws.topicUrl)
        return try {
            for (m in client.poll(Store.lastId(wsId) ?: "all")) if (Store.addMessage(wsId, m) && announce) Notifier.announce(context, ws, m)
            Store.polled(wsId, client.serverTime)
            true
        } catch (e: NtfyClient.HttpError) {
            Store.streamDown(wsId, e.code, "The alert server answered ${e.code}.")
            Diag.log("sync", "${ws.name}: server answered ${e.code}")
            false
        } catch (e: Exception) {
            Store.streamDown(wsId, null, "No connection.")
            Diag.log("sync", "${ws.name}: ${e.javaClass.simpleName}")
            false
        }
    }
}
