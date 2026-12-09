package com.adshield.pro.core.intel

/**
 * Stops the app from calling a hunch a fact (R12-03, Round 12).
 *
 * The DNS engine observes things: an answer that failed validation, a CNAME that left the site, a
 * beaconing pattern. None of those is proof of compromise, and the wording has to say so. The
 * calibration maps raw evidence to four bands with fixed vocabulary, and the top band is only
 * reachable with corroboration *and* a concrete failure.
 */
object ConfidenceCalibration {

    enum class Band(val label: String) {
        OBSERVATION("Observation"),
        LEAD("Lead"),
        INDICATIVE("Indicative"),
        CONFIRMED("Confirmed"),
    }

    data class Evidence(
        val corroboratingSources: Int = 0,
        val concreteFailures: Int = 0,
        val behaviouralSignals: Int = 0,
        val userReportedBreakage: Boolean = false,
    )

    data class Assessment(val band: Band, val score: Int, val wording: String) {
        val mayBePresentedAsFact: Boolean get() = band == Band.CONFIRMED
    }

    fun assess(evidence: Evidence): Assessment {
        val score = (
            evidence.corroboratingSources.coerceIn(0, 5) * 12 +
                evidence.concreteFailures.coerceIn(0, 5) * 18 +
                evidence.behaviouralSignals.coerceIn(0, 5) * 8
            ).coerceIn(0, 100)

        val band = when {
            evidence.userReportedBreakage -> Band.OBSERVATION
            evidence.corroboratingSources >= 2 && evidence.concreteFailures >= 1 -> Band.CONFIRMED
            evidence.concreteFailures >= 1 || evidence.corroboratingSources >= 2 -> Band.INDICATIVE
            score >= 8 -> Band.LEAD
            else -> Band.OBSERVATION
        }
        val wording = when (band) {
            Band.CONFIRMED -> "Confirmed by multiple sources after a concrete failure."
            Band.INDICATIVE -> "Indicative only: one kind of evidence, not proof."
            Band.LEAD -> "A lead to watch, not a verdict."
            Band.OBSERVATION -> "An observation. Could be a normal site or a broken app."
        }
        return Assessment(band, score, wording)
    }
}
