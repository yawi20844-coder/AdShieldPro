# Feature acceptance gates (Parts 34, 39, 40)

Every feature row must show all applicable gates before being called COMPLETE.
`✔` = evidence exists in repo · `—` = not applicable · `○` = pending (not complete).

| Feature | 1 Req | 2 Feas | 3 Arch | 4 Impl | 5 Integ | 6 Tests | 7 Sec/Priv | 8 Perf | 9 Compat | 10 UX | 11 Docs | 12 Regr |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| DNS response validator (core) | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ |
| Domain/URL/phishing engine (core) | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ |
| Typosquat/homoglyph engine | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ |
| CNAME cloaking analyzer | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ |
| DNS anomaly detector | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ |
| APK binary-manifest parser | ✔ | ✔ | ✔ | ✔ | ○ | ✔ (cross-validated) | ✔ | ✔ | ✔ | ○ | ✔ | ✔ |
| APK risk assessor | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ |
| Multi-agent coordinator + gates | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ |
| SBOM + advisory matching | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ |
| Crypto/PQ inventory | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ |
| Detection metrics/calibration | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ | ✔ | ✔ | ○ | ✔ | ✔ |
| Adversarial lab | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | ✔ | — | ✔ | ✔ |

"Integ" stays ○ until each core module is wired into the Android app with a device-verified
regression run; "UX" stays ○ until the surface is shown in the existing screens.

## Gate definitions used for sign-off

G6 requires an actual run whose summary line is quoted in
`docs/verification/CORE_TEST_RUN.md` (core) or Gradle output attached to the report (Android).
G8 requires a measured number on stated hardware; static reasoning is recorded separately as
*assessment*, never as a performance claim. G9 requires either an emulator run or an explicit
"not yet device-verified" label in the development report.

## Release-safety gate (Part 39)

No release unless: core suite exit 0 **and** `./gradlew testDebugUnitTest` green **and** signed
artifact produced with operator keys **and** this table shows no required gate ○.
