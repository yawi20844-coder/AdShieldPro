# Traceability matrix (Part 43, Part 26)

For every shipped capability: requirement → threat/weakness addressed → verification → result.
"Result" is only filled from an executed run; pending items say so.

## Core intelligence (verified in this repository)

| Requirement | Weakness addressed | Verification | Result |
|---|---|---|---|
| P3 DNS response validation | forged/malformed answers, cache poisoning, rebinding | `adversarialLab_allInvariantsHold`, `dnsValidator_acceptsLegitimateResponseAndRejectsForgeries` | PASS (40/40 suite green) |
| P3 DNS anomaly detection | beaconing, tunneling, DGA, volume spikes | `anomalyDetector_findsBeaconingButRefusesThinEvidence`, `anomalyDetector_detectsTunnelingIncludingKnownCdnExemption`, `anomalyDetector_rebindingAndNxdomain` | PASS |
| P8 CNAME cloaking | first-party tracker deception | `cnameAnalyzer_detectsCloakingAndAttributesVendor` | PASS |
| P5 phishing/URL analysis | credential lures, userinfo tricks, punycode | `urlInspector_detectsRealPhishingStructures`, `threatEngine_separatesPositivesFromNegatives` | PASS on 24-sample labelled set (explicitly below the 100-sample reporting bar) |
| P5 typosquatting | lookalike brands, homoglyphs | `typosquat_detectsEachTechniqueAndIgnoresOfficialDomains`, `homoglyph_skeletonFoldsConfusablesWithoutBreakingDigits` | PASS |
| P7 financial fraud corpus | bank/wallet impersonation | included in threat-engine labelled set (BPI, GCash, coinbase lures) | PASS |
| P6 APK static analysis | malicious capability profiles, exported components | `axmlParser_extractsSecurityRelevantManifestFacts` (fixture cross-validated by androguard), `apkRiskAssessor_flagsDangerousCombosAndCleartext` | PASS |
| P12 multi-agent system | unaudited automation | `coordinator_mergesDeduplicatesAndIsolatesFailures`, `coordinator_isolatesAgentAfterRepeatedFailures`, `deterministicGate_requiresStrongMultiSourceEvidence`, `conflictResolver_prefersObservedEvidence` | PASS |
| P19 crypto agility | deprecated primitives, key debt, PQ exposure | `cryptoInventory_flagsDeprecatedAndPlansMigration` | PASS |
| P20 supply chain / SBOM | vulnerable dependencies, license risk | `sbomEngine_parsesCatalogMatchesAdvisoriesAndComparesVersions` | PASS |
| P24 adversarial lab | parser robustness | `adversarialLab_allInvariantsHold` (DNS fuzz, URL fuzz, domain fuzz, boundary) | PASS |
| P25/P31 measurable detection | unmeasured accuracy claims | `DetectionMetrics` + notes forcing "insufficient data" | PASS (mechanism); accuracy report pending a 100+ sample corpus |
| P29 event orchestration | uncorrelated noise, unauthorised responses, one bad subscriber killing delivery | `eventBus_correlatesDeduplicatesAndPrioritises`, `eventBus_isolatesFailingSubscribersAndEnforcesResponsePolicy` | PASS |
| P25 prediction | fabricated trends from noise, false precision | `prediction_refusesToReportATrendFromNoise`, `prediction_detectsARealTrendAndRefusesThinHistory`, `prediction_reliabilityEstimateKeepsIntervalsHonest` | PASS |
| P26/27 static audit automation | undocumented regressions | `codeAuditor_securityInvariantsHoldInRepository` (CA-1…CA-7) | PASS |
| P16 evidence provenance | unattributed conclusions | `evidenceMath_*`, `Finding.observedCount/derivedCount/hypothesisCount`, `toJson()` | PASS |

## Pending integration (explicitly not complete)

| Requirement | Blocker | Next gate |
|---|---|---|
| DNS validator active in the running resolver | needs Android wiring + device run | G5/G9 |
| Threat findings surfaced in UI | needs UI composition in existing screens | G10 |
| APK picker + signature verification | needs SAF + PackageManager integration | G5 |
| On-device performance numbers | no device/emulator in this sandbox | G8 |

## MASVS/MASTG mapping (Part 26)

Primary reference: OWASP MASVS v2 / MASTG. Mapping is indicative; no certification is claimed.

| MASVS control | Project evidence | Status |
|---|---|---|
| MASVS-STORAGE-1 (no secrets in storage) | DataStore holds no credentials; Keystore not yet used for app secrets | partial — audit in AUDITOR agent |
| MASVS-CRYPTO-1 (proven crypto) | `CryptoInventory` audits algorithms, keys, rotation | implemented (inventory), enforcement pending |
| MASVS-NETWORK-1 (secure transport) | DoH/DoT fail-closed; validator hardens answers | implemented |
| MASVS-NETWORK-2 (pinning where appropriate) | not implemented (deliberate: user-selectable DNS operators, pinning would break provider changes) | documented decision |
| MASVS-PLATFORM-1 (component exposure) | `ApkRiskAssessor` exported-component analysis for any APK | implemented for analysed APKs |
| MASVS-PLATFORM-2 (WebView safety) | in-app browser restricts JS per user setting, no file access | existing behaviour, review pending |
| MASVS-RESILIENCE-1 (tamper detection) | AUDITOR agent scope defined; runtime self-check pending | pending |
| MASVS-PRIVACY-1 (data minimisation) | DNS logs optional, retention-bounded, no analytics SDK | implemented |
