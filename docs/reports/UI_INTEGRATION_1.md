# UI integration #1 — intelligence surface inside the existing app

**Date:** 2026-12-06 · **Suite:** `SUMMARY passed=52 failed=0`

## What was built

| File | Change | Risk |
|---|---|---|
| `ui/screens/IntelligenceScreen.kt` | **New** screen: findings, hostile-answer rejection toggle + counters, adaptive trust, agent audit trail, module health, research notes, proposals, receipt export | Additive |
| `core/presentation/IntelligenceText.kt` | **New** view-model-free text layer so the *wording* is JVM-testable | Additive |
| `MainNavDestination` | One new enum value, explicitly **excluded** from the bottom bar | Low — bar code filtered so it stays exactly five tabs |
| `HomeScreen` | One optional parameter + one card in the existing list | Low — `onOpenIntelligence` defaults to `null`, so nothing changes if not supplied |
| `AdShieldViewModel` | Additive state flow + four functions | Low — separate flow; nothing existing modified |
| `MainActivity` | One route + state collection | Low |

## Interface continuity (Parts 30 / 41)

- Bottom navigation: still **exactly five** tabs in the original order. The bar iterates the enum,
  so the new destination is filtered out explicitly — this was a real bug risk caught during
  implementation.
- Palette: only existing tokens (`EmeraldPrimary`, `CyberCyan`, `PurpleAccent`, `WarningAmber`,
  `AlertRed`). No new colours.
- Shapes/typography: existing `RoundedCornerShape(18.dp)` cards and Material3 type scale, matching
  the neighbouring Home and Settings cards.
- No existing screen was restructured; no feature removed.

## Honesty rules enforced in the UI **by test**

`presentation_neverRendersBarePercentagesOrAlarmistVerdicts` and
`presentation_emptyStateAndTrustWordingStayHonest` assert that:

- a confidence number is always accompanied by its band and evidence counts;
- the words "malware" and "attacker" never appear for heuristic findings;
- the empty state says an empty list **is not evidence that a device is safe**;
- the trust line states immediate revocation and 7-day expiry;
- categorical claims are labelled as never acted on automatically;
- a rejected DNS answer is described as rejected (SERVFAIL), never as silently blocked.

## A bug I caught in my own integration

`exportEvidenceReceipts` first rebuilt each finding from its **card**, inventing `INFO` severity
and empty evidence. The resulting receipt would have been cryptographically valid and completely
dishonest — it would have proven nothing about what was detected. Fixed to keep the original
`Finding` objects, with `receipts_payloadBindsSeverityAndEvidenceCount` added so that severity and
evidence count are provably bound into the hash.

## What is NOT verified

**The Android app was not compiled.** No Android SDK or Gradle is available in this environment.
The Compose and ViewModel changes are statically checked (brace balance, every referenced symbol
traced to a real declaration, exact theme tokens, real API signatures) but **not compiler-verified**.

Specific risks a build will settle:
1. Compose `items(...)` overload resolution — `LazyListScope.items(List<T>)` requires the
   `androidx.compose.foundation.lazy.items` import (added).
2. `Modifier.weight` inside `Column`/`Row` lambdas — resolved via scope receivers (standard usage).
3. `Icons.Default.ChevronRight` / `Icons.Default.Security` availability in the Material icon set
   bundled with this project — both are core icons, but this is the one import most worth checking
   if the build fails.

If any of these fail, they are one-line fixes; the logic underneath is tested.
