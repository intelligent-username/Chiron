package com.chiron.feature.timer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.chiron.core.common.CalorieEditorSave
import com.chiron.core.common.CalorieEntry
import com.chiron.core.common.CalorieFoodManagement
import com.chiron.core.common.CalorieHistory
import com.chiron.core.common.FoodManagementAction
import com.chiron.core.common.foodNameKey
import com.chiron.core.common.logFoodFailure
import com.chiron.core.common.rankFoodSearch

private data class ManageFoodDraft(
    val name: String, val description: String, val calories: String, val protein: String
)

private val ManageFoodDraftSaver = listSaver<ManageFoodDraft, String>(
    save = { listOf(it.name, it.description, it.calories, it.protein) },
    restore = {
        ManageFoodDraft(
            it.getOrElse(0) { "" }, it.getOrElse(1) { "" },
            it.getOrElse(2) { "" }, it.getOrElse(3) { "" }
        )
    }
)

private fun CalorieEntry.managementDraft() = ManageFoodDraft(
    name, description, caloriesPerServing.toString(), proteinPerServing.toString()
)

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
        }.groupBy { it.foodId!! }.values.map { entries ->
            entries.maxWithOrNull(compareBy<CalorieEntry> { it.date }.thenBy { it.id })!!
        }.sortedWith(compareBy<CalorieEntry> { foodNameKey(it.name) }.thenBy { it.foodId })
    }
    val active = foods.filter { it.foodId !in history.archivedFoodIds }
    val archived = foods.filter { it.foodId in history.archivedFoodIds }
    var sourceId by rememberSaveable { mutableStateOf<String?>(null) }
    var targetId by rememberSaveable { mutableStateOf<String?>(null) }
    var mode by rememberSaveable { mutableStateOf("") }
    var draft by rememberSaveable(stateSaver = ManageFoodDraftSaver) {
        mutableStateOf(ManageFoodDraft("", "", "", ""))
    }
    var saving by remember { mutableStateOf(false) }
    var pendingSave by rememberSaveable { mutableStateOf(false) }
    var currentToken by rememberSaveable { mutableStateOf(token) }
    var waitingForRefresh by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val source = foods.firstOrNull { it.foodId == sourceId }
    val target = active.firstOrNull { it.foodId == targetId }
    val sourceValid = when (mode) {
        "change", "nutrition", "merge", "confirm" -> source != null && source.foodId !in history.archivedFoodIds
        "unarchive" -> source != null && source.foodId in history.archivedFoodIds
        else -> true
    }
    val targetValid = mode != "confirm" || (target != null && target.foodId != sourceId)
    val stale = !waitingForRefresh && latestToken != currentToken
    val enabled = !saving && !pendingSave && !waitingForRefresh && !stale
    val canWrite = enabled && sourceValid && targetValid
    LaunchedEffect(waitingForRefresh, latestToken) {
        if (waitingForRefresh && latestToken != null && latestToken != currentToken) {
            currentToken = latestToken
            waitingForRefresh = false
        }
    }

    fun save(action: CalorieFoodManagement) {
        saving = true
        pendingSave = true
        error = null
        onSave(CalorieEditorSave(emptyList(), expectedStorageToken = currentToken, management = action)) { result ->
            saving = false
            pendingSave = false
            result.onSuccess {
                mode = ""; query = ""; sourceId = null; targetId = null
                waitingForRefresh = true
            }.onFailure {
                logFoodFailure("saveFoodManagement", it)
                error = it.message ?: "Could not update food. Try again."
            }
        }
    }

    fun submitChange(confirmed: Boolean) {
        val calories = draft.calories.toDoubleOrNull()
        val protein = draft.protein.toDoubleOrNull()
        if (foodNameKey(draft.name).isEmpty() || calories == null || protein == null ||
            !calories.isFinite() || !protein.isFinite() || calories < 0 || protein < 0) {
            error = "Enter a name and valid non-negative calories and protein."
            return
        }
        val activeSource = source
        if (activeSource == null || draft.name.isBlank()) {
            error = "Food selection changed. Go back and review the list."
            return
        }
        if (!confirmed &&
            (calories != activeSource.caloriesPerServing || protein != activeSource.proteinPerServing)) {
            error = null
            mode = "nutrition"
            return
        }
        val foodId = activeSource.foodId
        if (foodId == null) {
            error = "Food selection changed. Go back and review the list."
            return
        }
        save(CalorieFoodManagement(foodId, newName = draft.name.trim(),
            description = draft.description, caloriesPerServing = calories,
            proteinPerServing = protein, nutritionConfirmed = confirmed))
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Manage foods") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (mode) {
                    "change" -> ManageFoodFields(draft, enabled) { draft = it }
                    "nutrition" -> {
                        val count = history.entries.count { it.foodId == sourceId }
                        Text("Change nutrition in $count linked ${if (count == 1) "log" else "logs"}? " +
                            "Historical totals may change. Dates and servings stay the same.")
                    }
                    "unarchive" -> {
                        Text("Restore ${source?.name.orEmpty()} to active foods. Choose a unique name.")
                        FoodNameField(draft.name, enabled) { draft = draft.copy(name = it) }
                    }
                    "merge" -> {
                        Text("Choose the food that will replace ${source?.name.orEmpty()}.")
                        FoodSearchField(query, enabled) { query = it }
                        val candidates = rankFoodSearch(active.filter { it.foodId != sourceId }, query)
                        candidates.forEach { food ->
                            TextButton(enabled = enabled && sourceValid, onClick = { targetId = food.foodId; mode = "confirm" }) {
                                FoodDescription(food)
                            }
                        }
                        if (active.size < 2) Text("There are no other foods to merge into.")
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
                        FoodSearchField(query, enabled) { query = it }
                        FoodListSection("Active foods", rankFoodSearch(active, query), enabled, false,
                            if (active.isEmpty()) "No saved foods yet." else "No matching foods.",
                            onChange = { sourceId = it.foodId; draft = it.managementDraft(); error = null; mode = "change" },
                            onMerge = { sourceId = it.foodId; targetId = null; error = null; query = ""; mode = "merge" })
                        FoodListSection("Archived foods", rankFoodSearch(archived, query), enabled, true,
                            if (archived.isEmpty()) "No archived foods." else "No matching archived foods.",
                            onChange = { sourceId = it.foodId; draft = it.managementDraft(); error = null; mode = "unarchive" },
                            onMerge = {})
                    }
                }
                if (waitingForRefresh) Text("Refreshing foods…", style = MaterialTheme.typography.bodySmall)
                if (pendingSave && !saving) Text("Save status is unknown. Close and reopen to review before saving.",
                    color = MaterialTheme.colorScheme.error)
                if (stale) Text("Food data changed. Close and reopen to review before saving.",
                    color = MaterialTheme.colorScheme.error)
                if (!sourceValid || !targetValid) Text("Food selection changed. Go back and review the list.",
                    color = MaterialTheme.colorScheme.error)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when (mode) {
                "change" -> TextButton(enabled = canWrite, onClick = { submitChange(false) }) {
                    Text(if (saving) "Saving…" else "Save")
                }
                "nutrition" -> TextButton(enabled = canWrite, onClick = { submitChange(true) }) {
                    Text(if (saving) "Saving…" else "Change history")
                }
                "unarchive" -> TextButton(enabled = canWrite, onClick = {
                    val collision = active.any { foodNameKey(it.name) == foodNameKey(draft.name) }
                    if (foodNameKey(draft.name).isEmpty() || collision) error = "Choose a unique, nonempty name."
                    else sourceId?.let { save(CalorieFoodManagement(it, newName = draft.name,
                        action = FoodManagementAction.Unarchive)) }
                }) { Text(if (saving) "Saving…" else "Unarchive") }
                "confirm" -> TextButton(enabled = canWrite, onClick = {
                    sourceId?.let { save(CalorieFoodManagement(it, targetFoodId = targetId)) }
                }) { Text(if (saving) "Saving…" else "Merge") }
                else -> TextButton(enabled = !saving, onClick = onDismiss) { Text("Done") }
            }
        },
        dismissButton = {
            if (mode.isNotEmpty()) TextButton(enabled = !saving, onClick = {
                mode = when (mode) { "confirm" -> "merge"; "nutrition" -> "change"; else -> "" }
                if (mode.isEmpty()) query = ""
                error = null
            }) { Text("Back") }
        }
    )
}

@Composable
private fun ManageFoodFields(draft: ManageFoodDraft, enabled: Boolean, onChange: (ManageFoodDraft) -> Unit) {
    Text("Changes apply to all linked logs.")
    FoodNameField(draft.name, enabled) { onChange(draft.copy(name = it)) }
    OutlinedTextField(draft.description, { onChange(draft.copy(description = it)) }, enabled = enabled,
        label = { Text("Description (optional)") }, minLines = 2, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
    OutlinedTextField(draft.calories, { onChange(draft.copy(calories = it)) }, enabled = enabled,
        label = { Text("Calories per serving") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    OutlinedTextField(draft.protein, { onChange(draft.copy(protein = it)) }, enabled = enabled,
        label = { Text("Protein per serving (g)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

@Composable
private fun FoodNameField(name: String, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(name, onChange, enabled = enabled,
        label = { Text("Food name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None))
}

@Composable
private fun FoodSearchField(query: String, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(query, { onChange(it) }, enabled = enabled,
        label = { Text("Search foods") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
}

@Composable
private fun FoodListSection(
    title: String, foods: List<CalorieEntry>, enabled: Boolean, archived: Boolean, empty: String,
    onChange: (CalorieEntry) -> Unit, onMerge: (CalorieEntry) -> Unit
) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    if (foods.isEmpty()) Text(empty, style = MaterialTheme.typography.bodySmall)
    foods.forEach { food ->
        Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                FoodDescription(food)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = enabled, onClick = { onChange(food) }) {
                        Text(if (archived) "Unarchive" else "Change")
                    }
                    if (!archived) TextButton(enabled = enabled, onClick = { onMerge(food) }) {
                        Text("Merge into…")
                    }
                }
            }
        }
    }
}

@Composable
private fun FoodDescription(food: CalorieEntry) {
    Column(Modifier.fillMaxWidth()) {
        Text(food.name, style = MaterialTheme.typography.titleSmall)
        Text("${food.caloriesPerServing} kcal · ${food.proteinPerServing} g protein per serving",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (food.description.isNotBlank()) Text(food.description, style = MaterialTheme.typography.bodySmall)
    }
}
