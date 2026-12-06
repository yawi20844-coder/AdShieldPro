# Change control and release safety (Part 39)

## Before every cycle
1. `git status` clean or changes understood; branch is `arena/34554a13-adshieldpro`.
2. Record baseline version (`2.2.5`, code `20205`) — bump only with an approved release.
3. List affected modules and their invariants (`docs/audit/DNS_PRESERVATION_PLAN.md`).
4. Run the core gate: `tools/build-standalone.sh` → exit 0.
5. If Java/Android SDK present: `./gradlew testDebugUnitTest lintDebug`.
6. Review Room migrations — no destructive change may ship without an explicit migration test.

## Approval required before (do not do without explicit operator sign-off)
- Removing or renaming any existing feature, tab, colour token or screen.
- Replacing the DNS architecture or changing protected security behaviour (fail-closed, tunnels).
- Adding a mandatory external service or paid dependency.
- Changing permissions in `AndroidManifest.xml`.
- Irreversible data migration.
- Publishing a release or modifying release signing configuration.

## Rollback
- Core modules: pure/additive, revert the wiring commit.
- New preferences: absent = old behaviour (each new preference defaults to baseline).
- Database: new tables only, no column removal; schema version bumps ship with a
  `Migration` object and a test.
