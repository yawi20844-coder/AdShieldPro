# Device smoke test — AdShield Pro v3.2.0

Run this checklist against the debug APK from a successful `android-verification` workflow before
creating a production-signed release. Record device model, Android version, build fingerprint,
APK run/commit, date, tester, and result for each row.

## Preconditions

- [ ] Physical device and emulator (or a second physical device) available.
- [ ] Android 10/API 29 or newer.
- [ ] No other VPN active; disable another app's Always-on VPN if present.
- [ ] Install the debug APK and record its version name/code.
- [ ] Device time and network connection are working.

## Core VPN lifecycle

| Check | Expected result | Result/evidence |
|---|---|---|
| Launch app | Home screen renders without crash; navigation tabs work | |
| Tap VPN start | Android VPN consent appears; notification permission follows consent | |
| Accept consent | Persistent foreground notification appears; status becomes Connected | |
| Browse normally | DNS resolution and HTTPS browsing work; no routing loop | |
| Pause from notification | Status becomes Paused; traffic still resolves through upstream | |
| Resume from notification | Status becomes Connected; filtering resumes | |
| Stop from app and notification | Tunnel closes; status Disconnected; service stops | |
| Revoke VPN from system settings | Status reports permission revoked; no stale Connected state | |
| Rapid Stop → Start | Replacement tunnel remains active; persisted active flag stays true | |
| Change IPv6 setting while connected | Tunnel reloads and status remains correct | |
| Change resolver/exclusions while paused | Tunnel reloads; status stays Paused; passthrough uses the new resolver | |
| Leave an idle DNS TCP connection | Peer receives FIN; no silent flow disappearance | |
| Add/remove app exclusion while connected | Tunnel reloads; excluded app bypasses VPN | |
| Switch Wi-Fi ↔ mobile data | Network label updates; DNS continues working | |
| Reboot with auto-start enabled | VPN restores if Android policy permits | |

## DNS and filtering

| Check | Expected result | |
|---|---|---|
| Resolve a normal domain | Valid answer; query logged if logging enabled | |
| Resolve a known blocked ad domain | Local NXDOMAIN or configured sinkhole; blocked counter increments | |
| Test a Playback Guard host | Allowed when not covered by a user custom block | |
| Add custom block rule | Applied immediately without VPN restart | |
| Add custom allow rule | Overrides bundled list block as documented | |
| Toggle custom rule | Targeted enable/disable applies immediately | |
| Import mixed valid/invalid text | Valid rules import; malformed lines ignored; feedback is accurate | |
| Import beyond 10,000-rule cap | Whole batch fails; no partial import | |
| Export and restore v3 backup | Rules, resolver, exceptions, and exclusions restore atomically | |
| Restore malformed backup | Restore fails before replacing existing rules/settings | |
| DoH, DoT, and UDP/TCP resolvers | Each configured protocol resolves successfully | |
| Invalid custom resolver | Rejected with feedback; previous resolver remains active | |
| Custom DoH with IPv6 literal URL | Connects without a system hostname lookup | |
| Custom DoH with AAAA-only hostname | Bootstrap succeeds over AAAA; no plaintext DNS fallback | |
| Block all encrypted upstreams | Query returns SERVFAIL; system plaintext DNS is never queried | |

## Browser, updater, privacy

| Check | Expected result | |
|---|---|---|
| Open browser content blocker | Cosmetic filtering applies where supported | |
| Disable cosmetic filtering | Injected CSS is removed and observer disconnects without reload | |
| Add invalid cosmetic selector | Rejected with feedback | |
| Check for updates | No false update prompt; failures show honest feedback | |
| Export custom rules | Exported text appears; read/export failure is shown without closing the dialog | |
| Import malformed rules | Import error is shown and the dialog remains open for correction | |
| Verify package visibility | Launcher apps appear; no `QUERY_ALL_PACKAGES` permission | |
| Disable detailed DNS logging | New detailed logs stop; aggregate counters continue | |

## Sign-off

- [ ] All required rows passed on both test targets.
- [ ] No crash, ANR, DNS loop, stale Connected status, or unexpected bypass observed.
- [ ] Evidence attached to the release issue or stored with the release record.
- [ ] Reviewer approved the signed release workflow run.
