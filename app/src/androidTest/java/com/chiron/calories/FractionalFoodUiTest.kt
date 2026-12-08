package com.chiron.calories

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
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
import com.chiron.core.common.CalorieEditorSave
import com.chiron.core.common.CalorieEntry
import com.chiron.core.common.CalorieHistory
import com.chiron.core.common.FoodReadState
import com.chiron.feature.timer.BodyweightUiState
import com.chiron.feature.timer.CalorieScreen
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FractionalFoodUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val requests = mutableListOf<CalorieEditorSave>()

    @Composable
    private fun Screen(history: CalorieHistory = CalorieHistory()) {
        MaterialTheme {
            CalorieScreen(
                history = history,
                storageState = FoodReadState(history, "synthetic-token", emptyList(), false, null),
                weightState = BodyweightUiState(isLoading = false),
                error = null,
                onSaveEntries = { _, _ -> error("Unexpected save") },
                onSaveDay = { _, _, _, _ -> error("Unexpected save") },
                onDelete = { _, _ -> error("Unexpected deletion") },
                onSaveTarget = { _, _, _ -> error("Unexpected save") },
                onSaveFoodEditor = { request, complete ->
                    requests.add(request)
                    complete(Result.success(Unit))
                },
                onImportCalories = { _, _, _, _ -> error("Unexpected import") },
                onExportRecovery = { _ -> error("Unexpected export") },
                onRestoreRevision = { _, _, _, _ -> error("Unexpected restore") }
            )
        }
    }

    private fun field(label: String): SemanticsNodeInteraction =
        compose.onAllNodes(hasSetTextAction() and hasText(label))[0]

    private fun enter(label: String, value: String) {
        field(label).performScrollTo().performTextReplacement(value)
    }

    private fun click(text: String) {
        compose.onNodeWithText(text).performScrollTo().performClick()
    }

    private fun openDayEditor() {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Edit"))
        click("Edit")
    }

    @Test
    fun fractionalEntrySurvivesRecreationAndSavesExactly() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Screen() }
        click("Log food")
        enter("Name (optional)", "Oats")
        enter("Calories per serving", "100")
        enter("Protein per serving (g)", "4")
        enter("Servings", "1.25")
        restoration.emulateSavedInstanceStateRestore()
        field("Servings").assert(hasText("1.25"))
        click("Save")
        compose.runOnIdle {
            val entry = requests.single().entries.single()
            assertEquals(1.25, entry.servings, 0.0)
            assertEquals(125.0, entry.calories, 0.0)
        }
    }

    @Test
    fun zeroDraftCannotSaveUntilExplicitRemoval() {
        val date = LocalDate.now().minusDays(2)
        val original = CalorieEntry("original", date, "Oats", 100.0, 4.0, 0.25, foodId = "food")
        compose.setContent { Screen(CalorieHistory(entries = listOf(original))) }
        openDayEditor()
        compose.onNodeWithContentDescription("Decrease servings").performClick()
        compose.onNodeWithText("0").assertExists()
        click("Save")
        compose.runOnIdle { assertTrue(requests.isEmpty()) }
        compose.onNodeWithText("Remove row").assertExists()
        click("Remove row")
        click("Save")
        compose.runOnIdle {
            assertTrue(requests.single().entries.isEmpty())
            assertEquals(setOf(original.id), requests.single().originalIds)
        }
    }

    @Test
    fun cancelledFoodChoiceRetainsDetailsWithoutSaving() {
        val date = LocalDate.now().minusDays(2)
        val original = CalorieEntry("original", date, "Oats", 100.0, 4.0, 1.0, foodId = "food")
        compose.setContent { Screen(CalorieHistory(entries = listOf(original))) }
        openDayEditor()
        compose.onNodeWithContentDescription("Edit food details").performClick()
        enter("Calories per serving", "125")
        click("Done")
        compose.onNodeWithText("Archive and create new version").assertExists()
        compose.onAllNodesWithText("Cancel")[1].performClick()
        compose.onNodeWithContentDescription("Edit food details").performClick()
        field("Calories per serving").assert(hasText("125"))
        compose.runOnIdle { assertTrue(requests.isEmpty()) }
    }
}
