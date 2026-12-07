# tools/ — verification without Gradle

The intelligence core (`com.adshield.pro.core`) is deliberately platform-free, so it can be
compiled and tested with nothing but a JDK and the Kotlin compiler. That matters in environments
where the Android SDK is unavailable (some CI images, sandboxed reviewers, air-gapped machines).

## Requirements

- JDK 17 or newer (`java`, `javac` not required)
- Kotlin compiler 2.0+ (`kotlinc`) on `PATH`

## Run

```bash
tools/build-standalone.sh
```

Output is one `PASS`/`FAIL` line per test and a final summary:

```
SUMMARY passed=35 failed=0 elapsedMs=789
```

The script exits non-zero when anything fails, so it can be used directly as a CI gate.

## Export the binary-manifest fixture

```bash
tools/build-standalone.sh --dump=/tmp/fixture.axml
```

This writes the AXML document used by the parser tests so it can be checked against an
independent implementation (see `docs/verification/AXML_CROSSCHECK.md`).

## What this does NOT verify

Android runtime behaviour: the VpnService tunnel, solver sockets, WorkManager scheduling, Room
migrations and every Compose screen. Those require `./gradlew testDebugUnitTest` / an emulator.
The development report always states which of the two was actually run.
