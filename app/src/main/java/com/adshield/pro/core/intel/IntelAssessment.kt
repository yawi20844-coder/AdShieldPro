package com.adshield.pro.core.intel

/**
 * Composes provenance, decay, freshness and calibration into one sentence (R12-07, Round 12).
 *
 * Each of those is useless alone: a corroborated indicator from last spring, or a fresh sighting of
 * a lookalike nobody else reports. The assessment is deliberately conservative - it lowers a band
 * when the evidence is old and never raises one without corroboration and a concrete failure.
 */
object IntelAssessment {

    data class Input(
        val domain: String,
        val corroboratingSources: Int,
        val concreteFailures: Int,
        val behaviouralSignals: Int,
        val observedAtEpochMs: Long,
        val nowEpochMs: Long,
        val kind: IntelFreshnessWindow.Kind = IntelFreshnessWindow.Kind.MALWARE_DOMAIN,
        val userReportedBreakage: Boolean = false,
    )

    data class Output(
        val band: ConfidenceCalibration.Band,
        val freshness: IntelFreshnessWindow.Verdict,
        val headline: String,
        val detail: String,
    )

    fun assess(input: Input): Output {
        val freshness = IntelFreshnessWindow.evaluate(input.kind, input.observedAtEpochMs, input.nowEpochMs)
        val calibration = ConfidenceCalibration.assess(
            ConfidenceCalibration.Evidence(
                corroboratingSources = input.corroboratingSources,
                concreteFailures = input.concreteFailures,
                behaviouralSignals = input.behaviouralSignals,
                userReportedBreakage = input.userReportedBreakage,
            )
        )
        val band = when {
            !freshness.usable -> ConfidenceCalibration.Band.OBSERVATION
            freshness.verdict == IntelFreshnessWindow.Verdict.AGEING &&
                calibration.band == ConfidenceCalibration.Band.CONFIRMED -> ConfidenceCalibration.Band.INDICATIVE
            else -> calibration.band
        }
        val headline = when (band) {
            ConfidenceCalibration.Band.CONFIRMED -> "${input.domain}: confirmed - ${freshness.reason}"
            ConfidenceCalibration.Band.INDICATIVE -> "${input.domain}: indicative - ${freshness.reason}"
            ConfidenceCalibration.Band.LEAD -> "${input.domain}: lead - ${freshness.reason}"
            ConfidenceCalibration.Band.OBSERVATION -> "${input.domain}: observation only"
        }
        return Output(band, freshness.verdict, headline, calibration.wording)
    }
}
