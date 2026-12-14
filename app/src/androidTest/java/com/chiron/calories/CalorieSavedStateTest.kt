package com.chiron.calories

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import com.chiron.core.common.CalorieEntry
import com.chiron.core.common.CalorieHistory
import com.chiron.core.common.CalorieEditorSave
import com.chiron.core.common.FoodEditMode
import com.chiron.core.common.FoodReadState
import com.chiron.core.common.CalorieTarget
import com.chiron.feature.timer.BodyweightUiState
import com.chiron.feature.timer.CalorieScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/**
 * Synthetic UI only: never launch MainActivity or obtain a ViewModel/repository.
 * These tests are compiled centrally; device execution is a separate, explicit check.
 */
class CalorieSavedStateTest {
    @get:Rule
    val compose = createComposeRule()

    private val additions = mutableListOf<List<CalorieEntry>>()
    private val replacements = mutableListOf<Pair<List<CalorieEntry>, Set<String>>>()
    private val targets = mutableListOf<CalorieTarget>()
    private val deletes = mutableListOf<String>()

    @Composable
    private fun Screen(
        history: CalorieHistory = CalorieHistory(),
        save: ((CalorieEditorSave, (Result<Unit>) -> Unit) -> Unit)? = null
    ) {
        MaterialTheme {
            CalorieScreen(
                history = history,
                storageState = FoodReadState(history, "synthetic-token", emptyList(), false, null),
                weightState = BodyweightUiState(isLoading = false),
                error = null,
                onSaveEntries = { entries, _ -> additions.add(entries) },
                onSaveDay = { entries, ids, _, complete -> replacements.add(entries to ids); complete(Result.success(Unit)) },
                onDelete = { id, _ -> deletes.add(id) },
                onSaveTarget = { target, _, complete -> targets.add(target); complete(Result.success(Unit)) },
                onSaveFoodEditor = { request, complete ->
                    if (save != null) save(request, complete) else {
                        if (request.originalIds == null) additions.add(request.entries)
                        else replacements.add(request.entries to request.originalIds!!)
                        complete(Result.success(Unit))
                    }
                },
                onImportCalories = { _, _, _, complete -> complete(Result.success(Unit)) },
                onExportRecovery = { complete -> complete(Result.failure(IllegalStateException("Unavailable"))) },
                onRestoreRevision = { _, _, _, complete -> complete(Result.failure(IllegalStateException("Unavailable"))) }
            )
        }
    }

    private fun field(label: String, index: Int = 0): SemanticsNodeInteraction =
        compose.onAllNodes(hasSetTextAction() and hasText(label))[index]

    private fun enter(label: String, value: String, index: Int = 0) {
        field(label, index).performScrollTo().performTextReplacement(value)
    }

    private fun click(text: String) {
        compose.onNodeWithText(text).performScrollTo().performClick()
    }

    private fun assertNoWrites() {
        compose.runOnIdle {
            assertTrue(additions.isEmpty())
            assertTrue(replacements.isEmpty())
            assertTrue(targets.isEmpty())
            assertTrue(deletes.isEmpty())
        }
    }

    private fun openDayEditor() {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Edit"))
        click("Edit")
    }

    private fun linkedHistory(): CalorieHistory {
        val date = LocalDate.now().minusDays(2)
        return CalorieHistory(listOf(CalorieEntry("linked", date, "Oats", 40.0, 2.0, 1.0, foodId = "food")))
    }

    @Test
    fun dayCardsPreviewZeroWithoutRemovingTheRow() {
        compose.setContent { Screen(linkedHistory()) }
        openDayEditor()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onNodeWithContentDescription("Edit food details").assertExists()
        compose.onNodeWithContentDescription("Decrease servings").performClick()
        compose.onNodeWithText("Enter at least 0.01 servings or remove this row.").assertExists()
        click("Save")
        assertNoWrites()
        compose.onNodeWithContentDescription("Increase servings").performClick()
        click("Save")
        compose.runOnIdle { assertEquals(1.0, replacements.single().first.single().servings, 0.0) }
    }

    @Test
    fun pencilOverwriteRequiresBothConfirmationsBeforeStagedSave() {
        val requests = mutableListOf<CalorieEditorSave>()
        compose.setContent {
            Screen(linkedHistory()) { request, complete ->
                requests.add(request)
                complete(Result.success(Unit))
            }
        }
        openDayEditor()
        compose.onNodeWithContentDescription("Edit food details").performClick()
        compose.onNodeWithText("Edit food").assertExists()
        enter("Calories per serving", "75")
        click("Done")
        click("Change linked history")
        compose.onNodeWithText("Overwrite existing food").assertExists()
        assertTrue(requests.isEmpty())
        click("Continue")
        compose.onNodeWithText("Confirm overwrite").assertExists()
        assertTrue(requests.isEmpty())
        click("Overwrite")
        assertTrue(requests.isEmpty())
        click("Save")
        compose.runOnIdle {
            assertEquals(FoodEditMode.OverwriteExisting, requests.single().foodEdits.single().mode)
            assertEquals(75.0, requests.single().entries.single().caloriesPerServing, 0.0)
        }
    }

    @Test
    fun failedAsynchronousSaveRetainsDraftAndSuccessDismisses() {
        var completion: ((Result<Unit>) -> Unit)? = null
        val requests = mutableListOf<CalorieEditorSave>()
        compose.setContent {
            Screen(linkedHistory()) { request, complete ->
                requests.add(request)
                completion = complete
            }
        }
        openDayEditor()
        compose.onNodeWithContentDescription("Increase servings").performClick()
        click("Save")
        compose.onNodeWithText("Saving…").assertIsNotEnabled()
        compose.runOnIdle { completion!!(Result.failure(IllegalStateException("Save failed"))) }
        compose.onNodeWithText("Save failed").assertExists()
        compose.onNodeWithContentDescription("Edit food details").assertExists()
        click("Save")
        compose.runOnIdle {
            assertEquals(2, requests.size)
            assertEquals(2.0, requests.last().entries.single().servings, 0.0)
            completion!!(Result.success(Unit))
        }
        compose.onNodeWithContentDescription("Edit food details").assertDoesNotExist()
    }

    @Test
    fun detailDraftAndConfirmationRestoreAndCancelWithoutWrites() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Screen(linkedHistory()) }
        openDayEditor()
        compose.onNodeWithContentDescription("Edit food details").performClick()
        enter("Calories per serving", "1..")
        restoration.emulateSavedInstanceStateRestore()
        field("Calories per serving").assert(hasText("1.."))
        enter("Calories per serving", "75")
        click("Done")
        click("Change linked history")
        click("Continue")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Confirm overwrite").assertExists()
        compose.onAllNodesWithText("Cancel")[1].performClick()
        click("Cancel")
        assertNoWrites()
    }

    @Test
    fun addRowsPreserveRawInputOrderAndSelectedDateAcrossRestoration() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Screen() }
        compose.onNodeWithContentDescription("Previous day").performClick()
        val selectedDate = LocalDate.now().minusDays(1)
        click("Log food")
        enter("Name (optional)", "First draft")
        enter("Calories per serving", "1..")
        enter("Protein per serving (g)", "")
        enter("Number of servings", ".")
        click("+ Add row")
        enter("Name (optional)", "Discarded middle", 1)
        click("+ Add row")
        enter("Name (optional)", "Last draft", 2)
        enter("Calories per serving", "250", 2)
        enter("Protein per serving (g)", "12.5", 2)
        enter("Number of servings", "2", 2)
        compose.onAllNodesWithText("Remove row")[1].performScrollTo().performClick()

        restoration.emulateSavedInstanceStateRestore()

        compose.onAllNodes(hasSetTextAction() and hasText("Name (optional)")).assertCountEquals(2)
        field("Name (optional)").assert(hasText("First draft"))
        field("Name (optional)", 1).assert(hasText("Last draft"))
        field("Calories per serving").assert(hasText("1.."))
        field("Number of servings").assert(hasText("."))
        field("Calories per serving", 1).assert(hasText("250"))
        field("Protein per serving (g)", 1).assert(hasText("12.5"))
        field("Number of servings", 1).assert(hasText("2"))
        compose.onNodeWithText("Log food · $selectedDate").assertExists()
        assertNoWrites()
        // Invalid input must remain editable, and must never be submitted by restoration.
        compose.onNodeWithText("Save").performClick()
        assertNoWrites()
        enter("Calories per serving", "100")
        enter("Protein per serving (g)", "3")
        enter("Number of servings", "1.5")
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals(1, additions.size)
            val saved = additions.single()
            assertEquals(listOf("First draft", "Last draft"), saved.map { it.name })
            assertTrue(saved.all { it.date == selectedDate })
            assertEquals(2, saved.map { it.id }.toSet().size)
            assertEquals(1.5, saved[0].servings, 0.0)
            assertEquals(150.0, saved[0].calories, 0.0)
            assertEquals(500.0, saved[1].calories, 0.0)
            assertTrue(replacements.isEmpty())
        }
    }

    @Test
    fun typedExactNameLinksExistingFoodBeforeSaving() {
        compose.setContent { Screen(linkedHistory()) }
        click("Log food")
        enter("Name (optional)", "Oats")
        click("Save")
        compose.onNodeWithText("Matched existing food. Review the row and save again.").assertExists()
        assertNoWrites()
        click("Save")
        compose.runOnIdle {
            assertEquals("food", additions.single().single().foodId)
            assertEquals(40.0, additions.single().single().caloriesPerServing, 0.0)
        }
    }

    @Test
    fun changedSelectedFoodCanArchiveAndCreate() {
        val requests = mutableListOf<CalorieEditorSave>()
        compose.setContent {
            Screen(linkedHistory()) { request, complete ->
                requests.add(request)
                complete(Result.success(Unit))
            }
        }
        openDayEditor()
        compose.onNodeWithContentDescription("Edit food details").performClick()
        enter("Calories per serving", "75")
        click("Done")
        click("Archive and create new version")
        click("Save")
        compose.runOnIdle {
            assertEquals(FoodEditMode.ArchiveAndCreate, requests.single().foodEdits.single().mode)
            assertEquals("food", requests.single().entries.single().foodId)
            assertEquals(75.0, requests.single().entries.single().caloriesPerServing, 0.0)
        }
    }

    @Test
    fun fillingBlankDescriptionDoesNotRequireConflictChoice() {
        compose.setContent { Screen(linkedHistory()) }
        openDayEditor()
        compose.onNodeWithContentDescription("Edit food details").performClick()
        enter("Description (optional)", "Rolled oats")
        click("Done")
        compose.onNodeWithText("Choose how to save these food changes.").assertDoesNotExist()
        click("Save")
        compose.runOnIdle {
            assertEquals("Rolled oats", replacements.single().first.single().description)
        }
    }

    @Test
    fun editedDayRetainsRemovedOriginalIdAndAddedRowAcrossRestoration() {
        val date = LocalDate.now().minusDays(2)
        val originals = listOf(
            CalorieEntry("original-a", date, "Alpha", 100.0, 4.0, 1.0),
            CalorieEntry("original-b", date, "Beta", 200.0, 8.0, 2.0)
        )
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Screen(CalorieHistory(entries = originals)) }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Edit"))
        click("Edit")
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onAllNodesWithText("Remove row")[0].performScrollTo().performClick()
        click("+ Add row")
        enter("Name (optional)", "New food")
        enter("Calories per serving", "50")
        enter("Protein per serving (g)", "2")
        click("Done")

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithText("Beta").assertExists()
        compose.onNodeWithText("New food").assertExists()
        assertNoWrites()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertTrue(additions.isEmpty())
            assertEquals(1, replacements.size)
            val (saved, originalIds) = replacements.single()
            assertEquals(setOf("original-a", "original-b"), originalIds)
            assertEquals(listOf("Beta", "New food"), saved.map { it.name })
            assertEquals("original-b", saved.first().id)
            assertTrue(saved.last().id !in originalIds)
            assertTrue(saved.all { it.date == date })
            assertEquals(400.0, saved.first().calories, 0.0)
            assertEquals(50.0, saved.last().calories, 0.0)
            assertTrue(deletes.isEmpty())
        }
    }

    @Test
    fun cancelRestoresClosedEditorAndNextOpeningIsFresh() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Screen() }
        click("Log food")
        enter("Name (optional)", "Cancelled draft")
        click("+ Add row")
        compose.onNodeWithText("Cancel").performClick()

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithText("Food 1").assertDoesNotExist()
        assertNoWrites()
        click("Log food")
        compose.onAllNodes(hasSetTextAction() and hasText("Name (optional)")).assertCountEquals(1)
        field("Name (optional)").assert(hasText(""))
        compose.onNodeWithText("Cancelled draft").assertDoesNotExist()
        enter("Calories per serving", "5")
        enter("Protein per serving (g)", "0")
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals(1, additions.size)
            assertEquals("", additions.single().single().name)
            assertEquals(1.0, additions.single().single().servings, 0.0)
            assertTrue(replacements.isEmpty())
        }
    }

    @Test
    fun saveableHostDisposalAndReentryRetainUnfinishedFoodRows() {
        val visible = mutableStateOf(true)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val holder = rememberSaveableStateHolder()
            if (visible.value) {
                holder.SaveableStateProvider("calories") { Screen() }
            }
        }
        click("Log food")
        enter("Name (optional)", "Retained while away")
        enter("Calories per serving", "-")
        click("+ Add row")
        enter("Name (optional)", "Second retained row", 1)
        // Host disposal models navigating to another branch without accessing internal helpers.
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { visible.value = true }

        compose.onAllNodes(hasSetTextAction() and hasText("Name (optional)")).assertCountEquals(2)
        field("Name (optional)").assert(hasText("Retained while away"))
        field("Calories per serving").assert(hasText("-"))
        field("Name (optional)", 1).assert(hasText("Second retained row"))
        assertNoWrites()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        compose.runOnIdle { visible.value = true }
        compose.onNodeWithText("Food 1").assertDoesNotExist()
        assertNoWrites()
    }

    @Test
    fun targetRawDraftAndEffectiveDateSurviveRestorationAndIncomingHistory() {
        val initialDate = LocalDate.now().plusDays(3)
        val history = mutableStateOf(
            CalorieHistory(targets = listOf(CalorieTarget(initialDate, 2000.0, 100.0)))
        )
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Screen(history.value) }
        compose.onNodeWithContentDescription("Calorie settings").performClick()
        compose.onNodeWithText("Daily targets").performClick()
        enter("Calories", "2..")
        enter("Protein (g)", "")
        compose.runOnIdle {
            history.value = CalorieHistory(
                targets = listOf(CalorieTarget(initialDate.plusDays(5), 2500.0, 120.0))
            )
        }

        restoration.emulateSavedInstanceStateRestore()

        field("Calories").assert(hasText("2.."))
        field("Protein (g)").assert(hasText(""))
        assertNoWrites()
        enter("Calories", "2100")
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals(listOf(CalorieTarget(initialDate, 2100.0, null)), targets)
            assertTrue(additions.isEmpty())
            assertTrue(replacements.isEmpty())
        }
    }
}
