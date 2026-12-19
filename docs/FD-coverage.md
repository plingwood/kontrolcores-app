# Functional Design v1.0 (19 Dec 2026): what is built

The app is rebuilt as the operations companion the design describes. The design assumes a backend (REST read API, runner list, run IDs, push) that does not exist.
KontrolCore runs no relay or push service, and the extension speaks only through the person's own ntfy topic with one-time-code commands. So this app implements
**the whole client** over that transport, behind a `Capabilities` object (`core/Policy.kt`). Anything the transport cannot supply is shown as "not available over
this connection", never invented. A later Hub or Server adapter only has to turn those capabilities on.

Status: **Done** (built, covered by a test or a rendered screen), **Adapted** (built differently, reason given), **Not on this transport** (the data does not exist; honest state shown).
Nothing here has run on a phone. It is compiled, linted, unit-tested on the JVM, and every screen is rendered under Robolectric (`./gradlew :app:testDebugUnitTest`, pictures in `app/build/screens`).

| Area | IDs | Status | Notes |
|---|---|---|---|
| Navigation | NAV-01..03 | Done | Home, Alerts, Runs, Launch, More; bottom bar on phones, rail from 600 dp; filters, tab and search survive tab switches and a killed process (`Settings`); deep links (`kontrolcore://incident/…`) switch workspace and open the item after the lock. Two-pane master/detail on tablets is not built (detail opens full width). |
| Setup | SET-01..04 | Done | Welcome, scan or paste, confirm, reachability check before anything is saved, role and capability summary, notification permission with the reason first. |
| Home | HOM-01..04 | Done / Adapted | Attention card, 24 h snapshot, active runs, connection truth. "Passed" counts only results the computer reported; Queued is "—" (no queue on this transport). Never says all clear unless live and ever synced. |
| Alerts | ALT-01..08 | Done / Not on this transport | Incident inbox (Open, Acknowledged, Resolved with counts), severity, search, filters, grouping per automation, ack and mute through the ledger, activity timeline. Resolve and assign are not available (an alert resolves on recovery). |
| Runs | RUN-01..08 | Done / Adapted | Active, History, Failed, search; detail with timeline from the command ledger and the computer's replies. No step progress, logs or artifacts (not reported); stated on screen. |
| Failures and evidence | ERR-01..04 | Done / Not on this transport | Failure kind, step, expected and actual, redacted error text with copy, share and find; screenshot shown as "not captured over this connection" with distinct wording per evidence state. |
| Commands | CMD-01..12 | Done / Adapted | Launch list from names learned from alerts, commands and manual entry (the extension publishes no catalogue); favourites; protected names need a confirm and a fresh unlock; review before sending; record written before sending; duplicate guard; never auto-retried; lost answers found on the topic by hash; "Sent" means "waiting for your computer"; stop sheet and Stop requested state; expiry after 330 s. Inputs and environments are not choosable. |
| Connections | CON-01..04 | Done / Not on this transport | Several workspaces, switch, rename, test, ask for status, disconnect (clears all local data and the key). Runner and machine lists are not available. Remote revoke is not available; the screen says how to rotate the key. |
| More | SET-05..09 | Done | Account, notifications, security, activity, appearance, help with redacted local diagnostics. No telemetry service (none is run). |
| Notifications | NOT-01..05 | Done | Five channels, one notification per incident, silent reminders, quiet hours, critical override, lock-screen privacy on by default, only fresh events announced. Foreground service replaces FCM (no push service is run); WorkManager 15 minute fallback when Live alerts is off. |
| Offline and freshness | SYNC-01..05 | Done | Live within 40 s of the 30 s keepalive, then Not live, Offline, Sign-in needed, Server unavailable; commands only when Live. |
| Security | SEC-01..05 | Done | Key in the Keystore behind a 60 s unlock, per workspace; optional app lock; FLAG_SECURE; read-only switch (Observer role); no backups; https only. |
| Visual and accessibility | A11Y-01..04 | Done | FD palette, light and dark, 24/20/16/14/12 sp, 48 dp targets, state shown in words as well as colour, headings and content descriptions. Not audited with TalkBack on a device. |
| Roles | matrix | Adapted | The phone is an Operator; Read-only makes it an Observer; the computer's own switches decide the rest and are learned from "Not allowed" replies. Administrator does not exist here. |

## Deliberate differences from the design
- Views, not Jetpack Compose (the design says "recommended"); one activity, code-built screens, one small toolkit (`Ui.kt`).
- No FCM, no telemetry, no hosted service: the project rule is that we run none, and the extension's transport is ntfy.
- The catalogue, run IDs ("R-…") and incident IDs ("INC-…") are made on the phone from what the computer says.
