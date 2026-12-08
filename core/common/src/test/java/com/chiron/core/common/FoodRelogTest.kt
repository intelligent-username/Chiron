package com.chiron.core.common

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FoodRelogTest {
    private val date = LocalDate.of(2026, 11, 29)
    private val food = CalorieEntry("existing", date, "Oats", 380.0, 17.0, 2.0,
        description = "Saved food", foodId = "oats")

    @Test
    fun foodSearchRanksDirectMatchesBeforeSimilarNames() {
        val foods = listOf(
            food.copy(id = "typo", name = "Oates", foodId = "typo"),
            food.copy(id = "contains", name = "Goats Milk", foodId = "contains"),
            food.copy(id = "prefix", name = "Oats Bowl", foodId = "prefix"),
            food.copy(id = "unrelated", name = "Rice", foodId = "unrelated"),
            food
        )
        assertEquals(listOf("Oats", "Oats Bowl", "Goats Milk", "Oates"),
            foodSuggestions(foods, "oats").map { it.name })
        assertEquals(foods, rankFoodSearch(foods, ""))
        assertEquals(emptyList<CalorieEntry>(), foodSuggestions(foods, ""))
    }

    @Test
    fun relogAddsServingsAndPreservesExistingEntry() {
        val history = CalorieHistory(listOf(food))
        val incoming = food.copy(id = "new-log", servings = 3.0)
        val updated = applyCalorieEditorSave(history, CalorieEditorSave(
            listOf(incoming), expectedEntries = history.entries))
        assertEquals(listOf(food.copy(servings = 5.0)), updated.entries)
        assertEquals(1900.0, updated.entries.single().calories, 0.0)
        assertEquals(85.0, updated.entries.single().protein, 0.0)
        assertEquals(listOf(food), history.entries)
    }

    @Test
    fun onlySameDayIsIncrementedAndDifferentFoodsStaySeparate() {
        val yesterday = food.copy(id = "yesterday", date = date.minusDays(1), servings = 4.0)
        val other = food.copy(id = "other", name = "Rice", foodId = "rice")
        val history = CalorieHistory(listOf(food, yesterday, other))
        val updated = applyCalorieEditorSave(history,
            CalorieEditorSave(listOf(food.copy(id = "new-log", servings = 1.0)),
                expectedEntries = history.entries))
        assertEquals(3, updated.entries.size)
        assertEquals(food.copy(servings = 3.0), updated.entries.first { it.id == food.id })
        assertEquals(yesterday, updated.entries.first { it.id == yesterday.id })
        assertEquals(other, updated.entries.first { it.id == other.id })
    }

    @Test
    fun repeatedRowsInOneNewLogBecomeOneEntry() {
        val first = food.copy(id = "first-draft", foodId = null)
        val second = first.copy(id = "second-draft", servings = 3.0)
        val updated = applyCalorieEditorSave(CalorieHistory(), CalorieEditorSave(listOf(first, second)))
        val saved = updated.entries.single()
        assertEquals(first.id, saved.id)
        assertEquals(5.0, saved.servings, 0.0)
        assertTrue(saved.foodId != null)
    }

    @Test
    fun unnamedLogsRemainIndependent() {
        val original = food.copy(name = "", foodId = null)
        val incoming = original.copy(id = "new-unnamed")
        val updated = applyCalorieEditorSave(CalorieHistory(listOf(original)),
            CalorieEditorSave(listOf(incoming)))
        assertEquals(listOf(original, incoming), updated.entries)
    }

    @Test
    fun editingADaySetsQuantityWithoutIncrementingOrMergingOldDuplicates() {
        val duplicate = food.copy(id = "old-duplicate", servings = 1.0)
        val history = CalorieHistory(listOf(food, duplicate))
        val edited = food.copy(servings = 4.0)
        val updated = applyCalorieEditorSave(history, CalorieEditorSave(
            listOf(edited, duplicate), setOf(food.id, duplicate.id), expectedEntries = history.entries
        ))
        assertEquals(listOf(edited, duplicate), updated.entries)
    }

    @Test
    fun previouslyLoggedFoodOnAnotherDayGetsANewEntry() {
        val incoming = food.copy(id = "next-day", date = date.plusDays(1), servings = 1.0)
        val history = CalorieHistory(listOf(food))
        val updated = applyCalorieEditorSave(history,
            CalorieEditorSave(listOf(incoming), expectedEntries = history.entries))
        assertEquals(2, updated.entries.size)
        assertNotEquals(updated.entries[0].id, updated.entries[1].id)
        assertEquals(food, updated.entries.first())
    }

    @Test
    fun conflictingDefinitionsAndUnsafeSumsFailWithoutChangingHistory() {
        val history = CalorieHistory(listOf(food))
        assertThrows(IllegalArgumentException::class.java) {
            applyCalorieEditorSave(history,
                CalorieEditorSave(listOf(food.copy(id = "conflict", caloriesPerServing = 500.0)),
                    expectedEntries = history.entries))
        }
        val large = food.copy(servings = 4_503_599_627_370_496.0)
        val largeHistory = CalorieHistory(listOf(large))
        assertThrows(IllegalArgumentException::class.java) {
            applyCalorieEditorSave(largeHistory,
                CalorieEditorSave(listOf(large.copy(id = "too-many", servings = 0.01)),
                    expectedEntries = largeHistory.entries))
        }
        assertEquals(listOf(food), history.entries)
        assertEquals(listOf(large), largeHistory.entries)
    }

    @Test
    fun relogStillArchivesOriginalAndCanBeRolledBackExactly() {
        val raw = CalorieHistory(listOf(food)).toJson()
        val originalValues = mapOf(LEGACY_HISTORY_KEY to raw)
        val upgrade = planFoodTransition(originalValues, FoodCommand.Upgrade) as FoodTransition.Success
        val values = originalValues + upgrade.writes
        val request = CalorieEditorSave(listOf(food.copy(id = "new-log", servings = 1.0)),
            expectedEntries = listOf(food))
        val saved = planFoodTransition(values, FoodCommand.Save(
            requireNotNull(upgrade.state.token), FoodWriteKind.Save,
            { applyCalorieEditorSave(it, request) }
        )) as FoodTransition.Success
        assertEquals(listOf(food.copy(servings = 3.0)), saved.state.history!!.entries)
        val baseline = saved.state.revisions.single { it.isBaseline }
        assertEquals(raw, baseline.raw)
        val restored = planFoodTransition(values + saved.writes, FoodCommand.Restore(
            requireNotNull(saved.state.token), baseline.id
        )) as FoodTransition.Success
        assertEquals(raw, restored.writes[LEGACY_HISTORY_KEY])
    }
}
