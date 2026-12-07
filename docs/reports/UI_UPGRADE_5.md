# UI Upgrade 5 (v2.3.0) — Structural "v5" Interface

Date: 2026-12-07 · Branch: `arena/660ff743-adshieldpro` · Version: 2.3.0 (versionCode 20300)

## Scope

User direction: upgrade the UI to a "v5" generation — *advanced/future-facing in
structure, scrolling, and texture*, explicitly **not** a palette change. The
Material3 color scheme is untouched; everything below changes how content is
presented and how the app moves.

## What was built

### 1. `ui/components/V5Kit.kt` (new, zero new dependencies)

- **`AuroraBackground`** — static four-blob radial wash drawn over the theme's own
  `background` color using `primary/secondary/tertiary` at ≤0.16 alpha. Luminance
  gate: `boost = 1f` on dark backgrounds, `0.5f` on light so the wash never turns
  into fog. Drawn once per composition — no idle frame cost.
- **`Modifier.v5Entrance(order, stepMs = 55L)`** — one-shot staggered entrance:
  alpha 0→1 with an 18 dp upward settle over 380 ms (`FastOutSlowInEasing`),
  delayed `order × 55 ms`. Implemented with `composed` + `LaunchedEffect`; replays
  only when the composition is recreated (tab re-open), never while idle.
- **`V5SectionHeader(title, subtitle?, accent)`** — the shared hierarchy marker:
  4 dp gradient tick bar + title (`titleMedium/SemiBold`) + optional subtitle
  (`labelMedium`).

### 2. Shell (`MainActivity.kt`)

- **Aurora behind the whole scaffold**: root `Box` → `AuroraBackground` →
  `Scaffold(containerColor = Color.Transparent)`. Every transparent screen surface
  now sits on the textured wash instead of a flat fill.
- **Animated tab transitions**: `AnimatedContent` around the destination `when`
  with a directional cross-slide — forward tabs enter from the right, backward
  from the left (`slideIn/OutHorizontally`, 1/12 width offset, 340 ms
  `FastOutSlowInEasing`) cross-faded (in 280 ms / out 150 ms).
- **Nav bar**: 1 px gradient hairline above the bar + springy icon scale
  (`animateFloatAsState`, `DampingRatioMediumBouncy`, 1.0 → 1.15 on selection).

### 3. Home (`HomeScreen.kt`)

- **Pull-to-refresh**: root wrapped in `PullToRefreshBox(isRefreshing =
  isUpdatingFilters, onRefresh = onTriggerFilterSync)` (`@OptIn(ExperimentalMaterial3Api)`).
  `triggerManualFilterUpdate` already guards re-entry, so a second pull while
  syncing is a no-op. Content lambda is `BoxScope`; the scrollable `Column`
  stays as-is.
- **Staggered entrance cascade**: `.v5Entrance(0..9)` on the ten top-level
  sections (header → hero → stat rows → optimizer → intelligence → chart →
  protection mode → resolver → disclosure).
- Chart header converted to `V5SectionHeader`.

### 4. List motion (`animateItem()`)

Added to every **keyed** lazy item so insert/remove/reorder animates instead of
snapping (foundation 1.7 `Modifier.animateItem()`, stable — no OptIn):

| Screen | List | Key |
|---|---|---|
| Activity | session log | `it.id` |
| Filters | filter-list cards | `it.id` |
| Rules | custom rules | `it.id` |
| Settings | app allow/block list | `it.packageName` (Card gained a `modifier` param) |
| Optimizer | candidates + games | `it.id` / `it.packageName` |

Intelligence lists are unkeyed — skipped (animateItem without keys is not
meaningful).

### 5. Section headers

"Live top apps" (Activity) and the 7-day chart header (Home) now use
`V5SectionHeader`, establishing the accent-tick hierarchy marker.

## Constraints honored

- **No palette change** — only existing theme colors are used.
- **No new dependencies** — everything is foundation/material3/compose-animation
  already on the BOM (2024.11.00).
- **Idle cost ≈ 0** — aurora draws once; entrances are one-shot; no ambient loops
  (matches the FuturisticKit motion budget).
- Core test suites untouched; `tools/build-standalone.sh` compile list unchanged
  (UI screens compile in CI's `android-build` job).

## Version

`2.2.6 (20206)` → `2.3.0 (20300)` — tag `v2.3.0`, updater contract
`X*10000 + Y*100 + Z`.
