package com.adshield.pro.core.intel

import java.util.Locale

/**
 * Records who said what about a domain, and when (R12-01, Round 12).
 *
 * "This domain is malicious" is not one fact. It is one source's opinion, at a time, possibly
 * repeated by four lists that copied each other. Corroboration is counted per distinct source, and
 * the first and last sighting are kept so age can be judged separately from agreement.
 */
object IndicatorProvenance {

    data class Sighting(val sourceId: String, val firstSeenEpochMs: Long, val lastSeenEpochMs: Long)

    data class Entry(
        val domain: String,
        val sightings: List<Sighting>,
    ) {
        val sourceCount: Int get() = sightings.map { it.sourceId }.distinct().size
        val firstSeenEpochMs: Long get() = sightings.minOfOrNull { it.firstSeenEpochMs } ?: 0L
        val lastSeenEpochMs: Long get() = sightings.maxOfOrNull { it.lastSeenEpochMs } ?: 0L
        val corroborated: Boolean get() = sourceCount >= CORROBORATION_THRESHOLD

        fun describe(): String = String.format(
            Locale.ROOT,
            "%s: %d independent source(s)%s.",
            domain,
            sourceCount,
            if (corroborated) ", corroborated" else ", single-source",
        )
    }

    const val CORROBORATION_THRESHOLD = 2

    fun of(domain: String, sightings: List<Sighting>): Entry = Entry(
        domain = domain.trim().trimEnd('.').lowercase(Locale.ROOT),
        sightings = sightings.filter { it.sourceId.isNotBlank() },
    )
}
