# Infinity evolution backlog (Part 28)

Each proposal carries the 15 required fields. Ordered by value ÷ risk. Nothing here authorises
silent production changes; every item needs approval and its own gates.

---
## EV-001 — Wire DNS response validation into the resolver  **[IMPLEMENTED 2026-12-06]**
1. **Problem:** upstream answers are only ID-checked (baseline B1/B2).
2. **Evidence:** `core/dns/DnsResponseValidator.kt` + 5 tests; `docs/audit/DNS_PRESERVATION_PLAN.md`.
3. **Explanation:** an on-path attacker with a matching ID can inject answers; question-echo and
   ancestry checks make trivial injection fail closed (SERVFAIL).
4. **Solution:** call validator in `UpstreamDnsResolver.resolve` before cache insert/return.
5. **Feasibility:** A (pure local).
6. **Permissions:** none.
7. **Dependencies:** none new.
8. **Cost:** zero.
9. **Privacy:** no new data leaves the device.
10. **Security:** strictly increases; adds small CPU cost (~µs per answer).
11. **Performance:** measured in benchmark test; budget < 1% of resolver time.
12. **Plan:** preference `validateUpstreamAnswers` default on; cache only validated answers.
13. **Test:** `dnsValidator_*`, plus resolver integration test with a fake upstream.
14. **Rollback:** flip preference.
15. **Expected improvement:** eliminates a class of forged-answer acceptance; measurable as
    "rejected answers" counter > 0 in the adversarial lab.

---
## EV-002 — Provider health and latency intelligence
- Problem: users cannot tell when their chosen DoH/DoT provider is degraded.
- Evidence: `UpstreamResult.latencyMs`, `ProviderFact` already modelled.
- Solution: EWMA latency + consecutive-failure counter per protocol/endpoint, surfaced in Settings
  next to the existing resolver picker; no automatic provider switching (would change behaviour).
- Feasibility A · Permissions none · Cost zero · Privacy local only.
- Test: unit test of EWMA/failure state machine.
- Rollback: additive UI only.
- Expected improvement: faster self-diagnosis of "internet slow" reports caused by a dead provider.

---
## EV-003 — On-device detection corpus and calibration
- Problem: detection accuracy is only measured on 24 samples; calibration table is a prior.
- Solution: opt-in private labelled corpus (user-reported good/bad) stored locally; weekly
  `DetectionMetrics` report; fit `CalibrationTable` when ≥100 scored samples exist.
- Feasibility A · Privacy: stays on device, export only by user action.
- Test: metrics unit tests + report generation test.
- Rollback: delete corpus preference.
- Expected improvement: replaces prior calibration with measured calibration.

---
## EV-004 — Room batching for DNS statistics
- Problem: one mutex-guarded DB write per query.
- Solution: bounded queue + periodic flush (250 ms) behind a preference.
- Test: throughput benchmark on JVM (pure batching logic) + device profiling.
- Rollback: preference off.
- Expected improvement: measurable write reduction; no change to counters exposed to UI.

---
## EV-005 — APK inspector with signature verification
- Problem: users install APKs they download; no inspection exists.
- Solution: SAF picker → AXML + risk assessor; for installed packages use
  `PackageManager.getPackageInfo(..., GET_SIGNING_CERTIFICATES)` to report signer digest and
  scheme version.
- Feasibility B · Permissions: none beyond SAF.
- Test: core parser tests + instrumented test with a known-signed APK.
- Rollback: feature flag.
- Expected improvement: actionable pre-install signal; never called "malware detection".

---
## Known gaps that stay gaps (deliberately)
- No DNSSEC validation, no TLS interception, no root features, no universal video-ad removal,
  no real-time packet capture of non-DNS traffic. Adding any requires a new approved design.
