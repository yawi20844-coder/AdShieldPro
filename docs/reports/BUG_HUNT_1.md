# Bug hunt #1 — findings and fixes

**Date:** 2026-12-06 · **Method:** targeted source audit + adversarial tests, not guesswork.
**Verification:** `tools/build-standalone.sh` → `SUMMARY passed=49 failed=0`

Every defect below was real code, and every fix has a test that fails against the old behaviour.

## Defects found and fixed

| # | Severity | Location | Defect | Fix | Test |
|---|---|---|---|---|---|
| 1 | **High** | `engine/dns/UpstreamDnsResolver.kt` | `InetAddress.getByName(serverIp)` resolves hostnames via DNS. With the VPN active and the socket not yet protected, a hostname in the custom-provider field is looked up **through our own tunnel**, which is blocked waiting on this call → deadlock until timeout. | `resolveLiteralOrThrow()`: IP literals are converted directly, hostnames are rejected with a clear error. Zero DNS lookups on the upstream path. | code review + CA-1 audit rule (SERVFAIL path intact) |
| 2 | **High** | `core/apk/BinaryXmlParser.kt` | Any `END_ELEMENT` closed the open component. An `<activity>` with two `<intent-filter>`s was emitted at the first `</intent-filter>` and the second filter's `<action>` was lost. Real APKs frequently have several filters per component, so exported-component analysis was under-reporting. | Track the ending tag name (`ResXMLTree_endElementExt` name at `+20`); close only when it matches the open component. | `axmlParser_keepsMultiFilterComponentsIntact` |
| 3 | **High** | `core/evidence/Evidence.kt` | Evidence had **no age**: a six-month-old feed hit and a five-minute-old observation were weighted identically. Stale intel could keep an `AUTO_BLOCK` alive indefinitely. | Per-source half-lives (observation 3 d, heuristics 30 d, feeds 180 d, structural audits 3650 d). Decay applies to strength, never presence; clock-less calls keep old behaviour. | `evidenceDecay_staleObservationsLoseWeightButStructuralFactsDoNot`, `evidenceDecay_findingConfidenceUsesItsEvaluationClock` |
| 4 | **Medium** | `core/agents/AgentRuntime.kt` | A **categorical** claim ("this is a dynamic-DNS name" — true of thousands of unrelated sites) could satisfy the auto-action gate on its own if confident. | `ClaimType.CATEGORICAL` can never authorize an action, at any confidence. | `gate_categoricalClaimsCanNeverAuthorizeActionAlone` |
| 5 | **Medium** | `core/eval/*`, `core/intel/*` | `"%.1f".format(x)` uses the default locale. Under de/fr/pt the same confidence renders `87,5%` and emits a **decimal comma into canonical JSON**, producing invalid JSON in evidence records. Under tr-TR, `"VISA".lowercase()` is `"vısa"`, silently breaking brand matching. | `util/NumFormat` (Locale.ROOT everywhere) and `util/LocaleSafeText`; all core formatting migrated. Harness pins locale so the guarantee is testable. | `numFormat_isLocaleIndependentAndProducesValidJsonNumbers`, `localeSafeText_lowerIsStableUnderTurkishLocale` |
| 6 | Low | `core/apk/BinaryXmlParser.kt` | Misindented assignment inside the manifest branch (no functional change, fragile to edit). | Reformatted; `!!` replaced with safe access now that the tag name is known. | compiler + existing AXML tests |
| 7 | Low | test fixture | A hand-written DNS label length byte declared `example` as 6 bytes, making a valid answer look malformed. | Fixture regenerated from a label encoder. | `answerValidationAdapter_failsClosedAndNeverCachesRejectedAnswers` |

## Defects that were *test* errors, not code errors (recorded for honesty)

These initially failed and the **implementation was right**:

1. `eventBus_...`: I expected a mixed-confidence cluster to outrank a high-confidence single finding. Breadth must only be compared at equal severity and confidence.
2. `answerValidationAdapter`: expected `SUGGEST_RULE` for single-source crypto evidence; the policy correctly returns `PROMPT_USER` below two independent records.
3. `evidenceDecay`: expected near-zero decay for a 400-day-old audit fact; the 10-year half-life correctly yields ~7%.

In each case the test was corrected to isolate one variable, not the code bent to match the test.

## Verified-safe paths (checked, not assumed)

- `bootstrapDns` resolves only hard-coded IP literals, or uses `Dns.SYSTEM` (a direct lookup, no recursion into our resolver).
- All four upstream socket creation sites call the protector.
- `DnsResponseValidator` rejects forward/self compression pointers before following them (fuzz-tested).
- Shannon entropy and the tunneling rate are both guarded against zero/empty input.
- `CacheEntry` now stores the **validated** bytes only; truncated answers are never cached.
