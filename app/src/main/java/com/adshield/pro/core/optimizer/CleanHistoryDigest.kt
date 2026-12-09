package com.adshield.pro.core.optimizer

import com.adshield.pro.core.util.NumFormat

import java.util.Locale

/**
 * Turns the stored cleaning history into something a person can read (R7-07, Round 7).
 *
 * The history existed as up to 30 records that nothing summarised beyond a total byte count. A
 * digest answers the questions people actually ask: how much have I got back, how often do I clean,
 * and is storage getting worse or better?
 */
object CleanHistoryDigest {

    data class Entry(val timestampEpochMs: Long, val bytesRecovered: Long, val filesDeleted: Int)

    data class Digest(
        val runs: Int,
        val totalBytes: Long,
        val totalFiles: Int,
        val lastRunEpochMs: Long,
        val bestRunBytes: Long,
        val activeDays: Int,
    ) {
        val isEmpty: Boolean get() = runs == 0
    }

    private const val DAY_MS = 24L * 60L * 60L * 1000L

    fun of(entries: List<Entry>): Digest {
        if (entries.isEmpty()) return Digest(0, 0L, 0, 0L, 0L, 0)
        val sorted = entries.filter { it.bytesRecovered >= 0L }.sortedByDescending { it.timestampEpochMs }
        if (sorted.isEmpty()) return Digest(0, 0L, 0, 0L, 0L, 0)
        val days = sorted.map { it.timestampEpochMs / DAY_MS }.toSet().size
        return Digest(
            runs = sorted.size,
            totalBytes = sorted.sumOf { it.bytesRecovered },
            totalFiles = sorted.sumOf { it.filesDeleted.coerceAtLeast(0) },
            lastRunEpochMs = sorted.first().timestampEpochMs,
            bestRunBytes = sorted.maxOf { it.bytesRecovered },
            activeDays = days,
        )
    }

    fun lines(digest: Digest): List<String> {
        if (digest.isEmpty) return listOf("No clean-ups recorded yet.")
        return listOf(
            String.format(
                Locale.ROOT,
                "%d clean-up(s) on %d day(s) recovered %s across %d file(s).",
                digest.runs,
                digest.activeDays,
                NumFormat.bytes(digest.totalBytes),
                digest.totalFiles,
            ),
            String.format(
                Locale.ROOT,
                "Best run: %s.",
                NumFormat.bytes(digest.bestRunBytes),
            ),
        )
    }
}
