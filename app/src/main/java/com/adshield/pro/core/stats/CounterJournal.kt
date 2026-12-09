package com.adshield.pro.core.stats

/**
 * Crash-safe append-only journal for the daily counters (R20-18, EV-031).
 *
 * The counters live in memory and are flushed periodically. If the process dies mid-write - which
 * happens on low-memory phones constantly - the JSON file is truncated and the user loses the
 * whole day. This format writes one self-checking line per record: a torn line is dropped, a
 * duplicate sequence number is collapsed, and a gap is reported rather than silently smoothed
 * over.
 *
 * Text in, text out. No file I/O, so the recovery rules are unit-testable.
 */
object CounterJournal {

    data class Record(
        val seq: Long,
        val epochDay: Long,
        val blocked: Long,
        val allowed: Long,
    )

    data class Recovery(
        val records: List<Record>,
        val lastSeq: Long,
        val droppedLines: Int,
        val duplicateLines: Int,
        val gaps: Int,
        val intact: Boolean,
    ) {
        val summary: String
            get() = when {
                intact -> "Journal intact: ${records.size} record(s)."
                else -> "Recovered ${records.size} record(s); dropped $droppedLines, collapsed $duplicateLines, $gaps gap(s)."
            }
    }

    private const val SEPARATOR = '|'

    fun encode(record: Record): String {
        val payload = listOf(record.seq, record.epochDay, record.blocked, record.allowed)
            .joinToString(SEPARATOR.toString())
        return payload + SEPARATOR + checksum(payload)
    }

    /** Appends one record, keeping the journal bounded by dropping the oldest lines. */
    fun append(existing: String, record: Record, maxLines: Int = 400): String {
        val lines = existing.lineSequence().filter { it.isNotBlank() }.toMutableList()
        lines += encode(record)
        val limit = maxLines.coerceAtLeast(1)
        val trimmed = if (lines.size > limit) lines.takeLast(limit) else lines
        return trimmed.joinToString("\n")
    }

    fun recover(text: String): Recovery {
        val records = ArrayList<Record>()
        var dropped = 0
        var duplicates = 0
        var gaps = 0
        var lastSeq = 0L

        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val record = parse(trimmed)
            if (record == null) {
                dropped += 1
                continue
            }
            if (record.seq <= lastSeq && records.isNotEmpty()) {
                // Duplicate or out-of-order write: keep the first copy, drop the replay.
                duplicates += 1
                continue
            }
            if (records.isNotEmpty() && record.seq > lastSeq + 1) gaps += 1
            records += record
            lastSeq = record.seq
        }

        return Recovery(
            records = records,
            lastSeq = lastSeq,
            droppedLines = dropped,
            duplicateLines = duplicates,
            gaps = gaps,
            intact = dropped == 0 && duplicates == 0 && gaps == 0,
        )
    }

    private fun parse(line: String): Record? {
        val parts = line.split(SEPARATOR)
        if (parts.size != 5) return null
        val seq = parts[0].toLongOrNull() ?: return null
        val day = parts[1].toLongOrNull() ?: return null
        val blocked = parts[2].toLongOrNull() ?: return null
        val allowed = parts[3].toLongOrNull() ?: return null
        if (seq < 0 || day < 0 || blocked < 0 || allowed < 0) return null
        val payload = parts.take(4).joinToString(SEPARATOR.toString())
        if (checksum(payload) != parts[4]) return null
        return Record(seq, day, blocked, allowed)
    }

    /** FNV-1a 32-bit; cheap, dependency-free, and good enough to catch torn writes. */
    private fun checksum(payload: String): String {
        var hash = 0x811C9DC5.toInt()
        for (byte in payload.toByteArray(Charsets.UTF_8)) {
            hash = hash xor (byte.toInt() and 0xFF)
            hash *= 0x01000193
        }
        return Integer.toHexString(hash)
    }
}
