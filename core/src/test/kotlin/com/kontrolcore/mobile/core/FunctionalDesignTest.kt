package com.kontrolcore.mobile.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rules of the Functional Design that need no phone: counts, grouping, command states, idempotency, freshness, notifications. Names follow the FD's acceptance ids. */
class FunctionalDesignTest {
    private var seq = 0
    private fun msg(title: String, body: String, time: Long, id: String = "m${++seq}", tags: List<String> = emptyList()) =
        NtfyMessage(id, time, "message", title, body, tags, 3, emptyList(), "")
    private fun failing(name: String, time: Long, step: String = "Verify focus order", detail: String = "Expected keyboard focus on Submit; actual focus outside dialog.", id: String = "m${++seq}") =
        msg("\"$name\" started failing", "\"$name\" failed on:\nhttps://shop.example/checkout\n\nStep: $step\n$detail", time, id, listOf("x"))
    private fun streak(name: String, n: Int, time: Long) = msg("\"$name\" has failed $n times in a row", "Latest run failed on:\nhttps://shop.example\n\nStep: Verify focus order\nExpected focus on Submit but got outside dialog", time)
    private fun recovered(name: String, time: Long) = msg("\"$name\" recovered", "It is passing again after 3 failed runs.", time)
    private fun ack(name: String, time: Long) = msg("KontrolCore: Acknowledged", "\"$name\" acknowledged. It will not repeat its alerts.", time)
    private fun snoozed(name: String, hours: Int, time: Long) = msg("KontrolCore: Snoozed", "\"$name\" snoozed for $hours hour${if (hours == 1) "" else "s"}.", time)
    private val now = 10_000L

    // What the extension really sends: every alert title starts "KontrolCore: " ("[CRITICAL] " too when urgent). It must still be an alert, never taken for a reply
    // (field test 2026-12-19: the run list showed the failure but "View alert" found no incident).
    @Test fun alertsWithTheExtensionsPrefixAreIncidentsAndRunsTogether() {
        val real = msg("KontrolCore: \"Click Element\" started failing", "Open KontrolCore for details.", 1000, tags = listOf("x"))
        val urgent = msg("[CRITICAL] KontrolCore: \"Click Element\" has failed 3 times in a row", "Latest run failed on:\nhttps://shop.example\n\nStep: Click element", 1100, tags = listOf("x"))
        assertNull(Replies.parse(real)); assertNull(Replies.parse(urgent))
        val incidents = IncidentBook.build(listOf(real, urgent), now)
        assertEquals(1, incidents.size)
        val runs = RunBook.build(listOf(real, urgent), emptyList(), now)
        assertTrue(runs.isNotEmpty())
        assertTrue(runs.all { r -> incidents.any { it.id == r.incidentId } })
        assertEquals(ReplyKind.ACKNOWLEDGED, Replies.parse(ack("Click Element", 1200))!!.kind)
    }

    // The computer answers "no open problem" to an Acknowledge: the alert is not open there, so it closes here too, and a newer failure opens it again.
    @Test fun nothingOpenReplyClosesTheAlertAndANewFailureReopensIt() {
        val nothing = msg("KontrolCore: Nothing open", "\"Hard Selectors\" has no open problem.", 2000)
        val closed = IncidentBook.build(listOf(failing("Hard Selectors", 1000), nothing), now)
        assertEquals(IncidentState.RESOLVED, closed.single().state)
        val again = IncidentBook.build(listOf(failing("Hard Selectors", 1000), nothing, failing("Hard Selectors", 3000)), now)
        assertEquals(IncidentState.OPEN, again.single().state)
    }

    // AC-01: one incident with ten failing runs is one incident, and Home and Alerts agree.
    @Test fun oneIncidentWithTenFailingRunsIsOneIncident() {
        val messages = listOf(failing("Accessibility Issues", 1000)) + (2..10).map { streak("Accessibility Issues", it, 1000L + it * 60) }
        val incidents = IncidentBook.build(messages, now)
        assertEquals(1, incidents.size)
        val c = IncidentBook.counts(incidents)
        assertEquals(1, c.open); assertEquals(10, c.failingRuns); assertEquals(Severity.CRITICAL, c.worst)
        val openTab = IncidentBook.filter(incidents, IncidentBook.Filter(IncidentState.OPEN), now)
        assertEquals(c.open, openTab.size)
        assertEquals("Accessibility Issues", incidents[0].name)
        assertTrue(incidents[0].summary.startsWith("10 failing runs"))
    }

    // AC-03: a duplicate event id leaves the count unchanged; a new correlated event adds one, on the same incident.
    @Test fun duplicateEventsDoNotCount() {
        val a = failing("Login", 1000, id = "same")
        val once = IncidentBook.build(listOf(a), now)
        val twice = IncidentBook.build(listOf(a, a.copy(time = 1005)), now)
        assertEquals(once[0].occurrences, twice[0].occurrences)
        val more = IncidentBook.build(listOf(a, streak("Login", 2, 1100)), now)
        assertEquals(1, more.size); assertEquals(2, more[0].occurrences)
    }

    // ALT-06/07 and the state model: acknowledged is still open, mute is not closure, only the computer's reply changes state.
    @Test fun acknowledgeComesFromTheComputerNotFromTheCommand() {
        val f = failing("Checkout", 1000)
        val sentOnly = msg("", "ACK Checkout #123456", 1010)
        assertEquals(IncidentState.OPEN, IncidentBook.build(listOf(f, sentOnly), now)[0].state)
        val confirmed = IncidentBook.build(listOf(f, sentOnly, ack("Checkout", 1070)), now)[0]
        assertEquals(IncidentState.ACKNOWLEDGED, confirmed.state)
        assertTrue(confirmed.open)
        assertEquals("A paired phone", confirmed.acknowledgedBy)
        assertEquals(0, IncidentBook.counts(listOf(confirmed)).open)
        assertEquals(1, IncidentBook.counts(listOf(confirmed)).acknowledged)
    }

    @Test fun muteIsNotClosureAndEnds() {
        val base = listOf(failing("Checkout", 1000), snoozed("Checkout", 2, 1100))
        val during = IncidentBook.build(base, 2000)[0]
        assertEquals(IncidentState.OPEN, during.state); assertTrue(during.muted(2000)); assertEquals(1100 + 7200L, during.mutedUntil)
        val after = IncidentBook.build(base, 9000)[0]
        assertFalse(after.muted(9000))
        assertEquals(1, IncidentBook.counts(listOf(during)).open)
    }

    // ALT-02 / AC-04: recovery resolves, a later failure reopens the same incident, resolved ones age out after a week.
    @Test fun recoveryResolvesAndALaterFailureReopens() {
        val a = failing("Checkout", 1000); val r = recovered("Checkout", 2000)
        assertEquals(IncidentState.RESOLVED, IncidentBook.build(listOf(a, r), now)[0].state)
        val b = failing("Checkout", 3000)
        val reopened = IncidentBook.build(listOf(a, r, b), now)
        assertEquals(1, reopened.size); assertEquals(IncidentState.OPEN, reopened[0].state); assertEquals(1, reopened[0].reopened)
        assertEquals(IncidentBook.idFor("Checkout"), reopened[0].id)
        assertTrue(reopened[0].activity.any { it.type == EventType.REOPENED })
        val old = IncidentBook.build(listOf(a, r), 2000L + IncidentBook.RETENTION_SECONDS + 1)
        assertTrue(old.isEmpty())
    }

    @Test fun openCriticalAndHighComeFirstThenNewest() {
        val m = listOf(failing("Zeta", 1000), failing("Alpha", 1500),
            msg("\"Quiet one\" has gone quiet", "It is running but has recorded no run for 3 hours.", 1700),
            streak("Gamma", 6, 1200))
        val order = IncidentBook.build(m, now).map { it.name }
        assertEquals(listOf("Gamma", "Alpha", "Zeta", "Quiet one"), order)
    }

    @Test fun searchFindsByNameMessageAndIncidentId() {
        val incidents = IncidentBook.build(listOf(failing("Accessibility Issues", 1000), failing("Login smoke", 1100, step = "Click Sign in", detail = "Could not find the element")), now)
        fun q(s: String) = IncidentBook.filter(incidents, IncidentBook.Filter(query = s), now).map { it.name }
        assertEquals(listOf("Accessibility Issues"), q("access"))
        assertEquals(listOf("Login smoke"), q("sign in"))
        assertEquals(listOf("Login smoke"), q(incidents.first { it.name == "Login smoke" }.id.lowercase()))
        assertTrue(q("nothing like this").isEmpty())
        // a filter that matches nothing is not "no incidents"
        assertEquals(2, IncidentBook.filter(incidents, IncidentBook.Filter(), now).size)
    }

    // AC-05 / RUN-01/05: a run started here waits for the computer; the RESULT carries the id ntfy gave the command.
    private fun record(type: String, target: String, ntfyId: String, at: Long, kind: String = "suite") =
        CommandRecord("id-$type-$ntfyId-$at-xxxxxxxx", "w", type, target, kind, 1, "app", at, Delivery.SENT, ntfyId, at, "h")

    @Test fun aRunWaitsThenEndsWithItsResult() {
        val r = record("run", "Checkout regression", "ntfy1", 1000)
        val waiting = CommandLedger.resolve(listOf(r), emptyList(), 1005)
        assertEquals(CommandState.SUBMITTING, waiting[0].state)
        val unsure = CommandLedger.resolve(listOf(r), emptyList(), 1020)
        assertEquals(CommandState.UNKNOWN, unsure[0].state)
        val runs = RunBook.build(emptyList(), unsure, 1020)
        assertEquals(1, runs.size); assertEquals(RunState.UNKNOWN, runs[0].state); assertTrue(runs[0].active)
        val result = msg("KontrolCore: Passed", "RESULT ntfy1 passed\n\"Checkout regression\": 20 of 20 steps passed in 41.0 s.", 1090)
        val done = CommandLedger.resolve(listOf(r), listOf(result), 1100)
        assertEquals(CommandState.COMPLETED, done[0].state); assertEquals("passed", done[0].verdict)
        val after = RunBook.build(listOf(result), done, 1100)
        assertEquals(RunState.PASSED, after[0].state); assertTrue(after[0].terminal)
        assertEquals(1090, after[0].endedAt)
    }

    @Test fun aResultForAnotherRequestIsNotMine() {
        val mine = record("run", "A", "mine", 1000)
        val other = msg("KontrolCore: Failed", "RESULT someone-else failed\n\"A\": failed.", 1050)
        assertEquals(CommandState.UNKNOWN, CommandLedger.resolve(listOf(mine), listOf(other), 1060)[0].state)
    }

    // AC-11: a refused request is a command failure, not a failed run, and creates no run.
    @Test fun refusedRequestsCreateNoRun() {
        val r = record("run", "Payments", "n2", 1000)
        val refused = msg("KontrolCore: Not allowed", "RUN is turned off in Alerts > Channels.", 1030)
        val v = CommandLedger.resolve(listOf(r), listOf(refused), 1040)
        assertEquals(CommandState.REJECTED, v[0].state)
        assertTrue(RunBook.build(listOf(refused), v, 1040).isEmpty())
        assertEquals(setOf("run"), Capabilities.learn(v, listOf(Replies.parse(refused)!!)))
        assertFalse(Capabilities.ntfy(setOf("run")).run)
    }

    @Test fun tooOldAndErrorResultsReconcileInsteadOfResending() {
        val r = record("run", "Checkout", "n3", 1000, "scenario")
        val old = msg("KontrolCore: Too old", "That RUN command was sent more than 5 minutes ago, so it was not run. Send it again.", 1500)
        assertEquals(CommandState.REJECTED, CommandLedger.resolve(listOf(r), listOf(old), 1600)[0].state)
        val err = msg("KontrolCore: Not run", "RESULT n3 error\n\"Checkout\" was stopped before it finished.", 1200)
        val v = CommandLedger.resolve(listOf(r), listOf(err), 1300)[0]
        assertEquals(CommandState.COMPLETED, v.state); assertEquals("cancelled", v.verdict)
        assertEquals(RunState.CANCELLED, RunBook.build(listOf(err), listOf(v), 1300)[0].state)
    }

    // AC-10 / NFR-07: the same tap, a recreated screen and a retry are one command.
    @Test fun aPendingCommandBlocksADuplicate() {
        val r = record("stop", "Checkout", "n4", 1000, "scenario")
        val v = CommandLedger.resolve(listOf(r), emptyList(), 1004)
        assertNotNull(CommandLedger.inFlight(v, "STOP", "checkout"))
        assertNull(CommandLedger.inFlight(v, "run", "checkout"))
        val settled = CommandLedger.resolve(listOf(r), listOf(msg("KontrolCore: Stopped", "\"Checkout\" was stopped remotely.", 1040)), 1050)
        assertNull(CommandLedger.inFlight(settled, "stop", "Checkout"))
    }

    // AC-11: the answer to a send was lost; the command is found on the topic by its hash, never sent again.
    @Test fun anUncertainSendIsFoundOnTheTopic() {
        val text = "RUN Checkout #482913"
        val r = CommandRecord("idx", "w", "run", "Checkout", "scenario", 1, "app", 1000, Delivery.UNCERTAIN, "", 0, CommandLedger.hash(text))
        val onTopic = msg("", text, 1001, id = "found-id")
        val v = CommandLedger.resolve(listOf(r), listOf(onTopic), 1002)[0]
        assertEquals("found-id", v.ntfyId)
        val result = msg("KontrolCore: Failed", "RESULT found-id failed\n\"Checkout\": the run failed.", 1050)
        assertEquals("failed", CommandLedger.resolve(listOf(r), listOf(onTopic, result), 1060)[0].verdict)
        // not on the topic: still unknown, and nothing says "sent again"
        assertEquals(CommandState.UNKNOWN, CommandLedger.resolve(listOf(r), emptyList(), 1100)[0].state)
    }

    @Test fun commandsThatNeverGetAnAnswerExpire() {
        val r = record("ack", "Checkout", "n5", 1000, "scenario")
        assertEquals(CommandState.EXPIRED, CommandLedger.resolve(listOf(r), emptyList(), 1000 + CommandLedger.REPLY_DUE + 1)[0].state)
        val run = record("run", "Checkout", "n6", 1000, "scenario")
        assertEquals(CommandState.UNKNOWN, CommandLedger.resolve(listOf(run), emptyList(), 1000 + CommandLedger.REPLY_DUE + 1)[0].state)
        assertEquals(CommandState.EXPIRED, CommandLedger.resolve(listOf(run), emptyList(), 1000 + CommandLedger.RUN_FORGOTTEN + 1)[0].state)
        val timedOut = RunBook.build(emptyList(), CommandLedger.resolve(listOf(run), emptyList(), 1000 + CommandLedger.RUN_FORGOTTEN - 5), 1000 + CommandLedger.RUN_FORGOTTEN - 5)
        assertEquals(RunState.UNKNOWN, timedOut[0].state)
    }

    @Test fun twoCommandsGetTheirOwnReplies() {
        val a = record("ack", "One", "n7", 1000, "scenario"); val b = record("ack", "Two", "n8", 1001, "scenario")
        val replies = listOf(ack("Two", 1030), ack("One", 1031))
        val v = CommandLedger.resolve(listOf(a, b), replies, 1100).associateBy { it.record.target }
        assertEquals(1031, v["One"]!!.answeredAt); assertEquals(1030, v["Two"]!!.answeredAt)
    }

    @Test fun recordsSurviveAFileAndAnOldOne() {
        val r = record("run", "A", "x", 5)
        assertEquals(r, CommandRecord.fromJson(r.toJson()))
        assertNull(CommandRecord.fromJson("not json"))
        assertNotNull(CommandRecord.fromJson("""{"id":"i","type":"stop"}"""))
    }

    // RUN-02: a failure alert for a run started here is one run; Home counts passed/failed in the window and leaves cancelled out.
    @Test fun aFailureAlertForMyRunIsTheSameRun() {
        val r = record("run", "Checkout", "n9", 1000, "scenario")
        val result = msg("KontrolCore: Failed", "RESULT n9 failed\n\"Checkout\": \"Verify focus order\" failed (3 of 4 steps passed, 4.0 s).", 1060)
        val alert = failing("Checkout", 1061)
        val views = CommandLedger.resolve(listOf(r), listOf(result, alert), 1100)
        val runs = RunBook.build(listOf(result, alert), views, 1100)
        assertEquals(1, runs.size)
        assertEquals("Verify focus order", runs[0].step)
        assertEquals(RunSource.THIS_PHONE, runs[0].source)
    }

    @Test fun snapshotCountsWindowAndLeavesCancelledOut() {
        val messages = listOf(msg("Suite passed: Nightly", "12 of 12 scenarios passed.", 9000), msg("Suite failed: Nightly", "3 failed.", 9100), msg("Suite stopped: Nightly", "Stopped.", 9200), failing("Old", 100))
        val s = RunBook.snapshot(RunBook.build(messages, emptyList(), 9500), 9500, 1000)
        assertEquals(1, s.passed); assertEquals(1, s.failed); assertEquals(0, s.running); assertNull(s.queued)
        val failedTab = RunBook.filter(RunBook.build(messages, emptyList(), 9500), RunBook.Tab.FAILED)
        assertEquals(2, failedTab.size)
    }

    // SYNC-01/02/05: never a green all-clear from a stale link or an empty cache; each kind of trouble says its own thing.
    @Test fun connectionStatesAreSeparate() {
        fun h(up: Boolean = true, net: Boolean = true, event: Long = 990, err: Int? = null, connecting: Boolean = false) = Freshness.assess(up, net, event, 990, 900, err, connecting, 1000)
        assertEquals(Link.LIVE, h().link); assertTrue(h().canCommand)
        assertEquals(Link.STALE, h(event = 930).link); assertFalse(h(event = 930).canCommand)
        assertEquals(Link.OFFLINE, h(net = false).link)
        assertEquals(Link.AUTH_REQUIRED, h(err = 401).link)
        assertEquals(Link.SERVICE_UNAVAILABLE, h(err = 503).link)
        assertEquals(Link.CONNECTING, h(up = false, event = 0, connecting = true).link)
        assertFalse(Freshness.mayClaimAllClear(h(event = 930), true))
        assertFalse(Freshness.mayClaimAllClear(h(), false))
        assertTrue(Freshness.mayClaimAllClear(h(), true))
        assertEquals(setOf(Link.OFFLINE, Link.AUTH_REQUIRED, Link.SERVICE_UNAVAILABLE).size, 3)
    }

    // CMD-01..04 / AC-09: a catalogue of what is known, blocked with a reason, never a silent fallback.
    @Test fun catalogueIsWhatThePhoneKnowsAndBlocksWithAReason() {
        val messages = listOf(failing("Accessibility Issues", 1000), msg("Suite passed: Nightly", "ok", 1100))
        val prefs = Preferences(favourites = setOf("nightly"), protectedNames = setOf("payments validation"), manual = mapOf("Payments validation" to RunKind.SUITE))
        val list = Catalogue.build(messages, RunBook.build(messages, emptyList(), 2000), emptyList(), prefs)
        assertEquals(listOf("Nightly", "Accessibility Issues", "Payments validation"), list.map { it.name })
        assertEquals(RunKind.SUITE, list[0].kind); assertTrue(list[0].favourite); assertTrue(list[2].protected)
        assertEquals(listOf("Nightly", "Payments validation"), Catalogue.filter(list, Catalogue.Type.SUITES, "").map { it.name })
        assertEquals(listOf("Accessibility Issues"), Catalogue.filter(list, Catalogue.Type.ALL, "access").map { it.name })
        val live = Freshness.assess(true, true, 990, 990, 0, null, false, 1000)
        val caps = Capabilities.ntfy()
        assertEquals(Availability.READY, Catalogue.availability(list[1], emptyList(), live, caps, false))
        assertEquals(Availability.RESTRICTED, Catalogue.availability(list[2], emptyList(), live, caps, false))
        assertTrue(Catalogue.blocker(list[1], emptyList(), live, caps, true)!!.contains("read-only"))
        assertTrue(Catalogue.blocker(list[1], emptyList(), live, Capabilities.ntfy(setOf("run")), false)!!.contains("turned off"))
        val stale = Freshness.assess(true, true, 900, 900, 0, null, false, 1000)
        assertTrue(Catalogue.blocker(list[1], emptyList(), stale, caps, false)!!.contains("cannot be verified"))
        val offline = Freshness.assess(false, false, 0, 0, 0, null, false, 1000)
        assertEquals(Availability.UNAVAILABLE, Catalogue.availability(list[1], emptyList(), offline, caps, false))
    }

    // Roles and gating (section 20): an observer sees but cannot command; the matrix is ergonomics, never the only check.
    @Test fun observersCannotCommand() {
        val caps = Capabilities.ntfy()
        assertEquals(Role.OBSERVER, Access.role(true))
        for (a in listOf(Action.ACKNOWLEDGE, Action.MUTE, Action.RUN, Action.STOP, Action.VIEW_COMMANDS)) assertFalse(Access.may(Role.OBSERVER, a, caps), a.name)
        for (a in listOf(Action.ACKNOWLEDGE, Action.MUTE, Action.RUN, Action.STOP)) assertTrue(Access.may(Role.OPERATOR, a, caps), a.name)
        assertTrue(Access.may(Role.OBSERVER, Action.VIEW, caps)); assertTrue(Access.may(Role.OBSERVER, Action.REVOKE_SELF, caps))
        assertFalse(Access.may(Role.OPERATOR, Action.RUN, Capabilities.ntfy(setOf("run"))))
        assertNotNull(Access.reason(Role.OPERATOR, Action.RUN, Capabilities.ntfy(setOf("run"))))
        assertFalse(caps.resolve); assertFalse(caps.runners); assertFalse(caps.screenshots)
    }

    // ERR-01/02: expected and actual are read where the text gives both; missing evidence says so and is never a placeholder.
    @Test fun failureDetailIsHonestAboutEvidence() {
        val i = IncidentBook.build(listOf(failing("Accessibility Issues", 1000, detail = "Expected focus on Submit, but got focus outside dialog")), now)[0]
        val f = Failure.summarise(i)
        assertEquals(FailureKind.ASSERTION, f.kind); assertEquals("focus on Submit", f.expected); assertEquals("focus outside dialog", f.actual)
        val ev = Failure.evidence(i, Capabilities.ntfy(), true)
        assertEquals(EvidenceState.MISSING, ev.first { it.type == EvidenceType.SCREENSHOT }.state)
        assertEquals(EvidenceState.REDACTED, ev.first { it.type == EvidenceType.ERROR_LOG }.state)
        assertTrue(ev.first { it.type == EvidenceType.ERROR_LOG }.text.contains("Verify focus order"))
        val copies = EvidenceState.entries.map { EvidenceCopy.say(EvidenceType.SCREENSHOT, it) }
        assertEquals(copies.size, copies.toSet().size)
        assertEquals(EvidenceState.OFFLINE, Failure.evidence(i, Capabilities.ntfy().copy(screenshots = true), false).first().state)
        assertEquals(2, Failure.search("one\ntwo three\nTwo", "two").size)
    }

    // NOT-01..05: grouping per incident, flood control, quiet hours, privacy on the lock screen.
    @Test fun notificationsAreGroupedQuietAndPrivate() {
        val a = failing("Accessibility Issues", 9990)
        val incidents = IncidentBook.build(listOf(a), 10_000)
        val n = NotifyPolicy.plan(a, incidents, NotifyPrefs(), 600, false, 10_000)!!
        assertEquals(Category.FAILURES, n.category); assertEquals(incidents[0].id, n.groupKey)
        assertFalse(n.publicTitle.contains("Accessibility")); assertFalse(n.publicText.contains("Verify"))
        // the 6th failure makes it critical, and a repeat updates the same notification
        val more = (2..6).map { streak("Accessibility Issues", it, 9990L + it) }
        val inc2 = IncidentBook.build(listOf(a) + more, 10_000)
        val n2 = NotifyPolicy.plan(more.last(), inc2, NotifyPrefs(), 600, false, 10_000)!!
        assertEquals(Category.CRITICAL, n2.category); assertEquals(n.groupKey, n2.groupKey)
        // a reminder never makes a sound again
        val rem = msg("Still failing: \"Accessibility Issues\"", "It has failed 6 runs and nobody has acknowledged it.", 9995)
        assertTrue(NotifyPolicy.plan(rem, IncidentBook.build(listOf(a, rem), 10_000), NotifyPrefs(), 600, false, 10_000)!!.silent)
        // categories can be switched off; completions are off by default
        assertNull(NotifyPolicy.plan(a, incidents, NotifyPrefs(enabled = Category.entries.associateWith { it != Category.FAILURES }), 600, false, 10_000))
        assertNull(NotifyPolicy.plan(msg("Suite passed: Nightly", "ok", 9990), emptyList(), NotifyPrefs(), 600, false, 10_000))
        assertNotNull(NotifyPolicy.plan(msg("Suite passed: Nightly", "ok", 9990), emptyList(), NotifyPrefs(enabled = Category.entries.associateWith { true }), 600, false, 10_000))
        // quiet hours (22:00 to 07:00) silence it; a critical one can be allowed through
        val quiet = NotifyPrefs(quietStart = 22 * 60, quietEnd = 7 * 60)
        assertTrue(NotifyPolicy.plan(a, incidents, quiet, 23 * 60, false, 10_000)!!.silent)
        assertFalse(NotifyPolicy.plan(a, incidents, quiet, 12 * 60, false, 10_000)!!.silent)
        assertFalse(NotifyPolicy.plan(more.last(), inc2, quiet.copy(criticalBreaksQuiet = true), 23 * 60, false, 10_000)!!.silent)
        // history read after a reconnect is not announced again
        assertNull(NotifyPolicy.plan(a, incidents, NotifyPrefs(), 600, false, 10_000 + 3600))
        // replies are announced only while the phone is waiting for one
        val reply = ack("Accessibility Issues", 9999)
        assertNull(NotifyPolicy.plan(reply, incidents, NotifyPrefs(), 600, false, 10_000))
        assertEquals(Category.COMMANDS, NotifyPolicy.plan(reply, incidents, NotifyPrefs(), 600, true, 10_000)!!.category)
    }

    @Test fun repliesAreReadLikeTheExtensionWritesThem() {
        assertEquals(ReplyKind.SNOOZED, Replies.parse(snoozed("A", 4, 1))!!.kind); assertEquals(4, Replies.parse(snoozed("A", 4, 1))!!.hours)
        assertEquals("A", Replies.parse(ack("A", 1))!!.name)
        val res = Replies.parse(msg("KontrolCore: Failed", "RESULT abc123 failed\n\"A\": \"Step\" failed.", 1))!!
        assertEquals(ReplyKind.RESULT_FAILED, res.kind); assertEquals("abc123", res.requestId); assertEquals("A", res.name)
        assertEquals("run", Replies.parse(msg("KontrolCore: Too old", "That RUN command was sent more than 5 minutes ago, so it was not run.", 1))!!.command)
        assertEquals("stop", Replies.parse(msg("KontrolCore: Not allowed", "STOP is turned off in Alerts > Channels.", 1))!!.command)
        assertNull(Replies.parse(msg("\"A\" started failing", "x", 1)))
    }
}
