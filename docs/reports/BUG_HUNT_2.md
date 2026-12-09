# BUG HUNT 2 — build, DNS completeness, and the UI that had never been compiled

Scope: the two standing requests — *"100% complete working DNS and the UI"* and *"make possible
Android SDK"*.

Everything below was found **by making the code run**, not by re-reading it. The previous hunt
(BUG_HUNT_1) was static; this one had a real compiler, a real Android SDK and a real DNS wire
suite behind it, and it found defects that static review had missed four times over.

---

## 0. Why nothing had ever built

| Sev | Defect | Evidence |
|---|---|---|
| **Critical** | `gradle.properties` carried `-Djavax.net.ssl.trustStoreType=WINDOWS-ROOT`, present since the base commit `c0c34e6`. | Every Linux/macOS build died with `Could not initialize SSL context ... trustStoreType=WINDOWS-ROOT` before compiling a line. Gradle could not download one dependency. This single line made the project unbuildable on **any** non-Windows machine. |
| **High** | `gradlew` committed with mode `100644`. | CI exit 126, `Permission denied`, before Gradle started. |
| **High** | `android-actions/setup-android@v3` fails on the current runner image. | The SDK is already present at `$ANDROID_HOME`; the action was removed and the preinstalled SDK used directly. |

Repairing those three was necessary but not sufficient — see §2.

## 1. Defects in my own code, found only by a real compiler

| Sev | Defect | Why static review missed it |
|---|---|---|
| **High** | `MainActivity`: `intelligenceState` was collected inside `onCreate`'s `setContent` but consumed in `AdShieldMainApp` — a different composable scope. `Unresolved reference`. | The symbol exists and is spelled correctly; only scope is wrong. |
| **High** | `HomeScreen`: the intelligence entry card was wrapped in `item {}`, but the screen's root is a scrolling `Column`, not a `LazyColumn`. | It reads perfectly — `item {}` is idiomatic in this file's sibling screens. And because it sat in an `if`, the failure mode was not a crash but **a card that never renders**. `@Composable invocations can only happen from the context of a @Composable function` was the compiler's way of saying "that block does not exist". |
| **Medium** | 0x20 switch wiring: used `context.dataStore` (the property is `adShieldDataStore`), put a new state field in the wrong data class, and inserted a defaulted composable parameter in the middle of a non-default list. | Three separate one-line mistakes, all invisible without a compiler. |

**Honesty note.** I also *suspected* a severe bug in IPv4 UDP checksums and wrote the test to prove
it. The test passed — the suspicion was wrong and no code was changed. Recorded because "I looked
at this and it was correct" is a result worth keeping.

## 2. DNS completeness audit

The resolver was traced end to end: TUN packet loop → `IpPacketFraming` parse → `DnsPacketCodec`
parse → filter engine → upstream (DoH / DoT / UDP-TCP) → validation → cache → reply packet.

### Verified correct (tests written, all pass)

- IPv4 header checksum, IPv4 UDP checksum over the pseudo-header, IPv6 UDP checksum — each checked
  the way a kernel checks it: the ones-complement sum over pseudo-header + segment + checksum field
  must equal `0xFFFF`.
- Source/destination swap, port swap, payload round-trip.
- `readDomainName` returns `nextOffset` as "position after the name", captured **before** any
  compression jump — so TTL offsets are right even with compressed names.
- The TCP port-53 responder: SYN→SYN+ACK, length-prefixed payload→PSH+ACK, FIN→FIN+ACK.
- `resolveLiteralOrThrow` rejects hostnames instead of performing a lookup that would route back
  through our own tunnel and deadlock.
- Only the user-selected transport is used; encrypted DNS never silently downgrades to plaintext.

### Defects fixed

| Sev | Defect | Test |
|---|---|---|
| **High** | **Cache poisoning of good entries.** A second answer with a shorter TTL overwrote a cached answer that still had minutes left. Re-asking a question made responses *worse* than not asking. | `shorterNewAnswerNeverOverwritesALongerCachedOne` |
| **High** | **TTL from the first record only.** A CNAME with TTL 6000 in front of an A with TTL 30 pinned the alias for two hours — stale addresses served long after the real record expired. | `ttlIsTheMinimumAcrossTheAnswerSet_notTheFirstRecord` |
| **Medium** | **No QNAME 0x20.** The 16-bit transaction ID was the only spoofing resistance on the UDP path: ~1-in-65,536 per try, and a spoofer can try continuously. | `aSpoofedAnswerWithTheWrongLetterCaseIsDetected` |
| **Medium** | **Transient failures were cacheable.** SERVFAIL / FORMERR / REFUSED / NOTIMP could be stored and replayed, blackholing a domain for the whole TTL. | `servFailIsNeverCached`, `refusedAndFormErrAreNeverCached` |
| **Medium** | **A security switch that lied.** The answer-validation toggle wrote to a `@Volatile` field and was never persisted. After a restart the resolver ran with validation ON while the UI kept showing the user's choice to leave it OFF. | `setAnswerValidationEnabled` now writes DataStore; restored at startup |

New code: `core/dns/DnsCachePolicy.kt` (pure, deterministic, no clock) and
`DnsPacketCodec.randomiseQnameCase` / `answerEchoesQnameCase` / `extractMinAnswerTtlSeconds`.

### Still not verified

- **On-device runtime.** The APK is built and its manifest/dex inspected. The VPN has not run on
  real hardware here: end-to-end resolution through the tunnel, battery cost, per-app attribution
  and Always-On VPN interaction are **untested**.
- DoH/DoT against live upstreams: blocked in this environment; the code paths are exercised only
  through their pure functions.

## 3. CI defects (a build report you cannot trust is worse than none)

| Defect | Consequence |
|---|---|
| `./gradlew ... \| tee log \|\| true` | The step reported **success while the build was failing**, and produced no APK. Green runs that build nothing. |
| Error grep matched `> Task :app:...` | A **passing** build was annotated "Build failed". |
| `if-no-files-found: warn` on the APK upload | A missing APK was a warning, not a failure. Now `error`. |
| Kotlin stdlib missing from the run-time classpath in the DNS harness | `NoClassDefFoundError: kotlin/jvm/internal/Intrinsics` on the runner only. |

## 4. Verification

```
$ tools/build-standalone.sh
SUMMARY passed=69 failed=0          # was 59

$ tools/standalone/dns-harness.sh
DNS WIRE SUITE: 12 passed, 0 failed  # new suite, was 0
```

Android build (`android-build.yml`, GitHub-hosted runner with a real SDK):

```
DNS wire-format suite ............... success
Assemble debug APK .................. success
JVM unit tests ...................... success
Inspect the built APK ............... success
adshield-pro-debug-apk ...... 17,351,945 bytes
sha256:9118c356398bad28ddab06b93d44015193976d0443029fe3744bbbdcb58872b7
```

The SHA-256 above is the artifact digest GitHub recorded, not a locally computed value, so it can be
re-checked by anyone with the run.

## 5. Method note

Four of the defects in this report (§0 and §1) were **impossible to find by reading the source**.
They were found by giving the project a real toolchain and reading what it said. That is the
argument for the build infrastructure committed here: it is not scaffolding, it is the test.
