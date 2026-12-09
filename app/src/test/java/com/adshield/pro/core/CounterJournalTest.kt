package com.adshield.pro.core

import com.adshield.pro.core.stats.CounterJournal
import com.adshield.pro.core.stats.CounterJournal.Record
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R20-18 / EV-031 - a torn write must cost one line, not a day of statistics. */
class CounterJournalTest {

    @Test
    fun roundTripKeepsEveryRecord() {
        var journal = ""
        for (seq in 1L..5L) {
            journal = CounterJournal.append(journal, Record(seq, epochDay = 20_000 + seq, blocked = seq * 10, allowed = seq * 5))
        }
        val recovery = CounterJournal.recover(journal)
        assertEquals(5, recovery.records.size)
        assertEquals(5L, recovery.lastSeq)
        assertTrue(recovery.intact)
        assertEquals("Journal intact: 5 record(s).", recovery.summary)
        assertEquals(50L, recovery.records.last().blocked)
    }

    @Test
    fun tornLastLineIsDroppedNotFatal() {
        val good = CounterJournal.encode(Record(1, 20_001, 10, 20))
        val torn = CounterJournal.encode(Record(2, 20_002, 30, 40)).dropLast(3)
        val recovery = CounterJournal.recover("$good\n$torn\n")
        assertEquals(1, recovery.records.size)
        assertEquals(1, recovery.droppedLines)
        assertFalse(recovery.intact)
        assertTrue(recovery.summary.contains("dropped 1"))
    }

    @Test
    fun replayedRecordIsCollapsed() {
        val line = CounterJournal.encode(Record(3, 20_003, 10, 10))
        val recovery = CounterJournal.recover("$line\n$line\n")
        assertEquals(1, recovery.records.size)
        assertEquals(1, recovery.duplicateLines)
    }

    @Test
    fun gapInSequenceIsCounted() {
        val journal = listOf(
            CounterJournal.encode(Record(1, 1, 1, 1)),
            CounterJournal.encode(Record(4, 2, 2, 2)),
        ).joinToString("\n")
        val recovery = CounterJournal.recover(journal)
        assertEquals(1, recovery.gaps)
        assertEquals(2L, recovery.lastSeq)
        assertFalse(recovery.intact)
    }

    @Test
    fun garbageLinesAreIgnored() {
        val recovery = CounterJournal.recover("hello\n\n42|1|2|3|deadbeef\n")
        assertEquals(0, recovery.records.size)
        assertEquals(2, recovery.droppedLines)
    }

    @Test
    fun checksumCatchesTampering() {
        val line = CounterJournal.encode(Record(1, 20_001, 10, 20))
        val tampered = line.replace("|10|", "|99|")
        assertEquals(0, CounterJournal.recover(tampered).records.size)
    }

    @Test
    fun appendKeepsTheJournalBounded() {
        var journal = ""
        for (seq in 1L..20L) {
            journal = CounterJournal.append(journal, Record(seq, 1, seq, 0), maxLines = 5)
        }
        assertEquals(5, journal.lines().size)
        val recovery = CounterJournal.recover(journal)
        assertEquals(20L, recovery.lastSeq)
        assertEquals(5, recovery.records.size)
        assertTrue(recovery.intact)
    }

    @Test
    fun emptyJournalRecoversToNothing() {
        val recovery = CounterJournal.recover("")
        assertEquals(0, recovery.records.size)
        assertEquals(0L, recovery.lastSeq)
        assertTrue(recovery.intact)
    }
}
