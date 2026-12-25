package com.chiron.calories

import com.chiron.core.common.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class CalorieFoodOperationsTest {
    private val date = LocalDate.of(2026, 1, 1)
    private val first = CalorieEntry("a", date, "Oats", 40.0, 2.0, 1.0, foodId = "food")
    private val second = first.copy(id = "b", date = date.plusDays(1), servings = 2.0)

    @Test
    fun managementMergesConflictingFoodsWithoutDeletingLogs() {
        val replacement = first.copy(id = "c", foodId = "other", caloriesPerServing = 90.0,
            proteinPerServing = 8.0, description = "Different version")
        val history = CalorieHistory(listOf(first, second, replacement))
        val result = applyCalorieEditorSave(history, CalorieEditorSave(emptyList(),
            management = CalorieFoodManagement("food", targetFoodId = "other")))
        assertEquals(3, result.entries.size)
        assertEquals(replacement, result.entries.last())
        assertEquals(first.copy(foodId = "other", caloriesPerServing = 90.0,
            proteinPerServing = 8.0, description = "Different version"), result.entries[0])
        assertEquals(second.date, result.entries[1].date)
        assertEquals(second.servings, result.entries[1].servings, 0.0)
    }

    @Test
    fun managementRenamesAllLinkedLogsAndRejectsExistingNames() {
        val other = first.copy(id = "c", name = "Rice", foodId = "rice")
        val history = CalorieHistory(listOf(first, second, other))
        fun rename(name: String) = applyCalorieEditorSave(history, CalorieEditorSave(emptyList(),
            management = CalorieFoodManagement("food", newName = name)))
        val result = rename("Rolled Oats")
        assertEquals(listOf("Rolled Oats", "Rolled Oats", "Rice"), result.entries.map { it.name })
        assertThrows(IllegalArgumentException::class.java) { rename("rice") }
        assertThrows(IllegalArgumentException::class.java) { rename(" ") }
        assertThrows(IllegalArgumentException::class.java) {
            applyCalorieEditorSave(history, CalorieEditorSave(emptyList(),
                management = CalorieFoodManagement("food", targetFoodId = "missing")))
        }
    }

    @Test
    fun normalizationKeepsRawAndVariants() {
        val rows = listOf(first.copy(foodId = null, servings = 1.2),
            second.copy(name = " O\u00a0ATS ", foodId = null),
            first.copy(id = "c", foodId = null, caloriesPerServing = 50.0),
            first.copy(id = "d", name = "", foodId = null))
        val history = CalorieHistory(rows)
        val raw = history.toJson()
        val normalized = normalizeCalorieHistory(history, raw)
        assertEquals(1.2, normalized.entries[0].servings, 0.0)
        assertEquals(normalized.entries[0].foodId, normalized.entries[1].foodId)
        assertNotEquals(normalized.entries[0].foodId, normalized.entries[2].foodId)
        assertNull(normalized.entries[3].foodId)
        assertEquals(raw, normalized.recoverySnapshots.single().originalJson)
        assertEquals(normalized, normalizeCalorieHistory(normalized, normalized.toJson()))
    }

    @Test
    fun overwriteAndCreateHaveDifferentScope() {
        val history = CalorieHistory(listOf(first, second))
        val changed = first.copy(name = "New oats", caloriesPerServing = 80.0)
        val create = CalorieEditorSave(listOf(changed), setOf(first.id),
            listOf(CalorieFoodEdit(first.id, FoodEditMode.CreateNew, "food")), history.entries)
        val detached = applyCalorieEditorSave(history, create)
        assertNotEquals("food", detached.entries.first { it.id == "a" }.foodId)
        assertEquals(second, detached.entries.first { it.id == "b" })
        val overwrite = create.copy(entries = listOf(changed.copy(name = first.name)),
            foodEdits = listOf(CalorieFoodEdit("a", FoodEditMode.OverwriteExisting, "food",
                nutritionConfirmed = true)))
        val updated = applyCalorieEditorSave(history, overwrite)
        assertEquals(80.0, updated.entries.first { it.id == "b" }.caloriesPerServing, 0.0)
        assertEquals(2.0, updated.entries.first { it.id == "b" }.servings, 0.0)
    }

    @Test
    fun staleSnapshotsRejectChangesAndNewLinkedRows() {
        val history = CalorieHistory(listOf(first, second))
        val edit = CalorieFoodEdit("a", FoodEditMode.OverwriteExisting, "food")
        val request = CalorieEditorSave(listOf(first.copy(name = "Renamed")), setOf("a"),
            listOf(edit), history.entries)
        val stale = listOf(
            history.copy(entries = listOf(first.copy(servings = 3.0), second)),
            history.copy(entries = listOf(second)),
            history.copy(entries = listOf(first, second.copy(servings = 3.0))),
            history.copy(entries = history.entries + second.copy(id = "c"))
        )
        stale.forEach { assertThrows(IllegalArgumentException::class.java) { applyCalorieEditorSave(it, request) } }
        assertEquals(listOf(first, second), history.entries)
    }

    @Test
    fun mergePreservesSnapshotsAndFoodIds() {
        val snapshot = CalorieRecoverySnapshot("snapshot", "test", "{}")
        val old = CalorieHistory(listOf(first), recoverySnapshots = listOf(snapshot))
        val newer = CalorieHistory(listOf(first.copy(servings = 2.0)))
        assertEquals(1.0, mergeCalorieHistory(old, newer, false).entries.single().servings, 0.0)
        val replaced = mergeCalorieHistory(old, newer, true)
        assertEquals(2.0, replaced.entries.single().servings, 0.0)
        assertEquals("food", replaced.entries.single().foodId)
        assertEquals(listOf(snapshot), replaced.recoverySnapshots)
    }

    @Test
    fun saveAcceptsFractionsAndRejectsInvalidPrecisionWithoutChangingHistory() {
        val history = CalorieHistory(listOf(first))
        listOf(0.01, 0.5, 1.5).forEach { servings ->
            val request = CalorieEditorSave(listOf(first.copy(servings = servings)), setOf(first.id))
            assertEquals(servings, applyCalorieEditorSave(history, request).entries.single().servings, 0.0)
        }
        listOf(0.001, 1.234).forEach { servings ->
            val request = CalorieEditorSave(listOf(first.copy(servings = servings)), setOf(first.id))
            assertThrows(IllegalArgumentException::class.java) { applyCalorieEditorSave(history, request) }
        }
        assertEquals(first, history.entries.single())
    }

    @Test
    fun unnamedRowsRemainIndependentWithoutSharedFoodIds() {
        val rows = (1..12).map { index ->
            first.copy(id = "unnamed-$index", name = if (index % 2 == 0) " " else "", foodId = null)
        }
        val saved = applyCalorieEditorSave(CalorieHistory(), CalorieEditorSave(rows))
        assertEquals(rows.size, saved.entries.size)
        assertEquals(rows.size, saved.entries.map { it.id }.distinct().size)
        assertTrue(saved.entries.all { it.foodId == null })
    }

    @Test
    fun freshDayWithMultipleNewFoodsSavesBothRows() {
        val rows = listOf(
            first.copy(id = "new-a", name = "Apple", foodId = null),
            first.copy(id = "new-b", name = "Banana", foodId = null)
        )
        val saved = applyCalorieEditorSave(CalorieHistory(), CalorieEditorSave(rows))
        assertEquals(rows.map { it.id }, saved.entries.map { it.id })
        assertTrue(saved.entries.all { it.foodId != null })
        assertEquals(2, saved.entries.map { it.foodId }.distinct().size)
    }

    @Test
    fun unnamedFoodDetailsCanBeEditedWithoutChangingOtherLogs() {
        val unnamed = first.copy(name = "", foodId = null)
        val other = second.copy(name = "", foodId = null)
        val edited = unnamed.copy(caloriesPerServing = 75.0, description = "Updated")
        val result = applyCalorieEditorSave(
            CalorieHistory(listOf(unnamed, other)),
            CalorieEditorSave(listOf(edited), setOf(unnamed.id))
        )
        assertEquals(edited, result.entries.first { it.id == unnamed.id })
        assertEquals(other, result.entries.first { it.id == other.id })
    }

    @Test
    fun unnamedFoodCanBeNamedWithExplicitCreateChoice() {
        val unnamed = first.copy(name = "", foodId = null)
        val renamed = unnamed.copy(name = "Apple")
        val request = CalorieEditorSave(
            listOf(renamed),
            setOf(unnamed.id),
            listOf(CalorieFoodEdit(unnamed.id, FoodEditMode.CreateNew, null))
        )
        val result = applyCalorieEditorSave(CalorieHistory(listOf(unnamed)), request)
        assertEquals("Apple", result.entries.single().name)
        assertNotNull(result.entries.single().foodId)
    }

    @Test
    fun differentDetailsWithEquivalentNamesAreRejectedAtomically() {
        val candidate = first.copy(id = "new", name = " O\u00a0 A T S ", foodId = null,
            caloriesPerServing = 99.0)
        val history = CalorieHistory(listOf(first))
        assertThrows(IllegalArgumentException::class.java) {
            applyCalorieEditorSave(history, CalorieEditorSave(listOf(candidate)))
        }
        assertEquals(listOf(first), history.entries)
    }

    @Test
    fun overwriteRejectsChangedLinkedDetailsSinceOpening() {
        val expected = CalorieHistory(listOf(first, second))
        val current = expected.copy(entries = expected.entries.map { it.copy(description = "Changed elsewhere") })
        val request = CalorieEditorSave(listOf(first.copy(name = "Renamed")), setOf(first.id),
            listOf(CalorieFoodEdit(first.id, FoodEditMode.OverwriteExisting, "food")), expected.entries)
        assertThrows(IllegalArgumentException::class.java) { applyCalorieEditorSave(current, request) }
        assertEquals("Changed elsewhere", current.entries.first().description)
    }

    @Test
    fun removingStaleDayRowRejectsWholeSave() {
        val sameDay = second.copy(date = date)
        val expected = CalorieHistory(listOf(first, sameDay))
        val current = expected.copy(entries = listOf(first, sameDay.copy(servings = 3.0)))
        val request = CalorieEditorSave(listOf(first), setOf(first.id, sameDay.id),
            expectedEntries = expected.entries)
        assertThrows(IllegalArgumentException::class.java) { applyCalorieEditorSave(current, request) }
        assertEquals(2, current.entries.size)
    }
}
