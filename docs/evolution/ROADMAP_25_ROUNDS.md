# 25-round evolution plan

Rounds 1-2 are **implemented, tested and verified in CI** (see
`docs/reports/EVOLUTION_ROUNDS_1_2.md`). This file fixes the scope of the remaining rounds so
that no addition is duplicated and each round is independently verifiable.

Rules for every round, without exception:


1. Ten additions, each traceable to a module or file and a test.
2. Nothing is marked done until `core-verification` and `android-build` are green on the commit.
3. A round that cannot be verified is reported as incomplete, not shipped.
4. UI work ships behind the existing screens; no new navigation paradigm is invented.
5. Every claim in `docs/` matches what the code does on that commit.

| Round | Theme | Status |
|---|---|---|
| 1 | Core intelligence additions (EV-014…EV-023) | ✅ done, CI green |
| 2 | Device-aware additions (EV-024…EV-033) | ✅ done, CI green |
| 3 | Wire Rounds 1-2 into the running app | ✅ done, CI green (10/10) |
| 4 | DNS engine hardening | ✅ done, CI green (10/10) |
| 5 | Resolver probe, live diagnostics and list-pipeline policy | ✅ done, CI green (10/10) |
| 6 | Privacy browser guards and honest background sync | ✅ done, CI green (10/10) |
| 7 | Storage, cleanup budgets and bounded scans | ✅ done, CI green (10/10) |
| 8 | Background work and battery | ✅ done, CI green (10/10) |
| 9 | Alerts, quiet hours and focus | ✅ done, CI green (10/10) |
| 10 | Accessibility | ✅ done, CI green (10/10) |
| 11 | Localization | ✅ done, CI green (10/10) |
| 12 | Threat intelligence | ✅ done, CI green (10/10) |
| 13 | Update and release integrity | planned |
| 14 | Backup, restore and portability | planned |
| 15 | Widgets, tiles and shortcuts | planned |
| 16 | Testing and QA | planned |
| 17 | Performance | planned |
| 18 | Security hardening | planned |
| 19 | Diagnostics and observability | planned |
| 20 | Data model and migrations | planned |
| 21 | Architecture and tech debt | planned |
| 22 | Play Store readiness | planned |
| 23 | Documentation and evidence | planned |
| 24 | Reliability and crash recovery | planned |
| 25 | Release candidate hardening | planned |

## Round 3 — Wire Rounds 1-2 into the running app
3.1 Home screen shows VpnCoexistenceAdvisor diagnosis instead of a bare 'off'
3.2 Quick-tile state model rendered by a real TileService
3.3 Settings gains a scored search field backed by SettingsSearchIndex
3.4 Filters screen shows ListHealthScorecard grade per source
3.5 Custom-rule editor runs RuleLinter and blocks save on errors
3.6 Activity screen shows the weekly ProtectionDigest card
3.7 Settings shows TtlAdvisor recommendation with an Apply button
3.8 Connectivity banner uses CaptivePortalDetector with pause/allowlist actions
3.9 Notification worker routes alerts through NotificationDigestThrottle
3.10 About screen lists permissions via PermissionExplainer

## Round 4 — DNS engine hardening
4.1 Per-UID budget governor called from the VPN reader loop
4.2 Fallback ladder replaces the single-endpoint resolver call
4.3 Retry budget per upstream attempt with jitter-free backoff
4.4 Cold-start probe that validates the chosen resolver before claiming protection
4.5 IPv6-only network path test corpus
4.6 DoH bootstrap pinning refreshed on network change
4.7 Query coalescing keyed by (uid, qname, qtype) instead of qname only
4.8 SERVFAIL surface counter per upstream, shown in diagnostics
4.9 Negative-cache eviction policy tied to observed NXDOMAIN rate
4.10 Resolver change rollback when three consecutive probes fail

## Round 5 — Resolver probe, live diagnostics and list-pipeline policy (done)

Delivered: `ProbeQuery`, the cold-start probe in the VPN start path, probe-gated "protected" state,
`DnsDiagnosticsSnapshot` surfaced in About, `ListParseReport`, `SwapDecision` (wired into the sync
path), `AutoUpdateSchedule`, `SourceParseBudget`, `ListConflictReport`. See
`docs/reports/ROUND_5_PROBE_DIAGNOSTICS_PIPELINE.md`.

Carried over into Round 6 (not wired yet):
5.11 Wire `AutoUpdateSchedule` into `FilterUpdateWorker` with live constraints
5.12 Thread `SourceParseBudget` through `FilterRuleEngine.parseFilterListContent`
5.13 Surface `ListConflictReport` on the Rules screen
5.14 Re-run the probe on network change, not just at start-up

## Round 5 (original list, now Round 6) — Privacy browser and content blocking
5.1 Third-party cookie policy per site (allow once / always / never)
5.2 Cosmetic filter engine scoped to supported syntax only
5.3 Pop-up blocking with a visible blocked-counter badge
5.4 Tracking-parameter stripping preview before navigation
5.5 Per-site exemption list editable in Settings
5.6 HTTPS-only mode with a clear interstitial
5.7 Download manager that never auto-opens installers
5.8 Reader mode that disables scripts and remote fonts
5.9 Private tab that clears storage on close
5.10 Browser audit log limited to counts, never URLs

## Round 6 — Privacy browser and content blocking (see Round 5 list above)
6.1 Signed delta authoring tool and verification script
6.2 Source validator wired to the add-source dialog
6.3 Per-source parse report persisted for the scorecard
6.4 Conflict report between bundled and user lists
6.5 Scheduled sync that respects the battery budget
6.6 Partial-download detection with automatic retry
6.7 Atomic list swap so a failed parse never empties the engine
6.8 Per-list enable/disable without a full resync
6.9 List as-of date surfaced in the UI
6.10 Rollback to the previous list snapshot button

## Round 7 — Storage and optimizer
7.1 Scan results ranked by reclaimable bytes and safety tier
7.2 Duplicate detection using size then partial hash
7.3 APK installer review with signature digest
7.4 Scheduled deep scan gated by the battery budget
7.5 Cache-clear scope limited to AdShield-owned paths
7.6 Explicit confirmation sheet listing every path before deletion
7.7 Undo window for the last clean operation
7.8 Storage trend chart from journaled counters
7.9 Large-file finder with share/open actions only
7.10 Cleanup report exportable as text

## Round 8 — Background work and battery
8.1 WorkManager constraints derived from BatteryBudgetPlanner
8.2 Expedited work only while charging
8.3 Doze-aware scheduling with a maintenance window
8.4 Foreground service type declared and documented
8.5 Boot restart that respects user preference
8.6 Sync backoff after repeated failures
8.7 Wakelock held only for an in-flight sync
8.8 Battery screen explaining the current budget in plain language
8.9 Thermal throttle visible to the user
8.10 Background work audit log (counts only)

## Round 9 — Alerts, quiet hours and focus
9.1 Quiet-hours editor with validated windows
9.2 Threat blocking kept on during quiet hours by default
9.3 Digest notification scheduled at a user-chosen hour
9.4 Per-category notification toggles
9.5 Critical alert bypass documented in the UI
9.6 Pause-for-15-minutes tile long-press action
9.7 Notification channel split: protection vs digest
9.8 Silent hours respected for non-critical alerts
9.9 Alert history limited to counts and timestamps
9.10 One-tap 'stop showing this' that does not disable protection

## Round 10 — Accessibility
10.1 Content descriptions for every icon-only control
10.2 TalkBack traversal order on Home and Settings
10.3 Minimum touch target audit (48dp)
10.4 Text scaling to 200% without clipping
10.5 Colour-contrast audit against WCAG AA
10.6 Reduce-motion support for the animated preview
10.7 State announced for toggles, not just colour
10.8 Error messages paired with a field reference
10.9 Switch-control navigation for the protection toggle
10.10 Accessibility test checklist in the QA docs

## Round 11 — Localization
11.1 Filipino strings completed and audited by LocalizationGlossary
11.2 Placeholder-parity check in CI
11.3 RTL-safe layouts and paddings
11.4 Locale-aware number and date formatting
11.5 Plural handling through resources, not string concatenation
11.6 Language switch without a full app restart
11.7 Translated permission-purpose strings
11.8 Translated store listing assets
11.9 Translation review checklist
11.10 Untranslated-string detector in CI

## Round 12 — Threat intelligence
12.1 PH threat pack refreshed with an as-of date
12.2 Typosquat engine coverage for PH banks and wallets
12.3 Explainable risk grade surfaced on the domain detail sheet
12.4 CNAME cloaking evidence attached to the risk grade
12.5 Anomaly detector thresholds calibrated from the local corpus
12.6 False-positive feedback loop that only suggests, never auto-blocks
12.7 Threat detail screen with source attribution
12.8 Phishing-lookalike warning inside the browser
12.9 Threat feed signature verification
12.10 Threat list diff review before applying

## Round 13 — Update and release integrity
13.1 Signed update verification pinned to the release key
13.2 Downgrade prevention with an explicit versionCode check
13.3 Delta update support with digest verification
13.4 Update channel selection (stable / beta)
13.5 Install permission explained before the first prompt
13.6 Failed-update rollback messaging
13.7 Release checklist automation
13.8 Provenance note for each published APK
13.9 Build metadata screen (version, commit, channel)
13.10 Update notification through the digest throttle

## Round 14 — Backup, restore and portability
14.1 Export redaction preview before sharing
14.2 Schema version in the export with a migration path
14.3 Selective export (settings only / rules only / both)
14.4 Restore validation before any write
14.5 Conflict resolution for duplicate rules
14.6 Encrypted export option with a user passphrase
14.7 Import from a plain text rule list with a dry run
14.8 Backup reminder that never uploads anything
14.9 Restore audit summary
14.10 Corrupt-export recovery with field-level errors

## Round 15 — Widgets, tiles and shortcuts
15.1 Quick Settings tile bound to the real service state
15.2 Home-screen widget with today's blocked count
15.3 Widget update via WorkManager, not a polling service
15.4 App shortcut for pause/resume
15.5 Adaptive icon and monochrome layer
15.6 Tile disabled state when VPN permission is missing
15.7 Widget respects the 12/24-hour setting
15.8 Tile accessibility labels
15.9 Shortcut for the weekly digest
15.10 Surface state derived from one shared model

## Round 16 — Testing and QA
16.1 Device matrix checklist for API 29-36
16.2 Instrumented smoke test for the VPN permission flow
16.3 Robolectric tests for the ViewModel layer
16.4 Fuzz corpus for list parsers
16.5 Property tests for the rule engine precedence
16.6 Regression suite for captive-portal flows
16.7 Golden-file tests for exported JSON
16.8 CI job running lint with a documented baseline
16.9 Coverage report published per release
16.10 Bug triage template with reproduction steps

## Round 17 — Performance
17.1 Startup trace with a documented budget
17.2 Baseline profile for the Compose screens
17.3 Memory ceiling test for long sessions
17.4 Database write batching behind a preference
17.5 Cache hit-rate benchmark against the TTL advisor
17.6 Cold-start DNS resolution latency measurement
17.7 APK size tracking per release
17.8 StrictMode policy in debug builds
17.9 Jank measurement on list scrolling
17.10 Performance regression gate in CI

## Round 18 — Security hardening
18.1 Certificate pinning for the update channel
18.2 Keystore-backed integrity self-check
18.3 Manifest permission review enforced by PermissionExplainer
18.4 Exported-component audit with explicit intent filters
18.5 Backup disabled for app-private data
18.6 Debug-only logging guard
18.7 Input validation for every intent extra
18.8 Threat model documented per feature
18.9 Dependency vulnerability review cadence
18.10 Secret-scanning configuration

## Round 19 — Diagnostics and observability
19.1 Local diagnostics bundle with redaction
19.2 Resolver health panel from the fallback ladder
19.3 Tunnel error codes mapped to user guidance
19.4 Crash-safe journal shown in the diagnostics view
19.5 Export diagnostics as text, no URLs or history
19.6 Connection-quality timeline from local counters
19.7 Support checklist generated per failure class
19.8 Version and build channel surfaced with the report
19.9 Opt-in verbose logging with a time limit
19.10 No telemetry by default, stated plainly

## Round 20 — Data model and migrations
20.1 Room schema documented with an ER diagram
20.2 Migration test using real SQLite
20.3 Index review for the query-history table
20.4 Retention policy with automatic pruning
20.5 Counter journal integrated with the DAO flush
20.6 Nullability audit across entities
20.7 Backup/restore round-trip test on the schema
20.8 Deterministic IDs for imported rules
20.9 Migration rollback plan
20.10 Schema version surfaced in diagnostics

## Round 21 — Architecture and tech debt
21.1 Single responsibility split for the repository
21.2 Result types replacing swallowed exceptions
21.3 Coroutine dispatcher policy documented
21.4 Dead code removal pass
21.5 Dependency injection graph review
21.6 Module boundary documentation
21.7 Consistent error model across layers
21.8 Compose state hoisting review
21.9 Deprecated API sweep
21.10 Architecture decision records for new modules

## Round 22 — Play Store readiness
22.1 VPN declaration and policy text finalized
22.2 Foreground-service special-use justification
22.3 Data safety form answers matched to code
22.4 Privacy policy aligned with actual behaviour
22.5 Content rating and target audience review
22.6 Screenshots and feature graphic refresh
22.7 Store listing localized for Filipino
22.8 Internal testing track checklist
22.9 Rollout plan with staged percentages
22.10 Post-launch monitoring plan

## Round 23 — Documentation and evidence
23.1 README updated for each shipped round
23.2 User guide for every new screen
23.3 Evidence table linking tests to claims
23.4 Changelog generated from commits
23.5 Known-limitations document kept current
23.6 FAQ for the top support questions
23.7 Release notes template
23.8 Screenshot automation for docs
23.9 Contribution guide for rule authors
23.10 Architecture overview diagram

## Round 24 — Reliability and crash recovery
24.1 Crash-safe preferences write
24.2 Service restart policy for unexpected kills
24.3 Watchdog for a stuck tunnel
24.4 Startup reconciliation of journal and database
24.5 Graceful degradation when storage is full
24.6 Network-change resilience test
24.7 Battery-kill recovery path
24.8 ANR-risk audit for the DNS hot path
24.9 Retry budget shared across workers
24.10 Incident postmortem template

## Round 25 — Release candidate hardening
25.1 Full regression matrix executed
25.2 Battery and thermal soak test
25.3 Security review sign-off
25.4 Performance budget sign-off
25.5 Accessibility sign-off
25.6 Localization sign-off
25.7 Documentation freeze
25.8 Signed release build verified on a device
25.9 Rollback plan published
25.10 Final evidence report

