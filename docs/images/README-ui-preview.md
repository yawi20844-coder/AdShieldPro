# About `ui-upgrade-preview.png`

**This is AI-generated concept art. It is not a screenshot of the app, and it does not represent
the current build.**

It exists to communicate a *visual direction* for review. Do not use it in a store listing, and do
not treat anything it shows as an implemented feature.

## Where the concept differs from the actual implementation

| Concept art shows | Reality in the app |
|---|---|
| Four bottom tabs: OVERVIEW / INVESTIGATE / INTEL / CONFIGURE | **Five original tabs, unchanged**: Home, Ad Blocker, Optimizer, Statistics, Settings |
| Brand header "SENTINEL" | The app is **AdShield Pro** (`com.adshield.pro`) |
| Findings like "Suspicious PowerShell Execution", "Unusual Outbound Connection", "New Admin User Created" | **Impossible to detect on Android.** These are desktop EDR telemetry. This app sees DNS metadata and APK files only; claiming otherwise would violate Parts 31/32/37. Real findings read like "Lookalike of GCash", "CNAME cloaking via tracker vendor", "Regular-interval beaconing pattern". |
| `/100` risk score with "SYSTEM SECURE" badge | The gauge is a **risk index** (0–100 of *evidence of harm*), deliberately never labelled "secure" — that claim cannot be derived from findings |
| A plain "THREAT LANDSCAPE" graph | "Threat constellation" — abstract nodes, explicitly labelled *not a map* |

## What was taken from the concept and implemented

- Per-finding **confidence bar** under each finding (adopted — see `FindingCard`).
- Severity dot + title + subtitle hierarchy.
- Monospace metric readouts with thin uppercase labels.
- Gauge with rim ticks and a glowing endpoint dot.

Everything else in the concept was rejected because it would either change the navigation the user
asked to preserve, or invent detection capability that does not exist.
