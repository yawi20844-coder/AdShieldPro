# Self-heal, fault isolation and disaster recovery design (Parts 22, 23)

## Isolation model (implemented in core)

- Agents run through `AgentCoordinator.run`, which catches every `Throwable` per task. A crash is
  recorded as a failed `AgentTaskResult`; the DNS pipeline never sees it.
- After `MAX_CONSECUTIVE_FAILURES = 5` consecutive failures an agent is *isolated*: further tasks
  return an error result without executing, and the health state reads `Failing — isolated`.
- Health states: `Not yet run` → `Healthy` → `Degraded (n failures)` → `Failing — isolated`.
- The audit trail is bounded (`MAX_AUDIT_ENTRIES = 500`) so a failing loop cannot exhaust memory.

Evidence: `coordinator_mergesDeduplicatesAndIsolatesFailures`,
`coordinator_isolatesAgentAfterRepeatedFailures` (both green).

## Recovery plan for the essential engine (DNS)

The DNS path never depends on an agent, a worker or the database:

| Failure | Effect on DNS | Recovery |
|---|---|---|
| Intelligence worker crashes | none | WorkManager retries with backoff; agent health downgrades |
| Room database corrupt | none (filter engine is in-memory) | rebuild DB on next launch from bundled list + cache; stats history lost, protection continues |
| Filter cache file corrupt | none | atomic `.tmp/.bak` swap already in repository; falls back to bundled baseline |
| Rule engine snapshot invalid | none | snapshot swap is atomic; last good snapshot stays active |
| Resolver upstream down | SERVFAIL (fail-closed, intentional) | provider health counter surfaces it; user may switch provider |
| VPN permission revoked | protection stops | status = DISCONNECTED with reason; boot/launch restore path |

## Disaster recovery

- Configuration export/restore is existing functionality (JSON). New intelligence settings are
  additive keys with safe defaults, so restoring an old export keeps the app functional.
- Backups must be encrypted before leaving the device (Android Keystore-backed key, AES-GCM);
  until that exists, export is local-only and the UI must say so.

## Testing requirements before these claims become "complete"

1. Inject a database corruption in an instrumented test; assert filtering survives.
2. Kill the process during a filter update; assert `.bak` rollback restores the previous list.
3. Repeatedly throw from each agent; assert DNS counters keep advancing.
