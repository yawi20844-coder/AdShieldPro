# UI upgrade 6 — v2.3.2 Command Center

## Goal

Make v2.3.2 visibly newer without changing the app's security model or hiding existing controls.

## Changes

- Replaced the default bottom navigation with a floating, rounded command bar featuring animated
  selected icons, tinted active states, and a gradient surface.
- Introduced a cooler midnight/mint/cyan palette and larger Material shape corners while retaining
  the existing light theme.
- Renamed the Home header to **Protection Command Center** and added four quick actions: list sync,
  Intelligence, Optimize, and Updates.
- Refreshed Home statistic cards with accent gradients and borders.
- Added a **Protection Hub** header with live list/rule counts above the Blocklists, Rules, and
  Browser tabs.
- Added a Settings **Control Center** profile card summarizing the active resolver, filtering mode,
  and per-app VPN exclusions.

## Verification

- Android unit tests, release lint, debug APK, and release/R8 APK passed in
  [android-verification run 48222710800](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48222710800).
- DNS wire suite, Room migration check, unit tests, APK inspection, and packaging passed in
  [android-build run 48222710743](https://github.com/yawi20844-coder/AdShieldPro/actions/runs/48222710743).
- Serialized Room KSP schema export across debug/release variants to prevent intermittent empty
  schema files during combined lint/build verification.
