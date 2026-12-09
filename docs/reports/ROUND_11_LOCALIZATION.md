# Round 11 — Localization rules

**Commits:** `e3936b3` (round), `0ff3646` + `fd4e080` (fixes) · **Verified:** core-verification green
· android-verification success (unit tests + `lintRelease` + debug/release APKs) · android-build
success

The app formatted every count as "%d ads" and every timestamp as `MMM dd, HH:mm`, and asserted in its
own docs that Filipino translation was complete — which is fine until a Russian user sees
"5 реклама" or a Berlin user sees an American date order.

| # | Addition | Kind | Backing |
|---|---|---|---|
| R11-01 | `PluralCategory` — CLDR categories for English, Filipino, Romance, Slavic, Arabic, Hebrew, CJK | core + tests | `LocalizationPolicyTest` |
| R11-02 | `PluralFormat` — form selection with a fallback chain that never renders empty | core + tests | `LocalizationPolicyTest` |
| R11-03 | `LocaleTagNormalizer` — canonicalise `en_US` / `b+sr+Latn`, state support honestly | core + tests | `LocalizationPolicyTest` |
| R11-04 | `TextExpansionEstimator` — +35% for German, −40% for Chinese, with a layout verdict | core + tests | `LocalizationPolicyTest` |
| R11-05 | `DateTimeFormatPolicy` — date order, hour cycle and week start from the region | core + tests | `LocalizationPolicyTest` |
| R11-06 | `GraphemeText` — truncation that never splits a surrogate pair or a combining mark | core + tests | `LocalizationPolicyTest` |
| R11-07 | Spoken counts use the plural rule | **live core** | `ScreenReaderLabels` |
| R11-08 | Cleaning-history timestamps follow the region (12/24-hour, day or month first) | **live UI** | `OptimizerScreen` |
| R11-09 | Settings states the current language and how well the app speaks it | **live UI** | `SettingsScreen` |
| R11-10 | Browser notices truncate by code point | **live UI** | `BrowserScreen` |

## What is actually true now

- A Russian count of 21 renders as "21 ad blocked" — the singular form, because that is the rule;
  the test that asserted "1 ad blocked" for 21 was wrong and was corrected, not the code.
- `en_US`, `DE-de`, `fil_PH` and `b+sr+Latn` all canonicalise to `en-US`, `de-DE`, `fil-PH`,
  `sr-Latn`; an unknown tag falls back to English **and says so** instead of pretending.
- Support is stated in three levels — full (`en`, `fil`), layout-only (ten more), fallback — so the
  Settings line never claims a translation that does not exist.
- Truncating "😀😀😀" to two characters yields two emoji and an ellipsis, not a broken surrogate.

## Two real defects found by CI, fixed at the source

1. **`LocaleList.getOrNull` does not exist.** `Configuration.locales` is `android.icu.util.LocaleList`
   with `isEmpty` and `get`, not a Kotlin collection. Both call sites now guard explicitly. This was
   a compile failure caught by `:app:compileDebugKotlin` in `android-build` — the gate that exists
   for exactly this reason.
2. **The first Russian test was wrong, not the code** (21 takes the singular form). The expectation
   was corrected and the reason recorded in a comment.

## Honest limits

- The app has strings for English and Filipino. Ten other languages are *layout*-supported only:
  their text renders as English, which the Settings line states plainly.
- `TextExpansionEstimator` growth figures are published estimates, not measurements of this app's
  own strings; `GraphemeText` handles combining marks and surrogate pairs but is not a full UAX #29
  grapheme segmenter (no emoji ZWJ sequence or flag composition handling).
- No device run: the 12/24-hour switch and the RTL behaviour of the new rows are unobserved on
  hardware.
