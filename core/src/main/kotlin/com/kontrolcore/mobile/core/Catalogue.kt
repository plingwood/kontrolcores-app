package com.kontrolcore.mobile.core

/**
 * Launch catalogue (FD CMD-01 to CMD-04). KontrolCore publishes no list of scenarios to the phone (a standing state card would be a new data flow), so the
 * catalogue is what the phone has learned: names seen in alerts and results, names it has run, and names the person added themselves. Favourites, "protected"
 * and recents are the phone's own preferences and grant nothing: the computer still decides, by the name, whether it will run it.
 */
enum class Availability { READY, RUNNING, RESTRICTED, UNAVAILABLE }

data class Automation(
    /** The only identity this connection has: the name, lower case. */
    val id: String,
    val name: String,
    val kind: RunKind,
    val lastState: RunState?,
    val lastAt: Long,
    val favourite: Boolean,
    /** Marked by the person: a launch needs an extra confirmation and a fresh unlock. */
    val protected: Boolean,
    val manual: Boolean,
    val launches: Int,
)

data class Preferences(
    val favourites: Set<String> = emptySet(),
    val protectedNames: Set<String> = emptySet(),
    /** Names the person added by hand: name to kind. */
    val manual: Map<String, RunKind> = emptyMap(),
)

object Catalogue {
    fun build(messages: List<NtfyMessage>, runs: List<RunEntry>, views: List<CommandView>, prefs: Preferences): List<Automation> {
        val names = LinkedHashMap<String, Pair<String, RunKind>>()
        fun see(name: String, kind: RunKind) {
            val key = Ticket.cleanName(name)
            if (key.isEmpty()) return
            val cur = names[key]
            // A name seen as a suite stays a suite.
            names[key] = if (cur == null) name.trim() to kind else cur.first to (if (cur.second == RunKind.SUITE) RunKind.SUITE else kind)
        }
        for (m in messages) {
            val a = Alerts.classify(m) ?: continue
            if (a.kind == AlertKind.COMMAND || a.kind == AlertKind.REPLY || a.name.isEmpty()) continue
            see(a.name, if (a.title.startsWith("Suite ")) RunKind.SUITE else RunKind.SCENARIO)
        }
        for (v in views) if (v.record.type == "run" || v.record.type == "start") see(v.record.target, if (v.record.kind == "suite") RunKind.SUITE else RunKind.SCENARIO)
        for ((n, k) in prefs.manual) see(n, k)
        val launches = views.filter { it.record.type == "run" || it.record.type == "start" }.groupingBy { Ticket.cleanName(it.record.target) }.eachCount()
        return names.map { (key, v) ->
            val last = runs.filter { Ticket.cleanName(it.name) == key }.maxByOrNull { maxOf(it.endedAt, it.startedAt) }
            Automation(key, v.first, v.second, last?.state, last?.let { maxOf(it.endedAt, it.startedAt) } ?: 0L, key in prefs.favourites, key in prefs.protectedNames, prefs.manual.keys.any { Ticket.cleanName(it) == key }, launches[key] ?: 0)
        }.sortedWith(compareByDescending<Automation> { it.favourite }.thenBy { it.name.lowercase() })
    }

    enum class Type { ALL, SCENARIOS, SUITES }

    fun filter(list: List<Automation>, type: Type, query: String): List<Automation> {
        val q = query.trim().lowercase()
        return list.filter { a -> (type == Type.ALL || (type == Type.SCENARIOS && a.kind == RunKind.SCENARIO) || (type == Type.SUITES && a.kind == RunKind.SUITE)) && (q.isEmpty() || a.name.lowercase().contains(q)) }
    }

    /** Why something may not be launched, or null if it may. Never silently picks another target. */
    fun blocker(a: Automation, runs: List<RunEntry>, health: Health, caps: Capabilities, readOnly: Boolean): String? = when {
        readOnly -> "This phone is set to read-only. Turn that off in More, Security."
        !caps.run -> "Your computer has turned off running from the phone (KontrolCore, Alerts, Channels, Phone commands)."
        health.link == Link.AUTH_REQUIRED -> "Sign-in is needed before anything can be started. Pair again."
        !health.canCommand -> "The connection cannot be verified right now, so nothing can be started. " + health.note
        runs.any { it.active && it.name.equals(a.name, true) && it.state != RunState.UNKNOWN } -> "It is already running."
        else -> null
    }

    fun availability(a: Automation, runs: List<RunEntry>, health: Health, caps: Capabilities, readOnly: Boolean): Availability = when {
        runs.any { it.active && it.name.equals(a.name, true) } -> Availability.RUNNING
        blocker(a, runs, health, caps, readOnly) != null -> Availability.UNAVAILABLE
        a.protected -> Availability.RESTRICTED
        else -> Availability.READY
    }
}
