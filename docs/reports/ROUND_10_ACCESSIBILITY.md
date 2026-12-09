# Round 10 — Accessibility policies and the quiet-hours control

**Commit:** `e386edc` · **Verified:** core-verification 737 passing / 0 failing · android-verification success (unit tests + `lintRelease` + debug/release APKs) · android-build success

The app's status colours were chosen for looks, the browser toolbar was 40dp, three counters sat in
one Row regardless of font scale, and Round 9 shipped quiet hours with no way to turn them on.

| # | Addition | Kind | Backing |
|---|---|---|---|
| R10-01 | `ContrastCalculator` — WCAG luminance, ratio, readable foreground, push-to-target | core + tests | `AccessibilityPolicyTest` |
| R10-02 | `TouchTargetPolicy` — 48dp floor, growth with font scale, row padding | core + tests | `AccessibilityPolicyTest` |
| R10-03 | `FontScaleLayoutPolicy` — inline vs stacked, label line budget | core + tests | `AccessibilityPolicyTest` |
| R10-04 | `ScreenReaderLabels` — spoken sentences with plurals and comparisons | core + tests | `AccessibilityPolicyTest` |
| R10-05 | `ReducedMotionPolicy` — durations from animation scale and battery saver | core + tests | `AccessibilityPolicyTest` |
| R10-06 | `AnnouncementPolicy` — assertive/polite/none per event, silence on repeat | core + tests | `AccessibilityPolicyTest` |
| R10-07 | Protection banner: spoken description, live region, contrast-corrected title | **live code** | `ProtectionBannerCard` |
| R10-08 | Browser toolbar hit targets follow the font scale | **live code** | `BrowserScreen` |
| R10-09 | Telemetry counters stack instead of clipping at large font scale | **live code** | `BrowserScreen` |
| R10-10 | Quiet hours: a real control in Settings with three window presets | **UI + VM** | `SettingsScreen`, `AdShieldViewModel` |

## What changed for a user

- The banner's red/amber/cyan/green title is no longer painted straight onto the surface. Its
  contrast is measured against the current theme and the colour is pushed until it passes WCAG AA
  (4.5:1) — amber on a light surface was 1.8:1 and is now corrected rather than shipped.
- A screen reader hears "Protection paused. You are not protected right now." as one sentence
  instead of the title and detail separately, and a protection-change banner is announced
  assertively while a counter banner is polite.
- Icon buttons in the browser toolbar grow from 48dp to 59dp at a 1.6x font scale; the three
  telemetry counters move to a three-line column instead of clipping the third one.
- Settings › Quiet hours now has a switch and three one-tap windows (22:00–07:00, 23:00–08:00,
  21:00–06:00), with the current window spelled out and the promise that protection-critical alerts
  still arrive.

## Verified numbers, not adjectives

`ContrastCalculator.ratio(black, white) = 21.0`; amber `#FFB300` on white measures **1.79:1**
(fails even the 3.0 large-text threshold) and is reported as such by a test, not by prose.

## Honest limits

- `ReducedMotionPolicy` is tested but has **no caller yet**: there is no animation in the panels it
  would govern, and adding a decorative one just to use the policy would be the wrong trade.
- The quiet-hours control sets a window; it does not offer arbitrary times (presets only), and there
  is no per-alert override.
- No device run: the colour change, the announced banner and the large-font stacking are
  compile-, lint- and unit-test-verified, not observed with TalkBack or at 200% font on hardware.
