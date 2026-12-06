# Prioritised roadmap (Parts 33, 35)

Ordering rule: a critical defect in an earlier generation is fixed before starting a later one.

## Generation 1 — Audit and foundation *(this cycle)*
- Baseline audit, DNS preservation plan, feasibility matrix, gate matrix. ✔
- Platform-free `core/` package with executable verification harness (`tools/build-standalone.sh`). ✔
- 35 core tests green. ✔ (evidence: `docs/verification/CORE_TEST_RUN.md`)

## Generation 2 — DNS reliability and security
- Wire `DnsResponseValidator` into `UpstreamDnsResolver` (preference-gated). ○
- Tap DNS metadata into a bounded ring buffer for anomaly analysis. ○
- Provider health: consecutive failures, latency EWMA, surfaced in Settings. ○
- Device regression matrix: IPv4-only / dual-stack / captive portal / Private DNS on. ○

## Generation 3 — AETHER advertising & tracker intelligence
- Extend `AetherPlaybook` corpus from the existing blocklists; measurement card on Statistics. ○
- CNAME cloaking findings in the app with per-site allowlist. ○

## Generation 4 — Malware, phishing, fraud
- `ThreatEngine` on every uncached query (cheap path only), evidence stored for incidents. ○
- Scam URL checker UI (paste/share intent) using the same engine. ○

## Generation 5 — APK and application security
- APK picker (SAF) → `BinaryXmlParser` + `ApkRiskAssessor` + signature verification via
  `PackageManager` on installed packages. ○

## Generations 6–15
See `docs/evolution/EVOLUTION_BACKLOG.md`; each item is scored by value ÷ risk before starting.
