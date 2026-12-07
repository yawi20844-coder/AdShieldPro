# Android feasibility classification (Part 32)

Classification: **A** fully supported · **B** supported with limitations ·
**C** optional external service · **D** requires special privilege/root/device-owner ·
**E** not feasible under current constraints.

| Capability | Class | What is actually accessible | Constraint |
|---|---|---|---|
| DNS filtering of all apps | A | DNS packets to the tunnel | apps with own DoH/QUIC bypass the tunnel |
| Upstream answer validation | A | bytes from resolver | cannot detect on-path spoofing that also fixes IDs/questions |
| CNAME cloaking detection | B | CNAME records in answers | only for names the resolver sees |
| Tracker inventory per app | B | DNS names per UID | attribution unreliable for some apps; no payload inspection |
| APK static analysis (user file) | B | Storage Access Framework file | no dynamic analysis; signature check needs app's own PackageManager |
| Installed-app permission audit | A | `PackageManager` | limited to declared metadata |
| Threat feed matching | A | local lists | no live reputation without network (optional C) |
| Network diagnostics (latency, loss) | B | `ConnectivityManager`, sockets | ICMP not permitted without root |
| LAN device discovery | D | — | requires privileged multicast/ARP access |
| Router configuration read | D | — | no standard API |
| Battery / thermal telemetry | A/B | `BatteryManager`, `PowerManager` | current (mA) unavailable on many devices |
| Per-app CPU/memory | D | — | `/proc` restricted on modern Android |
| File-system junk cleaning | B | app-private + SAF-granted paths | cannot delete other apps' data |
| Killing background apps | E | — | Android forbids it; existing copy already says so |
| Background monitoring | B | WorkManager intervals ≥15 min | Doze/battery optimisation |
| Notice of app installs | B | `PACKAGE_ADDED` broadcast (own package only broadly) | Play restricts package visibility |
| Notification-based alerts | A | NotificationManager | user permission on 13+ |
| VirusTotal / any cloud reputation | C | — | requires API key; must stay optional |
| Root-based filtering | D | — | out of scope |
| Full TLS/payload inspection | E | — | prohibited by design (Part 2) |
| Guaranteed video-ad removal | E | — | first-party multiplexing; already disclosed |
