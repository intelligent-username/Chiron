package com.chiron.core.common

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FoodNutritionConflictTest {
    private val date = LocalDate.of(2026, 11, 29)
    private val food = CalorieEntry("first", date, "Oats", 380.0, 17.0, 1.0,
        description = "Original description", foodId = "oats")

    @Test
    fun repeatedLogsAndDescriptionChangesAreNotNutritionConflicts() {
        val entries = listOf(food, food.copy(
            id = "second", date = date.minusDays(1), servings = 3.0,
            description = "Edited description", foodId = "legacy-oats"
        ))
        assertTrue(foodNutritionConflicts(entries).isEmpty())
        assertTrue(conflictingFoodNames(entries).isEmpty())
        assertTrue(sameFoodNutrition(entries.first(), entries.last()))
        assertFalse(sameFoodDetails(entries.first(), entries.last()))
    }

    @Test
    fun realConflictsIncludeEveryVersionAndItsLogsInStableOrder() {
        val entries = listOf(
            food,
            food.copy(id = "older", date = date.minusDays(1), servings = 2.0),
            food.copy(id = "different-calories", caloriesPerServing = 381.0, foodId = "variant"),
            food.copy(id = "different-protein", proteinPerServing = 18.0, foodId = "protein-variant")
        )
        val original = entries.toList()
        val conflicts = foodNutritionConflicts(entries)
        assertEquals(listOf("oats"), conflicts.map { it.nameKey })
        assertEquals(3, conflicts.single().variants.size)
        assertEquals(listOf(2, 1, 1), conflicts.single().variants.map { it.size })
        assertEquals(entries.map { it.id }.toSet(),
            conflicts.single().variants.flatten().map { it.id }.toSet())
        assertEquals(conflicts, foodNutritionConflicts(entries.reversed()))
        assertEquals(original, entries)
    }

    @Test
    fun matchingUsesNormalizedNamesButNotUnnamedEntries() {
        val entries = listOf(
            food.copy(name = " Green\u00a0Apple "),
            food.copy(id = "other", name = "greenapple", caloriesPerServing = 100.01),
            food.copy(id = "unnamed", name = "", caloriesPerServing = 1.0),
            food.copy(id = "blank", name = " \t", caloriesPerServing = 2.0)
        )
        val conflicts = foodNutritionConflicts(entries)
        assertEquals(setOf("greenapple"), conflictingFoodNames(entries))
        assertEquals(100.01, conflicts.single().variants.first().first().caloriesPerServing, 0.0)
    }

    @Test
    fun importedDailyTotalsAreNotReusableFoodVariants() {
        val totals = listOf(
            NotebookFood(1, date, 1500.0, 80.0),
            NotebookFood(2, date.minusDays(1), 2000.0, 100.0)
        ).map(NutritionNotebookParser::calorieEntry)
        assertTrue(foodNutritionConflicts(totals).isEmpty())
        val manuallyNamedFoods = listOf(
            food.copy(name = "Daily total"),
            food.copy(id = "manual-other", name = "Daily total", caloriesPerServing = 500.0)
        )
        assertEquals(setOf("dailytotal"), conflictingFoodNames(totals + manuallyNamedFoods))
    }

    @Test
    fun equivalentZerosAndNumericFormattingDoNotCreateConflicts() {
        val first = food.copy(caloriesPerServing = 0.0, proteinPerServing = -0.0)
        val second = first.copy(id = "zero", caloriesPerServing = -0.0, proteinPerServing = 0.0)
        assertTrue(sameFoodNutrition(first, second))
        assertTrue(foodNutritionConflicts(listOf(first, second)).isEmpty())
        assertTrue(sameFoodNutrition(food, food.copy(caloriesPerServing = "380.00".toDouble())))
        assertFalse(sameFoodNutrition(food, food.copy(caloriesPerServing = 380.01)))
        assertFalse(sameFoodNutrition(food, food.copy(proteinPerServing = 17.01)))
    }

    @Test
    fun metadataOverwritePreservesAllHistoricalNutritionAndQuantities() {
        val second = food.copy(id = "second", date = date.minusDays(1), servings = 2.0)
        val history = CalorieHistory(listOf(food, second))
        val changed = food.copy(name = "Renamed oats", description = "Updated description")
        assertTrue(sameFoodNutrition(food, changed))
        val request = CalorieEditorSave(
            entries = listOf(changed), originalIds = setOf(food.id),
            foodEdits = listOf(CalorieFoodEdit(food.id, FoodEditMode.OverwriteExisting, food.foodId)),
            expectedEntries = history.entries
        )
        val updated = applyCalorieEditorSave(history, request)
        assertTrue(updated.entries.all { it.name == changed.name && it.description == changed.description })
        assertEquals(history.entries.sumOf { it.calories }, updated.entries.sumOf { it.calories }, 0.0)
        assertEquals(history.entries.sumOf { it.protein }, updated.entries.sumOf { it.protein }, 0.0)
        assertEquals(history.entries.associate { it.id to (it.date to it.servings) },
            updated.entries.associate { it.id to (it.date to it.servings) })
    }
}
