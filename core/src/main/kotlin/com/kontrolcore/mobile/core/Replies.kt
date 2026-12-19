package com.kontrolcore.mobile.core

/**
 * What the extension answers on the topic after a command ("KontrolCore: Acknowledged" and the like, and the "RESULT <id> passed" a RUN ends with). These are the
 * only authoritative acknowledgements the phone ever gets, so everything that says "done" in the app is built from them, never from the fact that a message was sent.
 */
enum class ReplyKind { STATUS, ACKNOWLEDGED, SNOOZED, NOTHING_OPEN, STOPPED, PAUSED, STARTED, COULD_NOT_START, NOT_ACCEPTED, TOO_OLD, NOT_ALLOWED, WHICH_ONE, RUN_DATA, RESULT_PASSED, RESULT_FAILED, RESULT_ERROR, OTHER }

data class Reply(
    val kind: ReplyKind,
    /** The scenario or suite the reply names (from its quotes); empty when it names none. */
    val name: String,
    /** For a snooze: how long. */
    val hours: Int,
    /** For "Too old" and "Not allowed": which command word it was about (lower case), else empty. */
    val command: String,
    /** For a RESULT: the id ntfy gave the RUN message. */
    val requestId: String,
    /** The one line a RESULT carries, or the reply's text. */
    val text: String,
    val time: Long,
    val messageId: String,
) {
    /** A reply that says the command was not carried out. */
    val refused: Boolean get() = kind == ReplyKind.NOT_ACCEPTED || kind == ReplyKind.TOO_OLD || kind == ReplyKind.NOT_ALLOWED || kind == ReplyKind.WHICH_ONE || kind == ReplyKind.COULD_NOT_START || kind == ReplyKind.RESULT_ERROR
}

object Replies {
    private val QUOTED = Regex("""^"(.+?)"|\s"(.+?)"""")
    private val RESULT = Regex("""^RESULT\s+(\S+)\s+(passed|failed|error)\s*\n?([\s\S]*)$""", RegexOption.IGNORE_CASE)
    private val HOURS = Regex("""for (\d+) hour""")
    private val WORD = Regex("""\b(start|run|pause|stop|reset|row|ack|snooze|status)\b""", RegexOption.IGNORE_CASE)

    /** The meaning of an answer from the computer, or null when the message is not one. */
    fun parse(m: NtfyMessage): Reply? {
        val title = m.title.trim()
        if (!m.isMessage || !title.startsWith("KontrolCore:")) return null
        val what = title.removePrefix("KontrolCore:").trim()
        if (Alerts.alertShaped(what)) return null // an alert about a scenario, not an answer to a command
        val body = m.message.trim()
        fun reply(kind: ReplyKind, name: String = "", hours: Int = 1, command: String = "", requestId: String = "", text: String = body) =
            Reply(kind, name, hours, command, requestId, text, m.time, m.id)
        val name = QUOTED.find(body)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } } ?: ""
        val result = RESULT.find(body)
        if (result != null && (what == "Passed" || what == "Failed" || what == "Not run")) {
            val verdict = result.groupValues[2].lowercase()
            val line = result.groupValues[3].trim()
            val n = QUOTED.find(line)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } } ?: ""
            return reply(when (verdict) { "passed" -> ReplyKind.RESULT_PASSED; "failed" -> ReplyKind.RESULT_FAILED; else -> ReplyKind.RESULT_ERROR }, n, requestId = result.groupValues[1], text = line)
        }
        return when (what) {
            "Status" -> reply(ReplyKind.STATUS)
            "Acknowledged" -> reply(ReplyKind.ACKNOWLEDGED, name)
            "Snoozed" -> reply(ReplyKind.SNOOZED, name, hours = HOURS.find(body)?.groupValues?.get(1)?.toIntOrNull() ?: 1)
            "Nothing open" -> reply(ReplyKind.NOTHING_OPEN, name)
            "Stopped" -> reply(ReplyKind.STOPPED, name)
            "Paused" -> reply(ReplyKind.PAUSED, name)
            "Started" -> reply(ReplyKind.STARTED, name)
            "Could not start" -> reply(ReplyKind.COULD_NOT_START, name)
            "Not accepted" -> reply(ReplyKind.NOT_ACCEPTED)
            "Too old" -> reply(ReplyKind.TOO_OLD, command = WORD.find(body)?.value?.lowercase() ?: "")
            "Not allowed" -> reply(ReplyKind.NOT_ALLOWED, command = WORD.find(body)?.value?.lowercase() ?: "")
            "Which one?" -> reply(ReplyKind.WHICH_ONE, name)
            "Data reset", "Run data", "No run data", "Could not reset" -> reply(ReplyKind.RUN_DATA, name)
            else -> reply(ReplyKind.OTHER, name)
        }
    }
}
