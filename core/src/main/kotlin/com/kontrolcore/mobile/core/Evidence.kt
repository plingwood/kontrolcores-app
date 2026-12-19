package com.kontrolcore.mobile.core

/**
 * Failure evidence (FD ERR-01 to ERR-04). The alert carries the failed step, its message and the page address, already redacted by the extension; it carries no
 * screenshot, trace or run log. So evidence is shown with an honest state for each piece, and a missing piece is never drawn as a placeholder (FD: "Do not show dummy
 * screenshot blocks as real evidence").
 */
enum class EvidenceState { LOADING, AVAILABLE, REDACTED, EXPIRED, MISSING, DENIED, OFFLINE, FETCH_ERROR }

enum class EvidenceType { SCREENSHOT, ERROR_LOG, TRACE }

data class Evidence(val type: EvidenceType, val state: EvidenceState, val title: String, val detail: String, val text: String = "")

object EvidenceCopy {
    /** The distinct wording for each state, as the FD asks: not a generic "unavailable". */
    fun say(type: EvidenceType, state: EvidenceState): String {
        val what = when (type) { EvidenceType.SCREENSHOT -> "screenshot"; EvidenceType.ERROR_LOG -> "error text"; EvidenceType.TRACE -> "trace" }
        return when (state) {
            EvidenceState.LOADING -> "Loading the $what…"
            EvidenceState.AVAILABLE -> "Available"
            EvidenceState.REDACTED -> "Shown with typed values and secrets removed"
            EvidenceState.EXPIRED -> "This $what has passed its retention time and was removed"
            EvidenceState.MISSING -> "Not captured: this connection does not send a $what"
            EvidenceState.DENIED -> "You do not have access to this $what"
            EvidenceState.OFFLINE -> "This phone is offline, so the $what cannot be fetched"
            EvidenceState.FETCH_ERROR -> "The $what could not be fetched. Try again"
        }
    }
}

enum class FailureKind { ASSERTION, TIMEOUT, ELEMENT_NOT_FOUND, NETWORK, NEEDS_LOOK, QUIET, SCHEDULE, DATA, UNKNOWN;
    val label: String get() = when (this) {
        ASSERTION -> "Assertion failed"; TIMEOUT -> "Timed out"; ELEMENT_NOT_FOUND -> "Element not found"; NETWORK -> "Request or page error"
        NEEDS_LOOK -> "Needs a look"; QUIET -> "Gone quiet"; SCHEDULE -> "Missed its schedule"; DATA -> "Ran out of run data"; UNKNOWN -> "Failed"
    }
}

/** What the failure text says, in the FD's terms: the kind of failure, and expected against actual where the text gives both. */
data class FailureSummary(val kind: FailureKind, val step: String, val message: String, val expected: String, val actual: String)

object Failure {
    private val EXPECTED_ACTUAL = Regex("""(?is)expected\s*:?\s*(.+?)\s*[,;.]?\s*(?:but\s+)?(?:got|found|was|actual(?:ly)?|saw)\s*:?\s*(.+)""")
    private val LABELLED = Regex("""(?is)expected\s*:\s*(.+?)\s*\n\s*actual\s*:\s*(.+)""")

    fun summarise(i: Incident): FailureSummary {
        val text = (i.stepDetail.ifEmpty { i.step }).trim()
        val lower = (i.step + " " + i.stepDetail).lowercase()
        val kind = when {
            i.kind == AlertKind.QUIET -> FailureKind.QUIET
            i.kind == AlertKind.NEEDS_LOOK -> FailureKind.NEEDS_LOOK
            i.title.contains("missed its scheduled") -> FailureKind.SCHEDULE
            i.title.contains("run data") -> FailureKind.DATA
            "timed out" in lower || "timeout" in lower || "did not appear" in lower -> FailureKind.TIMEOUT
            "could not find" in lower || "not found" in lower || "no element" in lower -> FailureKind.ELEMENT_NOT_FOUND
            "http " in lower || "status " in lower || "network" in lower || "request failed" in lower || "broken link" in lower -> FailureKind.NETWORK
            "expected" in lower || "assert" in lower || "should" in lower || "did not match" in lower -> FailureKind.ASSERTION
            else -> FailureKind.UNKNOWN
        }
        val m = LABELLED.find(i.stepDetail) ?: EXPECTED_ACTUAL.find(i.stepDetail)
        return FailureSummary(kind, i.step, text, m?.groupValues?.get(1)?.trim()?.take(240) ?: "", m?.groupValues?.get(2)?.trim()?.take(240) ?: "")
    }

    /** What evidence this incident has, by type, with the state of each. [online] is whether the phone can fetch things at all. */
    fun evidence(i: Incident, caps: Capabilities, online: Boolean): List<Evidence> {
        val list = ArrayList<Evidence>()
        list.add(Evidence(EvidenceType.SCREENSHOT, if (caps.screenshots) (if (online) EvidenceState.LOADING else EvidenceState.OFFLINE) else EvidenceState.MISSING,
            "Screenshot", EvidenceCopy.say(EvidenceType.SCREENSHOT, if (caps.screenshots) EvidenceState.LOADING else EvidenceState.MISSING)))
        val text = listOf(i.step, i.stepDetail, i.url).filter { it.isNotEmpty() }.joinToString("\n")
        list.add(if (text.isEmpty()) Evidence(EvidenceType.ERROR_LOG, EvidenceState.MISSING, "Error text", "The alert named no failed step.")
        else Evidence(EvidenceType.ERROR_LOG, EvidenceState.REDACTED, "Error text", EvidenceCopy.say(EvidenceType.ERROR_LOG, EvidenceState.REDACTED), text))
        return list
    }

    /** Lines of [text] that contain [query] (case-insensitive), for searching the log; all lines when the query is empty. */
    fun search(text: String, query: String): List<String> {
        val q = query.trim().lowercase()
        return text.lines().filter { q.isEmpty() || it.lowercase().contains(q) }
    }
}
