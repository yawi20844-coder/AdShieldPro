package com.adshield.pro.core.events

import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.EvidencePolarity
import com.adshield.pro.core.evidence.EvidenceRecord
import com.adshield.pro.core.evidence.EvidenceSource
import com.adshield.pro.core.evidence.Finding
import com.adshield.pro.core.evidence.Severity
import com.adshield.pro.core.util.ByteFormat
import com.adshield.pro.core.util.CanonicalJson

/**
 * SHARED SECURITY EVENT ORCHESTRATION (Part 29).
 *
 * Every detector, agent and worker publishes a [SecurityEvent] instead of calling another
 * component directly. The [EventBus] then performs the eight duties Part 29 requires:
 *
 *  1. standard event format          -> [SecurityEvent] with a fixed schema + canonical JSON
 *  2. provenance                     -> every event names its producer and source records
 *  3. correlation                    -> events sharing subjects are linked into one incident
 *  4. prioritisation                 -> deterministic score from severity, confidence, breadth
 *  5. confidence evaluation          -> uses the shared evidence maths, never a private scale
 *  6. delegation                     -> incidents name the agent that should investigate
 *  7. de-duplication                 -> identical events within a window collapse to one
 *  8. safe response policy           -> only [ResponsePolicy] may authorise an action
 *
 * Module isolation: the bus never throws to its publisher, a failing subscriber is recorded and
 * dropped, and the DNS path is never a subscriber (it must not depend on this subsystem).
 *
 * This is deliberately in-memory and synchronous. There is no threading, no persistence and no
 * networking: those would need lifecycle work that belongs to the Android layer, and pretending
 * otherwise in a platform-free module would be dishonest.
 */
object EventBus {

    /** Maximum retained incidents; beyond this the oldest low-priority incident is dropped. */
    const val MAX_INCIDENTS = 256

    /** Identical events inside this window are treated as duplicates. */
    const val DEDUP_WINDOW_MS = 60_000L

    data class Subscriber(
        val id: String,
        val interestedIn: Set<EventKind> = EventKind.values().toSet(),
        val handler: (SecurityEvent) -> Unit
    )

    data class BusState(
        val incidents: List<Incident>,
        val published: Int,
        val duplicatesDropped: Int,
        val subscriberFailures: Int,
        val droppedIncidents: Int
    )

    private val incidents = LinkedHashMap<String, Incident>()
    private val recentFingerprints = LinkedHashMap<String, Long>()
    private var published = 0
    private var duplicatesDropped = 0
    private var subscriberFailures = 0
    private var droppedIncidents = 0
    private val subscribers = ArrayList<Subscriber>()
    private val delegations = ArrayList<Delegation>()

    fun reset() {
        incidents.clear(); recentFingerprints.clear(); subscribers.clear(); delegations.clear()
        published = 0; duplicatesDropped = 0; subscriberFailures = 0; droppedIncidents = 0
    }

    fun subscribe(subscriber: Subscriber) {
        if (subscribers.none { it.id == subscriber.id }) subscribers.add(subscriber)
    }

    /**
     * Publishes one event. Returns the incident it landed in, or null when the event was a
     * duplicate inside the de-duplication window (the duplicate still increments the counter so
     * the suppression is visible in diagnostics rather than silent).
     */
    fun publish(event: SecurityEvent, nowMs: Long): Incident? {
        published++
        pruneFingerprints(nowMs)

        val fingerprint = event.fingerprint()
        if (recentFingerprints.containsKey(fingerprint)) {
            duplicatesDropped++
            return null
        }
        recentFingerprints[fingerprint] = nowMs

        val target = incidents.values.firstOrNull { it.correlatesWith(event) }
            ?: Incident(
                id = "INC-" + ByteFormat.shortFingerprint(event.subjectKey + "@" + event.occurredAtMs, 10),
                openedAtMs = event.occurredAtMs
            ).also { created ->
                incidents[created.id] = created
                trimToCapacity()
            }
        target.add(event)

        for (subscriber in subscribers.toList()) {
            if (event.kind !in subscriber.interestedIn) continue
            // Isolation: one failing subscriber must never break publishing for the others.
            runCatching { subscriber.handler(event) }.onFailure { subscriberFailures++ }
        }
        return target
    }

    /** Records that an incident was handed to an agent for investigation. */
    fun delegate(incident: Incident, agent: String, reason: String, nowMs: Long): Delegation {
        val delegation = Delegation(incident.id, agent, reason, nowMs)
        delegations.add(delegation)
        return delegation
    }

    fun incident(id: String): Incident? = incidents[id]

    fun snapshot(): BusState = BusState(
        incidents = incidents.values.sortedByDescending { it.priority() },
        published = published,
        duplicatesDropped = duplicatesDropped,
        subscriberFailures = subscriberFailures,
        droppedIncidents = droppedIncidents
    )

    fun delegations(): List<Delegation> = delegations.toList()

    private fun pruneFingerprints(nowMs: Long) {
        val iterator = recentFingerprints.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowMs - entry.value > DEDUP_WINDOW_MS) iterator.remove()
        }
    }

    private fun trimToCapacity() {
        while (incidents.size > MAX_INCIDENTS) {
            val victim = incidents.values.minByOrNull { it.priority() } ?: break
            incidents.remove(victim.id)
            droppedIncidents++
        }
    }
}

enum class EventKind(val label: String) {
    DNS_ANOMALY("DNS anomaly"),
    THREAT_MATCH("Threat match"),
    CLASHING_ANSWER("Hostile DNS answer"),
    TRACKER_CLOAK("Tracker cloaking"),
    APK_FINDING("APK finding"),
    CRYPTO_FINDING("Cryptographic finding"),
    SUPPLY_CHAIN("Supply-chain finding"),
    DEVICE_STATE("Device state"),
    RECOVERY("Recovery event"),
    POLICY_DECISION("Policy decision")
}

/**
 * Standard event format (Part 29.1). Fields are chosen so the same object can be logged,
 * correlated, deduplicated and rendered without a second schema.
 */
data class SecurityEvent(
    val id: String,
    val kind: EventKind,
    /** Stable identity used for correlation: usually a registrable domain, package or component. */
    val subjectKey: String,
    /** Human-readable subject for the UI. */
    val subjectLabel: String,
    val severity: Severity,
    val confidence: Double,
    val records: List<EvidenceRecord>,
    val producer: String,
    val occurredAtMs: Long,
    val scenario: String = "",
    val limitations: String = ""
) {
    init {
        require(confidence in 0.0..1.0) { "confidence must be within 0..1" }
    }

    val bandLabel: String get() = com.adshield.pro.core.evidence.EvidenceMath.band(confidence).label

    /** De-duplication identity: same producer, kind, subject and scenario = same observation. */
    fun fingerprint(): String =
        ByteFormat.sha256Hex("$producer|$kind|$subjectKey|$scenario|${severity.name}")

    fun toJson(): String = CanonicalJson.obj(
        "schema" to CanonicalJson.quote("omnishield.event.v1"),
        "id" to CanonicalJson.quote(id),
        "kind" to CanonicalJson.quote(kind.name),
        "subjectKey" to CanonicalJson.quote(subjectKey),
        "subjectLabel" to CanonicalJson.quote(subjectLabel),
        "severity" to CanonicalJson.quote(severity.name),
        "confidence" to CanonicalJson.num(confidence),
        "band" to CanonicalJson.quote(bandLabel),
        "producer" to CanonicalJson.quote(producer),
        "occurredAtMs" to CanonicalJson.num(occurredAtMs),
        "observed" to CanonicalJson.num(records.count { it.kind == EvidenceKind.OBSERVED }),
        "derived" to CanonicalJson.num(records.count { it.kind == EvidenceKind.DERIVED }),
        "hypothesis" to CanonicalJson.num(records.count { it.kind == EvidenceKind.HYPOTHESIS }),
        "contradicting" to CanonicalJson.num(records.count { it.polarity == EvidencePolarity.CONTRADICTS }),
        "sources" to CanonicalJson.strArray(records.map { it.source.id }.distinct()),
        "scenario" to CanonicalJson.quote(scenario),
        "limitations" to CanonicalJson.quote(limitations)
    )

    companion object {
        /** Builds an event from any engine's [Finding] without losing its evidence. */
        fun fromFinding(finding: Finding, kind: EventKind, producer: String, scenario: String = ""): SecurityEvent =
            SecurityEvent(
                id = finding.id,
                kind = kind,
                subjectKey = finding.subject.substringAfter("://").substringBefore("/").lowercase(),
                subjectLabel = finding.subject,
                severity = finding.severity,
                confidence = finding.confidence,
                records = finding.evidence,
                producer = producer,
                occurredAtMs = finding.detectedAtMs,
                scenario = scenario,
                limitations = finding.limitations
            )
    }
}

/**
 * An incident groups correlated events. Correlation is intentionally simple and explicit:
 * same subject key, or one subject is a subdomain of the other. No fuzzy matching, because a
 * wrong correlation produces a false narrative (Part 37: no attribution from weak correlation).
 */
class Incident(val id: String, val openedAtMs: Long) {
    private val events = ArrayList<SecurityEvent>()

    val size: Int get() = events.size
    fun events(): List<SecurityEvent> = events.toList()

    val subjectKey: String get() = events.firstOrNull()?.subjectKey ?: ""

    fun add(event: SecurityEvent) { events.add(event) }

    fun correlatesWith(candidate: SecurityEvent): Boolean = events.any { existing ->
        existing.subjectKey == candidate.subjectKey ||
            existing.subjectKey.endsWith("." + candidate.subjectKey) ||
            candidate.subjectKey.endsWith("." + existing.subjectKey)
    }

    val maxSeverity: Severity get() = events.maxOfOrNull { it.severity } ?: Severity.INFO

    /** Combined confidence: the strongest event, discounted when events disagree (Part 29.5). */
    val confidence: Double
        get() {
            if (events.isEmpty()) return 0.0
            val strongest = events.maxOf { it.confidence }
            val weakest = events.minOf { it.confidence }
            val spread = strongest - weakest
            // Wide disagreement between events about one subject is itself information.
            return (strongest * (1.0 - 0.25 * spread)).coerceIn(0.0, 0.99)
        }

    /**
     * Prioritisation score (Part 29.4). Higher is more urgent. Deterministic and documented:
     * severity dominates, confidence scales it, breadth (independent producers) adds at most 10%,
     * and breadth is capped at three producers so one noisy component cannot manufacture urgency.
     */
    fun priority(): Double {
        val breadth = events.map { it.producer }.distinct().size.coerceAtMost(3)
        val breadthFactor = 1.0 + 0.05 * (breadth - 1)
        return maxSeverity.rank * 100.0 * (0.5 + 0.5 * confidence) * breadthFactor
    }

    val bandLabel: String
        get() = com.adshield.pro.core.evidence.EvidenceMath.band(confidence).label

    fun toJson(): String = CanonicalJson.obj(
        "schema" to CanonicalJson.quote("omnishield.incident.v1"),
        "id" to CanonicalJson.quote(id),
        "subjectKey" to CanonicalJson.quote(subjectKey),
        "events" to CanonicalJson.num(events.size),
        "producers" to CanonicalJson.strArray(events.map { it.producer }.distinct()),
        "maxSeverity" to CanonicalJson.quote(maxSeverity.name),
        "confidence" to CanonicalJson.num(confidence),
        "band" to CanonicalJson.quote(bandLabel),
        "priority" to CanonicalJson.num(priority()),
        "openedAtMs" to CanonicalJson.num(openedAtMs)
    )

    /** Short deterministic explanation for the UI; never claims an attacker identity. */
    fun narrative(): String = buildString {
        append("Incident ").append(id).append(": ").append(events.size)
        append(" correlated event(s) about ").append(subjectKey).append(". ")
        append("Highest severity ").append(maxSeverity.label).append(", confidence ")
        append((confidence * 100).toInt()).append("% (").append(bandLabel).append("). ")
        append("Producers: ").append(events.map { it.producer }.distinct().joinToString(", ")).append(". ")
        append("Correlation links events by shared subject only; it does not establish causation.")
    }
}

data class Delegation(
    val incidentId: String,
    val agent: String,
    val reason: String,
    val assignedAtMs: Long
)

/**
 * Response policy (Part 29.8). States exactly which actions each event class may trigger.
 * Anything not listed is [ResponseAction.OBSERVE] — silence is the default, never an action.
 */
object ResponsePolicy {

    enum class ResponseAction(val label: String) {
        OBSERVE("Observe only"),
        PROMPT_USER("Ask the user"),
        SUGGEST_RULE("Prepare a rule for approval"),
        AUTO_CONTAIN("Automatic containment (policy-gated)")
    }

    data class Decision(val action: ResponseAction, val reason: String) {
        val requiresApproval: Boolean get() = action != ResponseAction.OBSERVE
    }

    fun decide(event: SecurityEvent): Decision {
        // Containment requires strong evidence AND an explicit high severity class.
        val strongEvidence = event.records.count {
            it.kind != EvidenceKind.HYPOTHESIS &&
                it.polarity == EvidencePolarity.SUPPORTS &&
                it.source != EvidenceSource.USER_REPORT
        } >= 2
        val contradiction = event.records.any { it.polarity == EvidencePolarity.CONTRADICTS }

        return when {
            event.kind == EventKind.POLICY_DECISION -> Decision(
                ResponseAction.OBSERVE,
                "Policy decisions are logged for audit and never re-acted upon."
            )
            event.severity.rank < Severity.HIGH.rank -> Decision(
                ResponseAction.OBSERVE,
                "Below the HIGH severity threshold, events are recorded only."
            )
            contradiction -> Decision(
                ResponseAction.PROMPT_USER,
                "Contradicting evidence is present; the user decides."
            )
            !strongEvidence -> Decision(
                ResponseAction.PROMPT_USER,
                "Fewer than two independent supporting records; insufficient for containment."
            )
            event.kind == EventKind.CLASHING_ANSWER -> Decision(
                ResponseAction.AUTO_CONTAIN,
                "Hostile DNS answer with independent supporting evidence may be dropped without a tap. " +
                    "This affects only the answer for that query; it never changes the user's rules."
            )
            event.kind == EventKind.THREAT_MATCH -> Decision(
                ResponseAction.AUTO_CONTAIN,
                "High-confidence curated match may be blocked under the deterministic gate."
            )
            else -> Decision(
                ResponseAction.SUGGEST_RULE,
                "Prepared for approval; this event class requires a user decision before acting."
            )
        }
    }
}
