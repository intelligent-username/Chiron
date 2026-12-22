package com.chiron.feature.timer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.chiron.core.common.*
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

internal data class FoodDraft(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "", val calories: String = "", val protein: String = "",
    val servings: String = "1", val description: String = "",
    val foodId: String? = null, val detailsMode: FoodEditMode? = null
)

internal fun capitalizeFoodName(value: String): String =
    Regex("(?<!\\S)[\\p{L}]").replace(value) {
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

private fun FoodDraft.entry(date: LocalDate, original: CalorieEntry? = null): CalorieEntry {
    val count = servings.toDouble()
    require(count != 0.0) { "Enter at least 0.01 servings or remove the row." }
    if (count != original?.servings) requireDecimalServings(count)
    val savedName = if (name == original?.name) name else name.trim()
    return CalorieEntry(id, date, savedName, calories.toDouble(), protein.toDouble(),
        count, description, foodId)
}

private fun canStep(row: FoodDraft, delta: Int): Boolean = runCatching {
    val current = row.servings.toDouble()
    val value = changeDecimalServings(current, delta)
    require(value != current)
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
    onDetailsOpened: () -> Unit = {}, onDetailsClosed: () -> Unit = {},
    latestToken: String? = session.storageToken
) {
    var saving by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var detailValues by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var detailDrafts by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var stage by rememberSaveable { mutableStateOf("") }
    var sourceJson by rememberSaveable { mutableStateOf(history.toJson()) }
    var reviewing by rememberSaveable { mutableStateOf(false) }
    val stale = latestToken == null || latestToken != session.storageToken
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
                        row.servings,
                        canStep(row, -1), canStep(row, 1), !saving,
                        onEdit = { openDetails(row) },
                        onDecrease = { update(row.copy(servings = changeDecimalServings(row.servings.toDouble(), -1).toString())) },
                        onIncrease = { update(row.copy(servings = changeDecimalServings(row.servings.toDouble(), 1).toString())) },
                        onRemove = {
                            detailDrafts = detailDrafts.chunked(8).filterNot { it.firstOrNull() == row.id }.flatten()
                            onSessionChange(session.copy(rows = session.rows.filterNot { it.id == row.id }))
                        })
                    if (row.servings.toDoubleOrNull() == 0.0) {
                        Text("Enter at least 0.01 servings or remove this row.",
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    Text("Food ${index + 1}", style = MaterialTheme.typography.titleSmall)
                    FoodFields(row, !saving, true, history, onChange = ::update)
                    if (session.rows.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(enabled = !saving, onClick = {
                            detailDrafts = detailDrafts.chunked(8).filterNot { it.firstOrNull() == row.id }.flatten()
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
                    detailValues = detailDrafts.chunked(8).firstOrNull { values ->
                        session.rows.none { it.id == values.firstOrNull() }
                    } ?: packRow(FoodDraft())
                    stage = "add"
                }
                else onSessionChange(session.copy(rows = session.rows + FoodDraft()))
            }) { Text("+ Add row") }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (stale) {
            Text("Food data changed or is unavailable. Review the latest data before saving.",
                color = MaterialTheme.colorScheme.error)
            TextButton(enabled = !saving && latestToken != null, onClick = { reviewing = true }) {
                Text("Review latest data")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(modifier = Modifier.weight(1f), shape = MaterialTheme.shapes.medium,
                onClick = onDismiss, enabled = !saving) { Text("Cancel") }
            Button(modifier = Modifier.weight(1f), shape = MaterialTheme.shapes.medium,
                enabled = !saving && !stale, onClick = {
                val retained = detailDrafts.chunked(8).firstOrNull()
                val unresolved = session.rows.firstOrNull { needsFoodChoice(it, history) }
                val archivedEdit = session.rows.firstOrNull { changesArchivedFood(it, history) }
                val unlinked = session.rows.firstOrNull {
                    it.id !in session.originalIds.orEmpty() && it.foodId == null &&
                        activeNameMatches(it.name, history).isNotEmpty()
                }
                if (retained != null) {
                    detailValues = retained
                    stage = if (session.rows.any { it.id == retained.firstOrNull() }) "edit" else "add"
                    onDetailsOpened()
                } else if (archivedEdit != null) {
                    detailValues = packRow(archivedEdit); stage = "archived"; onDetailsOpened()
                } else if (unlinked != null) {
                    val matches = activeNameMatches(unlinked.name, history)
                    val selected = matches.singleOrNull()
                    val linked = selected?.let { linkTypedFood(unlinked, it) }
                    if (linked != null && !needsFoodChoice(linked, history)) {
                        update(linked)
                        message = "Matched existing food. Review the row and save again."
                    } else {
                        detailValues = packRow(linked ?: unlinked)
                        stage = if (selected == null) "select" else "choose"
                        onDetailsOpened()
                    }
                } else if (unresolved != null) {
                    detailValues = detailDrafts.chunked(8).firstOrNull { it.firstOrNull() == unresolved.id }
                        ?: packRow(unresolved)
                    stage = "choose"; onDetailsOpened()
                } else {
                 val request = runCatching {
                    // Save is enabled only for the draft's storage token; the write rechecks it.
                    val originalEntries = history.entries
                    val originals = originalEntries.filter { it.id in session.originalIds.orEmpty() }.associateBy { it.id }
                    CalorieEditorSave(session.rows.map { it.entry(session.date, originals[it.id]) }, session.originalIds,
                        session.rows.mapNotNull { row -> row.detailsMode?.let {
                            CalorieFoodEdit(row.id, it, row.foodId, it == FoodEditMode.OverwriteExisting)
                        } }, if (session.originalIds != null) originalEntries else null,
                        expectedStorageToken = session.storageToken)
                }
                request.onFailure { message = it.message ?: "Check calories, protein and servings."; onImmediateMessage() }
                    .onSuccess {
                        saving = true; onSavingChange(true); message = null
                        onSave(it) { result ->
                            saving = false; onSavingChange(false)
                            result.onSuccess { onDismiss() }.onFailure { failure ->
                                message = failure.message ?: "Could not save foods. Try again."
                            }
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
                val baseline = session.rows.firstOrNull { it.id == draft.id } ?: FoodDraft(id = draft.id)
                if (discard || draft == baseline) detailDrafts = detailDrafts.chunked(8).filterNot { it.firstOrNull() == draft.id }.flatten()
                else retainDetails(values)
                detailValues = null; stage = ""; onDetailsClosed()
            })
    }
    if (reviewing) {
        ReviewLatestDialog(session, CalorieHistory.parse(sourceJson), history,
            canAccept = latestToken != null && session.originalIds.orEmpty().all { id -> history.entries.any { it.id == id } },
            onDismiss = { reviewing = false }, onAccept = {
                sourceJson = history.toJson()
                onSessionChange(session.copy(storageToken = latestToken,
                    rows = session.rows.map { it.copy(detailsMode = null) }))
                detailDrafts = detailDrafts.chunked(8).map { packRow(unpackRow(it).copy(detailsMode = null)) }.flatten()
                message = null; reviewing = false
            })
    }
}

private fun activeNameMatches(name: String, history: CalorieHistory): List<CalorieEntry> {
    val key = foodNameKey(name)
    if (key.isEmpty()) return emptyList()
    return history.entries.filter { it.foodId != null && it.foodId !in history.archivedFoodIds &&
        foodNameKey(it.name) == key }.distinctBy { it.foodId }
}

private fun linkTypedFood(row: FoodDraft, food: CalorieEntry): FoodDraft =
    row.copy(name = food.name, foodId = food.foodId,
        calories = row.calories.ifBlank { food.caloriesPerServing.toString() },
        protein = row.protein.ifBlank { food.proteinPerServing.toString() },
        description = row.description.ifBlank { food.description })

@Composable
private fun ReviewLatestDialog(
    session: FoodEditorSession, original: CalorieHistory, latest: CalorieHistory,
    canAccept: Boolean, onDismiss: () -> Unit, onAccept: () -> Unit
) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Review latest food data") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Compare saved values with your draft. Confirming keeps your draft and resets prior food choices.")
                if (!canAccept) Text("A log was removed or storage is unavailable. This draft cannot safely replace it.",
                    color = MaterialTheme.colorScheme.error)
                Text("Your draft", style = MaterialTheme.typography.titleSmall)
                session.rows.forEach { Text("${it.name} · ${it.calories} kcal · ${it.protein} g · ${it.servings} servings · ${it.description}") }
                ReviewHistory("Previously saved", original)
                ReviewHistory("Latest saved", latest)
            }
        },
        confirmButton = { TextButton(enabled = canAccept, onClick = onAccept) { Text("Keep draft and review choices") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun ReviewHistory(label: String, history: CalorieHistory) {
    Text(label, style = MaterialTheme.typography.titleSmall)
    if (history.entries.isEmpty()) Text("No saved food logs.")
    history.entries.forEach {
        val status = if (it.foodId in history.archivedFoodIds) "archived" else "active"
        Text("${it.date} · ${it.name} · ${it.caloriesPerServing} kcal · ${it.proteinPerServing} g · " +
            "${it.servings} servings · ${it.description} · $status · log ${it.id} · food ${it.foodId ?: "none"}")
    }
}

@Composable
private fun ConflictReview(session: FoodEditorSession, history: CalorieHistory, enabled: Boolean,
    onEdit: (FoodDraft) -> Unit) {
    val names = session.rows.map { foodNameKey(it.name) }.toSet()
    val conflicts = remember(history, names) {
        foodNutritionConflicts(history).filter { it.nameKey in names }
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
    history: CalorieHistory, autoCapitalizeName: Boolean = true, onChange: (FoodDraft) -> Unit) {
    var showSuggestions by remember { mutableStateOf(false) }
    var suggestionLimit by remember { mutableIntStateOf(10) }
    val suggestions = remember(history, row.name) { foodSuggestions(history, row.name) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(row.name, {
            onChange(row.copy(name = if (autoCapitalizeName) capitalizeFoodName(it) else it, detailsMode = null))
            showSuggestions = true
            suggestionLimit = 10
        }, enabled = enabled, label = { Text("Name (optional)") }, singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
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
                            foodId = food.foodId, detailsMode = null))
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
    OutlinedTextField(row.description, { onChange(row.copy(description = it, detailsMode = null)) }, enabled = enabled,
        label = { Text("Description (optional)") }, minLines = 2, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = maxWidth >= 260.dp && LocalDensity.current.fontScale <= 1.3f
        val caloriesField: @Composable (Modifier) -> Unit = { modifier ->
            OutlinedTextField(row.calories, { onChange(row.copy(calories = it, detailsMode = null)) }, enabled = enabled,
                label = { Text("Calories per serving", maxLines = 2) },
                singleLine = true, modifier = modifier,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        }
        val proteinField: @Composable (Modifier) -> Unit = { modifier ->
            OutlinedTextField(row.protein, { onChange(row.copy(protein = it, detailsMode = null)) }, enabled = enabled,
                label = { Text("Protein per serving (g)", maxLines = 2) },
                singleLine = true, modifier = modifier,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        }
        if (columns) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                caloriesField(Modifier.weight(1f))
                proteinField(Modifier.weight(1f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                caloriesField(Modifier.fillMaxWidth())
                proteinField(Modifier.fillMaxWidth())
            }
        }
    }
    if (includeServings) OutlinedTextField(row.servings, { onChange(row.copy(servings = it)) }, enabled = enabled,
        label = { Text("Number of servings") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    if (includeServings && row.servings.toDoubleOrNull() == 0.0) {
        Text("Enter at least 0.01 servings or remove this row.",
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

private fun needsFoodChoice(row: FoodDraft, history: CalorieHistory): Boolean {
    if (row.detailsMode != null) return false
    val source = history.entries.firstOrNull { it.foodId == row.foodId && it.foodId != null } ?: return false
    if (source.foodId in history.archivedFoodIds) return false
    val candidate = runCatching { row.entry(source.date, source) }.getOrNull() ?: return false
    return source.name != candidate.name || !sameFoodNutrition(source, candidate) ||
        (source.description != candidate.description &&
            !(source.description.isBlank() && candidate.description.isNotBlank()))
}

private fun archivedOriginal(row: FoodDraft, history: CalorieHistory): CalorieEntry? =
    history.entries.firstOrNull {
        it.id == row.id && it.foodId != null && it.foodId in history.archivedFoodIds
    }

private fun changesArchivedFood(row: FoodDraft, history: CalorieHistory): Boolean {
    val original = archivedOriginal(row, history) ?: return false
    return row.foodId != original.foodId || row.name != original.name ||
        row.description != original.description || row.calories.toDoubleOrNull() != original.caloriesPerServing ||
        row.protein.toDoubleOrNull() != original.proteinPerServing || row.detailsMode != null
}

private fun restoreArchivedDetails(row: FoodDraft, original: CalorieEntry): FoodDraft =
    row.copy(name = original.name, description = original.description,
        calories = original.caloriesPerServing.toString(), protein = original.proteinPerServing.toString(),
        foodId = original.foodId, detailsMode = null)

@Composable
private fun FoodDetailsDialog(row: FoodDraft, stage: String, session: FoodEditorSession,
    history: CalorieHistory, onChange: (FoodDraft) -> Unit, onStage: (String) -> Unit,
    onApply: (FoodDraft) -> Unit, onDismiss: (Boolean) -> Unit) {
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var visibleStage by remember { mutableStateOf(stage) }
    val confirmationMotion = remember { Animatable(1f) }
    LaunchedEffect(stage) {
        if (visibleStage == "warning" && stage == "confirm") {
            confirmationMotion.animateTo(0f, tween(90))
            visibleStage = stage
            confirmationMotion.animateTo(1f, tween(130))
        } else {
            visibleStage = stage
            confirmationMotion.snapTo(1f)
        }
    }
    val transitioning = visibleStage != stage || confirmationMotion.isRunning
    val collision = foodNameKey(row.name).isNotEmpty() && history.entries.any {
        it.foodId !in history.archivedFoodIds && foodNameKey(it.name) == foodNameKey(row.name)
    }
    Dialog(
        onDismissRequest = { onDismiss(false) },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.padding(24.dp).widthIn(max = 480.dp).fillMaxWidth().imePadding()
                .graphicsLayer {
                    val fraction = confirmationMotion.value
                    scaleX = 0.96f + 0.04f * fraction
                    scaleY = scaleX
                    alpha = fraction
                },
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
          Column(Modifier.heightIn(max = 640.dp)) {
            Text(
                when (visibleStage) {
                    "warning" -> "Overwrite existing food"
                    "confirm" -> "Confirm overwrite"
                    "choose" -> "Save food changes"
                    "select" -> "Choose a food"
                    "add" -> "Add food"
                    else -> "Edit food"
                },
                modifier = Modifier.padding(24.dp),
                style = MaterialTheme.typography.headlineSmall
            )
            HorizontalDivider()
            Column(
                Modifier.weight(1f, fill = false).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (visibleStage) {
                    "warning", "confirm" -> {
                        if (visibleStage == "confirm") {
                            Text("Double-check these changes before overwriting linked history.",
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            shape = MaterialTheme.shapes.medium
                        ) {
                            Column(Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "${history.entries.count { it.foodId == row.foodId }} linked historical logs",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text("Their calories or protein per serving will change, which can change historical totals.",
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        Text("Dates and servings stay unchanged.",
                            style = MaterialTheme.typography.bodyMedium)
                        Text(row.name, style = MaterialTheme.typography.titleMedium)
                        val linked = remember(history, row.foodId) {
                            history.entries.filter { it.foodId == row.foodId }
                        }
                        FoodNutritionChange("Calories per serving (kcal)",
                            linked.map { it.caloriesPerServing }, row.calories)
                        FoodNutritionChange("Protein per serving (g)",
                            linked.map { it.proteinPerServing }, row.protein)
                    }
                    "choose" -> {
                        Text("Choose how these changes affect your saved food and history. Then tap Save in the day editor.",
                            style = MaterialTheme.typography.bodyMedium)
                        FoodSaveOption("Use a new name", "Save as a separate food.", onClick = {
                            if (collision) error = "Name already exists. Rename this food."
                            else onApply(row.copy(detailsMode = FoodEditMode.CreateNew))
                        })
                        if (row.foodId != null) FoodSaveOption(
                            "Archive and create new version", "Keep past logs unchanged and start a new version.",
                            onClick = {
                                val source = history.entries.firstOrNull { it.foodId == row.foodId }
                                if (source == null || row.name.trim() != source.name) error = "Keep the selected food name to archive it."
                                else onApply(row.copy(detailsMode = FoodEditMode.ArchiveAndCreate))
                            }
                        )
                        if (row.foodId != null) FoodSaveOption(
                            "Change linked history", "Apply these changes to this food and all its linked logs.",
                            destructive = true, onClick = {
                                val key = foodNameKey(row.name)
                                val source = history.entries.firstOrNull { it.foodId == row.foodId }
                                if (source == null || key.isEmpty() || history.entries.any {
                                        it.foodId !in history.archivedFoodIds && foodNameKey(it.name) == key && it.foodId != row.foodId })
                                    error = "Choose a unique, nonempty name before overwriting."
                                else {
                                    error = null
                                    val changesNutrition = runCatching {
                                        !sameFoodNutrition(source, row.entry(session.date, source))
                                    }.getOrDefault(true)
                                    if (changesNutrition) onStage("warning")
                                    else onApply(row.copy(detailsMode = FoodEditMode.OverwriteExisting))
                                }
                            }
                        )
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            onClick = { error = null; onStage("edit") }
                        ) { Text("Edit details") }
                    }
                    "select" -> {
                        Text("Several active foods share this name. Select the version to review.")
                        activeNameMatches(row.name, history).forEach { food ->
                            FoodSaveOption(
                                food.name,
                                "${food.caloriesPerServing} kcal · ${food.proteinPerServing} g protein per serving" +
                                    food.description.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty(),
                                onClick = {
                                val linked = linkTypedFood(row, food)
                                onChange(linked)
                                if (needsFoodChoice(linked, history)) onStage("choose")
                                else onApply(linked)
                            })
                        }
                    }
                    "archived" -> Text("This food is archived. Restore its original details to edit servings, or unarchive it in Manage foods before changing details.")
                    else -> FoodFields(row, true, true,
                        if (stage == "add") history else CalorieHistory(),
                        autoCapitalizeName = stage == "add", onChange = onChange)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                TextButton(enabled = !transitioning, onClick = { onDismiss(true) }) {
                    Text("Discard changes", color = MaterialTheme.colorScheme.error)
                }
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
              OutlinedButton(
                  modifier = Modifier.weight(1f),
                  enabled = !transitioning,
                  shape = MaterialTheme.shapes.medium,
                  onClick = { onDismiss(false) }
              ) { Text("Cancel") }
              if (visibleStage != "choose") Box(Modifier.weight(1f)) {
              when (visibleStage) {
                "warning" -> Button(modifier = Modifier.fillMaxWidth(),
                    enabled = !transitioning,
                    shape = MaterialTheme.shapes.medium,
                    onClick = { onStage("confirm") }) { Text("Continue") }
                "confirm" -> Button(modifier = Modifier.fillMaxWidth(),
                    enabled = !transitioning,
                    shape = MaterialTheme.shapes.medium,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError),
                    onClick = { onApply(row.copy(detailsMode = FoodEditMode.OverwriteExisting)) }) { Text("Overwrite") }
                "archived" -> Button(modifier = Modifier.fillMaxWidth(),
                    enabled = !transitioning,
                    shape = MaterialTheme.shapes.medium, onClick = {
                    val original = archivedOriginal(row, history)
                    if (original == null) error = "Food changed. Reopen the editor."
                    else onApply(restoreArchivedDetails(row, original))
                }) { Text("Restore details") }
                "select" -> Button(modifier = Modifier.fillMaxWidth(),
                    enabled = !transitioning,
                    shape = MaterialTheme.shapes.medium,
                    onClick = { onStage("edit") }) { Text("Edit name") }
                "choose" -> Unit
                else -> Button(modifier = Modifier.fillMaxWidth(),
                    enabled = !transitioning,
                    shape = MaterialTheme.shapes.medium, onClick = {
                    val original = history.entries.firstOrNull { it.id == row.id }
                    val valid = runCatching { row.entry(session.date, original) }
                    valid.onFailure { error = it.message ?: "Enter valid calories, protein and servings." }
                        .onSuccess {
                            if (changesArchivedFood(row, history)) { error = null; onStage("archived") }
                            else if (needsFoodChoice(row, history)) { error = null; onStage("choose") }
                            else onApply(row)
                        }
                }) { Text("Done") }
            }
              }
            }
          }
        }
    }
}

@Composable
private fun FoodNutritionChange(label: String, before: List<Double>, after: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Before", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(before.distinct().sorted().joinToString(", ", transform = ::formatCalorieNumber)
                    .ifEmpty { "Unavailable" }, style = MaterialTheme.typography.bodyLarge)
            }
            Text("→", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text("After", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(after.toDoubleOrNull()?.let(::formatCalorieNumber) ?: after,
                    style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun FoodSaveOption(
    title: String,
    description: String,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    OutlinedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall,
                color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            Text(description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
