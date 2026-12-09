# Round 16 — In-app browser: cosmetic filtering safety and injection hardening

**Round purpose:** the built-in browser injects CSS generated from user-supplied selectors into every
page. The current safety check is a character blocklist, which stops script injection but does not
stop a selector that hides the whole page, and nothing bounds how much CSS one configuration can
produce.

**Measured starting point (2026-12-09):**

- `BrowserContentBlocker.isSafeCosmeticSelector` (line 254) accepts any string that is non-empty,
  ≤512 characters, contains none of `< ' " { } ; \` or control characters, and does not contain
  `url(` or `@`. That is a correct anti-injection rule and an insufficient anti-self-harm rule: `*`,
  `body` and `div` all pass, and any of them hides every page the browser opens.
- Custom selectors are merged with `DEFAULT_COSMETIC_SELECTORS`, filtered, and then joined into **one**
  CSS literal with no total-size bound, so a large saved set produces a large injected script on every
  page load.
- `addCustomCosmeticSelector` silently returns when a selector is rejected — the user gets no reason.
- There is no count bound, no normalisation (whitespace variants count as distinct entries), and no
  record of how many custom selectors were dropped.

**Already owned elsewhere:** option-string and rule validation (R02/R11), settings bounds (R13),
storage accounting (R09). This round adds **structural safety and budgets for page injection**.

---

### R16-F01 — A cosmetic selector policy with structural safety

- **Purpose:** The current check stops script injection but not page-blanking selectors, and gives no reason on rejection.
- **Functionality:** Classify each selector as allowed or rejected with a named reason: injection characters, over length, too broad (a bare type or universal selector), empty after normalisation, or over the total budget.
- **User Benefit:** A custom selector cannot silently blank every page, and a rejected one explains itself.
- **Technical Implementation:** `core/browser/CosmeticSelectorPolicy.kt` (pure, deterministic); the character rules are retained and a specificity requirement is added — a selector must contain at least one class, id, attribute or a second compound part.
- **Dependencies:** None.
- **Resource Impact:** One pass over a bounded set per page load.
- **Privacy and Security:** Keeps the existing anti-injection guarantee and adds the missing anti-self-harm one.
- **Testing Requirements:** Each rejection reason, broad-selector boundary, budget, determinism. **Implemented and tested in this round.**
- **Priority:** High
- **Implementation Status:** Implemented
- **Feasibility:** Verified

### R16-F02 — Reject universal and bare-type selectors

- **Purpose:** `*`, `body`, `html` and `div` are syntactically valid and hide everything.
- **Functionality:** They are rejected as too broad, with the reason stated.
- **User Benefit:** No self-inflicted blank pages.
- **Technical Implementation:** Specificity requirement in the policy (F01).
- **Dependencies:** R16-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** `*`, `body`, `div`, `#main` accepted/rejected exactly as specified.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F03 — Injection characters remain forbidden

- **Purpose:** The existing blocklist is the reason a selector cannot break out of the CSS literal.
- **Functionality:** `<`, `'`, `"`, `{`, `}`, `;`, `\`, control characters, `url(` and `@` stay rejected.
- **User Benefit:** No script or CSS injection through a saved selector.
- **Technical Implementation:** Same rule, now named and tested per character class.
- **Dependencies:** R16-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Preserves the only existing guarantee.
- **Testing Requirements:** One case per forbidden character; a valid selector containing a hyphen and a colon passes.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F04 — A total CSS budget

- **Purpose:** Fifty long selectors become a large injected string on every navigation.
- **Functionality:** The plan caps total selector count and total serialised CSS bytes, and reports what was dropped.
- **User Benefit:** Page injection stays small and fast.
- **Technical Implementation:** Byte accounting on the normalised list.
- **Dependencies:** R16-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Count cap, byte cap, drop reporting, exact boundary.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F05 — Normalisation before comparison

- **Purpose:** `div.ad  >  span` and `div.ad > span` are one selector stored twice.
- **Functionality:** Collapse whitespace, trim, lowercase tag names, deduplicate.
- **User Benefit:** Predictable counts and a smaller CSS string.
- **Technical Implementation:** Deterministic normaliser; case-insensitive dedupe.
- **Dependencies:** R16-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Whitespace variants collapse; case variants collapse; distinct selectors do not.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F06 — Rejections are shown, not swallowed

- **Purpose:** `addCustomCosmeticSelector` returns silently today.
- **Functionality:** The add action returns a typed result the screen renders.
- **User Benefit:** The user knows why their selector did not save.
- **Technical Implementation:** Repository returns `Result`; UI shows the reason.
- **Dependencies:** R16-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Each reason surfaces; accepted selector persists.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F07 — Default selectors are not editable

- **Purpose:** The bundled defaults are the app's own content; a user edit them makes support impossible.
- **Functionality:** Defaults are read-only; the policy is applied only to the custom set.
- **User Benefit:** Predictable baseline.
- **Technical Implementation:** Separate lists; plan reports both counts.
- **Dependencies:** R16-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Defaults never appear in the editable list; plan counts them separately.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F08 — The injected script is built from the plan

- **Purpose:** A second filtering path would diverge from the policy.
- **Functionality:** `buildCosmeticFilterScript` consumes the policy's output instead of re-filtering.
- **User Benefit:** What is validated is what is injected.
- **Technical Implementation:** Replace the inline `.filter { isSafeCosmeticSelector(it) }`.
- **Dependencies:** R16-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Single enforcement point.
- **Testing Requirements:** Script content equals plan output for a fixture; no selector bypasses the policy.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F09 — Site exceptions bypass cosmetic injection entirely

- **Purpose:** An allowlisted site should not receive cosmetic CSS, and today the check exists but is separate from the policy.
- **Functionality:** The plan is computed only when the host is not excepted, and the exception check is the same one used for blocking.
- **User Benefit:** Exceptions mean exceptions.
- **Technical Implementation:** Reuse `isHostInExceptionSet`.
- **Dependencies:** R16-F01.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Excepted host yields no plan; subdomain of an exception also yields none.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F10 — CSS is escaped once, centrally

- **Purpose:** String escaping is the last line of defence and must not be duplicated.
- **Functionality:** One function escapes the CSS literal for JavaScript.
- **User Benefit:** Consistent behaviour.
- **Technical Implementation:** Existing `javaScriptStringLiteral` retained and covered by a test.
- **Dependencies:** R16-F08.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Quotes, backslashes and newlines escaped; no raw `</script>` sequence possible.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F11 — No selector is fetched from the network

- **Purpose:** Remote cosmetic lists would add an update channel and a new privacy surface.
- **Functionality:** Cosmetic rules come from bundled assets and local user input only.
- **User Benefit:** No remote control of page rendering.
- **Technical Implementation:** No network call in the browser package.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Keeps the surface local.
- **Testing Requirements:** Architecture check on the package.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F12 — The MutationObserver is bounded

- **Purpose:** An observer on the whole document can fire thousands of times per second on a busy page.
- **Functionality:** Callbacks are coalesced to one style application per animation frame.
- **User Benefit:** No jank from the content blocker.
- **Technical Implementation:** `requestAnimationFrame` guard in the injected script.
- **Dependencies:** R16-F08.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Script contains the frame guard; reinjection is idempotent.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs a browser page)

### R16-F13 — Injection is removed cleanly on disable

- **Purpose:** The disable path exists but must also clear the observer and any frame callback.
- **Functionality:** Disable removes the style element, disconnects the observer and cancels a pending frame.
- **User Benefit:** No residue after turning the feature off.
- **Technical Implementation:** Extend the existing disable script.
- **Dependencies:** R16-F12.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Script removes element and observer; state flag cleared.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F14 — Third-party script blocking is content-type aware

- **Purpose:** Blocking by URL alone breaks some legitimate resources.
- **Functionality:** The blocker only blocks known ad and tracker paths, with an explicit allowlist of functional paths.
- **User Benefit:** Fewer broken pages.
- **Technical Implementation:** Existing patterns retained; new patterns require a test.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Each pattern has a positive and a negative fixture.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F15 — Redirect tracking parameters are stripped, not pages

- **Purpose:** Removing tracking parameters is a privacy win that must not break signed URLs.
- **Functionality:** Only the listed parameters are removed, and signed-URL parameters are never touched.
- **User Benefit:** Less tracking, no broken links.
- **Technical Implementation:** Existing `TRACKING_QUERY_PARAMS` plus a protected-parameter list.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Positive.
- **Testing Requirements:** Each listed parameter removed; signature parameters preserved.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F16 — No history is recorded by the browser layer

- **Purpose:** A content blocker that logs visited pages is a browsing log.
- **Functionality:** The browser layer holds no history and writes no visited URLs anywhere.
- **User Benefit:** Browsing stays local to the WebView's own storage.
- **Technical Implementation:** No persistence in the package; asserted by grep.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Removes a tempting log.
- **Testing Requirements:** No database or DataStore write from the browser package.
- **Priority:** Critical
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F17 — JavaScript is off unless the page needs it

- **Purpose:** A privacy browser should default to the least privilege that still works.
- **Functionality:** The JavaScript setting is honoured, and cosmetic injection is not used as a reason to enable it.
- **User Benefit:** No silent capability expansion.
- **Technical Implementation:** Existing setting; the script is only injected when JavaScript is enabled.
- **Dependencies:** R16-F08.
- **Resource Impact:** Positive.
- **Privacy and Security:** Smaller attack surface.
- **Testing Requirements:** Script not injected when JavaScript is disabled; setting honoured on reload.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F18 — Cookies and third-party storage are explicit settings

- **Purpose:** The browser has a third-party cookie setting; it must not be silently overridden.
- **Functionality:** The WebView configuration derives from the setting, not from a default.
- **User Benefit:** The switch does what it says.
- **Technical Implementation:** Single derivation point.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Setting present/absent reflected in the configuration object.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F19 — Popup blocking is observable

- **Purpose:** A blocked popup that opens a blank page looks like a bug.
- **Functionality:** Blocked popups are counted and shown in the browser's status line.
- **User Benefit:** The user knows the app acted.
- **Technical Implementation:** Local counter in the browser view model.
- **Dependencies:** None.
- **Resource Impact:** Negligible.
- **Privacy and Security:** Counts only.
- **Testing Requirements:** Counter increments on a blocked popup; resets per tab.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F20 — Cosmetic filtering is disclosed as best-effort

- **Purpose:** CSS hiding depends on page structure and will miss some ads.
- **Functionality:** The UI states that cosmetic filtering is best-effort and does not remove every ad.
- **User Benefit:** No overclaim.
- **Technical Implementation:** Wording tied to the round-07 honesty policy.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Wording test.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F21 — The browser's user agent is not spoofed by default

- **Purpose:** A spoofed agent breaks sites and is a fingerprinting change.
- **Functionality:** The WebView default is used unless the user explicitly chooses otherwise.
- **User Benefit:** Fewer broken pages.
- **Technical Implementation:** No override in the configuration.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No user-agent override present.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F22 — Downloads go through the system handler

- **Purpose:** A custom download path would need storage permissions and a new attack surface.
- **Functionality:** Downloads are delegated to the platform; the app stores nothing.
- **User Benefit:** Familiar and safer.
- **Technical Implementation:** No download listener that writes to app storage.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Smaller surface.
- **Testing Requirements:** No storage permission added; delegation present.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F23 — Selector rejection counts appear in diagnostics

- **Purpose:** "My selector does not work" needs an answer.
- **Functionality:** The diagnostics ring records rejection counts by reason, never the selector text.
- **User Benefit:** Diagnosable without disclosure.
- **Technical Implementation:** R10 counters keyed by reason.
- **Dependencies:** R10-F08.
- **Resource Impact:** Fixed.
- **Privacy and Security:** Selector text is user content and stays out.
- **Testing Requirements:** Counts recorded; no selector text in any export.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F24 — The policy is shared with import paths

- **Purpose:** A configuration restore can add selectors, which must pass the same policy.
- **Functionality:** Restore and manual entry both use the policy.
- **User Benefit:** No back door around validation.
- **Technical Implementation:** Shared policy call in both paths.
- **Dependencies:** R16-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Differential test across entry points.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F25 — A bounded number of rejected entries is reported per session

- **Purpose:** A restored configuration with 500 bad selectors should not produce 500 messages.
- **Functionality:** Rejections are summarised with counts and the first few reasons.
- **User Benefit:** Actionable without a wall of text.
- **Technical Implementation:** Summary construction in the plan.
- **Dependencies:** R16-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Summary count equals rejected count; message length bounded.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F26 — No selector may target the whole document by pseudoclass

- **Purpose:** `:root` and `:has(body)` are single-part selectors with page-wide effect.
- **Functionality:** They are rejected as too broad.
- **User Benefit:** Consistent with F02.
- **Technical Implementation:** Specificity rule handles the single-part case; `:has` is rejected outright.
- **Dependencies:** R16-F02.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** `:root`, `html:has(body)`, `div:has(> a)` behaviours pinned.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F27 — Whitespace-only and comment-only entries are dropped

- **Purpose:** Pasted list content often includes empty lines and CSS comments.
- **Functionality:** They are rejected as empty, not silently injected.
- **User Benefit:** Clean input.
- **Technical Implementation:** Normalisation then emptiness check.
- **Dependencies:** R16-F05.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Empty and comment-only inputs rejected; comment text never injected.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F28 — Selector additions are atomic

- **Purpose:** A partially written selector set produces an inconsistent script.
- **Functionality:** Add and remove operations rewrite the whole set in one transaction.
- **User Benefit:** No torn state.
- **Technical Implementation:** Existing DataStore set write.
- **Dependencies:** R13-F16.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Concurrent add/remove leaves a consistent set.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F29 — Injection failures do not break the page

- **Purpose:** If the injected script throws, the page must still render.
- **Functionality:** The script is wrapped so a failure cannot propagate into page code.
- **User Benefit:** No blank pages from a blocker error.
- **Technical Implementation:** try/catch inside the IIFE.
- **Dependencies:** R16-F08.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Script wraps its body; a thrown error is contained (inspection + page test when available).
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (needs a page)

### R16-F30 — No cosmetic filtering on non-HTML responses

- **Purpose:** Injecting into JSON or an image response is meaningless and can corrupt it.
- **Functionality:** The script is attached only for HTML documents.
- **User Benefit:** No corrupted responses.
- **Technical Implementation:** Content-type guard at the interception point.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Non-HTML content type yields no injection.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F31 — Subresource blocking has a size limit

- **Purpose:** Buffering a large resource in memory to inspect it can exhaust the heap (round 06).
- **Functionality:** Only responses under a documented size are inspected; larger ones pass through untouched and uncounted as blocked.
- **User Benefit:** No memory spikes.
- **Technical Implementation:** Size guard before interception.
- **Dependencies:** R06 budgets.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Over-size resource passes through; at-size inspected.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F32 — The blocking decision is a pure function

- **Purpose:** Interception logic that mixes I/O and rules cannot be tested.
- **Functionality:** The decision takes (url, resource type, page host) and returns a verdict.
- **User Benefit:** Testable behaviour.
- **Technical Implementation:** Extract the decision from the WebView client.
- **Dependencies:** R16-F14.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Decision tested without Android types.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F33 — Page host decisions reuse the DNS rule engine

- **Purpose:** Two independent notions of "blocked domain" would disagree.
- **Functionality:** Page-level blocking uses the same snapshot as DNS filtering.
- **User Benefit:** One policy across both surfaces.
- **Technical Implementation:** `FilterRuleEngine.evaluate` reused.
- **Dependencies:** `FilterRuleEngine`.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Same domain gives the same verdict in both surfaces.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F34 — WebView data is cleared on request only

- **Purpose:** Automatic clearing looks helpful and destroys the user's sessions.
- **Functionality:** Clearing is an explicit action with a confirmation and a stated scope (cookies, cache, form data).
- **User Benefit:** Control.
- **Technical Implementation:** Explicit call into the WebView storage APIs.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Positive when the user asks.
- **Testing Requirements:** No automatic clear path; each scope selectable.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F35 — Remote cosmetic rule lists

- **Purpose:** Considered for coverage, and rejected: it adds a second update channel and remote control of page rendering.
- **Functionality:** Would fetch selector lists from a server.
- **User Benefit:** Better coverage, at the cost of a new trust relationship.
- **Technical Implementation:** Not implemented.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Rejected by policy; the local asset and user list are the whole surface.
- **Testing Requirements:** Covered by F11's package check.
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R16-F36 — Automatic "aggressive" cosmetic mode

- **Purpose:** Considered as a way to hide more, and rejected: a broader injection that hides legitimate content is a support burden and a trust cost.
- **Functionality:** Would inject generic selectors beyond the curated list.
- **User Benefit:** Fewer visible ads, more broken pages.
- **Technical Implementation:** Not implemented.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Rejected; the curated list plus vetted custom selectors is the contract.
- **Testing Requirements:** No generic selector generation exists in the package.
- **Priority:** —
- **Implementation Status:** Rejected
- **Feasibility:** Unsupported (by policy)

### R16-F37 — Cosmetic filtering respects the exception list

- **Purpose:** A site the user allowlisted must not be modified at all.
- **Functionality:** Covered by F09 and asserted across both cosmetics and subresource blocking.
- **User Benefit:** Exceptions are absolute.
- **Technical Implementation:** One exception check used by both paths.
- **Dependencies:** R16-F09.
- **Resource Impact:** Positive.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Both paths skip an excepted host.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F38 — The browser states what it does not protect

- **Purpose:** Users assume the in-app browser is a full content blocker.
- **Functionality:** It states that DNS filtering applies inside the app, that cosmetic filtering is best-effort, and that third-party browsers are not affected.
- **User Benefit:** Correct expectations, consistent with the honest-capability rule.
- **Technical Implementation:** Wording.
- **Dependencies:** R16-F20.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** All three statements present.
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F39 — The policy has no Android dependency

- **Purpose:** Testability on the JVM is what makes the safety rules verifiable here.
- **Functionality:** The policy takes strings and returns results.
- **User Benefit:** Rules proven before shipping.
- **Technical Implementation:** Pure Kotlin only.
- **Dependencies:** R16-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No Android import in the policy file (inspection).
- **Priority:** High
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F40 — A selector corpus for regression

- **Purpose:** Safety rules erode with each "just allow this" change.
- **Functionality:** A committed table of selector → expected verdict, covering each reason.
- **User Benefit:** Stable behaviour.
- **Technical Implementation:** Table-driven test.
- **Dependencies:** R16-F01.
- **Resource Impact:** Test-only.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Corpus size asserted; every reason represented.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F41 — Rejection reasons are stable identifiers

- **Purpose:** The diagnostics counts and the UI message must agree over time.
- **Functionality:** An enum, not a string built at the call site.
- **User Benefit:** Consistent messaging.
- **Technical Implementation:** Reason enum from F01.
- **Dependencies:** R16-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Enum values pinned by a test.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F42 — Selector length limit is documented

- **Purpose:** A 512-character selector is almost certainly an accident.
- **Functionality:** The limit is documented and shown in the entry field's helper text.
- **User Benefit:** No trial-and-error.
- **Technical Implementation:** Shared constant.
- **Dependencies:** R16-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Constant used by message and validator.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F43 — No network request is made to validate a selector

- **Purpose:** A "selector test" service would leak the pages a user cares about.
- **Functionality:** Validation is purely local and syntactic.
- **User Benefit:** No leak.
- **Technical Implementation:** No network code in the package.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Covered by F11.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F44 — The injected CSS is identical for identical input

- **Purpose:** Non-deterministic selector ordering makes caching and regression tests impossible.
- **Functionality:** The plan sorts its output deterministically.
- **User Benefit:** Predictable injection.
- **Technical Implementation:** Explicit sort after normalisation.
- **Dependencies:** R16-F05.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Shuffled input yields identical CSS bytes.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F45 — Empty custom set is a valid plan

- **Purpose:** Zero custom selectors is the normal case and must not error.
- **Functionality:** The plan returns the defaults only, with zero custom entries.
- **User Benefit:** No edge-case failure.
- **Technical Implementation:** Explicit empty branch.
- **Dependencies:** R16-F01.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Empty input yields valid plan with zero custom selectors.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F46 — Blocked page explanation links to the rule

- **Purpose:** A blocked page with no reason is indistinguishable from a network failure.
- **Functionality:** The block page states the rule category and offers an exception for that host.
- **User Benefit:** Fixable without a support thread.
- **Technical Implementation:** Category from the evaluation result.
- **Dependencies:** R16-F33.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Category present; exception action present.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F47 — Cosmetic policy applies to bundled assets too

- **Purpose:** A bundled selector that is unsafe would be injected forever.
- **Functionality:** Bundled cosmetic selectors are validated at build/test time by the same policy.
- **User Benefit:** No unsafe default ships.
- **Technical Implementation:** Test over the bundled asset.
- **Dependencies:** R16-F01.
- **Resource Impact:** Test-only.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** Every bundled selector is accepted or explicitly exempt with a reason.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F48 — No per-site cosmetic overrides

- **Purpose:** Considered and deferred: per-site selector lists multiply the configuration surface and the support burden.
- **Functionality:** Only the global custom list exists.
- **User Benefit:** Simpler model.
- **Technical Implementation:** No per-site storage.
- **Dependencies:** None.
- **Resource Impact:** None.
- **Privacy and Security:** Neutral.
- **Testing Requirements:** No per-site selector key exists.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Conditional (deferred, not rejected)

### R16-F49 — Browser failures are diagnosable

- **Purpose:** A blank in-app browser needs a cause.
- **Functionality:** The browser records a typed event for injection failure and interception error, with counts in diagnostics.
- **User Benefit:** Triage without reproduction.
- **Technical Implementation:** R10 event codes.
- **Dependencies:** R10-F03.
- **Resource Impact:** Bounded.
- **Privacy and Security:** No page URL in the event.
- **Testing Requirements:** Event codes present; no URL field.
- **Priority:** Low
- **Implementation Status:** Proposed
- **Feasibility:** Verified

### R16-F50 — Browser policy documentation

- **Purpose:** Injection, exceptions, blocking and privacy boundaries form a matrix.
- **Functionality:** `docs/quality/BROWSER_POLICY.md` states each rule; the tests reference it.
- **User Benefit:** Reviewable behaviour.
- **Technical Implementation:** Documentation plus the pure policy.
- **Dependencies:** R16-F01.
- **Resource Impact:** None.
- **Privacy and Security:** States what is never logged and never fetched.
- **Testing Requirements:** Every documented rule has a test.
- **Priority:** Medium
- **Implementation Status:** Proposed
- **Feasibility:** Verified

---

## Round 16 exit state

| Item | Value |
|---|---|
| Records | 50 (F01–F50) |
| Implemented in this round | **F01** `CosmeticSelectorPolicy` (pure policy, 20 tests) |
| Rejected by policy | **F35** (remote cosmetic lists), **F36** (automatic aggressive mode) |
| Proposed | 48 |
| Wired into the app | **0** — `BrowserContentBlocker` still filters with `isSafeCosmeticSelector` at the call site |
| Verified evidence | `tools/build-standalone.sh` → `SUMMARY passed=681 failed=0` before this round's tests |
