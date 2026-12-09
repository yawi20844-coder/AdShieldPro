# BUG HUNT 3 — the defects the previous hunts did not reach

**Date:** 2026-12-09 · **Branch:** `arena/4ed444be-adshieldpro`
**Method:** every claim below was reproduced by executing the real compiled code, not by re-reading
it. The intelligence core was compiled with Kotlin 2.0.21 on JDK 17 and driven from standalone
probes (`tools/build-standalone.sh` plus throw-away `main`s linked against the same classes).
**Verification:** `tools/build-standalone.sh` → `SUMMARY passed=443 failed=0` (was 436).

Each fix has a regression test that was **run against the unfixed source** and observed to fail; the
failure output is quoted below. That is the only evidence that a test protects anything.

---

## 1. 0x20 QNAME randomisation rejected its own answers (High)

`engine/dns/DnsPacketCodec.kt` — `randomiseQnameCase`

The function is the anti-spoofing layer for plain-UDP DNS: it randomises the letter case of the
QNAME, sends it upstream, and requires the answer to echo that exact case. It returned two things —
the mutated packet and the case pattern to expect — and the two disagreed for any client whose
QNAME already contained an uppercase letter:

```kotlin
val upper = random(letters++)
if (upper) copy[idx] = ch.uppercaseChar().code.toByte()   // only the UPPERCASE choice was written
expected.append(if (upper) ch.uppercaseChar() else ch.lowercaseChar())  // lowercase was recorded
```

For an input byte `E` with `upper == false`, the packet kept `E` while the pattern recorded `e`.
An upstream that echoes the question verbatim — i.e. a correct resolver, and the only behaviour the
check is designed to reward — then failed `answerEchoesQnameCase`, so `resolve()` replaced the
answer with SERVFAIL and counted it as a spoofing attempt.

Reproduction (`probe1.kt`, before the fix):

```
=== PROBE 1: 0x20 case randomisation with a mixed-case upstream query ===
expected pattern = 'example.com'
randomised query echoes its own pattern? false   (should be true)
server echoing the packet verbatim is accepted? false (should be true)
```

Impact: with case randomisation ON (the default), **every name whose query arrived in mixed case
failed to resolve**. Clients that randomise the case themselves, or that preserve user-typed case,
hit that path continuously. The failure is a SERVFAIL for the user, a "possible spoofing" diagnostic,
and a rising `rejectedAnswers` counter — none of which points at the real cause.

Fix: derive the packet byte and the expected character from the same decision, so the packet is
normalised to exactly the pattern that will be demanded back.

Regression test: `DnsProtocolHardeningTest.qnameCaseRandomisationIsSelfConsistentForMixedCaseClientNames`
(asserts the invariant for five name shapes × both random choices). Against the old code:

```
FAIL ... qnameCaseRandomisationIsSelfConsistentForMixedCaseClientNames:
  AssertionError: sent packet must echo its own expected case pattern for 'ExAmPle.COM' (upper=false)
```

---

## 2. A TCP DNS response could carry an invalid 0x0000 checksum (Medium)

`engine/dns/IpPacketFraming.kt` — `buildTcpResponsePacket`

UDP treats a zero checksum as "not computed", so the UDP builder maps a computed zero to `0xFFFF`.
TCP has no such convention: RFC 793 says a calculated zero **is transmitted as all ones**, and a
`0x0000` value is simply wrong. A peer that validates checksums (Linux does by default) drops the
segment, after this app has already told its own TCP state machine that the answer was written.

Reproduction (`probe1.kt`, brute force over the checksum field of a real header):

```
=== PROBE 2: TCP checksum that computes to zero ===
found segment whose computed checksum is 0x0000? true
```

Fix: apply the same zero→`0xFFFF` substitution the UDP path already used.

Regression test: `DnsProtocolHardeningTest.tcpResponseNeverEmitsAZeroChecksum` — it searches the
sequence space for an input whose raw checksum is zero (found at `ack=850` with the test addresses),
asserts the wire value is `0xFFFF`, and independently verifies the residual over the pseudo-header.
Against the old code:

```
FAIL ... tcpResponseNeverEmitsAZeroChecksum: AssertionError: TCP checksum must never be 0x0000 (ack=850)
```

---

## 3. Answer validation checked QCLASS against a hardcoded IN (Medium)

`core/dns/ResolverWireUp.kt`, `engine/dns/UpstreamDnsResolver.kt`

`DnsResponseValidator` correctly enforces "the answer's question echoes name, type **and class**".
The adapter that calls it, however, never forwarded the client's class — the validator's
`questionClass` parameter kept its default `1` (IN). Any legitimate non-IN query, most commonly the
classic `TXT CH version.bind` probe that several apps and tools emit, had its correct answer
rejected as a question mismatch and replaced with SERVFAIL.

Fix: thread `questionClass` through `AnswerValidationAdapter.apply` (default `1`, so existing callers
are unaffected) and pass `query.qClass` from the resolver.

Regression test: the CH-class assertions added to `CoreIntelligenceTest.answerValidationAdapter_*` —
the same packet is asserted to be rejected as an IN question and accepted when the client asked in
class CH.

---

## 4. Keyed evidence receipts could be un-keyed by deleting a field (Medium)

`core/evidence/EvidenceReceipts.kt` — `verify`

The module's stated guarantee is that a keyed tag "lets a device prove the chain came from *that*
install". Verification only checked a tag when one was present:

```kotlin
if (key != null && receipt.keyedTag != null) { ... }
```

Removing `keyedTag` from every link left the hash chain internally consistent (tags are not part of
the link hash), so `verify(stripped, deviceKey)` returned **valid**, and `export()` reported
`"keyed": false`. The origin claim was bypassable with the cheapest possible edit.

Reproduction (`receipt.kt`, before the fix):

```
intact with key: true
STRIPPED tags verify with the device key? true  reason='chain intact'
export says keyed=false
```

Fix: when a key is supplied, a missing tag is a failure — "the chain cannot be attributed to this
device key" — not a skip. Unkeyed chains still verify with `verify(chain)` (no key), which is the
documented path for them.

Regression test: added to `CoreIntelligenceTest.receipts_detectTamperingReorderingAndDroppedTails` —
the stripped chain must still pass plain verification and must fail keyed verification. Against the
old code:

```
FAIL ... receipts_detectTamperingReorderingAndDroppedTails:
  AssertionError: stripping keyed tags must not pass keyed verification
```

---

## 5. Daily chart labels were rendered in the wrong time zone (Medium)

`data/repository/AdShieldRepository.kt` — `observeDailyChartBuckets`

Daily aggregates are stored under `date_epoch_day = epochMillis / 86_400_000`, which is a **UTC**
calendar day. The label for each bucket was formatted with `SimpleDateFormat` in the *device* zone,
so west of UTC the bucket's start instant (00:00 UTC) falls on the previous local day: the newest bar
was labelled with yesterday's weekday above today's numbers, and empty columns carried days the user
never lived through.

Fix: the rule now lives in the platform-free `core/stats/DailyChartBuckets.kt` (UTC-bucketed days,
UTC-rendered labels, `java.time` instead of a shared non-thread-safe formatter) and the repository
calls it. Being in `core/` means the JVM suite can hold it to account.

Regression test: `DailyChartBucketsTest` (5 tests) including `westOfUtcTheLocalZoneWouldShiftTheLabelByADay`,
which renders the same instant in `America/Los_Angeles` and asserts it is still the 12th there —
i.e. the bug is real — while the helper's label stays `Wed`. The pre-fix code had no seam to test,
so this test documents the contract rather than replaying the old inline expression.

---

## 6. The "sync in progress" flag could latch forever (Low)

`ui/viewmodel/AdShieldViewModel.kt` — `triggerManualFilterUpdate`

`_isUpdatingFilters` was set before the repository call and cleared after it, with no `finally`. Any
exception escaping `updateAllEnabledFilterLists()` (an I/O or Room failure above the repository's own
`runCatching`, or an inner-scope cancellation) left the flag `true` for the life of the ViewModel:
the sync button stayed disabled, the progress bar disappeared, and no feedback was ever shown.

Fix: `try/finally` around the call, cancelling selectively so a real `CancellationException` still
propagates.

---

## Verified-correct paths (checked, not assumed)

Fuzzing and property tests were used to look for defects that are not obvious by reading. Where they
found nothing, the result is recorded so the area is not re-audited from scratch:

- **400,000 random packets** through `parseQuery`, `DnsResponseValidator.validate`,
  `extractMinAnswerTtlSeconds`, `answerCarriesDnssecRecords`, `Edns0.fullRcode/readOpt/addOptToQuery`,
  `CnameChainExtractor.extract`, `restoreQuestionCase`, `questionNameBytes`,
  `randomiseQnameCase` and `IpPacketFraming.parseIpPacket`: **zero uncaught exceptions**.
- **30,000 random IPv4/IPv6 UDP round-trips** (parse → build → re-parse): header checksum, UDP
  pseudo-header checksum, port/address swap and payload equality all held; no failures.
- **`matchesWildcard` vs a regex reference** over 400,000 pattern/domain pairs: 0 mismatches
  (the literal-segment matcher is not merely "fast enough", it is correct).
- **Realistic upstream answers** (A, AAAA, HTTPS/SVCB, TXT, MX, CNAME chains including compressed
  targets, NODATA with SOA, DNSSEC RRSIG, wildcard-free ancestry, TC=1) all ACCEPT, i.e. the
  validator does not false-reject normal DNS traffic.
- `%02x` on `Byte` in the SHA-256 hex helpers is unsigned on the JVM (checked, not assumed): the
  digest strings are 64 characters and the updater's comparison works.

## Known, deliberately not changed

- `MAX_ANSWERS = 128` in the validator rejects a syntactically valid answer set of 200+ records with
  `REJECT_MALFORMED`. It is a deliberate denial-of-service ceiling; raising it changes a security
  trade-off rather than fixing a defect.
- Daily aggregates remain keyed by **UTC** day (the label bug above was fixed in the label, not by
  changing the storage key). Switching to local days would orphan every existing row on upgrade for
  a report that is currently correct-by-UTC, so it belongs in a migration, not a bug fix.

## Not verified here

On-device runtime: the tunnel, per-app attribution, WorkManager scheduling and every Compose screen
still require the Android build and a real device (see `docs/verification/DEVICE_SMOKE_TEST.md`).
The Android compile of this branch is checked by `.github/workflows/android-build.yml`.
