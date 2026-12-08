# AdShield Pro v2.2.5 — Google Play Console Release Checklist

Use this checklist before submitting the signed `AdShield-Pro-<tag>.aab` (`com.adshield.pro`) to Google Play Production or Closed Testing tracks. Create that artifact through the `production-release` workflow described in `docs/RELEASE_RUNBOOK.md`; do not upload the temporary CI-key build from `android-verification`.

---

## 1. Google Play `VpnService` Policy Compliance

- [x] **Core Functionality:** The app's primary purpose is device-wide DNS privacy, tracker protection, and malicious domain filtering using a local `VpnService` interface.
- [x] **Explicit User Consent:** `VpnService.prepare(context)` is invoked on user interaction before starting `AdShieldVpnService`.
- [x] **No Undisclosed Traffic Tunneling:** Only virtual DNS server IPs (`10.215.173.2/32`, `fd00:ad5:1e1d::2/128`) are routed through the local TUN descriptor.
- [x] **No Root Certificate / HTTPS Interception:** The app never installs a user/system CA certificate and never decrypts third-party HTTPS traffic.
- [x] **Play Console Declaration:** In **App Content -> VPN Service**, declare that `VpnService` is used locally on-device to filter DNS queries and encrypt upstream DNS via DoH/DoT.

---

## 2. Android 14 / 15 Foreground Service (`FOREGROUND_SERVICE_SPECIAL_USE`) Declaration

- [x] Manifest declares `android.permission.FOREGROUND_SERVICE` and `android.permission.FOREGROUND_SERVICE_SPECIAL_USE`.
- [x] `<service android:name=".service.AdShieldVpnService" android:foregroundServiceType="specialUse">` includes `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="local_dns_ad_and_tracker_filtering_vpn" />`.
- [ ] In Play Console **App Content -> Foreground Service Permissions**, submit the video walk-through showing the persistent notification ("AdShield Pro Active") and how the user can Pause or Stop the VPN directly from the notification or main dashboard.

---

## 3. Scoped Package Visibility

- [x] `QUERY_ALL_PACKAGES` is not declared. A launcher `<queries>` entry provides only the visibility needed for per-app VPN exclusions and launchable-game discovery.
- [x] Installed package names are never transmitted off the device.
- [ ] Confirm in Play Console that the launcher visibility use case and the per-app VPN exclusion UI satisfy package-visibility policy for the release.

---

## 4. Free App Pricing

- [x] AdShield Pro is free and has no in-app purchases, subscriptions, or billing verifier.

---

## 5. Honest Store Listing & Marketing Compliance

- [x] Do **not** claim "100% ad blocking in all apps".
- [x] Clearly disclose that YouTube, Facebook, TikTok, and some streaming platforms multiplex video advertisements through first-party content servers and cannot be completely blocked by DNS filtering alone.
