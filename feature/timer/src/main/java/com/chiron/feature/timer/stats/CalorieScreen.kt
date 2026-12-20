package com.chiron.feature.timer

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.chiron.core.common.CalorieEntry
import com.chiron.core.common.CalorieHistory
import com.chiron.core.common.CalorieEditorSave
import com.chiron.core.common.CalorieTarget
import com.chiron.core.common.FoodReadState
import com.chiron.core.common.FoodImport
import com.chiron.core.common.TimelineWindow
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch
import com.chiron.core.ui.theme.MonospaceFamily

private val CalorieDateSaver = Saver<LocalDate, Long>(
    save = { it.toEpochDay() },
    restore = { LocalDate.ofEpochDay(it) }
)

private data class PendingCalorieDayDeletion(val date: LocalDate, val entries: List<CalorieEntry>, val token: String)

@Composable
fun CalorieScreen(
    history: CalorieHistory,
    storageState: FoodReadState?,
    weightState: BodyweightUiState,
    error: String?,
    onSaveEntries: (List<CalorieEntry>, String) -> Unit,
    onSaveDay: (List<CalorieEntry>, Set<String>, String, (Result<Unit>) -> Unit) -> Unit,
    onDelete: (String, String) -> Unit,
    onSaveTarget: (CalorieTarget, String, (Result<Unit>) -> Unit) -> Unit,
    onSaveFoodEditor: (CalorieEditorSave, (Result<Unit>) -> Unit) -> Unit,
    onImportCalories: (FoodImport, Boolean, String, (Result<Unit>) -> Unit) -> Unit,
    onExportRecovery: ((Result<String>) -> Unit) -> Unit,
    onRestoreRevision: (String, String, String?, (Result<Unit>) -> Unit) -> Unit,
    graphModifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val today = LocalStatsToday.current
    val graphPreferences = remember(context) { context.getSharedPreferences("calorie_graph", android.content.Context.MODE_PRIVATE) }
    var showCalorieGoal by remember { mutableStateOf(graphPreferences.getBoolean("show_goal", true)) }
    var graphProtein by remember { mutableStateOf(graphPreferences.getBoolean("graph_protein", false)) }
    var graphCalories by remember {
        mutableStateOf(graphPreferences.getBoolean("graph_calories", !graphProtein))
    }
    var date by rememberSaveable(stateSaver = CalorieDateSaver) { mutableStateOf(today) }
    var weeks by rememberSaveable { mutableStateOf(1) }
    var graphEnd by rememberSaveable(stateSaver = CalorieDateSaver) { mutableStateOf(today) }
    var graphStartEpochDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var lastObservedDay by rememberSaveable { mutableStateOf(today.toEpochDay()) }
    LaunchedEffect(today) {
        val previousDay = LocalDate.ofEpochDay(lastObservedDay)
        if (date == previousDay) date = today
        if (graphStartEpochDay == null && graphEnd == previousDay) graphEnd = today
        lastObservedDay = today.toEpochDay()
    }
    var editorSession by rememberFoodEditorState()
    var editorGeneration by remember { mutableIntStateOf(0) }
    val editorScroll = rememberSaveable(editorGeneration, saver = ScrollState.Saver) { ScrollState(0) }
    val editorScope = rememberCoroutineScope()
    var editorScrollBeforeDetails by remember(editorGeneration) { mutableIntStateOf(0) }
    var editorHasImmediateMessage by remember { mutableStateOf(false) }
    var editorSaving by remember { mutableStateOf(false) }
    var showTargets by rememberSaveable { mutableStateOf(false) }
    var targetCalories by rememberSaveable { mutableStateOf("") }
    var targetProtein by rememberSaveable { mutableStateOf("") }
    var targetEpochDay by rememberSaveable { mutableStateOf(LocalDate.now().toEpochDay()) }
    var targetToken by rememberSaveable { mutableStateOf<String?>(null) }
    var showTransfer by rememberSaveable { mutableStateOf(false) }
    var showMenu by rememberSaveable { mutableStateOf(false) }
    var manageFoodsToken by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDayDeletion by remember { mutableStateOf<PendingCalorieDayDeletion?>(null) }
    var deletionMessage by remember { mutableStateOf<String?>(null) }
    val token = storageState?.takeIf { it.error == null && !it.needsUpgrade && it.history != null }?.token
    val entries = remember(history.entries) { CalorieGraphCalculator.history(history.entries) }
    val firstDate = history.entries.minOfOrNull { it.date }
    val maxWeeks = firstDate?.let {
        ((ChronoUnit.DAYS.between(it, today).coerceAtLeast(0) + 7) / 7).toInt().coerceIn(2, 520)
    } ?: 2
    val displayedWeeks = weeks.coerceIn(1, maxWeeks)
    val graphWindow = remember(graphEnd, graphStartEpochDay, displayedWeeks, history.entries, today) {
        graphStartEpochDay?.let { start ->
            TimelineWindow.startingAt(LocalDate.ofEpochDay(start), displayedWeeks * 7, firstDate, today)
        } ?: CalorieGraphCalculator.window(graphEnd, displayedWeeks, history.entries, today)
    }
    val target = history.globalTarget()
    val listState = rememberLazyListState()
    var historyPage by rememberSaveable { mutableStateOf(0) }
    var historyPageSize by rememberSaveable { mutableStateOf(10) }
    val editorTicket = editorGeneration
    val editor: @Composable () -> Unit = {
        editorSession?.let { session ->
            PersistentFoodEditor(session, storageState?.history ?: history,
                onSessionChange = {
                    if (editorTicket == editorGeneration && editorSession != null) editorSession = it
                },
                onDismiss = {
                    if (editorTicket == editorGeneration && editorSession != null) {
                        editorSession = null
                        editorGeneration++
                        editorHasImmediateMessage = false
                    }
                },
                onSave = { request, completion ->
                    if (token == null) completion(Result.failure(IllegalStateException("Calorie storage is unavailable")))
                    else onSaveFoodEditor(request) { result ->
                        if (editorTicket == editorGeneration && editorSession != null) completion(result)
                    }
                },
                onSavingChange = { if (editorTicket == editorGeneration) editorSaving = it },
                onImmediateMessage = { editorHasImmediateMessage = true },
                onDetailsOpened = { editorScrollBeforeDetails = editorScroll.value },
                latestToken = token,
                onDetailsClosed = {
                    val offset = editorScrollBeforeDetails
                    editorScope.launch {
                        withFrameNanos { }
                        withFrameNanos { }
                        if (editorTicket == editorGeneration && editorSession != null) editorScroll.scrollTo(offset)
                    }
                })
        }
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(key = "header") {
            Column(Modifier.heightIn(min = StatsChartGeometry.InputAreaHeight - 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { date = date.minusDays(1) }) {
                    Icon(Icons.Default.ChevronLeft, contentDescription = "Previous day")
                }
                Column(Modifier.weight(1f).clickable {
                    showStatsDatePicker(context, date) { date = it }
                }.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (date == today) "Today" else date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()),
                        style = MaterialTheme.typography.titleMedium)
                    Text(date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { date = date.plusDays(1).coerceAtMost(today) }, enabled = date < today) {
                    Icon(Icons.Default.ChevronRight, contentDescription = "Next day")
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                // Keep the progress animation's state when navigating between days.
                key("nutrition-summary") {
                    val dailyEntries = history.entries.filter { it.date == date }
                    val dailyTarget = target
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Daily nutrition", modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Default.Settings, "Calorie settings", Modifier.size(18.dp))
                            }
                        }
                        BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
                            val calories = dailyEntries.sumOf { it.calories }
                            val protein = dailyEntries.sumOf { it.protein }
                            val shownCalories = if (calories.toFloat().isFinite()) statsPresentedNumber(calories, "kcal") else calories
                            val shownProtein = if (protein.toFloat().isFinite()) statsPresentedNumber(protein, "g") else protein
                            val sideBySide = maxWidth >= 260.dp && LocalDensity.current.fontScale <= 1.2f
                            val cellWidth = if (sideBySide) (maxWidth - 12.dp) / 2 else maxWidth
                            val numberLayout = nutritionValueLayout(
                                listOf(shownCalories to dailyTarget?.calories, shownProtein to dailyTarget?.protein),
                                cellWidth - 16.dp
                            )
                            val calorieTotal: @Composable () -> Unit = {
                                NutritionTotal("Calories (kcal)", calories, shownCalories, dailyTarget?.calories, numberLayout)
                            }
                            val proteinTotal: @Composable () -> Unit = {
                                NutritionTotal("Protein (g)", protein, shownProtein, dailyTarget?.protein, numberLayout)
                            }
                            if (sideBySide) {
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Column(Modifier.weight(1f)) { calorieTotal() }
                                    Column(Modifier.weight(1f)) { proteinTotal() }
                                }
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    calorieTotal()
                                    proteinTotal()
                                }
                            }
                        }
                    }
                }
            }

            Button(onClick = {
                // Opening another slot must never discard an active raw draft.
                if (editorSession == null) {
                    editorGeneration++
                     editorSession = FoodEditorSession(date, listOf(FoodDraft()), storageToken = token)
                }
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                 enabled = editorSession == null && token != null,
                shape = RoundedCornerShape(12.dp)) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text("Log food", modifier = Modifier.padding(start = 8.dp))
            }
            }
        }
        error?.let { message -> item(key = "error") { Text(message, color = MaterialTheme.colorScheme.error) } }
        if (token == null) item(key = "storageError") {
            Text(storageState?.error ?: "Calorie storage is loading or unavailable.", color = MaterialTheme.colorScheme.error)
        }
        item(key = "graph") {
          Column {
            CalorieComparison(
                history = history,
                state = weightState,
                end = graphWindow.end,
                weeks = displayedWeeks,
                maxWeeks = maxWeeks,
                onWeeksChange = {
                    weeks = it
                    if (graphStartEpochDay == null) graphEnd = today
                },
                showCalorieGoal = showCalorieGoal,
                graphProtein = graphProtein,
                graphCalories = graphCalories,
                modifier = graphModifier
            )
            Spacer(Modifier.height(4.dp))
            val formatter = DateTimeFormatter.ofPattern(
                if (graphWindow.start.year != today.year || graphWindow.end.year != today.year)
                    "EEE, MMM d, uuuu" else "EEE, MMM d"
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(enabled = graphWindow.canGoPrevious, onClick = {
                    val previous = graphWindow.previous()
                    if (graphStartEpochDay != null) graphStartEpochDay = previous.start.toEpochDay()
                    else graphEnd = previous.end
                }) { Icon(Icons.Default.ChevronLeft, "Previous chart period") }
                TextButton(modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics {
                    contentDescription = "Choose chart starting date. Currently ${graphWindow.start} through ${graphWindow.end}."
                }, onClick = {
                    showStatsDatePicker(context, graphWindow.start) { selectedStart ->
                        graphStartEpochDay = selectedStart.toEpochDay()
                    }
                }) {
                    Text("${graphWindow.start.format(formatter)} – ${graphWindow.end.format(formatter)}",
                        textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
                }
                IconButton(enabled = graphWindow.canGoNext, onClick = {
                    val next = graphWindow.next()
                    if (graphStartEpochDay != null) graphStartEpochDay = next.start.toEpochDay()
                    else graphEnd = next.end
                }) { Icon(Icons.Default.ChevronRight, "Next chart period") }
            }
          }
        }
        item(key = "history") {
            CalorieHistoryList(
                entries = entries,
                target = target,
                editingDate = null,
                editor = {},
                editorMotionEnabled = !editorHasImmediateMessage,
                controlledPage = historyPage,
                controlledPageSize = historyPageSize,
                onControlledPageChange = { historyPage = it },
                onControlledPageSizeChange = { historyPageSize = it; historyPage = 0 },
                onEdit = { selectedDate ->
                     if (editorSession != null || token == null) return@CalorieHistoryList
                    val dayEntries = history.entries.filter { it.date == selectedDate }
                    if (dayEntries.isNotEmpty()) {
                      editorGeneration++
                      editorSession = FoodEditorSession(
                        selectedDate,
                        dayEntries.map { entry ->
                             FoodDraft(entry.id, entry.name, entry.caloriesPerServing.toString(),
                                 entry.proteinPerServing.toString(), entry.servings.toString(),
                                  entry.description, entry.foodId)
                        },
                         dayEntries.map { it.id }.toSet(), token
                    )
                    }
                },
                 onDelete = { selectedDate ->
                     if (token == null) return@CalorieHistoryList
                    val snapshot = history.entries.filter { it.date == selectedDate }
                        .sortedBy { it.id }.map { it.copy() }
                    deletionMessage = null
                    pendingDayDeletion = snapshot.takeIf { it.isNotEmpty() }?.let {
                         PendingCalorieDayDeletion(selectedDate, it, token)
                    }
                }
            )
        }
    }
    if (showMenu) {
        AlertDialog(
            onDismissRequest = { showMenu = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Settings, null, Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text("Nutrition settings")
                }
            },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Graph", style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Surface(shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)) {
                        Column {
                            NutritionGraphCheckbox("Graph calories", "Daily calories · kcal",
                                graphCalories, NutritionCalorieColor) {
                                graphCalories = it
                                graphPreferences.edit().putBoolean("graph_calories", it).apply()
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 12.dp),
                                color = MaterialTheme.colorScheme.outlineVariant)
                            NutritionGraphCheckbox("Graph protein", "Daily protein · grams",
                                graphProtein, NutritionProteinColor) {
                                graphProtein = it
                                graphPreferences.edit().putBoolean("graph_protein", it)
                                    .putBoolean("graph_calories", graphCalories).apply()
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 12.dp),
                                color = MaterialTheme.colorScheme.outlineVariant)
                            NutritionGraphSwitch("Show goal line",
                                "Show targets for the selected nutrients.",
                                showCalorieGoal) {
                                showCalorieGoal = it
                                graphPreferences.edit().putBoolean("show_goal", it).apply()
                            }
                        }
                    }
                    Text("Food log", style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Surface(shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f)) {
                        Column {
                            NutritionSettingsAction("Manage foods", "View, rename, or merge saved foods.",
                                enabled = token != null && editorSession == null) {
                                showMenu = false
                                manageFoodsToken = token
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 12.dp),
                                color = MaterialTheme.colorScheme.outlineVariant)
                            NutritionSettingsAction("Daily targets", "Set calorie and protein goals.",
                                enabled = token != null) {
                                showMenu = false
                                targetCalories = target?.calories?.toString() ?: ""
                                targetProtein = target?.protein?.toString() ?: ""
                                targetEpochDay = (target?.date ?: today).toEpochDay()
                                targetToken = token
                                showTargets = true
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 12.dp),
                                color = MaterialTheme.colorScheme.outlineVariant)
                            NutritionSettingsAction("Import / export", "JSON, text, and recovery files.") {
                                showMenu = false
                                showTransfer = true
                            }
                        }
                    }
                    if (date != today || graphEnd != today || graphStartEpochDay != null) {
                        NutritionSettingsAction("Back to today", "Reset the log date and show the latest graph.") {
                            date = today
                            graphEnd = today
                            graphStartEpochDay = null
                            showMenu = false
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showMenu = false }) { Text("Done") } }
        )
    }
    manageFoodsToken?.let { expected ->
        ManageFoodsDialog(history, expected, token, onSaveFoodEditor, onDismiss = { manageFoodsToken = null })
    }
    if (editorSession != null) {
        Dialog(onDismissRequest = {
            if (!editorSaving) {
                editorSession = null
                editorGeneration++
                editorHasImmediateMessage = false
            }
        }) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth().imePadding()
            ) {
                Box(
                    Modifier.heightIn(max = 560.dp)
                        .verticalScroll(editorScroll)
                        .padding(16.dp)
                ) {
                    editor()
                }
            }
        }
    }
    if (showTargets) {
        TargetDialog(targetCalories, targetProtein, LocalDate.ofEpochDay(targetEpochDay),
            onCaloriesChange = { targetCalories = it }, onProteinChange = { targetProtein = it },
            onDismiss = { showTargets = false }, onSave = { target, complete ->
             val expected = targetToken
             if (expected == null || token == null) {
                 complete(Result.failure(IllegalStateException("Storage unavailable. Close and reopen targets.")))
             } else onSaveTarget(target, expected, complete)
        })
    }
    if (showTransfer) {
         CalorieTransferDialog(history, showCalorieGoal, storageState, onExportRecovery, onRestoreRevision,
             onDismiss = { showTransfer = false }, onImport = { imported, replace, graphGoal, expected, completion ->
             onImportCalories(imported, replace, expected) { result ->
                result.onSuccess {
                    graphGoal?.let {
                        showCalorieGoal = it
                        graphPreferences.edit().putBoolean("show_goal", it).apply()
                    }
                     imported.history.entries.maxOfOrNull { it.date }?.let { importedDate ->
                        date = importedDate.coerceAtMost(LocalDate.now())
                        graphEnd = importedDate.coerceAtMost(LocalDate.now())
                    }
                }
                completion(result)
            }
        })
    }
    pendingDayDeletion?.let { snapshot ->
        fun closeDeletion() {
            pendingDayDeletion = null
            deletionMessage = null
        }
        AlertDialog(
            onDismissRequest = { closeDeletion() },
            title = { Text("Delete all foods for this day?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                     Text("Delete all ${snapshot.entries.size} food entries for " +
                         "${snapshot.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))}? " +
                         "The pre-deletion history is retained in Recovery.")
                    deletionMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (pendingDayDeletion !== snapshot) return@TextButton
                    val current = history.entries.filter { it.date == snapshot.date }
                        .sortedBy { it.id }.map { it.copy() }
                    if (current.isEmpty()) {
                        closeDeletion()
                     } else if (token == null) {
                         deletionMessage = "Storage unavailable. Reopen this confirmation."
                     } else if (token != snapshot.token || !calorieDayUnchanged(snapshot.date, snapshot.entries, history.entries)) {
                         pendingDayDeletion = PendingCalorieDayDeletion(snapshot.date, current, token)
                        deletionMessage = "Foods for this date changed. Review the updated count and confirm again."
                    } else {
                         onSaveDay(emptyList(), snapshot.entries.map { it.id }.toSet(), snapshot.token) { result ->
                             result.onSuccess { closeDeletion() }
                                 .onFailure { deletionMessage = it.message ?: "Could not delete day." }
                         }
                    }
                }) { Text("Delete day", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { closeDeletion() }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun NutritionGraphCheckbox(
    title: String, description: String, checked: Boolean, color: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onCheckedChange)
        .padding(12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = color)
            Text(description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Checkbox(checked = checked, onCheckedChange = null,
            colors = CheckboxDefaults.colors(checkedColor = color))
    }
}

@Composable
private fun NutritionGraphSwitch(
    title: String, description: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit
) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange)
        .padding(12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun NutritionSettingsAction(
    title: String, description: String, enabled: Boolean = true, onClick: () -> Unit
) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun nutritionValueLayout(values: List<Pair<Double, Double?>>, width: Dp): NutritionValueLayout {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val baseStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = MonospaceFamily)
    val available = with(density) { width.toPx() }.coerceAtLeast(1f)
    val parts = values.map { (current, target) ->
        formatNutritionSummaryNumber(current) to target?.takeIf { it > 0 }?.let(::formatNutritionSummaryNumber)
    }
    fun widthOf(text: String) =
        measurer.measure(text, style = baseStyle, softWrap = false, maxLines = 1).size.width
    val rowWidth = parts.maxOf { (current, goal) ->
        widthOf(current) + (goal?.let { widthOf("/") + widthOf(it) } ?: 0)
    }.coerceAtLeast(1)
    val rowSize = baseStyle.fontSize.value * (available / rowWidth).coerceAtMost(1f)
    val stacked = rowSize < 14f && parts.any { it.second != null }
    val size = if (stacked) 14f else rowSize.coerceAtLeast(14f)
    val style = baseStyle.copy(fontSize = size.sp, lineHeight = (size * 1.25f).sp)
    val pixelWidth = with(density) { width.roundToPx() }.coerceAtLeast(1)
    fun heightOf(text: String) =
        measurer.measure(text, style = style, constraints = Constraints(maxWidth = pixelWidth)).size.height
    val height = parts.maxOf { (current, goal) ->
        if (stacked && goal != null) heightOf(current) + heightOf("/ $goal")
        else heightOf(current)
    }
    return NutritionValueLayout(style, stacked, with(density) { height.toDp() } + if (stacked) 4.dp else 0.dp)
}

private data class NutritionValueLayout(val style: TextStyle, val stacked: Boolean, val height: Dp)

@Composable
private fun NutritionTotal(
    label: String, value: Double, shownValue: Double, target: Double?, layout: NutritionValueLayout
) {
    val currentText = formatNutritionSummaryNumber(shownValue)
    val goal = target?.takeIf { it > 0 }
    val rawFraction = goal?.let { (value / it).toFloat() } ?: 0f
    val progress by animateFloatAsState(
        targetValue = rawFraction.coerceIn(0f, 1f),
        animationSpec = tween(StatsMotionMillis),
        label = "nutritionProgress"
    )
    val excess = (rawFraction - 1f).coerceIn(0f, 1f)
    val valueStyle = layout.style
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val fillColor = if (excess > 0f) {
        MaterialTheme.colorScheme.error.copy(alpha = 0.4f + 0.6f * excess)
    } else {
        MaterialTheme.colorScheme.primary
    }
    val trackComposite = lerp(
        MaterialTheme.colorScheme.surface,
        MaterialTheme.colorScheme.onSurface,
        0.08f
    )
    val fillComposite = lerp(trackComposite, fillColor, fillColor.alpha)
    fun contrastOn(bg: Color) = if (bg.luminance() > 0.45f) Color.Black else Color.White
    val labelColor = contrastOn(lerp(trackComposite, fillComposite, progress))
    val currentColor = contrastOn(if (progress > 0f) fillComposite else trackComposite)
    val slashColor = contrastOn(if (progress >= 0.5f) fillComposite else trackComposite)
    val goalColor = contrastOn(if (progress >= 0.99f) fillComposite else trackComposite)
    val cellModifier = if (goal != null) {
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(trackColor)
            .drawBehind {
                drawRect(
                    color = fillColor,
                    size = Size(size.width * progress.coerceIn(0f, 1f), size.height)
                )
            }
    } else {
        Modifier.fillMaxWidth()
    }
    Column(
        modifier = cellModifier.padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            label,
            color = labelColor,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        val goalText = goal?.let(::formatNutritionSummaryNumber)
        Box(Modifier.fillMaxWidth().heightIn(min = layout.height)) {
          if (layout.stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedValueText(currentText, currentColor, valueStyle, allowWrap = true)
                if (goalText != null) OutlinedValueText("/ $goalText", goalColor, valueStyle, allowWrap = true)
            }
          } else if (goalText == null) {
            OutlinedValueText(currentText, currentColor, valueStyle, allowWrap = true)
          } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedValueText(currentText, currentColor, valueStyle)
                OutlinedValueText("/", slashColor, valueStyle)
                OutlinedValueText(goalText, goalColor, valueStyle)
            }
          }
        }
    }
}

@Composable
private fun OutlinedValueText(
    text: String,
    color: Color,
    style: TextStyle,
    modifier: Modifier = Modifier,
    textAlign: TextAlign? = null,
    allowWrap: Boolean = false
) {
    val outlineStyle = style.copy(
        color = if (color.luminance() < 0.5f) Color.White else Color.Black,
        drawStyle = Stroke(width = 4f, join = StrokeJoin.Round)
    )
    Box(modifier) {
        Text(
            text,
            style = outlineStyle,
            textAlign = textAlign,
            maxLines = if (allowWrap) Int.MAX_VALUE else 1,
            softWrap = allowWrap,
            overflow = TextOverflow.Clip
        )
        Text(
            text,
            style = style.copy(color = color),
            textAlign = textAlign,
            maxLines = if (allowWrap) Int.MAX_VALUE else 1,
            softWrap = allowWrap,
            overflow = TextOverflow.Clip
        )
    }
}

@Composable
private fun TargetDialog(
    calories: String, protein: String, targetDate: LocalDate,
    onCaloriesChange: (String) -> Unit, onProteinChange: (String) -> Unit,
    onDismiss: () -> Unit, onSave: (CalorieTarget, (Result<Unit>) -> Unit) -> Unit
) {
    var message by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var reopenRequired by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!saving) onDismiss() }, title = { Text("Daily targets") },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Leave a target blank to turn it off.")
                OutlinedTextField(calories, onCaloriesChange, enabled = !saving, label = { Text("Calories") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(protein, onProteinChange, enabled = !saving, label = { Text("Protein (g)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(enabled = !saving && !reopenRequired, onClick = {
            runCatching {
                CalorieTarget(maxOf(LocalDate.now(), targetDate), calories.takeIf { it.isNotBlank() }?.toDouble(),
                    protein.takeIf { it.isNotBlank() }?.toDouble())
            }.onSuccess { target ->
                saving = true
                message = null
                onSave(target) { result ->
                    saving = false
                    result.onSuccess { onDismiss() }.onFailure {
                        reopenRequired = true
                        message = "${it.message ?: "Could not save targets."} Close and reopen targets to review again."
                    }
                }
            }.onFailure { message = "Targets must be positive numbers or blank." }
        }) { Text(if (saving) "Saving…" else "Save") } },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") } })
}

internal fun formatCalorieNumber(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else "%.1f".format(value)

private fun formatNutritionSummaryNumber(value: Double): String =
    "%.0f".format(kotlin.math.floor(value))
