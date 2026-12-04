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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.chiron.core.common.*
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil

internal data class FoodDraft(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "", val calories: String = "", val protein: String = "",
    val servings: String = "1", val description: String = "",
    val foodId: String? = null, val detailsMode: FoodEditMode? = null
)

internal fun capitalizeFoodName(value: String): String =
    Regex("(?<![\\p{L}\\p{N}])[\\p{L}]").replace(value) {
        it.value.uppercase(Locale.getDefault())
    }

internal data class FoodEditorSession(
    val date: LocalDate, val rows: List<FoodDraft>, val originalIds: Set<String>? = null,
    val storageToken: String? = null
)

private fun packRow(row: FoodDraft): List<String> = listOf(row.id, row.name, row.calories,
    row.protein, row.servings, row.description, row.foodId.orEmpty(), row.detailsMode?.name.orEmpty())

private fun unpackRow(values: List<String>): FoodDraft = FoodDraft(
    values[0], values[1], values[2], values[3], values[4], values.getOrElse(5) { "" },
    values.getOrNull(6)?.ifEmpty { null },
    values.getOrNull(7)?.let { mode -> FoodEditMode.values().firstOrNull { it.name == mode } }
)

private val FoodEditorSessionSaver = listSaver<FoodEditorSession?, Any>(
    save = { session ->
        if (session == null) listOf(false) else buildList {
            add(true); add(session.date.toEpochDay()); add(session.originalIds != null)
            add(session.originalIds.orEmpty().size); addAll(session.originalIds.orEmpty())
            add(session.rows.size); addAll(session.rows.flatMap(::packRow))
            add(session.storageToken.orEmpty()); add("v3")
        }
    },
    restore = { saved ->
        if (saved[0] == false) null else {
            var index = 1
            val date = LocalDate.ofEpochDay(saved[index++] as Long)
            val replacing = saved[index++] as Boolean
            val ids = List(saved[index++] as Int) { saved[index++] as String }.toSet()
            val count = saved[index++] as Int
            val versioned = saved.lastOrNull() == "v2" || saved.lastOrNull() == "v3"
            val width = if (versioned) 8 else if (count == 0) 6 else (saved.size - index) / count
            val rows = List(count) { unpackRow(List(width) { saved[index++] as String }) }
            val token = if (saved.lastOrNull() == "v3") (saved[index] as String).ifEmpty { null } else null
            FoodEditorSession(date, rows, ids.takeIf { replacing }, token)
        }
    }
)

@Composable
internal fun rememberFoodEditorState(): MutableState<FoodEditorSession?> =
    rememberSaveable(stateSaver = FoodEditorSessionSaver) { mutableStateOf<FoodEditorSession?>(null) }

private fun FoodDraft.entry(date: LocalDate): CalorieEntry {
    val count = servings.toDouble()
    require(count.isFinite() && count >= 1 && count == ceil(count) && count + 1 > count) {
        "Servings must be a whole number of at least 1."
    }
    return CalorieEntry(id, date, name.trim(), calories.toDouble(), protein.toDouble(),
        count, description, foodId)
}

private fun canStep(row: FoodDraft, delta: Int): Boolean = runCatching {
    val value = changeWholeServings(row.servings.toDouble(), delta)
    val calories = row.calories.toDouble()
    val protein = row.protein.toDouble()
    require((calories * value).isFinite() && (protein * value).isFinite())
}.isSuccess

@Composable
internal fun PersistentFoodEditor(
    session: FoodEditorSession, history: CalorieHistory,
    onSessionChange: (FoodEditorSession) -> Unit, onDismiss: () -> Unit,
    onSave: (CalorieEditorSave, (Result<Unit>) -> Unit) -> Unit,
    onSavingChange: (Boolean) -> Unit, onImmediateMessage: () -> Unit = {},
    onDetailsOpened: () -> Unit = {}, onDetailsClosed: () -> Unit = {}
) {
    var saving by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var detailValues by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var detailDrafts by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var stage by rememberSaveable { mutableStateOf("") }
    val sourceJson = rememberSaveable { history.toJson() }
    fun openDetails(row: FoodDraft) {
        onDetailsOpened()
        detailValues = detailDrafts.chunked(8).firstOrNull { it.firstOrNull() == row.id } ?: packRow(row)
        stage = "edit"
    }
    fun retainDetails(values: List<String>) {
        detailDrafts = detailDrafts.chunked(8).filterNot { it.firstOrNull() == values.firstOrNull() }
            .flatten() + values
    }
    fun update(row: FoodDraft) {
        onSessionChange(session.copy(rows = session.rows.map { if (it.id == row.id) row else it }))
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (session.originalIds != null) formatFoodEditorDate(session.date, LocalDate.now())
            else "Log food · ${session.date}", style = MaterialTheme.typography.titleLarge)
        ConflictReview(session, history, !saving, ::openDetails)
        Column(verticalArrangement = Arrangement.spacedBy(if (session.originalIds != null) 12.dp else 8.dp)) {
          session.rows.forEachIndexed { index, row ->
            key(row.id) {
                if (session.originalIds != null) {
                    CalorieFoodCard(row.name, row.description, row.calories, row.protein,
                        row.servings.toDoubleOrNull()?.let(::formatCalorieNumber) ?: row.servings,
                        canStep(row, -1), canStep(row, 1), !saving,
                        onEdit = { openDetails(row) },
                        onDecrease = { update(row.copy(servings = changeWholeServings(row.servings.toDouble(), -1).toLong().toString())) },
                        onIncrease = { update(row.copy(servings = changeWholeServings(row.servings.toDouble(), 1).toLong().toString())) },
                        onRemove = { onSessionChange(session.copy(rows = session.rows.filterNot { it.id == row.id })) })
                } else {
                    Text("Food ${index + 1}", style = MaterialTheme.typography.titleSmall)
                    FoodFields(row, !saving, true, history.entries, ::update)
                    if (session.rows.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(enabled = !saving, onClick = {
                            onSessionChange(session.copy(rows = session.rows.filterNot { it.id == row.id }))
                        }) { Text("Remove row", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
          }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            FilledTonalButton(enabled = !saving, onClick = {
                if (session.originalIds != null) {
                    onDetailsOpened()
                    detailValues = packRow(FoodDraft()); stage = "add"
                }
                else onSessionChange(session.copy(rows = session.rows + FoodDraft()))
            }) { Text("+ Add row") }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (session.storageToken == null) Text("Reopen this draft before saving.", color = MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss, enabled = !saving) { Text("Cancel") }
            TextButton(enabled = !saving && session.storageToken != null, onClick = {
                val request = runCatching {
                    CalorieEditorSave(session.rows.map { it.entry(session.date) }, session.originalIds,
                        session.rows.mapNotNull { row -> row.detailsMode?.let {
                            CalorieFoodEdit(row.id, it, row.foodId)
                        } }, if (session.originalIds != null) CalorieHistory.parse(sourceJson).entries else null,
                        expectedStorageToken = session.storageToken)
                }
                request.onFailure { message = it.message ?: "Check calories, protein and whole servings."; onImmediateMessage() }
                    .onSuccess {
                        saving = true; onSavingChange(true); message = null
                        onSave(it) { result ->
                            saving = false; onSavingChange(false)
                            result.onSuccess { onDismiss() }.onFailure { failure ->
                                message = failure.message ?: "Could not save foods. Try again."
                            }
                        }
                    }
            }) { Text(if (saving) "Saving…" else "Save") }
        }
    }
    detailValues?.let { values ->
        val draft = unpackRow(values)
        FoodDetailsDialog(draft, stage, session, history, { detailValues = packRow(it) },
            { stage = it }, {
                if (session.rows.any { row -> row.id == it.id }) update(it)
                else onSessionChange(session.copy(rows = session.rows + it))
                detailDrafts = detailDrafts.chunked(8).filterNot { values -> values.firstOrNull() == it.id }.flatten()
                detailValues = null; stage = ""; onDetailsClosed()
            }, { discard ->
                if (discard) detailDrafts = detailDrafts.chunked(8).filterNot { it.firstOrNull() == draft.id }.flatten()
                else retainDetails(values)
                detailValues = null; stage = ""; onDetailsClosed()
            })
    }
}

@Composable
private fun ConflictReview(session: FoodEditorSession, history: CalorieHistory, enabled: Boolean,
    onEdit: (FoodDraft) -> Unit) {
    val names = session.rows.map { foodNameKey(it.name) }.toSet()
    val conflicts = remember(history.entries, names) {
        foodNutritionConflicts(history.entries).filter { it.nameKey in names }
    }
    conflicts.forEach { conflict ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val name = conflict.variants.first().last().name.trim()
            Text("Different nutrition saved for “$name”", color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.titleSmall)
            Text("These logs share a name but differ per serving. Different dates, serving counts, or descriptions alone are not nutrition conflicts.",
                style = MaterialTheme.typography.bodySmall)
            conflict.variants.forEachIndexed { index, entries ->
                val example = entries.last()
                val calories = example.caloriesPerServing.toString().removeSuffix(".0")
                val protein = example.proteinPerServing.toString().removeSuffix(".0")
                Text("Version ${index + 1}: $calories kcal · $protein g protein per serving",
                    style = MaterialTheme.typography.bodyMedium)
                val dates = if (entries.first().date == example.date) example.date.toString()
                    else "${entries.first().date} – ${example.date}"
                Text("${entries.size} ${if (entries.size == 1) "log" else "logs"} · $dates",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                val descriptions = entries.map { it.description.trim() }.filter { it.isNotEmpty() }.distinct()
                if (descriptions.isNotEmpty()) {
                    Text("Description: ${descriptions.joinToString(" / ")}",
                        style = MaterialTheme.typography.bodySmall)
                }
                val editable = session.rows.firstOrNull {
                    it.id in session.originalIds.orEmpty() && foodNameKey(it.name) == conflict.nameKey &&
                        it.calories.toDoubleOrNull() == example.caloriesPerServing &&
                        it.protein.toDoubleOrNull() == example.proteinPerServing
                }
                if (editable != null) {
                    TextButton(enabled = enabled, onClick = { onEdit(editable) }) {
                        Text("Edit version ${index + 1}")
                    }
                } else {
                    Text("Open the log for ${example.date} to review this version.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun FoodFields(row: FoodDraft, enabled: Boolean, includeServings: Boolean,
    history: List<CalorieEntry>, onChange: (FoodDraft) -> Unit) {
    var showSuggestions by remember { mutableStateOf(false) }
    var suggestionLimit by remember { mutableIntStateOf(10) }
    val suggestions = remember(history, row.name) { foodSuggestions(history, row.name) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(row.name, {
            onChange(row.copy(name = capitalizeFoodName(it), foodId = if (includeServings) null else row.foodId))
            showSuggestions = true
            suggestionLimit = 10
        }, enabled = enabled, label = { Text("Name (optional)") }, singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth())
        if (showSuggestions && enabled && suggestions.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
                Column {
                    suggestions.take(suggestionLimit).forEach { food ->
                        TextButton(modifier = Modifier.fillMaxWidth(), onClick = {
                            showSuggestions = false
                            onChange(row.copy(name = food.name, description = food.description,
                            calories = food.caloriesPerServing.toString(), protein = food.proteinPerServing.toString(),
                            foodId = food.foodId))
                        }) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(food.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${food.caloriesPerServing} kcal · ${food.proteinPerServing} g protein per serving",
                                    style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (food.description.isNotBlank()) Text(food.description,
                                    style = MaterialTheme.typography.bodySmall, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (suggestions.size > suggestionLimit) TextButton(onClick = {
                        suggestionLimit += 10
                    }) { Text("Show more") }
                    TextButton(onClick = { showSuggestions = false }) {
                        Text("Hide suggestions")
                    }
                }
            }
        }
    }
    OutlinedTextField(row.description, { onChange(row.copy(description = it)) }, enabled = enabled,
        label = { Text("Description (optional)") }, minLines = 2, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
    OutlinedTextField(row.calories, { onChange(row.copy(calories = it)) }, enabled = enabled,
        label = { Text("Calories per serving") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    OutlinedTextField(row.protein, { onChange(row.copy(protein = it)) }, enabled = enabled,
        label = { Text("Protein per serving (g)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    if (includeServings) OutlinedTextField(row.servings, { onChange(row.copy(servings = it)) }, enabled = enabled,
        label = { Text("Servings") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

@Composable
private fun FoodDetailsDialog(row: FoodDraft, stage: String, session: FoodEditorSession,
    history: CalorieHistory, onChange: (FoodDraft) -> Unit, onStage: (String) -> Unit,
    onApply: (FoodDraft) -> Unit, onDismiss: (Boolean) -> Unit) {
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val isNew = row.id !in session.originalIds.orEmpty()
    val collision = foodNameKey(row.name).isNotEmpty() && history.entries.any {
        foodNameKey(it.name) == foodNameKey(row.name) && (stage != "overwrite" || it.foodId != row.foodId)
    }
    AlertDialog(onDismissRequest = { onDismiss(false) },
        title = { Text(when (stage) { "warning" -> "Overwrite existing food"; "confirm" -> "Are you sure?"; else -> "Edit food" }) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (stage) {
                    "warning", "confirm" -> Text("This changes calories or protein per serving in all ${history.entries.count { it.foodId == row.foodId }} linked historical logs and can change their totals. Dates and servings stay unchanged.")
                    "choose" -> Text("Create a separate food or overwrite the existing food across history.")
                    else -> FoodFields(row, true, stage == "add",
                        if (stage == "add") history.entries else emptyList(), onChange)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when (stage) {
                "warning" -> TextButton(onClick = { onStage("confirm") }) { Text("Continue") }
                "confirm" -> TextButton(onClick = { onApply(row.copy(detailsMode = FoodEditMode.OverwriteExisting)) }) { Text("Overwrite") }
                "choose" -> Column {
                    TextButton(onClick = {
                        if (collision) error = "Name already exists. Rename this food."
                        else onApply(row.copy(detailsMode = FoodEditMode.CreateNew))
                    }) { Text("Create new food") }
                    if (row.foodId != null) TextButton(onClick = {
                        val key = foodNameKey(row.name)
                        if (key.isEmpty() || history.entries.any { foodNameKey(it.name) == key && it.foodId != row.foodId })
                            error = "Choose a unique, nonempty name before overwriting."
                        else {
                            error = null
                            val changesNutrition = runCatching {
                                val original = session.rows.first { it.id == row.id }.entry(session.date)
                                !sameFoodNutrition(original, row.entry(session.date))
                            }.getOrDefault(true)
                            if (changesNutrition) onStage("warning")
                            else onApply(row.copy(detailsMode = FoodEditMode.OverwriteExisting))
                        }
                    }) { Text("Overwrite existing") }
                }
                else -> TextButton(onClick = {
                    val valid = runCatching { row.entry(session.date) }
                    valid.onFailure { error = "Enter valid non-negative calories and protein." }
                        .onSuccess {
                            if (isNew) onApply(row) else { error = null; onStage("choose") }
                        }
                }) { Text("Done") }
            }
        },
        dismissButton = { TextButton(onClick = { onDismiss(true) }) { Text("Cancel") } })
}
