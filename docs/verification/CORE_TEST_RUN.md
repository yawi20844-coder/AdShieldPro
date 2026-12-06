# Core verification run

**Command:** `tools/build-standalone.sh`
**Environment:** JDK 17+ runtime, Kotlin compiler 2.5.0, no Gradle, no Android SDK, no network.
**Date:** 2026-12-06

```
SUMMARY passed=35 failed=0
```

All 35 tests in `app/src/test/java/com/adshield/pro/core/CoreIntelligenceTest.kt` pass. The same
class runs under JUnit 4 in `./gradlew testDebugUnitTest` when the Android toolchain is present
(the standalone harness only supplies a source-compatible shim so the suite is executable
anywhere).

## Code auditor (CA-1 … CA-7)

`core/audit/CodeAuditor.kt` executes seven security-invariant rules against the real repository
files and is asserted by `codeAuditor_securityInvariantsHoldInRepository`:

| Rule | Invariant | Result |
|---|---|---|
| CA-1 | Encrypted DNS never downgrades to plaintext; SERVFAIL path present | PASS |
| CA-2 | Only the two /32 and /128 DNS routes enter the tunnel (no 0.0.0.0/0) | PASS |
| CA-3 | No deprecated crypto primitives (MD5/SHA-1/DES/RC4) in production code | PASS |
| CA-4 | Cleartext traffic and backup disabled in the manifest | PASS |
| CA-5 | The intelligence core performs no live networking | PASS |
| CA-6 | Upstream resolver sockets are protected from the tunnel | PASS |
| CA-7 | Optional agents are isolated; the DNS service does not depend on them | PASS |

## Scope of what this proves

- Every algorithm in `com.adshield.pro.core` compiles and behaves as asserted against labelled
  inputs, adversarial inputs and boundary values.
- Detection quality on the bundled 24-sample set meets the stated thresholds (0 false negatives,
  ≤10% false positive rate). **This is not a general accuracy claim** — the metrics layer flags
  the sample as below the 100-sample reporting bar, and that flag is itself asserted.

## Scope of what this does **not** prove

- Anything about Android runtime behaviour (tunnel, sockets, WorkManager, UI).
- Real-world detection rates.
- Performance on device.
- That the Android app builds — that requires Gradle + Android SDK and is recorded separately.
