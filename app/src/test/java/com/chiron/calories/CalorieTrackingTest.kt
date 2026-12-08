package com.chiron.calories

import com.chiron.core.common.CalorieEntry
import com.chiron.core.common.CalorieHistory
import com.chiron.core.common.CalorieTarget
import com.chiron.core.common.CalorieRecoverySnapshot
import com.chiron.core.common.changeWholeServings
import com.chiron.core.common.roundedServings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate

class CalorieTrackingTest {
    private val day = LocalDate.of(2026, 1, 10)

    @Test
    fun servingTotalsAreCalculatedWithoutRounding() {
        val food = CalorieEntry("a", day, "Rice", 180.5, 4.0, 1.5)
        assertEquals(270.75, food.calories, 0.00001)
        assertEquals(6.0, food.protein, 0.00001)
    }

    @Test
    fun targetsApplyFromTheirEffectiveDates() {
        val old = CalorieTarget(day, 2000.0, 120.0)
        val newer = CalorieTarget(day.plusDays(3), 2500.0, 150.0)
        val history = CalorieHistory(targets = listOf(newer, old))
        assertNull(history.targetFor(day.minusDays(1)))
        assertEquals(old, history.targetFor(day.plusDays(2)))
        assertEquals(newer, history.targetFor(day.plusDays(3)))
    }

    @Test
    fun globalTargetUsesLatestSavedTargetRegardlessOfViewedDate() {
        val old = CalorieTarget(day, 2000.0, 120.0)
        val newer = CalorieTarget(day.plusDays(3), 2500.0, 150.0)
        assertEquals(newer, CalorieHistory(targets = listOf(newer, old)).globalTarget())
        assertNull(CalorieHistory().globalTarget())
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonFiniteCaloriesAreRejected() {
        CalorieEntry("a", day, "", Double.NaN, 0.0, 1.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroServingsAreRejected() {
        CalorieEntry("a", day, "", 100.0, 10.0, 0.0)
    }

    @Test
    fun legacyAndExtendedJsonRoundTrip() {
        val original = """{"version":1,"entries":[{"id":"a","date":"2026-01-10","name":"Rice","calories":2,"protein":1,"servings":1.5}],"targets":[]}"""
        val legacy = CalorieHistory.parse(original)
        assertNull(legacy.entries.single().foodId)
        assertEquals(emptyList<CalorieRecoverySnapshot>(), legacy.recoverySnapshots)
        assertEquals(1.5, legacy.entries.single().servings, 0.0)
        val extended = legacy.copy(entries = listOf(legacy.entries.single().copy(foodId = "food")),
            recoverySnapshots = listOf(CalorieRecoverySnapshot("snapshot", "legacy", original)))
        assertEquals(extended, CalorieHistory.parse(extended.toJson()))
        assertEquals(legacy, CalorieHistory.parse(extended.recoverySnapshots.single().originalJson))
    }

    @Test
    fun invalidVersionsDuplicatesAndSnapshotMetadataAreRejected() {
        val entry = CalorieEntry("a", day, "", 1.0, 1.0, 1.0)
        val target = CalorieTarget(day, 1.0, null)
        assertThrows(Exception::class.java) { CalorieHistory.parse("""{"version":2,"entries":[],"targets":[]}""") }
        assertThrows(Exception::class.java) { CalorieHistory.parse(CalorieHistory(entries = listOf(entry, entry)).toJson()) }
        assertThrows(Exception::class.java) { CalorieHistory.parse(CalorieHistory(targets = listOf(target, target)).toJson()) }
        assertThrows(Exception::class.java) {
            CalorieHistory.parse("""{"version":1,"entries":[],"targets":[],"recoverySnapshots":[{"id":"x","origin":"legacy","originalJson":"bad"}]}""")
        }
        val snapshot = CalorieRecoverySnapshot("x", "legacy", "{}")
        assertThrows(Exception::class.java) {
            CalorieHistory.parse(CalorieHistory(recoverySnapshots = listOf(snapshot, snapshot)).toJson())
        }
    }

    @Test
    fun conversionRejectsUnsafeArithmetic() {
        assertEquals(2.0, roundedServings(CalorieEntry("a", day, "", 1.0, 1.0, 1.2)), 0.0)
        assertEquals(2.0, changeWholeServings(1.0, 1), 0.0)
        assertEquals(0.0, changeWholeServings(1.0, -1), 0.0)
        assertEquals(1.25, changeWholeServings(0.25, 1), 0.0)
        assertThrows(IllegalArgumentException::class.java) { changeWholeServings(Double.NaN, 1) }
        assertThrows(IllegalArgumentException::class.java) { changeWholeServings(Double.POSITIVE_INFINITY, 1) }
        assertThrows(IllegalArgumentException::class.java) { changeWholeServings(Double.MAX_VALUE, 1) }
        assertThrows(IllegalArgumentException::class.java) {
            roundedServings(CalorieEntry("a", day, "", 0.0, 0.0, Double.MAX_VALUE))
        }
        assertThrows(IllegalArgumentException::class.java) {
            roundedServings(CalorieEntry("a", day, "", Double.MAX_VALUE / 1.5, 0.0, 1.5))
        }
    }
}
