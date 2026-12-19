package com.kontrolcore.mobile

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.kontrolcore.mobile.core.NtfyClient

/**
 * Keeps one stream open per workspace so alerts arrive at once (what ntfy's own app does; we run no push service of our own, and FCM would put a third party
 * between the computer and the phone). It is only started while "Live alerts" is on; with it off, a periodic background check (WorkManager) takes its place. It asks
 * for what it missed since the last message it saw, reconnects with a growing wait, and tells [Store] whether the link is really alive (a keepalive every
 * 30 seconds) so the screens never show a green dot for a stream that died quietly.
 */
class ListenService : Service() {
    private class Stream(val ws: Workspace) { @Volatile var running = true; var thread: Thread? = null }
    private val streams = HashMap<String, Stream>()
    private val changed: () -> Unit = { reconcile() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() { super.onCreate(); Store.listen(changed) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notifier.ensureChannels(this)
        val n = Store.workspaces().size
        val note = Notifier.serviceNotification(this, if (n > 1) "Listening for alerts in $n workspaces" else getString(R.string.listening))
        // The "special use" type exists from Android 14; before that a service has no type to give (naming it would throw).
        if (Build.VERSION.SDK_INT >= 34) ServiceCompat.startForeground(this, 1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, note)
        reconcile()
        return START_STICKY
    }

    @Synchronized private fun reconcile() {
        val want = Store.workspaces().associateBy { it.id }
        for ((id, s) in streams.toMap()) if (id !in want || want[id] != s.ws) { s.running = false; s.thread?.interrupt(); streams.remove(id) }
        for ((id, ws) in want) if (id !in streams) { val s = Stream(ws); streams[id] = s; s.thread = Thread({ loop(s) }, "kontrolcore-listen-${id}").also { it.start() } }
        if (want.isEmpty()) stopSelf()
    }

    private fun loop(s: Stream) {
        val ws = s.ws
        var wait = 2_000L
        while (s.running) {
            Store.setConnecting(ws.id, true)
            val client = NtfyClient(ws.topicUrl)
            try {
                client.stream(
                    since = Store.lastId(ws.id) ?: "all",
                    shouldStop = { !s.running },
                    onConnected = { wait = 2_000L; Store.heard(ws.id, 0) },
                    onEvent = { e -> Store.heard(ws.id, e.time) },
                ) { m -> if (Store.addMessage(ws.id, m)) Notifier.announce(applicationContext, ws, m) }
                Store.streamDown(ws.id, null, "Reconnecting…")
            } catch (e: Exception) {
                val code = (e as? NtfyClient.HttpError)?.code
                Store.streamDown(ws.id, code, if (code != null) "The alert server answered $code." else "No connection. Trying again…")
                Diag.log("stream", "${ws.name}: ${code ?: e.javaClass.simpleName}")
            }
            if (!s.running) break
            try { Thread.sleep(wait) } catch (e: InterruptedException) { break }
            wait = minOf(wait * 2, 60_000L)
        }
        Store.streamDown(ws.id, null, "")
    }

    override fun onDestroy() {
        Store.unlisten(changed)
        synchronized(this) { streams.values.forEach { it.running = false; it.thread?.interrupt() }; streams.clear() }
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            if (!Store.hasWorkspace()) return
            context.startForegroundService(Intent(context, ListenService::class.java))
        }
        fun stop(context: Context) { context.stopService(Intent(context, ListenService::class.java)) }
    }
}
