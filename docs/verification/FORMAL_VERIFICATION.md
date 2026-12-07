# Formal verification of critical components (Part 17)

"Formal" here means: properties are stated as invariants, then **mechanically checked** where a
machine check is honest and affordable. No theorem-prover proof is claimed. Each row says exactly
which kind of evidence exists.

## Method

1. State the invariant in executable form (a test or a property assertion).
2. Exercise the implementation directly (not a model of it).
3. For unbounded-input properties use bounded exhaustive / randomised exploration with fixed
   seeds so failures are reproducible.

## Invariants and their evidence

| ID | Invariant (formal statement) | Form | Evidence |
|---|---|---|---|
| FV-1 | ∀ inputs i: `parse(i)` terminates and returns either a value or a typed failure; it never throws, never loops unboundedly. | bounded property test | `AdversarialLab.runDnsValidatorSuite`, `runUrlInspectorFuzz(400, seed 42)`, `runDomainUtilsFuzz(300, seed 43)`, `axmlParser_rejectsGarbageAndNeverThrows` |
| FV-2 | ∀ evidence sets E: `0 ≤ combinedConfidence(E) ≤ 0.99`; adding supporting evidence is monotone non-decreasing; adding contradicting evidence is monotone non-increasing. | property assertions | `evidenceMath_isMonotonicBoundedAndContradictionAware` |
| FV-3 | ∀ raw scores s ∈ [0,100]: `calibrate(s)` is monotone non-decreasing and `calibrate(100) ≤ 1`. | exhaustive sweep | `calibrationTable_isMonotonicAndNeverOverClaims` |
| FV-4 | ∀ scores: the confidence-band function is monotone (a higher score never yields a lower band). | exhaustive sweep | `confidenceBands_areMonotonic` |
| FV-5 | ∀ packets p with a forward or self-referential compression pointer, `validate(p)` rejects. No pointer is ever followed forward. | targeted cases + fuzz | `dnsValidator_*`, `pointer-loop-self`, `pointer-forward` |
| FV-6 | An automatic policy action is authorised only if: agent granted `canAutoBlock` ∧ band ∈ {HIGH, CRITICAL} ∧ ≥2 independent non-hypothesis supporting records ∧ contradiction ≤ 0.15. | decision-table test | `deterministicGate_requiresStrongMultiSourceEvidence` |
| FV-7 | A failing agent cannot change another agent's result or stop the coordinator; after 5 consecutive failures it is isolated. | state-machine test | `coordinator_*` tests |
| FV-8 | Rule precedence is total and deterministic: allow(exact) > allow(subdomain) > allow(wildcard) > block(exact) > block(subdomain) > safety-allow > feed(exact) > feed(subdomain) > feed(wildcard). | existing Gradle test | `AdShieldEngineTestSuite.testFilterRuleEngine_*` (baseline, not re-run here) |

## What is **not** formally verified

- The Android VpnService packet loop (depends on kernel/OS behaviour).
- TLS correctness of the DoH/DoT clients (delegated to OkHttp/Conscrypt).
- Multi-threaded interleavings of the resolver cache (bounded by synchronized blocks; reasoning,
  not proof).
- DNSSEC (not implemented).

Stating these as *not verified* is required by Parts 17 and 37; they must never appear as
"verified" in any report.
