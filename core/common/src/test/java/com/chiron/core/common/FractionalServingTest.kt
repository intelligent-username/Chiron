package com.chiron.core.common

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FractionalServingTest {
    private val date = LocalDate.of(2026, 11, 29)
    private val legacy = CalorieEntry("legacy", date, "Oats", 100.0, 20.0, 1.234)

    @Test
    fun decimalValidatorAcceptsBoundariesAndEquivalentNumericValues() {
        listOf(0.01, 1.25, 1.0, 1.00, 100.0).forEach(::requireDecimalServings)
    }

    @Test
    fun decimalValidatorRejectsInvalidValues() {
        listOf(0.0, -0.01, 0.001, 1.234, Double.NaN,
            Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach { value ->
            assertThrows(IllegalArgumentException::class.java) { requireDecimalServings(value) }
        }
    }

    @Test
    fun stepsExactlyOneAndClampsOnlyBelowMinimum() {
        assertEquals(1.25, changeDecimalServings(0.25, 1), 0.0)
        assertEquals(0.25, changeDecimalServings(1.25, -1), 0.0)
        assertEquals(0.01, changeDecimalServings(1.01, -1), 0.0)
        assertEquals(0.0, changeDecimalServings(0.25, -1), 0.0)
        assertEquals(0.0, changeDecimalServings(1.0, -1), 0.0)
        assertEquals(1.0, changeDecimalServings(0.0, 1), 0.0)
        assertEquals(2.234, changeDecimalServings(1.234, 1), 0.0)
        assertEquals(1.25, changeWholeServings(0.25, 1), 0.0)
    }

    @Test
    fun steppingRejectsInvalidArgumentsAndUnrepresentableResults() {
        listOf(-0.01, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
            .forEach { value ->
                assertThrows(IllegalArgumentException::class.java) { changeDecimalServings(value, 1) }
            }
        assertThrows(IllegalArgumentException::class.java) { changeDecimalServings(1.0, 0) }
        assertThrows(IllegalArgumentException::class.java) { changeDecimalServings(1.0, 2) }
        assertThrows(IllegalArgumentException::class.java) { changeDecimalServings(Double.MAX_VALUE, 1) }
    }

    @Test
    fun zeroPreviewCannotBecomeAnEntryOrRemoveTheOriginal() {
        val history = CalorieHistory(listOf(legacy.copy(servings = 0.25)))
        val preview = changeDecimalServings(history.entries.single().servings, -1)
        assertEquals(0.0, preview, 0.0)
        assertThrows(IllegalArgumentException::class.java) {
            history.entries.single().copy(servings = preview)
        }
        assertEquals(0.25, history.entries.single().servings, 0.0)
        assertEquals("legacy", history.entries.single().id)
    }

    @Test
    fun entryRejectsNonfiniteProductsWithoutRoundingNutrition() {
        val entry = legacy.copy(servings = 1.25)
        assertEquals(125.0, entry.calories, 0.0)
        assertEquals(25.0, entry.protein, 0.0)
        assertThrows(IllegalArgumentException::class.java) {
            legacy.copy(caloriesPerServing = Double.MAX_VALUE, servings = 2.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            legacy.copy(proteinPerServing = Double.MAX_VALUE, servings = 2.0)
        }
    }

    @Test
    fun normalizationLinksLegacyEntriesWithoutChangingPrecision() {
        val small = legacy.copy(id = "small", servings = 0.001)
        val history = CalorieHistory(listOf(legacy, small))
        val raw = history.toJson()
        val normalized = normalizeCalorieHistory(history, raw)
        assertEquals(legacy.servings.toBits(), normalized.entries[0].servings.toBits())
        assertEquals(small.servings.toBits(), normalized.entries[1].servings.toBits())
        assertNotNull(normalized.entries[0].foodId)
        assertEquals(normalized.entries[0].foodId, normalized.entries[1].foodId)
        assertEquals(raw, normalized.recoverySnapshots.single().originalJson)
        assertEquals(history.entries, CalorieHistory.parse(raw).entries)
    }

    @Test
    fun targetOnlySaveAndRestorePreserveLegacyFraction() {
        val raw = CalorieHistory(listOf(legacy)).toJson()
        val initial = mapOf(LEGACY_HISTORY_KEY to raw)
        val upgrade = planFoodTransition(initial, FoodCommand.Upgrade) as FoodTransition.Success
        val upgraded = initial + upgrade.writes
        val save = planFoodTransition(upgraded, FoodCommand.Save(
            requireNotNull(upgrade.state.token), FoodWriteKind.Save,
            { it.copy(targets = listOf(CalorieTarget(date, 2000.0, 100.0))) }
        )) as FoodTransition.Success
        val savedEntry = requireNotNull(save.state.history).entries.single()
        assertEquals(legacy.servings.toBits(), savedEntry.servings.toBits())
        assertEquals(legacy.calories, savedEntry.calories, 0.0)
        assertEquals(legacy.protein, savedEntry.protein, 0.0)
        val baseline = save.state.revisions.single { it.isBaseline }
        val restored = planFoodTransition(upgraded + save.writes,
            FoodCommand.Restore(requireNotNull(save.state.token), baseline.id)) as FoodTransition.Success
        assertEquals(raw, restored.writes[LEGACY_HISTORY_KEY])
        assertEquals(legacy.servings.toBits(), requireNotNull(restored.state.history).entries.single().servings.toBits())
        assertTrue(initial.size == 1)
    }
}
