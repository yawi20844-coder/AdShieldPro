# UI upgrade #2 — futuristic component system

**Date:** 2026-12-06 · **Suite:** `SUMMARY passed=58 failed=0`

## Design principle

The app should look like a 2026 security console **without** becoming a different app. So the
upgrade is a *component kit* built from what the project already has: the same palette tokens, the
same `RoundedCornerShape(18.dp)` cards, the same Material3 type scale. Nothing new was added to the
dependency list, no fonts, no image assets, no animation libraries.

Everything is `Canvas` + `animateFloatAsState` / `rememberInfiniteTransition`, which means it works
offline forever and adds a negligible amount to the APK.

## New components (`ui/components/FuturisticKit.kt`)

| Component | What it does | Why it is not decoration |
|---|---|---|
| `ConicHalo` | rotating rim sweep + 72 rim ticks + soft radial glow | draws **only** while protection is active — the motion means "connected" |
| `RiskGauge` | 270° arc with gradient sweep and endpoint dot | a gauge that **cannot wrap**: out-of-scale values clamp, so "off the scale" never renders as "zero" |
| `Sparkline` | trend line with gradient fill and latest-value marker | handles the two cases real data has: flat series (centres) and <2 points (baseline), never divides by zero |
| `BarMeter` | animated proportional bar | used where a bare number hides the ratio |
| `ScanLinePanel` | border with a travelling highlight | used only on panels representing **active** work |
| `StatusPill` | state chip with pulsing dot | state is stated in words as well as colour |
| `ThreatConstellation` | abstract node/edge graph, ≤24 nodes | relationship *shape*, explicitly labelled "not a map" |
| `SegmentedBar` | segmented mode selector | replaces ambiguous chip rows |
| `MetricReadout` | monospace technical value + label | instrument feel, tabular alignment |
| `AnimatedCount` | numbers that travel to their value | makes a counter read as measured |

## Where it was applied

- **Intelligence screen** — rebuilt hero: halo, scan-line panel, risk gauge, four metric readouts,
  proportion bar, risk-history sparkline, status pills (ANALYSING / ATTENTION / MONITORING), and a
  **Threat constellation** panel.
- **Home** — `ConicHalo` added *behind* the existing shield (kept exactly as it was, including the
  rotating wire arcs and the tap-to-toggle behaviour), active only while connected.
- **Statistics** — new metrics strip: blocked-ratio gauge, three monospace readouts, proportion bar
  and a sparkline over the existing `chartBuckets`.

## Correctness work that mattered more than the visuals

1. **Two imports would have broken the build.** `TextPrimaryDark` and `sp` were used but not
   imported in `IntelligenceScreen.kt`. Found by a symbol-audit script, not by eye.
2. **`chartBuckets.map { it.blockedCount }` did not compile** — `TimeBucketStat` exposes
   `blockedQueries`. Found by checking every field against its declaration.
3. **Canvas maths extracted to `core/presentation/KitGeometry.kt`** so it can run on the JVM. A NaN
   reaching a `DrawScope` renders as a silently blank layer on some Android versions — invisible in a
   screenshot review. `kitGeometry_producesFiniteCoordinatesForEveryComponent` asserts finite
   coordinates for every component across boundary and degenerate inputs (zero radius, zero count,
   empty series, NaN samples, single-point series).
4. **The JUnit shim lacked `Float` overloads** that real JUnit has. Added, so a test that passes
   here cannot fail on the Gradle build for a signature reason.

## Risk index (`core/presentation/RiskIndex.kt`)

A single 0..1 number, tested for the failure mode that matters:

- a **CRITICAL finding cannot be diluted** by 100 INFO findings (asserted);
- 20 INFO findings alone stay below 0.5;
- hostile-answer rejections add at most 0.15 and are **capped**, not linear;
- the caption never says "secure", "safe" or "protected" — those claims cannot be derived from
  findings. It says "quiet" / "watch" / "review needed" / "active concern".

## Still not compiler-verified

No Android SDK here. Static verification performed:
- brace/paren balance on all five edited files (all zero);
- symbol audit across every touched file (two real breakers found and fixed);
- every field access checked against its data class declaration (one real breaker fixed);
- no duplicate top-level declarations inside `ui/components`;
- no dependency added.

Remaining build risks are the usual Compose ones the compiler will name immediately: icon
availability (`ChevronRight`, `Security`, `ExpandLess/More` are all core `material-icons-extended`
category icons — this project already uses `Dns`, `VerifiedUser`, `Memory`, `Report`, so the set is
available), and `items(List<T>)` overload resolution.
