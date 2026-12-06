# DNS preservation and regression plan (Parts 3, 38.4, 39)

## Invariants that must hold at all times

| ID | Invariant | Enforced by | Regression test |
|---|---|---|---|
| DNS-1 | Only DNS (UDP/TCP 53) to the two virtual addresses enters the tunnel | `VpnService.Builder.addRoute(...32)` / `.../128` | manual on-device (Phase 2) |
| DNS-2 | Upstream sockets are `protect()`ed; app itself is disallowed | `bindVpnSocketProtectors`, `addDisallowedApplication` | manual |
| DNS-3 | Encrypted DNS never silently downgrades; failure ⇒ SERVFAIL | `UpstreamDnsResolver.resolve` | static review + unit test of validator |
| DNS-4 | Blocked responses preserve the query ID and question section | `DnsPacketCodec.buildBlockedResponse` | `AdShieldEngineTestSuite` |
| DNS-5 | Malformed/hostile packets never crash or hang the loop | codec + framing hardening | `AdversarialLab.runDnsValidatorSuite()` |
| DNS-6 | Upstream answers are validated (ID, question echo, pointer safety, ancestry) | **new** `DnsResponseValidator` | `CoreIntelligenceTest.dnsValidator_*` |
| DNS-7 | TC=1 ⇒ retry over TCP, never trust the partial answer | resolver + validator verdict | `dnsValidator_acceptsLegitimateResponseAndRejectsForgeries` |
| DNS-8 | Query attribution never fabricates a package name | `resolveDnsOwner` returns null on failure | code review |

## Integration order (each step reversible)

1. Add `DnsResponseValidator` (no call sites yet). ✅ *done in core, not yet wired.*
2. Wire validator into `UpstreamDnsResolver` behind `IntelligenceConfig.validateUpstreamAnswers`
   (default **on** for DoH/DoT, **on** for UDP/TCP). Cache only validated answers.
3. Add anomaly/CNAME taps that copy metadata out of the hot path (bounded queue, dropped when
   full) — the packet path must never await analysis.
4. Only after 1–3 pass: expose statistics and findings in Statistics/Settings.

## Rollback

Every step is additive and guarded by a preference. Reverting the preference restores the exact
baseline behaviour without touching the tunnel, the cache or the rule engine. The baseline files
`engine/dns/*` are otherwise untouched; if a defect appears, `git revert` of the wiring commit is
sufficient because the validator is a pure function with no state.

## What will *not* be done (explicit)

- No DNSSEC validation (a full validator + trust anchors is a separate subsystem; claiming it
  without implementing it is forbidden by Parts 3 and 37).
- No DoH3/QUIC resolver (would require replacing OkHttp transport).
- No TLS interception, no root CA installation.
- No change to the existing DoT hostname-verification logic.
