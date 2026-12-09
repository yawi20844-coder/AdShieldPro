# Round 3 — Integration of Rounds 1-2 into the running app

**Commit:** `601162ee` · **Verified:** core-verification (635 passing, 0 failing), android-build, android-verification

Rounds 1-2 added twenty tested cores that no screen called. Round 3 is the wiring round: ten
additions, each one reachable by a user, each one backed by a presenter that already has JUnit
coverage. The composables contain no decisions - they paint a result computed in `core/`.

| # | Addition | Where a user sees it | Backing core |
|---|---|---|---|
| R3-01 | Protection diagnosis banner | Home, above the shield | `ProtectionBannerModel` + `VpnCoexistenceAdvisor` |
| R3-02 | Per-source health grade + finding | Filters, on every source card | `FilterSourceHealthPresenter` + `ListHealthScorecard` |
| R3-03 | Weekly digest card | Activity, above the chart | `DigestPresenter` + `ProtectionDigest` |
| R3-04 | Searchable settings | Settings, top of the list | `SettingsSearchCatalog` + `SettingsSearchIndex` |
| R3-05 | Rule linting before save | Rules, Add/Edit dialog | `RuleLinter` |
| R3-06 | Quick Settings tile | Android Quick Settings | `QuickTileStateModel` (+ new `OFF` state) |
| R3-07 | List URL validation | Filters, Add Custom List | `FilterSourceValidator` |
| R3-08 | Permission explainer | About | `PermissionExplainer` |
| R3-09 | Redacted diagnostics copy | About | `ExportRedactor` |
| R3-10 | Digest sentence for compact surfaces | shared component | `DigestPresenter.oneLine` |

## Behaviour changes a user can notice

- **Home** now says *why* protection is off, and offers one action. When protection is running
  with no problem, the banner does not exist, so the previously shipped layout is unchanged.
- **Filters** shows `Health A · 96` per source, with the single most important finding underneath.
  An empty source, a failed sync, duplicates or a stale refresh date are named in plain language.
- **Add Custom List** refuses `http://`, bare IPs, local hosts and malformed URLs, with the reason
  shown inline, and normalises the URL that is saved. This is a deliberate tightening.
- **Activity** gains a "This Week" card that refuses to state a rate below 100 queries.
- **Settings** gains a search field over the controls that actually exist; unimplemented settings
  (quiet hours, per-app budgets) are deliberately not indexed.
- **Rules** disables *Save & Apply* when the typed rule is a TLD-wide block, a malformed domain or
  prose, and explains why under the field. Wildcard rules (this app's own syntax) are skipped
  rather than mis-flagged.
- **About** lists every declared permission with a purpose and risk tier, and copies a redacted
  diagnostics block (no domains, no history, no identifiers).
- **Quick Settings** shows `Protected / Paused / Preparing / Needs attention / Off` from the same
  runtime state the app uses. Tapping pauses or resumes; turning *on* opens the app because VPN
  consent cannot be requested from a tile.

## Tests added this round

`ProtectionBannerModelTest`, `FilterSourceHealthPresenterTest`, `DigestPresenterTest`,
`SettingsSearchCatalogTest` - all registered in the standalone suite and run by Gradle.

### Final verified state on `601162ee`

| Gate | What it runs | Result |
|---|---|---|
| `core-verification` | standalone suite, Kotlin 2.0.21 | **passed=635 failed=0** |
| `android-build` | `testDebugUnitTest`, `assembleDebug`, `assembleRelease` | **success** |
| `android-verification` | `testDebugUnitTest`, **`lintRelease`**, `assembleDebug`, `assembleRelease` | **success** |

Two real failures were caught and fixed during this round rather than hidden:

1. `DigestPresenter` declared `LinkedHashMap<Long, longArrayOf>()`, a type-name typo that broke
   compilation of the core suite. Fixed to `LongArray` and re-verified.
2. `lintRelease` (which only `android-verification` runs - `android-build` does not) failed on
   `TileService#startActivityAndCollapse(Intent)` with `StartActivityAndCollapseDeprecated`.
   The Intent overload is the only one available below API 34, so the branch is guarded by a
   version check and carries a documented `@SuppressLint`; deleting the branch would break the
   tile on Android 10-13, which is this app's whole supported range.

Because of (2), the per-round gate for every later round is: **all three workflows green**, not
just the two that build.

## What is still not proven

- **No device run.** The Compose changes are compile-verified, not screenshot-verified: layout of
  the new cards on a small screen, the tile's appearance in the Quick Settings editor, and the
  clipboard action have not been observed on hardware. That is the first task of Round 4's QA
  items and is listed as such.
- **The tile does not persist a "paused" expiry.** It mirrors state; a pause started from the tile
  has no countdown until the pause-until feature lands.
- **Search results are informational.** Tapping "Use" fills the query with the setting name; it
  does not scroll the owning screen to the control. Deep-link scrolling is Round 4 work.
