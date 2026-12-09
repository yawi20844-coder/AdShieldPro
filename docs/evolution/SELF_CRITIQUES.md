# Per-round self-critiques

Required by the directive: each completed round is assessed against the standard, including where it
is weak. These are written by the author of the round, about that round, and are not edited afterwards.

A round is **complete** when it has 50 records at or above the bar (purpose ≥110 characters, mechanism
≥70, acceptance ≥18), the gate reports zero structural problems, every evidence citation resolves, and
every "Proposed" record that cites evidence states the gap it is proposing to close.

---

## Round 04 — Reliability and stability

**What it got right.** The retry and backoff records are specific about thresholds and cap behaviour,
and the round separates "retry the operation" from "retry the same query", which was a real confusion
in the code at the time.

**Where it is weak.** Several records assume a failure taxonomy the app does not have yet, so their
acceptance criteria describe a world that has to be built first. That is honest in the mechanism field
but it makes the round harder to act on than it looks.

## Round 05 — Error detection and recovery

**What it got right.** The distinction between a failure the app caused and one it observed is carried
through every record, and the acceptance criteria can mostly be reduced to a test of a pure function.

**Where it is weak.** Fewer of these are testable without a device than the round implies. Recovery
behaviour under real revocation is the hardest thing in the app to rehearse, and the records say
"assert" where the honest verb would be "observe on hardware".

## Round 06 — First run and consent

**What it got right.** The round found that a good post-refusal dialog already existed and built the
first-run case around the absence before it rather than around the permission itself. The two
directions of honesty — no claim of invisibility, and no unsupported assurance — are in the round
because that is where marketing language usually enters.

**Where it is weak.** The ordering claim (EV-059) rests on reading the call sequence rather than on
observing it, and I did not run the app to confirm the order a user would actually experience.

## Round 07 — Performance

**What it got right.** Budgets are stated as numbers with the measurement method named, which makes
each one falsifiable.

**Where it is weak.** The budgets are chosen from reasonable expectation, not from a baseline I
measured on this repo. They are honest as targets and would be dishonest as claims of current
performance, and the round labels them as targets for that reason.

## Round 08 — Battery

**What it got right.** The round treats wakeups and radio state as the currency rather than "uses less
battery", and ties several records to the existing worker scheduling.

**Where it is weak.** I did not measure the app's current wakeup count, so the records cannot say how
far it is from the target. That is the largest single measurement gap in the completed rounds.

## Round 09 — Storage

**What it got right.** The retention and size records connect to real DAO methods and a real setting,
and the round distinguishes what is stored from what is merely cached.

**Where it is weak.** The storage growth estimates are arithmetic from field counts, not observations.
Any of them could be wrong by a factor and the round does not say so in each record.

## Round 10 — Device compatibility

**What it got right.** The gated-call inventory is grounded in actual manifest and SDK usage, and the
round's biggest honest gap — that no gate's boundary is tested — is stated as a finding rather than
buried.

**Where it is weak.** The OEM-specific records generalise from common knowledge about Android
fragmentation rather than from anything observed in this codebase.

## Round 11 — Dashboard truth

**What it got right.** This is the strongest round of the first tranche. Every record traces to a
specific way a number or state could be misleading, and the six-state `VpnStatus` model gave the round
a real spine to hang on.

**Where it is weak.** Three records depend on a staleness threshold that does not exist yet, so their
acceptance criteria are circular until one is chosen. I flagged this in EV-054 but the records
themselves read as if the threshold were simply missing rather than undecided.

## Round 12 — Interface and interaction

**What it got right.** The undo-first framing came from a real measurement (zero undo affordances in
7,218 lines) rather than from a checklist, and the round consistently prefers reversibility to
confirmation dialogs.

**Where it is weak.** Several records are craft knowledge about interface design that would be true of
any app, which is the closest this project has come to padding. They meet the bar and they are real,
but they are the least specific round so far.

## Round 13 — Accessibility

**What it got right.** Grounded in counts: 85 contentDescription sites, zero semantics blocks, 30 icons
under 20dp, four string resources. The touch-target record exists because of the third count.

**Where it is weak.** The round is about making the existing screens accessible, and it does not
address the harder question of whether a canvas-heavy interface can be made accessible at all. That is
deferred to round 17, and the deferral is not stated in round 13.

## Round 14 — Localisation

**What it got right.** Found a genuine filter-bypass bug: 42 of 44 `lowercase()` calls omit the locale,
including the rule-normalisation path, so a Turkish-locale device mis-normalises names containing I.

**Where it is weak.** The bug is found and named but not fixed. The round proposes the test that would
catch it rather than the fix, which is consistent with the directive but leaves a critical defect in
the tree longer than it should stay.

## Round 15 — Notifications and alerts

**What it got right.** Found that every channel in the app is IMPORTANCE_LOW, so protection stopping is
silent. That is the single most severe operational gap found so far.

**Where it is weak.** The round assumes an alerting channel at higher importance is the right remedy
without considering whether a user who has silenced notifications would prefer the app surface the
failure next time it is opened. Both are in the records but the round leads with the notification.

## Round 16 — Personalisation

**What it got right.** Found the split-brain: `ProtectionMode` is persisted, `AetherPlaybook.Profile` is
tested and defaults to BALANCED, and no call site passes the user's mode into it. Three profile
concepts, one of them not connected.

**Where it is weak.** The recommendation to collapse the three types into one is a design opinion
presented with the confidence of the finding above it. The finding is a fact; the collapse is a
judgement.

## Round 17 — Monitoring and visualisation

**What it got right.** Ten canvas components, zero semantics between them, three infinite transitions
with no reduced-motion check. The counts make the round.

**Where it is weak.** The round does not resolve its own hardest question: whether a canvas-drawn
interface should be replaced with something semantic or described instead. Both appear in the records
and the round does not choose.

## Round 18 — Statistics

**What it got right.** Found the second unwired implementation: `AetherPlaybook.measure()` computes the
site-deduplicated ratio its own header calls the honest one, and only a test calls it. Every figure the
user sees is the raw one.

**Where it is weak.** The round says the displayed figure should be deduplicated without saying what
should happen to the historical figures that were computed the other way, which will make a
before-and-after comparison misleading if it is not addressed.

## Round 19 — Activity history

**What it got right.** The finding is honest about its own near-miss: the first grep suggested a fourth
unwired implementation, a wider grep found three callers, and the finding shrank to scheduling.

**Where it is weak.** The round proposes opt-in per-query logging without addressing that the app
currently logs regardless while the setting governs retention. Whether logging is already conditional
is something I read but did not trace to a single decision point.

## Round 20 — Reports and export

**What it got right.** Established that no export capability exists at all before proposing one, so
every record is new work and none of them can be mistaken for corrections. The privacy-first defaults
are the right opening for a feature whose artefact is shared by definition.

**Where it is weak.** This is the most speculative round. Nothing here corrects existing behaviour
because there is no existing behaviour, and the records are therefore a design proposal in a ledger
format rather than a set of improvements to something.

## Round 21 — Privacy

**What it got right.** Found that the default upstream is a public DoH endpoint, so a fresh install
sends every hostname to a third party while the app describes itself as a local firewall. The round
separates this from the resolver's actual quality, which is good.

**Where it is weak.** The proposed on-device resolution mode is named as an option without any analysis
of whether the platform permits it or what it would cost in resolution success. That is the largest
unexamined assumption in any completed round.

---

## Note on CI reliability

Commit `75e4d9d`, which adds only this file, failed core-verification on its
"Run unit tests, lint, and debug/release builds" step and passed on a re-run of the
identical commit with no change. The preceding commit `ba03418` passed the same job.

This is recorded rather than dismissed because a red build that goes green without a
code change is not evidence that the change was safe, and it is certainly not evidence
that the tests are stable. The unit test suite has a flaky member. It has not been
identified, and until it is, a red core-verification run cannot be read as "the change
broke something" with any confidence.
