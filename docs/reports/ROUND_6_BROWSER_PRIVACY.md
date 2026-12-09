# Round 6 — Privacy browser guards and honest background sync

**Commit:** `8fb25b8` · **Verified:** core-verification 699 passing / 0 failing · android-verification success (unit tests + `lintRelease` + debug/release APKs) · android-build success

The browser had blocking, cosmetic filtering and tracker-parameter stripping. What it did not have
was an opinion about the *address* itself, and it accepted any download the page offered.

| # | Addition | Kind | Backing |
|---|---|---|---|
| R6-01 | `HomographDetector` — punycode decoding, mixed-script and confusable detection | core + tests | `BrowserPrivacyPolicyTest` |
| R6-02 | `UrlSchemePolicy` — HTTPS upgrade, `javascript:`/`data:`/`intent:` refusal | core + tests | `BrowserPrivacyPolicyTest` |
| R6-03 | `PopupPolicy` — gesture or same-site dialog passes, everything else blocks | core + tests | `BrowserPrivacyPolicyTest` |
| R6-04 | `DownloadGuard` — installers refused, archives flagged | core + tests | `BrowserPrivacyPolicyTest` |
| R6-05 | `BrowserSessionLedger` — bounded per-site block counts (200 hosts) | core + tests | `BrowserPrivacyPolicyTest` |
| R6-06 | URL guard wired into `shouldOverrideUrlLoading` | **live code** | `BrowserScreen` |
| R6-07 | Homograph notice on page start + gesture-aware popup blocking | **live code** | `BrowserScreen` |
| R6-08 | Download listener: refuses installers, hands the rest to Android | **live code** | `BrowserScreen` |
| R6-09 | `AutoUpdateSchedule` drives real WorkManager constraints from live battery/power state | **live code** | `FilterUpdateWorker` |
| R6-10 | Visible address notice with dismissal, instead of silent blocking | **UI** | `BrowserScreen` |

## What a user now sees

- Tapping a `javascript:` or `intent:` link does nothing except explain why. Plain `http://` is
  upgraded to `https://` and the upgrade is stated once.
- Visiting `xn--80ak6aa92e.com` shows the notice "This address only looks like apple.com: it is
  аррӏе.com from a different alphabet." — the decoded host is shown, not just claimed.
- A popup that opens without a tap is blocked and counted; a login window from a real tap or a
  page dialog still passes.
- A download of `.apk` / `.exe` / `application/vnd.android.package-archive` is refused inside the
  browser; a `.zip` is handed to Android with the warning kept on screen.
- Filter sync no longer runs on a fixed 6-hour schedule: battery saver or a battery below 15%
  doubles the interval and requires charging; mobile data stretches it to at least 24 hours.

## Bug found and fixed during verification

The punycode decoder required a `-` delimiter whenever any ASCII character was present, which
rejected every label encoded entirely in the extended part (`xn--e1afmkfd` → `пример`). Per
RFC 3492 only the part before the last `-` is basic; a label without a delimiter is decoded
entirely. Without the fix, all pure-Cyrillic and pure-Arabic lookalikes would have passed silently —
the exact case the feature exists for. Caught by `punycodeLookalikeOfATrustedSiteIsCalledOut`.

## Honest limits

- The confusable check compares against a fixed list of well-known names (banking, cloud, social).
  A lookalike of a site not on that list is reported only when one label mixes alphabets.
- `BrowserSessionLedger` records per-host counts on the device and nowhere else; there is no export
  and no upload, and the map is capped at 200 hosts.
- The download guard classifies by name and MIME type. It does not scan content and does not claim
  to; a `.pdf` that is really an exploit is out of scope for a rule-based check.
- No device run: the notice banner, the download refusal and the popup boundaries are
  compile-, lint- and unit-test-verified but not observed on hardware.
