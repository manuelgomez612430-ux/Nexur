package com.gomezmart.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class ReminderSchedulerTest {
    private val lima = TimeZone.getTimeZone("America/Lima")

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance(lima).apply {
            clear()
            set(year, month, day, hour, minute, 0)
        }.timeInMillis

    @Test
    fun beforeEight_runsSameMorning() {
        val now = at(2026, Calendar.DECEMBER, 12, 6, 30)
        assertEquals(TimeUnit.MINUTES.toMillis(90), ReminderScheduler.delayUntilNextRun(now, lima, 8))
    }

    @Test
    fun afterEight_runsNextMorning() {
        val now = at(2026, Calendar.DECEMBER, 12, 20, 0)
        assertEquals(TimeUnit.HOURS.toMillis(12), ReminderScheduler.delayUntilNextRun(now, lima, 8))
    }

    @Test
    fun exactlyEight_waitsForTomorrow() {
        val now = at(2026, Calendar.DECEMBER, 12, 8, 0)
        assertEquals(TimeUnit.HOURS.toMillis(24), ReminderScheduler.delayUntilNextRun(now, lima, 8))
    }

    @Test
    fun endOfYear_rollsOver() {
        val now = at(2026, Calendar.DECEMBER, 31, 23, 0)
        assertEquals(TimeUnit.HOURS.toMillis(9), ReminderScheduler.delayUntilNextRun(now, lima, 8))
    }

    @Test
    fun morningWindow() {
        assertTrue(ReminderScheduler.isMorningRun(8))
        assertTrue(ReminderScheduler.isMorningRun(5))
        assertTrue(ReminderScheduler.isMorningRun(11))
        assertFalse(ReminderScheduler.isMorningRun(12))
        assertFalse(ReminderScheduler.isMorningRun(4))
    }

    @Test
    fun dayKey_changesAtMidnight() {
        val late = at(2026, Calendar.DECEMBER, 12, 23, 59)
        val early = at(2026, Calendar.DECEMBER, 13, 0, 1)
        assertEquals(ReminderScheduler.dayKey(late, lima), ReminderScheduler.dayKey(late - 3_600_000, lima))
        assertNotEquals(ReminderScheduler.dayKey(late, lima), ReminderScheduler.dayKey(early, lima))
    }
}
