package com.kontrolcore.mobile

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kontrolcore.mobile.core.Capabilities
import com.kontrolcore.mobile.core.Catalogue
import com.kontrolcore.mobile.core.CommandLedger
import com.kontrolcore.mobile.core.CommandRecord
import com.kontrolcore.mobile.core.CommandView
import com.kontrolcore.mobile.core.Freshness
import com.kontrolcore.mobile.core.Health
import com.kontrolcore.mobile.core.Incident
import com.kontrolcore.mobile.core.IncidentBook
import com.kontrolcore.mobile.core.NtfyAddress
import com.kontrolcore.mobile.core.NtfyMessage
import com.kontrolcore.mobile.core.Reply
import com.kontrolcore.mobile.core.Replies
import com.kontrolcore.mobile.core.RunBook
import com.kontrolcore.mobile.core.RunEntry
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.CRC32

/** One place this phone is paired with: a topic on an ntfy server and, in the Keystore, the setup key for it. Several can be paired; the scopes never mix (CON-01). */
data class Workspace(val id: String, val name: String, val topic: String, val server: String?, val pairedAt: Long) {
    val topicUrl: String get() = NtfyAddress.topicUrl(server ?: NtfyAddress.DEFAULT, topic)
    val host: String get() = server?.removePrefix("https://") ?: "ntfy.sh"
    /** Never the whole topic: it is a shared secret of a kind, and must not reach a notification, a log or a support bundle (CON-03). */
    val shortTopic: String get() = if (topic.length <= 4) "…" else topic.take(3) + "…"
}

/** Everything worked out from one workspace's messages and commands, made once per change. */
class Derived(val incidents: List<Incident>, val views: List<CommandView>, val runs: List<RunEntry>, val replies: List<Reply>, val counts: IncidentBook.Counts)

/**
 * The app's memory. Per workspace: the messages seen on its topic (a private file, at most [MAX], at most a week old) and this phone's own command records. Nothing
 * secret is kept here: alerts are on a topic anyone with the name could read, and the setup key is only in the Keystore (see [Vault]). Everything the screens show is
 * derived from these two lists by the pure code in :core, so the same data always gives the same screen.
 */
object Store {
    /** Tests: no network, no service. */
    @JvmField var quiet = false

    private const val MAX = 500
    private const val MAX_AGE_SECONDS = 8L * 86400
    private const val MAX_COMMANDS = 300
    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    private class Ws(val id: String) {
        val messages = ArrayList<NtfyMessage>()
        val commands = ArrayList<CommandRecord>()
        var version = 0
        var derivedAt = -1
        var derived: Derived? = null
        // runtime, not stored
        @Volatile var streamUp = false
        @Volatile var connecting = false
        @Volatile var lastEventLocal = 0L
        @Volatile var lastSyncServer = 0L
        @Volatile var httpError: Int? = null
        @Volatile var note = ""
    }

    private val data = HashMap<String, Ws>()
    private var list = ArrayList<Workspace>()
    @Volatile var networkOnline: Boolean = true

    @Synchronized
    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        app = context.applicationContext
        prefs = app.getSharedPreferences("kontrolcore", Context.MODE_PRIVATE)
        load()
        migrateOldInstall()
        for (w in list) open(w.id)
        watchNetwork()
    }

    // ---- workspaces ----

    private fun load() {
        list.clear()
        val text = prefs.getString("workspaces", null) ?: return
        val arr = try { JsonParser.parseString(text).asJsonArray } catch (e: Exception) { return }
        for (e in arr) {
            val o = e.asJsonObject
            fun s(k: String) = o.get(k)?.takeIf { it.isJsonPrimitive }?.asString
            val id = s("id") ?: continue
            val topic = s("topic") ?: continue
            list.add(Workspace(id, s("name") ?: "Workspace", topic, s("server"), o.get("pairedAt")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L))
        }
    }

    private fun save() {
        val arr = JsonArray()
        for (w in list) arr.add(JsonObject().apply { addProperty("id", w.id); addProperty("name", w.name); addProperty("topic", w.topic); w.server?.let { addProperty("server", it) }; addProperty("pairedAt", w.pairedAt) })
        prefs.edit().putString("workspaces", arr.toString()).apply()
    }

    /** An install from before several workspaces had one pairing, in plain keys: it becomes the first workspace, with its messages and its key. */
    private fun migrateOldInstall() {
        val topic = prefs.getString("topic", null) ?: return
        if (list.isNotEmpty()) return
        val w = Workspace(newId(topic), "My workspace", topic, prefs.getString("server", null), System.currentTimeMillis() / 1000)
        list.add(w); save()
        File(app.filesDir, "messages.jsonl").takeIf { it.exists() }?.renameTo(file(w.id, "messages"))
        Vault.migrateLegacy(app, w.id)
        prefs.edit().remove("topic").remove("server").remove("lastId").putString("active", w.id).apply()
    }

    private fun newId(seed: String): String { val c = CRC32(); c.update((seed + System.nanoTime()).toByteArray()); return "w" + "%08x".format(c.value) }

    fun workspaces(): List<Workspace> = synchronized(this) { list.toList() }
    fun hasWorkspace(): Boolean = synchronized(this) { list.isNotEmpty() }
    fun get(id: String?): Workspace? = synchronized(this) { list.firstOrNull { it.id == id } }

    /** The workspace the screens are scoped to: pinned until the person switches it (CON-01). */
    fun active(): Workspace? = synchronized(this) { list.firstOrNull { it.id == prefs.getString("active", null) } ?: list.firstOrNull() }

    fun setActive(id: String) { prefs.edit().putString("active", id).apply(); changed() }

    /** Adds a workspace for a topic. Pairing the same topic on the same server again returns the one already there (the person resumes it). */
    @Synchronized
    fun add(name: String, topic: String, server: String?): Workspace {
        list.firstOrNull { it.topic == topic && it.server == server }?.let { return it }
        val w = Workspace(newId(topic), name.trim().ifEmpty { "Workspace ${list.size + 1}" }, topic, server, System.currentTimeMillis() / 1000)
        list.add(w); save(); open(w.id)
        prefs.edit().putString("active", w.id).apply()
        changed()
        return w
    }

    fun rename(id: String, name: String) {
        synchronized(this) { val i = list.indexOfFirst { it.id == id }; if (i >= 0 && name.isNotBlank()) { list[i] = list[i].copy(name = name.trim()); save() } }
        changed()
    }

    /** Removes a workspace and everything held for it: messages, commands, the key, its settings (CON-04: sign out clears cache, subscriptions and tokens). */
    fun remove(id: String) {
        synchronized(this) {
            list.removeAll { it.id == id }; save()
            data.remove(id)
            file(id, "messages").delete(); file(id, "commands").delete()
            Settings.forget(id)
            if (prefs.getString("active", null) == id) prefs.edit().remove("active").apply()
        }
        Vault.remove(app, id)
        changed()
    }

    // ---- messages and commands ----

    private fun file(id: String, kind: String) = File(app.filesDir, "ws-$id.$kind.jsonl")

    private fun open(id: String) {
        val ws = data.getOrPut(id) { Ws(id) }
        ws.messages.clear(); ws.commands.clear()
        file(id, "messages").takeIf { it.exists() }?.readLines()?.mapNotNullTo(ws.messages) { NtfyMessage.parse(it) }
        file(id, "commands").takeIf { it.exists() }?.readLines()?.mapNotNullTo(ws.commands) { CommandRecord.fromJson(it) }
        ws.messages.sortBy { it.time }
    }

    private fun ws(id: String): Ws = synchronized(this) { data.getOrPut(id) { Ws(id).also { open(id) } } }

    fun lastId(id: String): String? = prefs.getString("lastId-$id", null)

    /** Keeps a message from the stream or a poll. Returns true if it was new (a repeat after a reconnect is not, so nothing is counted twice). */
    fun addMessage(id: String, m: NtfyMessage): Boolean {
        val w = ws(id)
        synchronized(w) {
            if (m.id.isNotEmpty() && w.messages.any { it.id == m.id }) return false
            w.messages.add(m)
            w.messages.sortBy { it.time }
            val floor = System.currentTimeMillis() / 1000 - MAX_AGE_SECONDS
            w.messages.removeAll { it.time in 1 until floor }
            while (w.messages.size > MAX) w.messages.removeAt(0)
            if (m.id.isNotEmpty()) prefs.edit().putString("lastId-$id", m.id).apply()
            runCatching { file(id, "messages").writeText(w.messages.map { it.raw }.filter { it.isNotBlank() }.joinToString("\n")) }
            w.version++
        }
        changed()
        return true
    }

    fun messages(id: String): List<NtfyMessage> = ws(id).let { synchronized(it) { it.messages.toList() } }

    fun commands(id: String): List<CommandRecord> = ws(id).let { synchronized(it) { it.commands.toList() } }

    /** Saves a command record (a new one, or the same one with more known). */
    fun putCommand(rec: CommandRecord) {
        val w = ws(rec.workspaceId)
        synchronized(w) {
            val i = w.commands.indexOfFirst { it.id == rec.id }
            if (i >= 0) w.commands[i] = rec else w.commands.add(rec)
            while (w.commands.size > MAX_COMMANDS) w.commands.removeAt(0)
            runCatching { file(rec.workspaceId, "commands").writeText(w.commands.joinToString("\n") { it.toJson() }) }
            w.version++
        }
        changed()
    }

    // ---- what the screens read ----

    fun derived(id: String): Derived {
        val w = ws(id)
        synchronized(w) {
            val now = System.currentTimeMillis() / 1000
            // Waiting rules depend on the clock, so a result is only reused within the same second and the same data.
            val d = w.derived
            if (d != null && w.derivedAt == w.version && now == lastDerivedSecond(w)) return d
            val views = CommandLedger.resolve(w.commands, w.messages, now)
            val incidents = IncidentBook.build(w.messages, now, views)
            val runs = RunBook.build(w.messages, views, now)
            val replies = w.messages.mapNotNull { Replies.parse(it) }
            val fresh = Derived(incidents, views, runs, replies, IncidentBook.counts(incidents))
            w.derived = fresh; w.derivedAt = w.version; derivedSecond[w.id] = now
            return fresh
        }
    }
    private val derivedSecond = HashMap<String, Long>()
    private fun lastDerivedSecond(w: Ws) = derivedSecond[w.id] ?: -1L

    fun capabilities(id: String): Capabilities = Capabilities.ntfy(derived(id).replies.filter { it.kind == com.kontrolcore.mobile.core.ReplyKind.NOT_ALLOWED && it.command.isNotEmpty() }.map { it.command }.toSet())

    fun catalogue(id: String) = derived(id).let { d -> Catalogue.build(messages(id), d.runs, d.views, Settings.automationPrefs(id)) }

    /** True once anything at all has been read from this workspace's topic, so "nothing needs you" is never said about an empty, never-synced cache (AC-02). */
    fun everSynced(id: String): Boolean = prefs.getLong("synced-$id", 0L) > 0L

    fun health(id: String): Health {
        val w = ws(id)
        val now = System.currentTimeMillis() / 1000
        val heard = messages(id).lastOrNull { Replies.parse(it) != null || com.kontrolcore.mobile.core.Alerts.classify(it)?.let { a -> a.kind != com.kontrolcore.mobile.core.AlertKind.COMMAND } == true }?.time ?: 0L
        return Freshness.assess(w.streamUp, networkOnline, w.lastEventLocal, maxOf(w.lastSyncServer, prefs.getLong("synced-$id", 0L)), heard, w.httpError, w.connecting, now)
    }

    // ---- runtime state set by the listening service and by syncing ----

    fun setConnecting(id: String, connecting: Boolean) { val w = ws(id); w.connecting = connecting; changed() }

    /** Something came from the server (a message or its keepalive): the link is live. [serverTime] is the server's own clock, shown as "last sync". */
    fun heard(id: String, serverTime: Long) {
        val w = ws(id)
        w.streamUp = true; w.connecting = false; w.httpError = null; w.note = ""
        w.lastEventLocal = System.currentTimeMillis() / 1000
        if (serverTime > 0) { w.lastSyncServer = serverTime; prefs.edit().putLong("synced-$id", serverTime).apply() }
        changed()
    }

    /** A read (not a stream) succeeded: the data is current as of now, for the next 40 seconds. */
    fun polled(id: String, serverTime: Long) {
        val w = ws(id)
        w.lastEventLocal = System.currentTimeMillis() / 1000
        w.httpError = null; w.connecting = false
        val t = if (serverTime > 0) serverTime else System.currentTimeMillis() / 1000
        w.lastSyncServer = t; prefs.edit().putLong("synced-$id", t).apply()
        changed()
    }

    fun streamDown(id: String, httpError: Int?, note: String) {
        val w = ws(id)
        w.streamUp = false; w.httpError = httpError; w.note = note; w.connecting = httpError == null && note.startsWith("Reconnecting")
        changed()
    }

    fun note(id: String): String = ws(id).note

    // ---- plumbing ----

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    fun changed() { main.post { listeners.forEach { it() } } }

    private fun watchNetwork() {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        fun online(): Boolean = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        networkOnline = online()
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { networkOnline = true; changed() }
                override fun onLost(network: Network) { networkOnline = online(); changed() }
            })
        }
    }

    /** Clears everything for a fresh start (tests). */
    @Synchronized fun resetForTests(context: Context) {
        app = context.applicationContext
        prefs = app.getSharedPreferences("kontrolcore", Context.MODE_PRIVATE)
        prefs.edit().clear().apply(); list.clear(); data.clear(); derivedSecond.clear()
        app.filesDir.listFiles()?.filter { it.name.startsWith("ws-") }?.forEach { it.delete() }
    }
}
