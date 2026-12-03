package com.chiron.feature.timer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.chiron.core.common.CalorieEditorSave
import com.chiron.core.common.CalorieEntry
import com.chiron.core.common.CalorieFoodManagement
import com.chiron.core.common.CalorieHistory
import com.chiron.core.common.foodNameKey
import com.chiron.core.common.rankFoodSearch

@Composable
internal fun ManageFoodsDialog(
    history: CalorieHistory,
    token: String,
    latestToken: String?,
    onSave: (CalorieEditorSave, (Result<Unit>) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    val foods = remember(history.entries) {
        history.entries.filter {
            val key = foodNameKey(it.name)
            it.foodId != null && key.isNotEmpty() && key != "dailytotal"
        }
            .groupBy { it.foodId!! }
            .values.map { entries -> entries.maxWithOrNull(compareBy<CalorieEntry> { it.date }.thenBy { it.id })!! }
            .sortedWith(compareBy<CalorieEntry> { foodNameKey(it.name) }.thenBy { it.foodId })
    }
    var sourceId by remember { mutableStateOf<String?>(null) }
    var targetId by remember { mutableStateOf<String?>(null) }
    var mode by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var currentToken by remember { mutableStateOf(token) }
    var waitingForRefresh by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val source = foods.firstOrNull { it.foodId == sourceId }
    val target = foods.firstOrNull { it.foodId == targetId }
    val enabled = !saving && !waitingForRefresh
    LaunchedEffect(waitingForRefresh, latestToken) {
        if (waitingForRefresh && latestToken != null && latestToken != currentToken) {
            currentToken = latestToken
            waitingForRefresh = false
        }
    }

    fun save(action: CalorieFoodManagement) {
        saving = true
        error = null
        onSave(CalorieEditorSave(emptyList(), expectedStorageToken = currentToken, management = action)) { result ->
            saving = false
            result.onSuccess {
                mode = ""
                query = ""
                sourceId = null
                targetId = null
                waitingForRefresh = true
            }
                .onFailure { error = it.message ?: "Could not update food. Try again." }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Manage foods") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (mode) {
                    "rename" -> {
                        Text("Rename ${source?.name.orEmpty()} across all linked logs.")
                        OutlinedTextField(name, { name = capitalizeFoodName(it) }, enabled = enabled,
                            label = { Text("Food name") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                            modifier = Modifier.fillMaxWidth())
                    }
                    "merge" -> {
                        Text("Choose the food that will replace ${source?.name.orEmpty()}.")
                        OutlinedTextField(query, { query = capitalizeFoodName(it) }, enabled = enabled,
                            label = { Text("Search foods") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
                        val candidates = rankFoodSearch(foods.filter { it.foodId != sourceId }, query)
                        candidates.forEach { food ->
                            TextButton(enabled = enabled, onClick = { targetId = food.foodId; mode = "confirm" }) {
                                FoodDescription(food)
                            }
                        }
                        if (foods.size < 2) Text("There are no other foods to merge into.")
                        else if (candidates.isEmpty()) Text("No matching foods.")
                    }
                    "confirm" -> {
                        val count = history.entries.count { it.foodId == sourceId }
                        Text("Replace $count ${if (count == 1) "log" else "logs"} of ${source?.name.orEmpty()} with ${target?.name.orEmpty()}? " +
                            "The replacement's calories, protein and description will be used; historical totals may change. " +
                            "Dates and servings will stay the same.")
                        target?.let { FoodDescription(it) }
                    }
                    else -> {
                        OutlinedTextField(query, { query = capitalizeFoodName(it) }, enabled = enabled,
                            label = { Text("Search foods") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
                        if (foods.isEmpty()) Text("No saved foods yet.")
                        val matches = rankFoodSearch(foods, query)
                        if (foods.isNotEmpty() && matches.isEmpty()) Text("No matching foods.")
                        matches.forEach { food ->
                            Column(Modifier.fillMaxWidth()) {
                                FoodDescription(food)
                                Row {
                                    TextButton(enabled = enabled, onClick = {
                                        sourceId = food.foodId; name = food.name; error = null; mode = "rename"
                                    }) { Text("Rename") }
                                    TextButton(enabled = enabled, onClick = {
                                        sourceId = food.foodId; targetId = null; error = null; query = ""; mode = "merge"
                                    }) { Text("Merge into…") }
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
                if (waitingForRefresh) Text("Refreshing foods…", style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when (mode) {
                "rename" -> TextButton(enabled = enabled && sourceId != null, onClick = {
                    save(CalorieFoodManagement(sourceId!!, newName = name))
                }) { Text(if (saving) "Saving…" else "Save") }
                "confirm" -> TextButton(enabled = enabled && sourceId != null && targetId != null, onClick = {
                    save(CalorieFoodManagement(sourceId!!, targetFoodId = targetId))
                }) { Text(if (saving) "Saving…" else "Merge") }
                else -> TextButton(enabled = !saving, onClick = onDismiss) { Text("Done") }
            }
        },
        dismissButton = {
            if (mode.isNotEmpty()) TextButton(enabled = !saving, onClick = {
                mode = if (mode == "confirm") "merge" else ""
                if (mode.isEmpty()) query = ""
                error = null
            }) { Text("Back") }
        }
    )
}

@Composable
private fun FoodDescription(food: CalorieEntry) {
    Column(Modifier.fillMaxWidth()) {
        Text(food.name, style = MaterialTheme.typography.titleSmall)
        Text("${food.caloriesPerServing} kcal · ${food.proteinPerServing} g protein per serving",
            style = MaterialTheme.typography.bodySmall)
        if (food.description.isNotBlank()) Text(food.description, style = MaterialTheme.typography.bodySmall)
    }
}
