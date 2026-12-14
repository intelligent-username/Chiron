package com.chiron.calories

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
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
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import com.chiron.core.common.CalorieEditorSave
import com.chiron.core.common.CalorieEntry
import com.chiron.core.common.CalorieHistory
import com.chiron.core.common.CalorieTarget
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

    private fun assertNumberFits(text: String) {
        val nodes = compose.onAllNodesWithText(text, useUnmergedTree = true)
        val count = nodes.fetchSemanticsNodes().size
        assertTrue("Expected the complete number: $text", count > 0)
        repeat(count) { index ->
            nodes[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(action(layouts))
                assertTrue(layouts.isNotEmpty())
                layouts.forEach {
                    assertTrue("Number must not be clipped or ellipsized", !it.hasVisualOverflow)
                    assertTrue("Number must remain readable", it.layoutInput.style.fontSize.value >= 14f)
                }
            }
        }
    }

    @Test
    fun nutritionFractionFitsWithoutEllipsis() {
        val today = LocalDate.now()
        val history = CalorieHistory(
            entries = listOf(CalorieEntry("entry", today, "Food", 2833.3, 109.3, 1.0)),
            targets = listOf(CalorieTarget(today, 2800.0, 150.0))
        )
        compose.setContent { Box(Modifier.width(320.dp)) { Screen(history) } }
        assertNumberFits("%.1f".format(2833.3))
        assertNumberFits("2800")
    }

    @Test
    fun enormousNutritionFractionsWrapAtReadableSize() {
        val today = LocalDate.now()
        val current = 1e100
        val goal = 2e100
        val history = CalorieHistory(
            entries = listOf(CalorieEntry("entry", today, "Food", current, 109.3, 1.0)),
            targets = listOf(CalorieTarget(today, goal, 150.0))
        )
        compose.setContent { Box(Modifier.width(320.dp)) { Screen(history) } }
        assertNumberFits("%.1f".format(current))
        assertNumberFits("/ ${"%.1f".format(goal)}")
    }

    @Test
    fun fractionalEntrySurvivesRecreationAndSavesExactly() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Screen() }
        click("Log food")
        enter("Name (optional)", "Oats")
        enter("Calories per serving", "100")
        enter("Protein per serving (g)", "4")
        enter("Number of servings", "1.25")
        restoration.emulateSavedInstanceStateRestore()
        field("Number of servings").assert(hasText("1.25"))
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
