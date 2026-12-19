package com.kontrolcore.mobile

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kontrolcore.mobile.core.Category
import com.kontrolcore.mobile.core.IncidentBook
import com.kontrolcore.mobile.core.IncidentState
import com.kontrolcore.mobile.core.NotifyPrefs
import com.kontrolcore.mobile.core.Preferences
import com.kontrolcore.mobile.core.RunBook
import com.kontrolcore.mobile.core.RunKind
import com.kontrolcore.mobile.core.Severity
import com.kontrolcore.mobile.core.Catalogue

/**
 * The person's own preferences on this phone. None of them grants anything: a favourite, a "protected" mark or the read-only switch only makes the app more careful
 * (the computer decides what it will do). Non-sensitive, so plain private preferences. Per-workspace ones are keyed by the workspace id and removed with it.
 */
object Settings {
    private lateinit var p: SharedPreferences

    fun init(context: Context) { if (!this::p.isInitialized) p = context.applicationContext.getSharedPreferences("kontrolcore-settings", Context.MODE_PRIVATE) }

    // ---- appearance (SET-09) ----
    var theme: String
        get() = p.getString("theme", "system") ?: "system"
        set(v) { p.edit().putString("theme", v).apply(); applyTheme() }

    fun applyTheme() = AppCompatDelegate.setDefaultNightMode(when (theme) { "light" -> AppCompatDelegate.MODE_NIGHT_NO; "dark" -> AppCompatDelegate.MODE_NIGHT_YES; else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM })

    // ---- security (SET-07) ----
    /** The app opens behind the phone's lock. On by default; the setup key stays behind it either way. */
    var appLock: Boolean
        get() = p.getBoolean("appLock", true)
        set(v) = p.edit().putBoolean("appLock", v).apply()

    /** Makes this phone an Observer: it can look but cannot acknowledge, mute, run or stop. Self-imposed. */
    var readOnly: Boolean
        get() = p.getBoolean("readOnly", false)
        set(v) { p.edit().putBoolean("readOnly", v).apply(); Store.changed() }

    val deviceName: String get() = p.getString("deviceName", null) ?: (Build.MODEL ?: "This phone")

    // ---- background (NFR-05) ----
    /** Keep one connection open to the alert topic so alerts arrive at once. Off means a check about every 15 minutes (WorkManager) and when the app opens. */
    var liveListening: Boolean
        get() = p.getBoolean("live", true)
        set(v) = p.edit().putBoolean("live", v).apply()

    // ---- notifications (NOT-01 to NOT-05) ----
    fun notify(): NotifyPrefs {
        val o = try { JsonParser.parseString(p.getString("notify", "{}")).asJsonObject } catch (e: Exception) { JsonObject() }
        val on = Category.entries.associateWith { c -> o.get("on-" + c.channelId)?.takeIf { it.isJsonPrimitive }?.asBoolean ?: c.defaultOn }
        fun n(k: String, d: Int) = o.get(k)?.takeIf { it.isJsonPrimitive }?.asInt ?: d
        return NotifyPrefs(on, n("qs", -1), n("qe", -1), o.get("cbq")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false, o.get("hide")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: true)
    }

    fun setNotify(n: NotifyPrefs) {
        val o = JsonObject()
        for (c in Category.entries) o.addProperty("on-" + c.channelId, n.on(c))
        o.addProperty("qs", n.quietStart); o.addProperty("qe", n.quietEnd); o.addProperty("cbq", n.criticalBreaksQuiet); o.addProperty("hide", n.hideOnLockScreen)
        p.edit().putString("notify", o.toString()).apply()
    }

    // ---- launch catalogue (CMD-02): client preferences only ----
    fun automationPrefs(ws: String): Preferences {
        fun set(k: String) = (p.getString("$k-$ws", "") ?: "").split('\n').filter { it.isNotEmpty() }.toSet()
        val manual = (p.getString("manual-$ws", "") ?: "").split('\n').filter { it.contains('\t') }.associate { it.substringBefore('\t') to (if (it.substringAfter('\t') == "suite") RunKind.SUITE else RunKind.SCENARIO) }
        return Preferences(set("fav"), set("prot"), manual)
    }

    private fun toggle(key: String, name: String) {
        val cur = (p.getString(key, "") ?: "").split('\n').filter { it.isNotEmpty() }.toMutableSet()
        val k = com.kontrolcore.mobile.core.Ticket.cleanName(name)
        if (!cur.remove(k)) cur.add(k)
        p.edit().putString(key, cur.joinToString("\n")).apply()
        Store.changed()
    }
    fun toggleFavourite(ws: String, name: String) = toggle("fav-$ws", name)
    fun toggleProtected(ws: String, name: String) = toggle("prot-$ws", name)

    fun addManual(ws: String, name: String, kind: RunKind) {
        val cur = (p.getString("manual-$ws", "") ?: "").split('\n').filter { it.contains('\t') && it.substringBefore('\t') != name }.toMutableList()
        cur.add(name.trim() + "\t" + (if (kind == RunKind.SUITE) "suite" else "scenario"))
        p.edit().putString("manual-$ws", cur.joinToString("\n")).apply()
        Store.changed()
    }

    // ---- what each screen was showing (NAV-01, AC-07): filters survive tab switches, rotation and a killed process ----
    var tab: String
        get() = p.getString("ui-tab", "home") ?: "home"
        set(v) = p.edit().putString("ui-tab", v).apply()

    fun alertsFilter(): IncidentBook.Filter = IncidentBook.Filter(
        state = runCatching { IncidentState.valueOf(p.getString("ui-a-state", "OPEN")!!) }.getOrDefault(IncidentState.OPEN),
        severities = (p.getString("ui-a-sev", "") ?: "").split(',').mapNotNull { runCatching { Severity.valueOf(it) }.getOrNull() }.toSet(),
        automation = p.getString("ui-a-auto", "") ?: "",
        withinSeconds = p.getLong("ui-a-within", 0L),
        query = p.getString("ui-a-q", "") ?: "",
    )

    fun setAlertsFilter(f: IncidentBook.Filter) = p.edit().putString("ui-a-state", f.state.name).putString("ui-a-sev", f.severities.joinToString(",")).putString("ui-a-auto", f.automation)
        .putLong("ui-a-within", f.withinSeconds).putString("ui-a-q", f.query).apply()

    var runsTab: RunBook.Tab
        get() = runCatching { RunBook.Tab.valueOf(p.getString("ui-r-tab", "ACTIVE")!!) }.getOrDefault(RunBook.Tab.ACTIVE)
        set(v) = p.edit().putString("ui-r-tab", v.name).apply()
    var runsQuery: String
        get() = p.getString("ui-r-q", "") ?: ""
        set(v) = p.edit().putString("ui-r-q", v).apply()

    var launchType: Catalogue.Type
        get() = runCatching { Catalogue.Type.valueOf(p.getString("ui-l-type", "ALL")!!) }.getOrDefault(Catalogue.Type.ALL)
        set(v) = p.edit().putString("ui-l-type", v.name).apply()
    var launchQuery: String
        get() = p.getString("ui-l-q", "") ?: ""
        set(v) = p.edit().putString("ui-l-q", v).apply()

    /** First notification explanation shown after pairing (SET-02). */
    var askedNotifications: Boolean
        get() = p.getBoolean("askedNotifications", false)
        set(v) = p.edit().putBoolean("askedNotifications", v).apply()

    /** Removes what is kept for a workspace. */
    fun forget(ws: String) {
        val e = p.edit()
        for (k in p.all.keys) if (k.endsWith("-$ws")) e.remove(k)
        e.apply()
    }
}
