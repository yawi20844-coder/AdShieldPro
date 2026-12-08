# Rules CI (EV-013)

Replays a DNS question corpus through the real filter engine and fails on any
resolution regression: known-good queries must resolve, known-bad queries must be
blocked, and rule matching must respect label boundaries ("notdoubleclick.net" is
not "doubleclick.net").

- The executable gate is `RulesCiReplayTest` in the standalone suite — it runs in
  `core-verification` on every push.
- This directory holds the same corpus as data files for the EV-007 delta pipeline:
  every list delta must replay green here before it ships (the "rules-CI green"
  attestation).
- Corpus policy: queries only, from public sites and documented service endpoints.
  Never record user traffic.
