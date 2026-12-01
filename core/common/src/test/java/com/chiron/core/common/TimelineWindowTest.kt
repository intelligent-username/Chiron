package com.chiron.core.common

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineWindowTest {
    private val today = LocalDate.of(2026, 11, 30)
    private val sunday = LocalDate.of(2026, 11, 22)
    private val earliest = LocalDate.of(2026, 10, 1)

    @Test
    fun oneWeekStartsExactlyOnSelectedSundayAndEndsSaturday() {
        val window = TimelineWindow.startingAt(sunday, 7, earliest, today)
        assertEquals(sunday, window.start)
        assertEquals(DayOfWeek.SUNDAY, window.start.dayOfWeek)
        assertEquals(DayOfWeek.SATURDAY, window.end.dayOfWeek)
        assertEquals(6L, ChronoUnit.DAYS.between(window.start, window.end))
    }

    @Test
    fun pagingPreservesSelectedWeekAlignment() {
        val window = TimelineWindow.startingAt(sunday, 7, earliest, today)
        assertEquals(sunday.minusWeeks(1), window.previous().start)
        assertEquals(window, window.previous().next())
        assertEquals(sunday.plusWeeks(1), window.next().start)
        assertEquals(DayOfWeek.SUNDAY, window.next().start.dayOfWeek)
    }

    @Test
    fun currentPartialWeekKeepsItsSundayInsteadOfShiftingBackwards() {
        val currentSunday = LocalDate.of(2026, 11, 29)
        val window = TimelineWindow.startingAt(currentSunday, 7, earliest, today)
        assertEquals(currentSunday, window.start)
        assertEquals(LocalDate.of(2026, 12, 5), window.end)
        assertFalse(window.canGoNext)
        assertEquals(window, window.next())
        assertEquals(window, window.previous().next())
    }

    @Test
    fun firstLogInMiddleOfWeekDoesNotShiftSelectedStart() {
        val window = TimelineWindow.startingAt(sunday, 7, sunday.plusDays(3), today)
        assertEquals(sunday, window.start)
        assertFalse(window.canGoPrevious)
        assertEquals(window, window.previous())
    }

    @Test
    fun increasingRangeKeepsChosenStartingDate() {
        val oneWeek = TimelineWindow.startingAt(sunday, 7, earliest, today)
        val twoWeeks = TimelineWindow.startingAt(oneWeek.start, 14, earliest, today)
        assertEquals(oneWeek.start, twoWeeks.start)
        assertEquals(sunday.plusDays(13), twoWeeks.end)
    }

    @Test
    fun rangeCrossesYearBoundaryWithoutAnExtraDay() {
        val start = LocalDate.of(2026, 12, 27)
        val window = TimelineWindow.startingAt(start, 7, earliest, LocalDate.of(2027, 1, 4))
        assertEquals(start, window.start)
        assertEquals(LocalDate.of(2027, 1, 2), window.end)
    }

    @Test
    fun legacyTodayAnchoredPagingIsUnchanged() {
        val window = TimelineWindow.endingAt(today, 7, earliest, today)
        assertEquals(today.minusDays(6), window.start)
        assertEquals(today.minusDays(7), window.previous().end)
        assertEquals(window, window.previous().next())
        assertFalse(window.canGoNext)
        assertTrue(window.canGoPrevious)
    }

    @Test
    fun emptyHistoryAndFutureSelectionRemainBounded() {
        val window = TimelineWindow.startingAt(today.plusDays(10), 7, null, today)
        assertEquals(today, window.start)
        assertFalse(window.canGoPrevious)
        assertFalse(window.canGoNext)
    }
}
