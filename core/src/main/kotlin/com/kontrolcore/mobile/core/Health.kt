package com.kontrolcore.mobile.core

/**
 * Connection truth (FD HOM-04, CON-01 to CON-04, SYNC-01 to SYNC-05). Four things are kept apart and never merged into a green dot:
 * whether the phone can reach the alert server, whether it is confirmed live, how long since it last heard from the server, and whether anything has been
 * heard from the computer. Reaching the topic does not mean the computer can be commanded, so "ready to command" is a separate, stricter answer.
 */
enum class Link { LIVE, STALE, OFFLINE, AUTH_REQUIRED, SERVICE_UNAVAILABLE, CONNECTING }

data class Health(
    val link: Link,
    /** The last time the server confirmed anything (a message or its 30-second keepalive), unix seconds by the server's own time; 0 if never. */
    val lastSync: Long,
    /** The last time anything from the computer was seen (an alert or a reply); 0 if never. */
    val lastHeard: Long,
    /** In plain words, with what to do next. */
    val note: String,
) {
    /** Whether the data on screen is current enough to say "all clear" or to start something. */
    val fresh: Boolean get() = link == Link.LIVE
    /** Whether a command may be sent: only when live (SYNC-03: never act on state that cannot be verified). */
    val canCommand: Boolean get() = link == Link.LIVE
}

object Freshness {
    /** ntfy sends a keepalive every 30 seconds; the FD's 30-second threshold gets 10 seconds of slack for it. */
    const val LIVE_MAX_AGE = 40L
    /** The FD's 90 seconds: past this the connection is treated as unknown/unreachable, not merely slow. */
    const val UNKNOWN_AGE = 90L

    fun assess(streamUp: Boolean, networkOnline: Boolean, lastEvent: Long, lastSync: Long, lastHeard: Long, httpError: Int?, connecting: Boolean, now: Long): Health {
        if (httpError == 401 || httpError == 403) return Health(Link.AUTH_REQUIRED, lastSync, lastHeard, "The alert server refused this phone ($httpError). Check the server address, or pair again.")
        if (httpError != null && httpError >= 400) return Health(Link.SERVICE_UNAVAILABLE, lastSync, lastHeard, "The alert server answered $httpError. It is reachable but not working; try again shortly.")
        if (!networkOnline) return Health(Link.OFFLINE, lastSync, lastHeard, "This phone is offline. Showing saved information; nothing can be started or stopped.")
        if (streamUp && lastEvent > 0 && now - lastEvent <= LIVE_MAX_AGE) return Health(Link.LIVE, lastSync, lastHeard, "Live")
        if (streamUp && lastEvent > 0 && now - lastEvent <= UNKNOWN_AGE) return Health(Link.STALE, lastSync, lastHeard, "Waiting for the alert server; the last confirmation was ${now - lastEvent} seconds ago.")
        if (connecting) return Health(Link.CONNECTING, lastSync, lastHeard, "Connecting…")
        return Health(Link.STALE, lastSync, lastHeard, "Not live. Showing information from the last sync.")
    }

    /** "Nothing needs you" may only be said from a fresh, successful read: never from an empty cache or a stale link (AC-02). */
    fun mayClaimAllClear(h: Health, everSynced: Boolean): Boolean = h.link == Link.LIVE && everSynced
}
