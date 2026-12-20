package com.chiron.core.common

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FoodVersionOperationsTest {
    private val date = LocalDate.of(2026, 11, 29)
    private val food = CalorieEntry("old", date, "Oats", 100.0, 10.0, 1.234,
        description = "", foodId = "old-food")

    private fun manage(history: CalorieHistory, action: CalorieFoodManagement): CalorieHistory =
        applyCalorieEditorSave(history, CalorieEditorSave(emptyList(), management = action))

    @Test
    fun archiveAndCreateRetainsHistoryAndSeparatesSameNameSources() {
        val older = food.copy(id = "older", date = date.minusDays(1), servings = 0.5)
        val history = CalorieHistory(listOf(food, older))
        val draft = food.copy(id = "new", servings = 0.25, caloriesPerServing = 120.0)
        val result = applyCalorieEditorSave(history, CalorieEditorSave(
            listOf(draft), foodEdits = listOf(CalorieFoodEdit(draft.id, FoodEditMode.ArchiveAndCreate, food.foodId)),
            expectedEntries = history.entries
        ))
        val active = result.entries.single { it.id == draft.id }
        assertEquals(listOf(food, older), result.entries.filter { it.foodId == food.foodId })
        assertNotEquals(food.foodId, active.foodId)
        assertEquals(setOf("old-food"), result.archivedFoodIds)
        assertEquals(listOf(active), foodSuggestions(result, "oats"))
        assertTrue(foodNutritionConflicts(result).isEmpty())
        val staleDraft = food.copy(id = "archived-selection", servings = 0.25)
        assertThrows(IllegalArgumentException::class.java) {
            applyCalorieEditorSave(result, CalorieEditorSave(listOf(staleDraft), expectedEntries = result.entries))
        }
        assertEquals(listOf(food, older), history.entries)
    }

    @Test
    fun managementChangesOnlySelectedActiveVersionAndRequiresNutritionConfirmation() {
        val archived = food.copy(id = "archived", foodId = "archived-food", caloriesPerServing = 80.0)
        val history = CalorieHistory(listOf(food, archived), archivedFoodIds = setOf("archived-food"))
        val change = CalorieFoodManagement("old-food", newName = "Porridge", description = "Warm",
            caloriesPerServing = 110.0, proteinPerServing = 11.0)
        assertThrows(IllegalArgumentException::class.java) { manage(history, change) }
        val result = manage(history, change.copy(nutritionConfirmed = true))
        assertEquals(food.copy(name = "Porridge", description = "Warm",
            caloriesPerServing = 110.0, proteinPerServing = 11.0), result.entries.first())
        assertEquals(archived, result.entries.last())
        assertEquals(listOf(food, archived), history.entries)
    }

    @Test
    fun logAndManagementRenamesUseTheSameLinkedFoodRules() {
        val older = food.copy(id = "older", date = date.minusDays(1), servings = 0.5)
        val other = food.copy(id = "other", name = "Rice", foodId = "rice")
        val history = CalorieHistory(listOf(food, older, other))
        fun editLog(name: String, calories: Double = food.caloriesPerServing, confirmed: Boolean = false) =
            applyCalorieEditorSave(history, CalorieEditorSave(
                listOf(food.copy(name = name, caloriesPerServing = calories)),
                originalIds = setOf(food.id),
                foodEdits = listOf(CalorieFoodEdit(food.id, FoodEditMode.OverwriteExisting, food.foodId, confirmed)),
                expectedEntries = history.entries
            ))
        fun editManagement(name: String, calories: Double = food.caloriesPerServing, confirmed: Boolean = false) =
            manage(history, CalorieFoodManagement("old-food", newName = name,
                caloriesPerServing = calories, nutritionConfirmed = confirmed))

        listOf("oats", "Rolled oats").forEach { name ->
            val fromLog = editLog(name).entries.associateBy { it.id }
            val fromManagement = editManagement(name).entries.associateBy { it.id }
            assertEquals(fromManagement, fromLog)
            assertEquals(name, fromLog.getValue(older.id).name)
            assertEquals(other, fromLog.getValue(other.id))
        }
        listOf("", "rice").forEach { name ->
            assertThrows(IllegalArgumentException::class.java) { editLog(name) }
            assertThrows(IllegalArgumentException::class.java) { editManagement(name) }
        }
        assertThrows(IllegalArgumentException::class.java) { editLog("oats", 120.0) }
        assertThrows(IllegalArgumentException::class.java) { editManagement("oats", 120.0) }
        assertEquals(editManagement("oats", 120.0, true).entries.associateBy { it.id },
            editLog("oats", 120.0, true).entries.associateBy { it.id })
        assertEquals(listOf(food, older, other), history.entries)
    }

    @Test
    fun mergeTargetsActiveIdentityAndRejectsArchivedTarget() {
        val archived = food.copy(id = "archived", foodId = "archived-food", caloriesPerServing = 80.0)
        val target = food.copy(id = "target", name = "Rice", foodId = "rice", servings = 2.0)
        val history = CalorieHistory(listOf(food, archived, target), archivedFoodIds = setOf("archived-food"))
        assertThrows(IllegalArgumentException::class.java) {
            manage(history, CalorieFoodManagement("old-food", targetFoodId = "archived-food"))
        }
        val result = manage(history, CalorieFoodManagement("old-food", targetFoodId = "rice"))
        assertEquals(food.copy(name = target.name, foodId = target.foodId), result.entries.first())
        assertEquals(archived, result.entries[1])
        assertEquals(target, result.entries[2])
        assertEquals(listOf(food, archived, target), history.entries)
    }

    @Test
    fun unarchiveRequiresUniqueNameAndPreservesArchivedNutrition() {
        val active = food.copy(id = "active", foodId = "active-food", caloriesPerServing = 120.0)
        val history = CalorieHistory(listOf(food, active), archivedFoodIds = setOf("old-food"))
        val action = CalorieFoodManagement("old-food", action = FoodManagementAction.Unarchive)
        assertThrows(IllegalArgumentException::class.java) { manage(history, action) }
        assertThrows(IllegalArgumentException::class.java) {
            manage(history, action.copy(newName = "Old oats", caloriesPerServing = 200.0))
        }
        val result = manage(history, action.copy(newName = "Old oats"))
        assertEquals(food.copy(name = "Old oats"), result.entries.first())
        assertEquals(active, result.entries.last())
        assertTrue(result.archivedFoodIds.isEmpty())
        assertEquals(setOf("old-food"), history.archivedFoodIds)
    }

    @Test
    fun relogAddsExactDecimalsWithoutChangingArchivedSameName() {
        val active = food.copy(id = "active", foodId = "active-food", servings = 0.1)
        val history = CalorieHistory(listOf(food, active), archivedFoodIds = setOf("old-food"))
        val draft = active.copy(id = "draft", servings = 0.2)
        val result = applyCalorieEditorSave(history, CalorieEditorSave(listOf(draft), expectedEntries = history.entries))
        assertEquals(food, result.entries.first())
        assertEquals(active.copy(servings = 0.3), result.entries.last())
        assertEquals(listOf(food, active), history.entries)
    }

    @Test
    fun staleSnapshotsAndUnrepresentableSumsFailAtomically() {
        val current = food.copy(servings = 1.235)
        val history = CalorieHistory(listOf(current))
        val draft = current.copy(id = "draft", servings = 0.2)
        assertThrows(IllegalArgumentException::class.java) {
            applyCalorieEditorSave(history, CalorieEditorSave(listOf(draft), expectedEntries = listOf(food)))
        }
        val huge = food.copy(servings = 9_007_199_254_740_992.0)
        val hugeHistory = CalorieHistory(listOf(huge))
        val small = huge.copy(id = "small", servings = 0.01)
        assertThrows(IllegalArgumentException::class.java) {
            applyCalorieEditorSave(hugeHistory, CalorieEditorSave(listOf(small), expectedEntries = hugeHistory.entries))
        }
        assertEquals(listOf(current), history.entries)
        assertEquals(listOf(huge), hugeHistory.entries)
    }

    @Test
    fun legacyPrecisionSurvivesEditsAndBlankDescriptionCompletion() {
        val other = food.copy(id = "other", date = date.minusDays(1), servings = 0.333)
        val history = CalorieHistory(listOf(food, other))
        val draft = food.copy(description = "Whole grain")
        val result = applyCalorieEditorSave(history, CalorieEditorSave(
            listOf(draft), originalIds = setOf(food.id), expectedEntries = history.entries
        ))
        assertEquals(draft, result.entries.single { it.id == food.id })
        assertEquals(other.copy(description = "Whole grain"), result.entries.single { it.id == other.id })
        assertThrows(IllegalArgumentException::class.java) {
            applyCalorieEditorSave(history, CalorieEditorSave(
                listOf(food.copy(servings = 1.235)), originalIds = setOf(food.id), expectedEntries = history.entries
            ))
        }
        assertEquals(listOf(food, other), history.entries)
    }
}
