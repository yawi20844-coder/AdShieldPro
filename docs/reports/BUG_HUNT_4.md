# Bug hunt #4 — the cache hit that never expires, and two invariants that were not enforced

**Date:** 2026-12-09 · **Branch:** `arena/7e6f42dc-adshieldpro` · **PR:** #8
**Base:** `329a997` · **Prior report:** [`BUG_HUNT_3.md`](BUG_HUNT_3.md)
**Method:** adversarial property testing against the compiled core (JDK 17 + Kotlin 2.0.21), driven
by two purpose-built harnesses, with every finding reduced to a minimal byte-level reproduction
before a fix was written.

**Verification on the fixed tree**

| Gate | Result |
|---|---|
| `tools/build-standalone.sh` | **447 / 447 PASS** (was 439; +8 new tests) |
| `tools/standalone/dns-harness.sh` | **42 / 42 PASS** (was 34; +8 new tests) |
| `verify_room_migration.py 2 3` | **VALID** |
| `website-smoke.mjs` | **PASS** — 127 146 bytes, unique IDs, anchors, runtime, demo, reduced motion, recovery |
| `FuzzTtl.kt` (new, on the fix) | **80 078 checks, 0 throwables, 0 violations** |
| `Fuzz2.kt` (carried over) | 129 780 checks, 0 throwables, 3 low-severity findings (triaged below) |

**CI on `e157f14`** — all three workflows green on the push:

| Workflow | Result | Run |
|---|---|---|
| `core-verification` | **PASS** — the job's own `Assert suite result` gate rejects anything but `failed=0` | [`48469551594`](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48469551594) |
| `android-build` | **PASS** — DNS wire suite, Room migration vs real SQLite, JVM unit tests, debug + release APK, APK inspection | [`48469551547`](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48469551547) |
| `android-verification` | **PASS** — unit tests, lint, `assembleDebug`, `assembleRelease` | [`48469551588`](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48469551588) |

---

## 1. High — a cache hit hands the client the *original* TTL, so a popular name never expires

**File:** `engine/dns/UpstreamDnsResolver.kt` (cache-hit path) · **Fix:** `DnsPacketCodec.ageResponseTtls`

### What was wrong

The resolver cache stores the upstream response bytes verbatim and, on a hit, rewrites only the
transaction ID and the question's letter case:

```kotlin
val cached = dnsCache.get(cacheKey)
if (cached != null && cached.expiresAtEpochMs > now) {
    val rewritten = DnsPacketCodec.rewriteTransactionId(cached.wireResponse, query.transactionId)
    val restored  = DnsPacketCodec.restoreQuestionCase(rewritten, query.rawPayload)
    return restored                                   // <-- TTL still says 300
}
```

Nothing decrements the record TTLs. A forwarder that does this restarts the client's TTL clock on
**every** hit. A name looked up more often than its TTL expires therefore never expires anywhere
downstream.

### Why it matters

This is the cache-poisoning window, inverted. If a host is re-pointed — the ordinary reason TTLs
exist — every client behind this app keeps resolving to the **old** address for as long as traffic
continues, not for the TTL. Worse, it makes the app's own `DnsCachePolicy` cap meaningless: the
resolver forgets an entry after at most 30 minutes, but has already promised the client up to a
week. It is invisible in testing because a single lookup is correct; only sustained traffic shows
it, which is exactly the pattern that hides in production.

### Proof

Reduced to a byte-level reproduction against unmodified `HEAD`:

```
Upstream sent TTL=300

PRE-FIX cache-hit expression:
  -> client receives TTL=300   <-- unchanged: client's clock restarts at 300s

FIXED cache-hit expression (100s later):
  -> client receives TTL=200   <-- remaining lifetime
```

On the pre-fix source the fixed test suite fails 5 of 8 cases (`expected <200> but was <3222011905>`
— the un-awaited read lands on bytes that are not a TTL), and on the fixed source all 8 pass.

### The fix

`DnsPacketCodec.ageResponseTtls(response, elapsedSeconds)` walks the response and subtracts elapsed
whole seconds from each record TTL, floored at **0**. RFC 2181 §8: TTL 0 means "valid for this
transaction only", which is precisely right at end of life. Deliberate properties:

- **The ANSWER section is aged.** A negative answer (NXDOMAIN / no answers) has no answer records,
  so its **AUTHORITY** section is aged instead — that is where the SOA's negative-cache lifetime
  lives (RFC 2308). Getting this backwards would leave negative caching permanently un-ageable.
- **The OPT pseudo-record (type 41) is never touched.** Its "TTL" field carries the extended RCODE
  and flags. Ageing it would silently turn an EDNS failure into `NOERROR`. This is pinned by test
  `optPseudoRecordTtlIsLeftAloneBecauseItCarriesTheExtendedRcode`.
- **Hostile input returns the packet unchanged, never partially patched.** A truncated record, a
  header whose counts lie, or an implausible record count (> 4096) is not one whose TTLs can be
  trusted to be where the function thinks they are. It does not throw: this runs on the DNS hot
  path.
- **Zero elapsed returns the same instance** — no allocation on the common path when a hit is
  served in the same second it was stored.
- The cached bytes are **not** mutated. The next hit needs the full remaining lifetime, so the
  original `storedAtEpochMs` stays authoritative.

`CachedDnsEntry` gained `storedAtEpochMs` (single constructor site, verified by grep), and the hit
path subtracts `(now - storedAtEpochMs) / 1000`, clamped to `Int.MAX_VALUE`.

### Tests

`app/src/test/java/com/adshield/pro/dns/CachedTtlAgeingTest.kt` — 8 tests, registered in **both**
`TestSuiteRunner` and `DnsTestRunner` so the main suite and the DNS harness keep them.

---

## 2. Low — `ThreatEngine.riskScore` accepts out-of-range evidence weights

**File:** `core/.../ThreatEngine.kt` (`riskScore`) · **Source:** `Fuzz2.kt` (§19), 308 hits

`EvidenceRecord.weight` is documented `0..1` but nothing enforces it. A negative weight produces a
negative breakdown contribution (e.g. `-0.5` → `-27` points); an enormous one overflows to
`2147483647`. The **final score is still `coerceIn(0.0, 100.0)`**, so there is no escalation bypass —
this is a diagnostics-integrity issue in the breakdown the UI shows, not a safety hole.

**Status:** not fixed. Every weight in the codebase comes from a constant in `Evidence.kt`; the
out-of-range values only exist if a future caller invents one. Clamping input is cheap and would
make the documented contract real, but changing scoring arithmetic without a demonstrated
production caller is a worse risk than the defect. Recorded here; recommend clamping
`e.weight.coerceIn(0.0, 1.0)` at the top of the loop if a caller ever computes a weight.

## 3. Low — malformed-URL evidence carries an empty subject

**File:** `core/intel/UrlInspector.kt` (`structuralEvidence`) · **Source:** `Fuzz2.kt`, 26 hits

For blank/whitespace input the subject is `parsed.raw.take(200)` = `""`, so the evidence record
cannot say *what* was malformed. Cosmetic traceability only; no scoring or decision reads it.

**Status:** not fixed. The honest replacement is a literal like `"(empty)"`, which is a UI string
change, not a correctness one. Recorded rather than churned.

## 4. Investigated and **dismissed** — resolver-validator whitespace

**Original claim (mine, `Fuzz2.kt`):** `ResolverConfigValidator` accepts a DoH URL with a trailing
newline that `DohEndpoint.isValidUrl` rejects.

**Retracted.** Re-reading the code shows `ResolverConfigValidator.validate` **trims before it
validates**, which is the correct hardening; my probe simply compared the untrimmed input against
`DohEndpoint.isValidUrl`. Independently, `UserPreferencesRepository.writeResolverConfig` trims all
four fields before persisting, so nothing whitespace-padded can ever reach the endpoint check. There
is no defect here. Recorded so it is not re-reported.

---

## Also round: the packet layer is byte-exact

`Probe3.kt` property-tests the framing the VPN loop depends on, over 6 000 generated packets:

- UDP and TCP × IPv4 and IPv6 build→parse round-trips; payloads of 0 / 1 / 512 / 1 200 / 4 000 /
  65 507 bytes;
- source/destination **address and port swaps** are exact, and the transport checksum is recomputed
  and independently re-verified against the pseudo-header;
- the IPv4 header checksum satisfies the ones-complement property;
- random payload/port/address substitutions never produce a packet that parses to something else.

**Result: PROBE3 PASS.** The one refusal (`buildTcpResponsePacket` throws for a 65 500-byte
payload) is correct: that payload cannot fit a TCP segment in a 65 535-byte IPv4 packet.

The new `FuzzTtl.kt` then fuzzed the *fix* itself: 40 000 structurally valid packets, 60 000
byte-mutated and truncated ones, and 45 pathological header combinations. Asserted properties: never
throws; when the output differs from the input, every targeted TTL equals `max(0, original −
elapsed)`, no untouched section is modified, no byte outside a target TTL field changes, and no TTL
ever *lengthens*.

**Result: 80 078 checks, 0 throwables, 0 violations.**

---

## Scope and evidence boundary

- **Reproduced locally:** the TTL defect and its fix (byte-level, before and after), the packet
  framing properties, and the two carried-over low-severity findings from `Fuzz2.kt`.
- **Not reproduced locally:** the Compose UI and the full Gradle build — AndroidX is not reachable
  from this sandbox (only npm/PyPI are). GitHub Actions remains the compile gate for anything
  outside the platform-free core.
- **Not fixed on purpose:** findings 2 and 3 above. Both are input-hygiene issues with no
  production caller that can supply the bad input; the honest engineering answer is to record the
  contract and the trigger, not to change scoring or UI strings for them.
- The fix touches the DNS hot path, so it was kept allocation-free on the no-change path
  (`elapsedSeconds <= 0`, or nothing left to age, returns the same instance).

## Files changed in this round

| File | Change |
|---|---|
| `engine/dns/DnsPacketCodec.kt` | `ageResponseTtls` + `TYPE_OPT` / `MAX_TTL_WALK_RECORDS` |
| `engine/dns/UpstreamDnsResolver.kt` | `storedAtEpochMs` on `CachedDnsEntry`; age on cache hit |
| `app/src/test/.../dns/CachedTtlAgeingTest.kt` | **new**, 8 tests |
| `tools/standalone/TestSuiteRunner.kt`, `DnsTestRunner.kt` | register the new tests |
| `tools/build-standalone.sh`, `tools/standalone/dns-harness.sh` | compile the new test file |
| `.github/workflows/core-verification.yml` | path filter for `app/src/test/java/com/adshield/pro/dns/**` |

`docs/reports/BUG_HUNT_3.md` was re-synced from the branch tip (the local copy was a stale
pre-commit draft, 111 lines behind) and is unchanged in substance.
