# Round 12 — Network handover, captive portals and connectivity transitions

**Round purpose:** a phone changes networks constantly — Wi-Fi to cellular, a dead zone, a hotel
portal, a second VPN — and every transition is a chance to hand the user a wrong answer, a poisoned
cache entry, or a tunnel that claims to be connected while nothing resolves.

**Measured starting point (2026-12-09):**

- `AdShieldVpnService.registerNetworkCallback()` registers a `NetworkCallback` for
  `NET_CAPABILITY_INTERNET` + `NET_CAPABILITY_NOT_VPN`, and calls
  `setUnderlyingNetworks(arrayOf(network))` on `onAvailable`, plus a replacement lookup on `onLost`.
  It does **not** read `NET_CAPABILITY_VALIDATED` or `NET_CAPABILITY_CAPTIVE_PORTAL`, and it makes no
  decision about in-flight or cached DNS answers when the network changes.
- There is **no** handover generation counter, no retry budget tied to a network change, and no cache
  flush on DNS identity change. A cached answer obtained through a captive portal survives into the
  next network.
- `VpnStatus` and `detectCurrentNetworkLabel()` already exist, so the UI has a place to tell the truth
  about the current network; nothing decides when that truth changes.
- No `setUnderlyingNetworks(null)` call exists, so a lost network leaves the previous underlying
  network set until a replacement is found (`onLost` passes `replacement?.let { … }`).

**Already owned elsewhere:** tunnel planning and MTU (FX-03), restore decisions (FX-04), upstream
circuit breaking (FX-05), power/Doze deferral (FX-08), network event logging (R10-F18, proposed).
This round adds **decisions on transition**: what happens to queries and to the cache.

---

### R12-F01 — A decision for every in-flight query on a network change

- **Purpose:** Today a network change silently affects queries that are already queued or in flight; nothing decides whether they should be retried, failed, or left alone.
- **Functionality:** Given the previous and current network state plus the phase of each query, produce one explicit action per query: keep, retry on the new network, or fail with a stated reason.
- **User Benefit:** Transitions produce a definite outcome instead of a timeout the user cannot explain.
- **Technical Implementation:** `core/net/HandoverPolicy.kt` (pure, deterministic); answered queries are never discarded, and unvalidated or captive-portal networks never receive retries.
- **Dependencies:** None.
- **Resource Impact:** Arithmetic over the in-flight set, computed once per transition.
- **Privacy and Security:** Reasons describe the network state only; no SSID, no addresses.
- **Testing Requirements:** Every action path, answered-always-kept, retry budget, determinism. **Implemented and tested in this round.**
- **Priority:** Critical
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R12-F02 — Cache flush on DNS identity change

- **Purpose:** Cache entries resolved through one network's resolver can be wrong on another, and through a captive portal can be actively wrong.
- **Functionality:** Flushes the DNS cache when the resolver signature changes or when the previous network was a captive portal.
- **User Benefit:** No stale or hijacked answers after moving networks.
- **Technical Implementation:** The handover plan carries `flushDnsCache`; the service clears the existing `LruCache` on that flag.
- **Dependencies:** R12-F01.
- **Resource Impact:** One cache clear, negligible.
- **Privacy and Security:** Prevents a portal from planting answers that later look legitimate.
- **Testing Requirements:** Flush on signature change, on portal exit; no flush on a metered-only change.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F03 — Captive portals never receive retries

- **Purpose:** A portal answers every query with its own address; retrying through it converts a login page into an apparent DNS outage or, worse, caches the portal's answer.
- **Functionality:** When the current network reports a captive portal, no query is retried and the cache is flushed; the user sees a specific message.
- **User Benefit:** A hotel Wi-Fi problem is named as such.
- **Technical Implementation:** `NET_CAPABILITY_CAPTIVE_PORTAL` is read (API 29+, matching minSdk) and mapped into the network snapshot.
- **Dependencies:** R12-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral, but prevents content substitution.
- **Testing Requirements:** No retry on portal; message names the portal; cache flushed on exit.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F04 — Validation gate

- **Purpose:** An interface that is up is not necessarily one that can reach the internet.
- **Functionality:** `NET_CAPABILITY_VALIDATED` is part of the snapshot; an unvalidated network fails queries fast with "network not ready" rather than letting them time out.
- **User Benefit:** Faster, more accurate failure during the seconds after a handover.
- **Technical Implementation:** Capability read in `onCapabilitiesChanged`, stored in the snapshot.
- **Dependencies:** R12-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Unvalidated → fail with the reason; validated → normal path; capability change triggers a re-evaluation.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F05 — Underlying network must be updated on every callback

- **Purpose:** `onCapabilitiesChanged` currently updates the status label but not `setUnderlyingNetworks`, so a network whose capabilities change can leave the tunnel pointing at an old underlying network.
- **Functionality:** Every callback that yields a usable network calls `setUnderlyingNetworks`; a lost network sets it to `null` rather than leaving the stale value.
- **User Benefit:** Traffic follows the network that actually works.
- **Technical Implementation:** Single helper `applyUnderlying(network?)` used by `onAvailable`, `onCapabilitiesChanged` and `onLost`.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Helper called from all three callbacks (unit-testable via a thin wrapper); lost network passes null.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (callback wiring needs device verification)

### R12-F06 — Handover generation counter

- **Purpose:** Without a generation, a late callback from an old network can undo a newer decision.
- **Functionality:** Each transition increments a counter; decisions carry the generation and are ignored if stale.
- **User Benefit:** No flapping between old and new state.
- **Technical Implementation:** `AtomicLong` in the service; the plan records the generation it was computed for.
- **Dependencies:** R12-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Stale generation rejected; monotonic increments; no overflow path in practice.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F07 — Retry budget per handover, not per query forever

- **Purpose:** Retrying every query on every flap multiplies traffic exactly when the network is weakest.
- **Functionality:** A query is retried at most once per handover generation and fails with "retry budget exhausted" beyond that.
- **User Benefit:** No retry storms on a flapping connection.
- **Technical Implementation:** Attempt count carried in the query state; the plan compares it to the policy's `maxAttemptsPerHandover`.
- **Dependencies:** R12-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** First retry allowed, second refused; exhausted reason reported; answered queries unaffected.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F08 — Metered transition defers background sync

- **Purpose:** Moving to cellular should not trigger a list download, and today nothing tells the sync path that the transport changed.
- **Functionality:** The plan carries `suspendBackgroundSync` when the current network is metered and policy says to defer.
- **User Benefit:** No surprise data usage after leaving Wi-Fi.
- **Technical Implementation:** Flag consumed by the existing workers' constraints plus FX-08's power policy.
- **Dependencies:** FX-08.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Metered → suspend; unmetered → not suspended; flag does not affect DNS queries.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F09 — Network label accuracy

- **Purpose:** The UI says which network is in use; after a handover it can be stale for as long as the next callback.
- **Functionality:** The label is recomputed from the snapshot that produced the plan, so what the user reads matches what the tunnel uses.
- **User Benefit:** Accurate state during transitions.
- **Technical Implementation:** Label derived from the plan's current snapshot rather than re-queried later.
- **Dependencies:** R12-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Transport class only — **no SSID**, consistent with R10-F18.
- **Testing Requirements:** Label matches snapshot for each transport; no SSID anywhere.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F10 — IPv6-only networks

- **Purpose:** Some mobile networks are IPv6-only with NAT64; a tunnel configured only for IPv4 silently fails there.
- **Functionality:** The plan reports the address families available, and the tunnel keeps its IPv6 route so resolution still works.
- **User Benefit:** Works on networks that would otherwise look broken.
- **Technical Implementation:** Capability read plus the existing `TunnelPlan` address assignment.
- **Dependencies:** FX-03.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** IPv6-only snapshot yields a working plan; both-family snapshot unchanged.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs device)

### R12-F11 — IPv4-only networks

- **Purpose:** The symmetric case: an IPv4-only network must not receive AAAA-route traffic that cannot leave.
- **Functionality:** Address-family reporting drives which routes are installed.
- **User Benefit:** Fewer timeouts on legacy networks.
- **Technical Implementation:** Same snapshot field as F10.
- **Dependencies:** FX-03.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** IPv4-only plan has no unreachable IPv6 route; determinism.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs device)

### R12-F12 — Private DNS interaction disclosed, not fought

- **Purpose:** Android private DNS (DoT) can bypass the app's resolver, and users blame the app when a site is not blocked.
- **Functionality:** When private DNS is detected as active, the app states that some lookups may bypass filtering and points at the setting.
- **User Benefit:** An honest explanation instead of a silent failure.
- **Technical Implementation:** No new permission; detection is limited to what the platform exposes, and absence of information is reported as unknown.
- **Dependencies:** R10-F46.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Unknown state is rendered as unknown; message never claims certainty.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (detection fidelity varies by OEM)

### R12-F13 — DNS server signature

- **Purpose:** The same Wi-Fi network can hand out different resolvers after DHCP renewal; the tunnel must notice.
- **Functionality:** A short signature over the resolver set (order-independent) is part of the snapshot; a change triggers the flush from F02.
- **User Benefit:** Correct answers after a DHCP change without a visible disconnect.
- **Technical Implementation:** Sorted join hashed with the same primitive as R10-F04; no addresses stored in diagnostics.
- **Dependencies:** R12-F02.
- **Resource Impact:** Negligible.
- **Privacy and Security:** A hash, not the addresses, is recorded.
- **Testing Requirements:** Order-independent; different set → different signature; empty set handled.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F14 — Roaming is reported, not inferred

- **Purpose:** It is tempting to claim "roaming detected"; the platform does not expose that reliably without extra permissions.
- **Functionality:** The app reports changes it can observe and says nothing about roaming.
- **User Benefit:** No invented diagnosis.
- **Technical Implementation:** No new permission; documented limitation.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Avoids a data-collection temptation.
- **Testing Requirements:** Absence of roaming claims in UI strings (grep).
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F15 — Airplane mode and back

- **Purpose:** Airplane mode is an abrupt loss followed by a fresh network; both paths must be correct.
- **Functionality:** Loss → queries fail fast, tunnel stays up with no underlying network; return → flush and resume.
- **User Benefit:** No stale error state after toggling.
- **Technical Implementation:** Covered by F01's null-network and new-network paths.
- **Dependencies:** R12-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Airplane sequence produces FAIL then RETRY-with-flush; no crash.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs device)

### R12-F16 — Grace period before declaring no network

- **Purpose:** A momentary blip during a handover would otherwise fail queries that could have succeeded.
- **Functionality:** Loss is tolerated for a short policy window before non-answered queries fail.
- **User Benefit:** Fewer spurious errors while walking between access points.
- **Technical Implementation:** The grace window lives in the policy; the clock is injected.
- **Dependencies:** R12-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Within window → no failure; beyond window → fail; boundary exact.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F17 — Upstream breaker reset on handover

- **Purpose:** An open breaker earned on a dead Wi-Fi network should not keep short-circuiting after a handover to a working one.
- **Functionality:** A successful handover to a validated network puts every upstream into half-open so a probe can re-establish it.
- **User Benefit:** Recovery in seconds instead of after the cool-down.
- **Technical Implementation:** Explicit `resetForNewNetwork()` on FX-05, tested there and called from the service.
- **Dependencies:** FX-05.
- **Resource Impact:** At most one probe per upstream.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Reset only on validated new network; one probe per upstream; no bypass of the breaker.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F18 — Connection cleanup, not connection reuse across networks

- **Purpose:** A pooled HTTP/2 connection to a DoH endpoint opened on the old network may be dead after a handover.
- **Functionality:** Idle sockets are closed on handover; in-flight requests are allowed to fail naturally and are retried under the F07 budget.
- **User Benefit:** No multi-second stalls on dead sockets.
- **Technical Implementation:** Connection pool eviction on the flush signal.
- **Dependencies:** R12-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Idle sockets closed; no forced teardown of in-flight requests.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs the OkHttp integration)

### R12-F19 — Tunnel stays up when the network drops

- **Purpose:** Tearing down the tunnel on a blip forces the user through a reconnect and loses per-app state.
- **Functionality:** The tunnel remains established with no underlying network and recovers on the next validated network.
- **User Benefit:** Faster recovery and a steadier status.
- **Technical Implementation:** Explicit decision: handover never stops the service; only user action, revocation or policy does.
- **Dependencies:** R12-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Must remain honest: status shows "waiting for network", not "connected".
- **Testing Requirements:** No stop call on loss; status shows waiting; recovery clears it.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F20 — Lockdown mode honesty

- **Purpose:** If the user has enabled "block connections without VPN", traffic is dropped while there is no network, and the app must say so rather than implying filtering is idle.
- **Functionality:** When lockdown is active and the network is lost, the UI states that connections are blocked by policy.
- **User Benefit:** The drop is explained, not mysterious.
- **Technical Implementation:** Read the platform setting where available; report unknown where not.
- **Dependencies:** R12-F19.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Wording test for both states; unknown handled.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (platform surface varies)

### R12-F21 — Always-on VPN interaction

- **Purpose:** With always-on enabled, the system restarts the service, which collides with a pending handover decision.
- **Functionality:** A fresh service start treats the system-provided network as a new generation and never replays a decision from the previous process.
- **User Benefit:** No doubled retries after a restart.
- **Technical Implementation:** Generation starts at zero per process; no persistence.
- **Dependencies:** R12-F06.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Generation resets; no stale decisions after restart.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F22 — Handover during a rule update

- **Purpose:** An update applied during a handover can half-succeed if the network disappears mid-download.
- **Functionality:** Rule updates hold their existing atomic-swap discipline; a handover during download aborts the attempt without touching the active snapshot.
- **User Benefit:** No partially applied rules.
- **Technical Implementation:** Existing temp-then-swap path; handover cancellation signal added.
- **Dependencies:** FX-06.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Abort leaves the previous snapshot active and identical; retry starts from scratch.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F23 — Handover during an app update download

- **Purpose:** A large APK download over cellular after leaving Wi-Fi is exactly the surprise users complain about.
- **Functionality:** Download pauses on a metered transition unless the user allowed metered updates, and resumes on an unmetered network.
- **User Benefit:** Data cost control.
- **Technical Implementation:** Consumes the F08 flag from the existing update worker.
- **Dependencies:** R12-F08.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Pause/resume semantics; user override respected; no partial install.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (worker integration)

### R12-F24 — What to do with a captive portal, in words

- **Purpose:** "Open your browser and sign in" is more useful than "DNS failed".
- **Functionality:** The portal state produces one sentence with the next step, and the tunnel stays up so the portal page itself is reachable.
- **User Benefit:** Faster recovery from a common situation.
- **Technical Implementation:** Message keyed by the portal state from F03.
- **Dependencies:** R12-F03.
- **Resource Impact:** None.
- **Privacy and Security:** The app does not attempt to detect the portal content.
- **Testing Requirements:** Sentence present for portal state; portal host is not queried by the app (no portal probing).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F25 — Per-network resolver preference is explicit

- **Purpose:** A user may want the system resolver on cellular and a custom one on Wi-Fi; today there is one global setting.
- **Functionality:** An optional per-transport override with the global setting as default, and a visible indicator of which applies.
- **User Benefit:** Control without ambiguity.
- **Technical Implementation:** Extends the resolver settings model; defaults unchanged.
- **Dependencies:** R12-F13.
- **Resource Impact:** None.
- **Privacy and Security:** The override is user configuration and is visible.
- **Testing Requirements:** Default applied when unset; override applied per transport; indicator matches the applied resolver.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F26 — Handover events in the diagnostics ring

- **Purpose:** A support report should show the transition, not just its aftermath.
- **Functionality:** Emits typed events for available, capabilities-changed, lost, portal and validation changes.
- **User Benefit:** The timeline exists when it matters.
- **Technical Implementation:** R10-F03 event codes; bounded ring.
- **Dependencies:** R10-F03, R10-F18.
- **Resource Impact:** Bounded.
- **Privacy and Security:** Transport class and booleans only.
- **Testing Requirements:** One event per callback kind; no SSID or address in the event; ring bound respected.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F27 — Handover counters

- **Purpose:** "It disconnects constantly" is measurable if transitions are counted.
- **Functionality:** Counts handovers, failed queries during handovers and flushes, with a rolling window.
- **User Benefit:** A number instead of an impression.
- **Technical Implementation:** R10-F08 counters.
- **Dependencies:** R10-F08.
- **Resource Impact:** Fixed.
- **Privacy and Security:** Counts only.
- **Testing Requirements:** Counters increment exactly once per transition; window rollover.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F28 — Never show "connected" for an unvalidated network

- **Purpose:** The status is the app's most-read claim, and "connected" while nothing resolves is a lie the user acts on.
- **Functionality:** Three distinct states: waiting for network, connected and validated, connected but unvalidated.
- **User Benefit:** The status can be trusted.
- **Technical Implementation:** Status derived from the snapshot's validated flag.
- **Dependencies:** R12-F04.
- **Resource Impact:** None.
- **Privacy and Security:** Honest absence.
- **Testing Requirements:** Each state reachable and rendered distinctly; no state shows filtering as active when DNS cannot leave the device.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F29 — Callback cost is bounded

- **Purpose:** A chatty `onCapabilitiesChanged` can wake the process often; on a battery-sensitive app that matters.
- **Functionality:** Capability callbacks are coalesced into at most one plan per policy window.
- **User Benefit:** No battery cost from a noisy network.
- **Technical Implementation:** Time-window coalescing with the injected clock.
- **Dependencies:** R12-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Burst produces one plan; window boundary exact.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F30 — Callback lifecycle is owned

- **Purpose:** A leaked callback keeps firing after the tunnel stops.
- **Functionality:** Registration and unregistration are paired on start and stop, and unregistration is idempotent.
- **User Benefit:** No background wakeups after stopping the VPN.
- **Technical Implementation:** Existing `unregisterNetworkCallback` path made idempotent and asserted.
- **Dependencies:** None.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Paired calls; double-unregister safe; no callback after stop.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F31 — Two networks at once

- **Purpose:** A phone can hold Wi-Fi and cellular simultaneously; the tunnel must follow the one that is actually the default.
- **Functionality:** The plan uses the active default network and ignores non-default callbacks for underlying-network selection.
- **User Benefit:** No oscillation when both are up.
- **Technical Implementation:** `activeNetwork` comparison before applying.
- **Dependencies:** R12-F05.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Non-default callback does not change the underlying network; default change does.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs device)

### R12-F32 — Ethernet and tethering

- **Purpose:** Android TV boxes and tethered laptops present as Ethernet or as a client of our own hotspot.
- **Functionality:** Transport mapping covers Ethernet; tethering is reported as unknown rather than guessed.
- **User Benefit:** Correct behaviour on non-phone form factors.
- **Technical Implementation:** Transport enum includes Ethernet; unknown branch is explicit.
- **Dependencies:** R12-F09.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Ethernet label; unknown transport label; no crash.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (device)

### R12-F33 — VPN over VPN is refused, clearly

- **Purpose:** Two VPNs cannot both own the interface; the second one wins and the first sees `onRevoke`.
- **Functionality:** The existing revoke path explains the takeover instead of reporting a generic stop.
- **User Benefit:** The user knows why protection ended.
- **Technical Implementation:** Reuse the existing revoke reason, assert the wording.
- **Dependencies:** Existing revoke handling.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Revoke produces the takeover message; tunnel state is stopped, not "paused".
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F34 — Proxy networks are not silently bypassed

- **Purpose:** A device-configured proxy can carry DNS in ways the tunnel does not see.
- **Functionality:** Proxy state is included in the snapshot and surfaced when present.
- **User Benefit:** Another silent-bypass path becomes visible.
- **Technical Implementation:** Read-only capability check; unknown where unavailable.
- **Dependencies:** R10-F46.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Proxy present/absent/unknown rendering; no proxy address logged.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (platform surface)

### R12-F35 — Automatic Wi-Fi scanning to pre-empt handovers

- **Purpose:** Considered as a way to predict transitions, and rejected: it needs location-adjacent permissions and turns a DNS filter into a scanner.
- **Functionality:** Would scan nearby networks to anticipate handovers.
- **User Benefit:** Marginally faster transitions, at a large privacy cost.
- **Technical Implementation:** Not implemented.
- **Dependencies:** Would need location permission.
- **Resource Impact:** Negative (battery, permissions).
- **Privacy and Security:** Scanning reveals location; a privacy product must not. Rejected.
- **Testing Requirements:** CI check that no scan API is referenced.
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R12-F36 — Never disable protection to "fix" a captive portal

- **Purpose:** The quickest way to make a portal work is to stop filtering; the correct answer is to explain and let the user decide.
- **Functionality:** Protection stays on through portal states; the UI offers "pause for 1 minute" as an explicit, visible user action.
- **User Benefit:** Filtering is not silently traded away.
- **Technical Implementation:** The portal path never calls the stop or pause methods; a user action does.
- **Dependencies:** R12-F03.
- **Resource Impact:** None.
- **Privacy and Security:** Keeps the product's core guarantee under user control.
- **Testing Requirements:** No automatic pause path from portal handling (inspection + test of the plan's action set).
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F37 — Transport-specific DNS preference is visible in diagnostics

- **Purpose:** When two resolvers could apply, a report must state which one did.
- **Functionality:** Health snapshot names the resolver in use and the rule that selected it (global or per-transport).
- **User Benefit:** No guessing which setting won.
- **Technical Implementation:** Snapshot field populated from the applied configuration.
- **Dependencies:** R12-F25, R10-F06.
- **Resource Impact:** None.
- **Privacy and Security:** Resolver name is configuration.
- **Testing Requirements:** Override and default cases both named; unknown when not yet selected.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F38 — MTU changes across networks

- **Purpose:** A tunnel established on Wi-Fi with a large MTU can black-hole traffic on a cellular path with a smaller one.
- **Functionality:** A transport change re-evaluates MTU within the validated range from FX-03 and rebuilds the tunnel only if the value actually changes.
- **User Benefit:** No silent black-holing after a handover.
- **Technical Implementation:** Compare planned MTU; rebuild is the existing path.
- **Dependencies:** FX-03.
- **Resource Impact:** One rebuild at most per handover.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Changed MTU triggers rebuild; unchanged does not; value stays inside the documented range.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F39 — Socket rebinding is explicit

- **Purpose:** A UDP socket bound to an old network's interface can keep sending into a void.
- **Functionality:** The handover signal requests rebinding; sockets that cannot rebind are closed and recreated.
- **User Benefit:** Resolution resumes promptly.
- **Technical Implementation:** Explicit rebind step in the DNS transport lifecycle.
- **Dependencies:** R12-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Rebind requested on transition; failure path recreates the socket; no duplicate sockets leak.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs the socket transport)

### R12-F40 — DoH bootstrap re-resolution after handover

- **Purpose:** Cached bootstrap IPs can be unreachable on a new network (IPv6-only, filtered DNS).
- **Functionality:** The bootstrap cache is invalidated on handover and re-resolved through the system resolver once.
- **User Benefit:** DoH recovers instead of failing repeatedly.
- **Technical Implementation:** Clear bootstrap cache on the flush signal.
- **Dependencies:** R12-F02.
- **Resource Impact:** One bootstrap resolution.
- **Privacy and Security:** Bootstrap uses the same validation as any other answer.
- **Testing Requirements:** Cache cleared; single re-resolution; failure surfaces a category, not a raw error.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F41 — Latency history is not carried across networks

- **Purpose:** Mixing Wi-Fi and cellular latencies makes any reported percentile meaningless.
- **Functionality:** The histogram (FX-07) is reset on a transport change, and the report states the network it covers.
- **User Benefit:** Percentiles that mean something.
- **Technical Implementation:** Reset hook on the histogram owner.
- **Dependencies:** FX-07.
- **Resource Impact:** Loses history — intentional.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Transport change resets; metered-only change does not; report names the transport.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F42 — Transition tests with a fake clock and fake network

- **Purpose:** Handover bugs live in timing and ordering, which are testable without a device if the inputs are injectable.
- **Functionality:** A table-driven test covers sequences: wifi→cell, cell→none→wifi, portal→wifi, flapping, two networks.
- **User Benefit:** The policy is proven before it ships.
- **Technical Implementation:** Pure policy plus a scenario table; no Android types.
- **Dependencies:** R12-F01.
- **Resource Impact:** Test-only.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every scenario asserts per-query action, flush flag and sync flag.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F43 — The transition is visible to the user

- **Purpose:** A status that changes without explanation looks like a bug.
- **Functionality:** A short, non-modal line states the transition ("Wi-Fi lost — waiting for a network").
- **User Benefit:** The app narrates its own state.
- **Technical Implementation:** Derived from the same plan the service applies.
- **Dependencies:** R12-F09.
- **Resource Impact:** None.
- **Privacy and Security:** Transport class only.
- **Testing Requirements:** One sentence per transition kind; no SSID.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F44 — Per-app rules are unaffected by handover

- **Purpose:** A transition must not reset which apps are excluded from the tunnel.
- **Functionality:** Per-app configuration is orthogonal to network state and is preserved.
- **User Benefit:** No reconfiguration after moving networks.
- **Technical Implementation:** No handover code path touches per-app settings; asserted.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Plan computation makes no per-app decision; settings unchanged after a simulated transition.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F45 — Notification reflects transition state

- **Purpose:** The ongoing notification is the only place a user sees the tunnel outside the app.
- **Functionality:** Notification text uses the three-state status from F28.
- **User Benefit:** Correct information at a glance.
- **Technical Implementation:** Single source for status text.
- **Dependencies:** R12-F28.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Three texts, no SSID, no stale value after transition.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F46 — Handover while paused

- **Purpose:** A paused tunnel surviving a transition must resume into the correct network, not the old one.
- **Functionality:** Pause state is preserved and the underlying network is updated while paused.
- **User Benefit:** Resume works first time.
- **Technical Implementation:** Callback path does not early-return on paused.
- **Dependencies:** R12-F05.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Underlying network updated while paused; status still shows paused.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F47 — Boot restore with no network

- **Purpose:** A device that boots in airplane mode has no network for the restore path.
- **Functionality:** Restore starts the tunnel and reports waiting-for-network; it does not enter the crash-loop counter (R10-F11).
- **User Benefit:** No false quarantine.
- **Technical Implementation:** Restore decision treats no-network as a waiting state, not a failure.
- **Dependencies:** FX-04, R10-F11.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No-network boot does not increment the failure counter; waiting state rendered.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F48 — Rapid flashing does not multiply work

- **Purpose:** A network that flaps every second can produce thousands of plans.
- **Functionality:** Coalescing (F29) plus generation checks (F06) bound the work to one plan per window regardless of callback rate.
- **User Benefit:** Stable CPU and battery while the radio fights itself.
- **Technical Implementation:** Window check before plan computation.
- **Dependencies:** R12-F06, R12-F29.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** 1,000 simulated callbacks in one window produce one plan; state after the window is correct.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F49 — No zero-packet-loss claim

- **Purpose:** A handover necessarily loses or delays some queries; claiming otherwise is the kind of metric this program refuses to invent.
- **Functionality:** The app promises fast recovery and a stated outcome per query, not seamless migration.
- **User Benefit:** Expectations match reality.
- **Technical Implementation:** Wording policy and documentation.
- **Dependencies:** R12-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Grep for "seamless"/"zero loss" in UI strings; documented behaviour states the bounded retry.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R12-F50 — A written decision table for transitions

- **Purpose:** The behaviour is a matrix of previous state, current state and query phase; prose cannot keep it consistent.
- **Functionality:** A decision table in `docs/quality/HANDOVER_DECISIONS.md` mirrors the policy's branches, and a test asserts the table covers every combination the code handles.
- **User Benefit:** Reviewable, auditable behaviour.
- **Technical Implementation:** Table + test enumerating combinations.
- **Dependencies:** R12-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every branch reachable; every table row maps to a test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 12 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | **F01** `HandoverPolicy` (pure policy, 18 tests) |
| Rejected by policy | **F35** (automatic Wi-Fi scanning) |
| Proposed | 49 |
| Wired into the app | **0** — `AdShieldVpnService` still applies `setUnderlyingNetworks` without consulting any policy |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=599 failed=0` before this round's tests |

**Known defect carried forward:** F05 is a real bug in the current callback code, not a hypothetical:
`onCapabilitiesChanged` updates the status label but never re-applies the underlying network, and
`onLost` can leave the stale value when no replacement exists. It is recorded here; fixing it belongs
to F05 and is not this round's implemented feature.
