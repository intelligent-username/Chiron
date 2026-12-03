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

private fun searchFoods(foods: List<CalorieEntry>, query: String): List<CalorieEntry> {
    val key = foodNameKey(query)
    if (key.isEmpty()) return foods
    fun grams(value: String): Set<String> =
        if (value.length < 2) setOf(value) else value.windowed(2).toSet()
    val queryGrams = grams(key)
    return foods.map { food ->
        val name = foodNameKey(food.name)
        val nameGrams = grams(name)
        val overlap = queryGrams.intersect(nameGrams).size
        val score = overlap.toDouble() / (queryGrams.size + nameGrams.size - overlap)
        val priority = when {
            name == key -> 3
            name.startsWith(key) -> 2
            name.contains(key) -> 1
            else -> 0
        }
        Triple(food, priority, score)
    }.filter { (_, priority, score) -> priority > 0 || score > 0 }
        .sortedWith(compareByDescending<Triple<CalorieEntry, Int, Double>> { it.second }
            .thenByDescending { it.third }.thenBy { foodNameKey(it.first.name) }
            .thenBy { it.first.foodId })
        .map { it.first }
}

@Composable
internal fun ManageFoodsDialog(
    history: CalorieHistory,
    token: String,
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
    var error by remember { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val source = foods.firstOrNull { it.foodId == sourceId }
    val target = foods.firstOrNull { it.foodId == targetId }

    fun save(action: CalorieFoodManagement) {
        saving = true
        error = null
        onSave(CalorieEditorSave(emptyList(), expectedStorageToken = token, management = action)) { result ->
            saving = false
            result.onSuccess { onDismiss() }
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
                        OutlinedTextField(name, { name = capitalizeFoodName(it) }, enabled = !saving,
                            label = { Text("Food name") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                            modifier = Modifier.fillMaxWidth())
                    }
                    "merge" -> {
                        Text("Choose the food that will replace ${source?.name.orEmpty()}.")
                        OutlinedTextField(query, { query = capitalizeFoodName(it) }, enabled = !saving,
                            label = { Text("Search foods") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
                        val candidates = searchFoods(foods.filter { it.foodId != sourceId }, query)
                        candidates.forEach { food ->
                            TextButton(enabled = !saving, onClick = { targetId = food.foodId; mode = "confirm" }) {
                                FoodDescription(food)
                            }
                        }
                        if (foods.size < 2) Text("There are no other foods to merge into.")
                        else if (candidates.isEmpty()) Text("No matching foods.")
                    }
                    "confirm" -> {
                        Text("Replace every log of ${source?.name.orEmpty()} with ${target?.name.orEmpty()}? " +
                            "The replacement's calories, protein and description will be used; historical totals may change. " +
                            "Dates and servings will stay the same.")
                        target?.let { FoodDescription(it) }
                    }
                    else -> {
                        OutlinedTextField(query, { query = capitalizeFoodName(it) }, enabled = !saving,
                            label = { Text("Search foods") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
                        if (foods.isEmpty()) Text("No saved foods yet.")
                        val matches = searchFoods(foods, query)
                        if (foods.isNotEmpty() && matches.isEmpty()) Text("No matching foods.")
                        matches.forEach { food ->
                            Column(Modifier.fillMaxWidth()) {
                                FoodDescription(food)
                                Row {
                                    TextButton(enabled = !saving, onClick = {
                                        sourceId = food.foodId; name = food.name; error = null; mode = "rename"
                                    }) { Text("Rename") }
                                    TextButton(enabled = !saving, onClick = {
                                        sourceId = food.foodId; targetId = null; error = null; query = ""; mode = "merge"
                                    }) { Text("Merge into…") }
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when (mode) {
                "rename" -> TextButton(enabled = !saving && sourceId != null, onClick = {
                    save(CalorieFoodManagement(sourceId!!, newName = name))
                }) { Text(if (saving) "Saving…" else "Save") }
                "confirm" -> TextButton(enabled = !saving && sourceId != null && targetId != null, onClick = {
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
