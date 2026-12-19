package com.kontrolcore.mobile.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.MessageDigest
import java.util.UUID

/**
 * The phone's commands, one record each (FD section 24 and 18). A record holds only what the phone knows for certain: what it asked for, the idempotency key
 * ([id]), and whether the request reached the topic. What happened to it is never stored: it is worked out again from the topic by [CommandLedger.resolve], so
 * a restart, a dropped response or two phones cannot disagree, and a command is never sent a second time to find out.
 */
enum class Delivery { PENDING, SENT, NOT_SENT, UNCERTAIN }

/** The state model of the FD: Submitting, Accepted / Rejected / Unknown, Completed / Failed / Expired. */
enum class CommandState { SUBMITTING, ACCEPTED, REJECTED, UNKNOWN, COMPLETED, FAILED, EXPIRED }

data class CommandRecord(
    /** The idempotency key and the stable command ID: made once, when the person confirms. */
    val id: String,
    val workspaceId: String,
    /** run, stop, ack, snooze, status, pause, start, ... (the phone-command words). */
    val type: String,
    /** The scenario or suite named, empty for status. */
    val target: String,
    /** "scenario", "suite" or "" when not known. */
    val kind: String,
    val hours: Int,
    /** "app" (sent with a one-time code from this app) or "ticket" (a notification button). */
    val source: String,
    /** When the person confirmed, unix seconds by this phone's clock: used only to order this phone's own commands. */
    val submittedAt: Long,
    val delivery: Delivery,
    /** The id ntfy gave the message: what a RESULT line names. */
    val ntfyId: String = "",
    /** ntfy's own time for the message (the computer compares this, not the phone's clock). */
    val publishedAt: Long = 0L,
    /** SHA-256 of the exact message, so an uncertain send can be found on the topic later without keeping its one-time code. */
    val messageHash: String = "",
    val error: String = "",
    /** The incident or run this was started from, if any (for the history). */
    val about: String = "",
) {
    fun toJson(): String = JsonObject().apply {
        addProperty("id", id); addProperty("ws", workspaceId); addProperty("type", type); addProperty("target", target); addProperty("kind", kind)
        addProperty("hours", hours); addProperty("source", source); addProperty("submittedAt", submittedAt); addProperty("delivery", delivery.name)
        addProperty("ntfyId", ntfyId); addProperty("publishedAt", publishedAt); addProperty("hash", messageHash); addProperty("error", error); addProperty("about", about)
    }.toString()

    companion object {
        fun create(workspaceId: String, type: String, target: String, kind: String = "", hours: Int = 1, source: String = "app", nowSeconds: Long, about: String = "") =
            CommandRecord(UUID.randomUUID().toString(), workspaceId, type.lowercase(), target.trim(), kind, hours, source, nowSeconds, Delivery.PENDING, about = about)

        /** A record read back from a file. Missing fields mean the old default; a damaged line is null. */
        fun fromJson(text: String?): CommandRecord? {
            val o = try { JsonParser.parseString((text ?: "").trim()).asJsonObject } catch (e: Exception) { return null }
            fun s(k: String) = o.get(k)?.takeIf { it.isJsonPrimitive }?.asString ?: ""
            fun n(k: String) = o.get(k)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() } ?: 0L
            val id = s("id"); val type = s("type")
            if (id.isEmpty() || type.isEmpty()) return null
            return CommandRecord(id, s("ws"), type, s("target"), s("kind"), n("hours").toInt().coerceIn(1, 24), s("source").ifEmpty { "app" }, n("submittedAt"),
                runCatching { Delivery.valueOf(s("delivery")) }.getOrDefault(Delivery.UNCERTAIN), s("ntfyId"), n("publishedAt"), s("hash"), s("error"), s("about"))
        }
    }
}

/** A record with what is now known about it. */
data class CommandView(
    val record: CommandRecord,
    val state: CommandState,
    /** In plain words: why it was refused, what the computer said, or what is being waited for. */
    val note: String,
    /** When the computer answered (its message time), 0 while it has not. */
    val answeredAt: Long,
    /** For a run: "passed" or "failed" once the RESULT arrived, else empty. */
    val verdict: String,
    /** The id ntfy knows the message by (a found uncertain send gets it here), which links a run to its RESULT. */
    val ntfyId: String,
) {
    val settled: Boolean get() = state == CommandState.COMPLETED || state == CommandState.REJECTED || state == CommandState.FAILED || state == CommandState.EXPIRED
    val pending: Boolean get() = !settled
    /** A reference a person can read out, quote or paste: not the full key. */
    val reference: String get() = "C-" + record.id.take(6).uppercase()
}

object CommandLedger {
    /** Seconds with no answer after which the phone says it is checking rather than waiting (NFR-04: 10 s). */
    const val UNCERTAIN_AFTER = 10L
    /** The computer looks about once a minute and refuses a command older than five minutes: a reply is due within this time, or it never read it. */
    const val REPLY_DUE = 330L
    /** A RUN with no result for an hour is forgotten by the computer (its own limit). */
    const val RUN_FORGOTTEN = 3600L

    fun hash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun matches(r: CommandRecord, reply: Reply): Boolean {
        fun sameName(): Boolean {
            if (reply.name.isEmpty() || r.target.isEmpty()) return true
            val t = r.target.substringAfterLast('/').trim().lowercase()
            return reply.name.trim().lowercase() == t || reply.name.trim().lowercase() == r.target.trim().lowercase()
        }
        return when (reply.kind) {
            ReplyKind.RESULT_PASSED, ReplyKind.RESULT_FAILED, ReplyKind.RESULT_ERROR -> r.type == "run" && r.ntfyId.isNotEmpty() && reply.requestId == r.ntfyId
            ReplyKind.NOT_ACCEPTED -> true
            ReplyKind.TOO_OLD, ReplyKind.NOT_ALLOWED -> reply.command.isEmpty() || reply.command == r.type
            ReplyKind.WHICH_ONE -> sameName()
            ReplyKind.ACKNOWLEDGED -> r.type == "ack" && sameName()
            ReplyKind.SNOOZED -> r.type == "snooze" && sameName()
            ReplyKind.NOTHING_OPEN -> (r.type == "ack" || r.type == "snooze") && sameName()
            ReplyKind.STOPPED -> r.type == "stop" && sameName()
            ReplyKind.PAUSED -> r.type == "pause" && sameName()
            ReplyKind.STARTED, ReplyKind.COULD_NOT_START -> r.type == "start" && sameName()
            ReplyKind.STATUS -> r.type == "status"
            ReplyKind.RUN_DATA -> r.type == "reset" || r.type == "row"
            ReplyKind.OTHER -> false
        }
    }

    /**
     * What has happened to each command, from the messages on the topic. Replies are given to the oldest command they can belong to, each reply once, so two
     * commands in a row are not mixed up. [now] is the phone's clock and is used only for the waiting rules (10 seconds, five minutes, an hour), never to order events.
     */
    fun resolve(records: List<CommandRecord>, messages: List<NtfyMessage>, now: Long): List<CommandView> {
        val replies = messages.sortedBy { it.time }.mapNotNull { Replies.parse(it) }
        val used = HashSet<String>()
        val byHash = messages.filter { it.isMessage }.associateBy { hash(it.message) }
        val out = ArrayList<CommandView>()
        for (r0 in records.sortedBy { it.submittedAt }) {
            var r = r0
            // An uncertain send (the answer was lost) is found on the topic by the hash of what was sent: never by sending again.
            if (r.delivery == Delivery.UNCERTAIN || (r.delivery == Delivery.PENDING && r.messageHash.isNotEmpty())) {
                val found = if (r.messageHash.isNotEmpty()) byHash[r.messageHash] else null
                if (found != null) r = r.copy(delivery = Delivery.SENT, ntfyId = found.id, publishedAt = found.time)
            }
            val view = when (r.delivery) {
                Delivery.NOT_SENT -> CommandView(r, CommandState.FAILED, "Not sent: ${r.error.ifEmpty { "it never left this phone" }}. Nothing was started.", 0, "", "")
                Delivery.PENDING -> if (now - r.submittedAt > 90) CommandView(r, CommandState.UNKNOWN, "The app was interrupted while sending. Checking whether it arrived; it will not be sent again.", 0, "", "")
                else CommandView(r, CommandState.SUBMITTING, "Sending…", 0, "", "")
                Delivery.UNCERTAIN, Delivery.SENT -> answer(r, replies, used, now)
            }
            out.add(view)
        }
        return out.sortedByDescending { it.record.submittedAt }
    }

    private fun answer(r: CommandRecord, replies: List<Reply>, used: MutableSet<String>, now: Long): CommandView {
        val from = if (r.publishedAt > 0) r.publishedAt else r.submittedAt
        val hit = replies.firstOrNull { it.messageId !in used && it.time >= from - 1 && matches(r, it) }
        val ntfyId = r.ntfyId
        if (hit != null) {
            used.add(hit.messageId)
            val said = hit.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: ""
            return when (hit.kind) {
                ReplyKind.RESULT_PASSED -> CommandView(r, CommandState.COMPLETED, said.ifEmpty { "Passed." }, hit.time, "passed", ntfyId)
                ReplyKind.RESULT_FAILED -> CommandView(r, CommandState.COMPLETED, said.ifEmpty { "Failed." }, hit.time, "failed", ntfyId)
                ReplyKind.RESULT_ERROR -> if (said.contains("stopped before it finished"))
                    CommandView(r, CommandState.COMPLETED, said, hit.time, "cancelled", ntfyId)
                else CommandView(r, CommandState.FAILED, said.ifEmpty { "Your computer could not run it." }, hit.time, "", ntfyId)
                ReplyKind.NOT_ACCEPTED, ReplyKind.TOO_OLD, ReplyKind.NOT_ALLOWED, ReplyKind.WHICH_ONE -> CommandView(r, CommandState.REJECTED, said, hit.time, "", ntfyId)
                ReplyKind.COULD_NOT_START -> CommandView(r, CommandState.FAILED, said, hit.time, "", ntfyId)
                ReplyKind.NOTHING_OPEN -> CommandView(r, CommandState.REJECTED, said, hit.time, "", ntfyId)
                else -> CommandView(r, CommandState.COMPLETED, said, hit.time, "", ntfyId)
            }
        }
        val age = now - r.submittedAt
        if (r.type == "run" || r.type == "start") {
            // A run that has started says nothing until it ends, so no reply is not a refusal; the computer forgets it after an hour.
            return when {
                age <= UNCERTAIN_AFTER -> CommandView(r, CommandState.SUBMITTING, "Requesting the run…", 0, "", ntfyId)
                age > RUN_FORGOTTEN -> CommandView(r, CommandState.EXPIRED, "No result came back within an hour, so your computer has stopped waiting for it.", 0, "", ntfyId)
                else -> CommandView(r, CommandState.UNKNOWN, "Your computer has not confirmed this yet. It reads requests about once a minute and reports when the run ends.", 0, "", ntfyId)
            }
        }
        return when {
            age <= UNCERTAIN_AFTER -> CommandView(r, CommandState.SUBMITTING, "Sending…", 0, "", ntfyId)
            age > REPLY_DUE -> CommandView(r, CommandState.EXPIRED, "Your computer did not answer. It may be asleep or the browser closed. A command older than five minutes is not acted on.", 0, "", ntfyId)
            else -> CommandView(r, CommandState.UNKNOWN, "Checking the outcome. Your computer reads commands about once a minute.", 0, "", ntfyId)
        }
    }

    /** Whether an action of this type and target already waits for an answer (so a second tap, or a recreated screen, is not a second command). */
    fun inFlight(views: List<CommandView>, type: String, target: String): CommandView? =
        views.firstOrNull { it.pending && it.record.type == type.lowercase() && it.record.target.equals(target.trim(), ignoreCase = true) && it.state != CommandState.EXPIRED }
}
