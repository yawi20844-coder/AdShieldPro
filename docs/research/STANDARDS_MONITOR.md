# Security research and standards monitor (Part 26)

Last reviewed: 2026-12-06. **No certification or compliance is claimed.**

## Primary mobile-security references

- OWASP MASVS v2.1 / MASTG — used as the verification vocabulary for
  `docs/specification/TRACEABILITY.md`. Controls referenced: STORAGE, CRYPTO, NETWORK, PLATFORM,
  RESILIENCE, PRIVACY.
- OWASP MASWE — weakness catalogue used to name findings (e.g. exported components, cleartext,
  weak crypto).
- Android Security Bulletins — monitored for platforms the app supports (API 29–36).

## Cryptographic standards to track (agility plan input)

| Standard | Purpose | Status in this app |
|---|---|---|
| FIPS 203 ML-KEM | PQ key encapsulation | not used; migration seam defined in `CryptoInventory` |
| FIPS 204 ML-DSA | PQ signatures | not used; APK signing depends on platform support |
| FIPS 205 SLH-DSA | PQ hash-based signatures | not used |
| RFC 8484 DoH / RFC 7858 DoT | encrypted DNS transport | implemented |
| RFC 4033–4035 DNSSEC | answer authentication | **not implemented**; not claimed |

## Traceability: requirement → weakness → test → result → remediation

| Requirement | Weakness | Test | Result | Remediation |
|---|---|---|---|---|
| Answers must not be trusted on ID match alone | forged/mismatched answers | `dnsValidator_*` | pass | validator wired behind preference |
| No deprecated crypto | MD5/SHA-1 usage | `cryptoInventory_flagsDeprecatedAndPlansMigration` | pass (detects) | migration plan per finding |
| No unmeasured accuracy claims | marketing drift | `DetectionMetrics.notes` asserts insufficiency messaging | pass | reporting bar = 100 samples |
| APK components not silently exposed | exported without permission | `apkRiskAssessor_flagsDangerousCombosAndCleartext` | pass | guidance in report |

## Update protocol

Research notes are appended with a date and a source; any change that affects a control above
must add or update a row here **and** a test or audit entry. Items that cannot be verified stay
listed as *monitoring*, not as capability.
