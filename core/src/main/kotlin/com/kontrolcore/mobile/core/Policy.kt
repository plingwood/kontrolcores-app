package com.kontrolcore.mobile.core

/**
 * What this connection can and cannot do (FD sections 20, 22, 23: capability gating, roles, "advertise unsupported actions explicitly"). The phone's connection is
 * the person's own ntfy topic and one-time codes; it has no accounts, roles or runner list, so those are reported as not supported rather than made up. A future
 * Hub or Server connection returns a fuller [Capabilities] and the screens already read only these flags.
 */
data class Capabilities(
    val transport: String,
    val run: Boolean,
    val stop: Boolean,
    val cancelQueued: Boolean,
    val acknowledge: Boolean,
    val mute: Boolean,
    val resolve: Boolean,
    val assign: Boolean,
    val pause: Boolean,
    val screenshots: Boolean,
    val logs: Boolean,
    val progress: Boolean,
    val runners: Boolean,
    val queue: Boolean,
    val catalogue: Boolean,
    val inputs: Boolean,
    val remoteRevoke: Boolean,
    /** Commands the computer has said are turned off (learned from its "Not allowed" replies). */
    val disabled: Set<String> = emptySet(),
) {
    fun allows(command: String): Boolean = command.lowercase() !in disabled

    companion object {
        /** The existing phone remote control: the alert topic plus commands ending in a one-time code. */
        fun ntfy(disabled: Set<String> = emptySet()) = Capabilities(
            transport = "ntfy topic with one-time codes", run = "run" !in disabled, stop = "stop" !in disabled, cancelQueued = false,
            acknowledge = "ack" !in disabled, mute = "snooze" !in disabled, resolve = false, assign = false, pause = "pause" !in disabled,
            screenshots = false, logs = false, progress = false, runners = false, queue = false, catalogue = false, inputs = false, remoteRevoke = false, disabled = disabled,
        )

        /** Learns which commands the computer refuses from its replies, so a button it would refuse is never offered again. */
        fun learn(views: List<CommandView>, replies: List<Reply>): Set<String> =
            replies.filter { it.kind == ReplyKind.NOT_ALLOWED && it.command.isNotEmpty() }.map { it.command }.toSet()
    }
}

/** The FD's three roles. On this connection the person holding the one-time-code secret can do whatever the computer allows, so the phone itself is an Operator. */
enum class Role { OBSERVER, OPERATOR, ADMINISTRATOR;
    val label: String get() = name.lowercase().replaceFirstChar { it.uppercase() }
}

enum class Action { VIEW, ACKNOWLEDGE, MUTE, RUN, STOP, VIEW_COMMANDS, REVOKE_SELF }

/**
 * The access matrix of FD section 20, applied on the phone for what the interface shows and enables. It is ergonomics only: the computer checks every command
 * again (the one-time code, its own allowed list), and no screen relies on this alone.
 */
object Access {
    /** [readOnly] is the person's own "read-only" setting on this phone, which makes it an Observer. */
    fun role(readOnly: Boolean): Role = if (readOnly) Role.OBSERVER else Role.OPERATOR

    fun may(role: Role, action: Action, caps: Capabilities): Boolean = when (action) {
        Action.VIEW, Action.REVOKE_SELF -> true
        Action.VIEW_COMMANDS -> role != Role.OBSERVER
        Action.ACKNOWLEDGE -> role != Role.OBSERVER && caps.acknowledge
        Action.MUTE -> role != Role.OBSERVER && caps.mute
        Action.RUN -> role != Role.OBSERVER && caps.run
        Action.STOP -> role != Role.OBSERVER && caps.stop
    }

    /** Why an action is unavailable, in words, or null if it is available: a denial never hints at whether something else exists. */
    fun reason(role: Role, action: Action, caps: Capabilities): String? = if (may(role, action, caps)) null else when {
        role == Role.OBSERVER -> "This phone is read-only. Turn that off in More, Security."
        else -> "Your computer has turned this command off (KontrolCore, Alerts, Channels, Phone commands)."
    }
}
