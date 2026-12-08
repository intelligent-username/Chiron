package com.chiron.feature.timer

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.chiron.core.common.CalorieEntry
import com.chiron.core.common.CalorieHistory
import com.chiron.core.common.CalorieTextImporter
import com.chiron.core.common.CalorieTextPreview
import com.chiron.core.common.FoodImport
import com.chiron.core.common.FoodReadState
import com.chiron.core.common.FoodRevisionSummary
import com.chiron.core.common.parseFoodRecovery
import com.chiron.core.common.inspectFoodState
import com.chiron.core.common.LEGACY_HISTORY_KEY
import com.chiron.core.common.SAFETY_BASELINE_KEY
import com.chiron.core.common.SAFETY_ARCHIVE_KEY
import com.chiron.core.common.SAFETY_LINKS_KEY
import com.chiron.core.ui.theme.MonospaceFamily
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable
internal fun CalorieTransferDialog(
    history: CalorieHistory,
    showCalorieGoal: Boolean,
    storageState: FoodReadState?,
    onExportRecovery: ((Result<String>) -> Unit) -> Unit,
    onRestoreRevision: (String, String, String?, (Result<Unit>) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    onImport: (FoodImport, Boolean, Boolean?, String, (Result<Unit>) -> Unit) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf("") }
    var year by rememberSaveable { mutableStateOf(LocalDate.now().year.toString()) }
    var preview by remember { mutableStateOf<CalorieTextPreview?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var parsing by remember { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var recovery by rememberSaveable { mutableStateOf(false) }
    var rawImport by rememberSaveable { mutableStateOf(false) }
    var rawExportFormat by rememberSaveable { mutableStateOf<String?>(null) }
    var rawRecoveryImport by rememberSaveable { mutableStateOf(false) }
    var rawRecoveryExport by remember { mutableStateOf<String?>(null) }
    var rawRevisionId by rememberSaveable { mutableStateOf<String?>(null) }
    var fileBusy by remember { mutableStateOf(false) }
    var previewToken by remember { mutableStateOf<String?>(null) }
    var recoveryText by rememberSaveable { mutableStateOf("") }
    var importedRevisions by remember { mutableStateOf<List<FoodRevisionSummary>?>(null) }
    var importedBundle by remember { mutableStateOf<String?>(null) }
    var recoveryToken by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<FoodRevisionSummary?>(null) }
    var restoreError by remember { mutableStateOf<String?>(null) }
    var previewRequired by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<String?>(null) }
    fun writeDocument(uri: Uri?) {
        val contents = pendingExport
        pendingExport = null
        if (uri == null) {
            fileBusy = false
            return
        }
        if (contents == null) {
            fileBusy = false
            message = "Export interrupted. Choose Export again."
            return
        }
        fileBusy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use {
                        it.write(contents.toByteArray(Charsets.UTF_8))
                    } ?: error("Could not open document")
                }
                message = "File exported."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "Could not export file."
            } finally {
                fileBusy = false
            }
        }
    }
    fun readDocument(uri: Uri?, recoveryFile: Boolean) {
        if (uri == null) {
            fileBusy = false
            return
        }
        fileBusy = true
        preview = null
        previewToken = null
        message = null
        scope.launch {
            try {
                val contents = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("Could not open document")
                }
                recovery = recoveryFile
                exporting = false
                if (recoveryFile) {
                    recoveryText = contents
                    importedRevisions = null
                    importedBundle = null
                    recoveryToken = null
                    previewRequired = true
                } else {
                    input = contents
                }
                message = "File loaded. Preview it before importing."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "Could not read file."
            } finally {
                fileBusy = false
            }
        }
    }
    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"), ::writeDocument
    )
    val createTextDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"), ::writeDocument
    )
    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        readDocument(it, recoveryFile = true)
    }
    val openImportDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        readDocument(it, recoveryFile = false)
    }
    val busy = parsing || importing || fileBusy
    val token = storageState?.takeIf { it.error == null && !it.needsUpgrade && it.history != null }?.token
    val recoveryAccessToken = storageState?.token
    fun importPreview(data: CalorieTextPreview, replace: Boolean) {
        val expected = previewToken ?: return
        if (importing || parsing || fileBusy || token == null) return
        importing = true
        message = null
        onImport(FoodImport(CalorieHistory(data.entries, data.targets, data.recoverySnapshots,
            data.archivedFoodIds, data.archiveStatusExplicit), data.sourceRaw),
            replace, data.showCalorieGoal, expected) { result ->
            importing = false
            result.onSuccess { onDismiss() }.onFailure { message = it.message ?: "Could not import calories." }
        }
    }
    val existingById = remember(history.entries) { history.entries.associateBy { it.id } }
    val existingTargetDates = remember(history.targets) { history.targets.map { it.date }.toSet() }
    val conflicts = preview?.let { data ->
        data.entries.count { it.id in existingById } + data.targets.count { it.date in existingTargetDates }
    } ?: 0
    val canImport = token != null && previewToken != null && !busy && preview?.let {
        (it.entries.isNotEmpty() || it.targets.isNotEmpty() || it.recoverySnapshots.isNotEmpty() ||
            it.archivedFoodIds.isNotEmpty() || it.showCalorieGoal != null) && it.errors.isEmpty()
    } == true
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (recovery) "Calorie recovery" else if (exporting) "Export calories" else "Import calories") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row {
                    TextButton(enabled = !busy && token != null, onClick = { recovery = false; exporting = false; message = null }) { Text("Import") }
                    TextButton(enabled = !busy && token != null, onClick = { recovery = false; exporting = true; message = null }) { Text("Export") }
                    TextButton(enabled = !busy, onClick = { recovery = true; message = null }) { Text("Recovery") }
                }
                if (recovery || token == null) {
                    if (token == null) {
                        Text("Normal exports are unavailable while calorie storage is loading or blocked. Recovery export remains available.",
                            color = MaterialTheme.colorScheme.error)
                    }
                    Text("Legacy fractions are not automatically rounded during upgrade, saving, or recovery.")
                    Text("Raw originals are archived for recovery. Restoring a revision preserves its historical fractions.")
                    Text("Foods whose original identity or archive status cannot be verified are restored as archived. Review them in Manage foods.")
                    Text("An absent original restores equivalent empty history without deleting the key.")
                    Text("Older app backup re-exports may strip archives. Keep a standalone recovery document.")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy, modifier = Modifier.weight(1f), onClick = {
                            fileBusy = true
                            onExportRecovery { result ->
                                fileBusy = false
                                result.onSuccess {
                                    pendingExport = it
                                    fileBusy = true
                                    createDocument.launch("food-recovery.json")
                                }
                                    .onFailure { message = it.message ?: "Could not export recovery." }
                            }
                        }) { Text("Export .json") }
                        TextButton(enabled = !busy, onClick = {
                            if (rawRecoveryExport != null) {
                                rawRecoveryExport = null
                            } else {
                                fileBusy = true
                                onExportRecovery { result ->
                                    fileBusy = false
                                    result.onSuccess { rawRecoveryExport = it }
                                        .onFailure { message = it.message ?: "Could not export recovery." }
                                }
                            }
                        }) { Text("Raw text") }
                    }
                    rawRecoveryExport?.let { contents ->
                        RawTransferText("Raw recovery JSON", contents, !busy) {
                            clipboard.setText(AnnotatedString(contents))
                            message = "Recovery JSON copied."
                        }
                    }
                    Button(enabled = !busy, onClick = {
                        fileBusy = true
                        openDocument.launch(arrayOf("application/json", "text/plain"))
                    }) { Text("Open recovery .json") }
                    TextButton(enabled = !busy, onClick = { rawRecoveryImport = !rawRecoveryImport }) {
                        Text(if (rawRecoveryImport) "Hide raw text" else "Raw text import")
                    }
                    if (rawRecoveryImport) {
                        OutlinedTextField(recoveryText, {
                            recoveryText = it; importedRevisions = null; importedBundle = null
                            recoveryToken = null; previewRequired = true
                        }, enabled = !busy,
                            label = { Text("Paste recovery JSON") }, modifier = Modifier.fillMaxWidth(),
                            minLines = 3, maxLines = 6)
                    }
                    TextButton(enabled = recoveryAccessToken != null && recoveryText.isNotBlank() && !busy, onClick = {
                        try {
                            val bundle = parseFoodRecovery(recoveryText)
                            val values = buildMap {
                                if (bundle.current.present) put(LEGACY_HISTORY_KEY, requireNotNull(bundle.current.raw))
                                bundle.baseline?.let { put(SAFETY_BASELINE_KEY, it) }
                                bundle.archiveJson?.let { put(SAFETY_ARCHIVE_KEY, it) }
                                bundle.linksJson?.let { put(SAFETY_LINKS_KEY, it) }
                            }
                            val inspected = inspectFoodState(values)
                            require(inspected.error == null) { inspected.error ?: "Invalid recovery bundle" }
                            importedRevisions = inspected.revisions
                            importedBundle = recoveryText
                            recoveryToken = recoveryAccessToken
                            previewRequired = false
                            message = null
                        } catch (e: Exception) { message = e.message ?: "Could not read recovery bundle." }
                    }) { Text("Preview bundle") }
                    TextButton(enabled = !busy, onClick = {
                        importedRevisions = null; importedBundle = null; recoveryToken = recoveryAccessToken; previewRequired = false
                    }) {
                        Text("Show local revisions")
                    }
                    (importedRevisions ?: storageState?.revisions.orEmpty()).forEach { revision ->
                        val label = when {
                            revision.isBaseline -> "Original"
                            revision.isCurrent -> "Current"
                            else -> "Prior"
                        }
                        val details = if (!revision.present) {
                            "originally no history key · empty history"
                        } else {
                            runCatching { CalorieHistory.parse(requireNotNull(revision.raw)) }
                                .getOrNull()?.takeIf { revision.restorable }
                                ?.let { "${it.entries.size} entries · ${it.targets.size} targets" }
                                ?: "unreadable"
                        }
                        Text("$label · $details")
                        revision.raw?.let { contents ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(enabled = !busy, onClick = {
                                    pendingExport = contents
                                    fileBusy = true
                                    createDocument.launch("food-$label.json")
                                }) { Text("Export .json") }
                                TextButton(enabled = !busy, onClick = {
                                    rawRevisionId = if (rawRevisionId == revision.id) null else revision.id
                                }) { Text("Raw text") }
                            }
                            if (rawRevisionId == revision.id) {
                                RawTransferText("Raw $label JSON", contents, !busy) {
                                    clipboard.setText(AnnotatedString(contents))
                                    message = "$label JSON copied."
                                }
                            }
                        }
                        TextButton(enabled = !busy && recoveryAccessToken != null && revision.restorable && !previewRequired, onClick = {
                            selected = revision
                            restoreError = null
                            if (importedRevisions == null) recoveryToken = recoveryAccessToken
                        }) { Text("Restore $label") }
                    }
                } else if (exporting) {
                    val exportHistory = requireNotNull(storageState?.history)
                    val dailyText = remember(exportHistory.entries) { calorieDailyText(exportHistory.entries) }
                    val jsonText = remember(exportHistory, showCalorieGoal) {
                        org.json.JSONObject(exportHistory.copy(targets = emptyList()).toJson())
                            .put("showCalorieGoal", showCalorieGoal).toString()
                    }
                    Text("${exportHistory.entries.size} entries", style = MaterialTheme.typography.titleMedium)
                    Text("TXT saves daily totals only. JSON saves food rows, archive status, and the graph goal setting. Targets and the full recovery archive are not included; use Recovery for a full recovery file.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy, modifier = Modifier.weight(1f), onClick = {
                            pendingExport = jsonText
                            fileBusy = true
                            createDocument.launch("calories-${LocalDate.now()}.json")
                        }) { Text("Export .json") }
                        TextButton(enabled = !busy, onClick = {
                            rawExportFormat = if (rawExportFormat == "json") null else "json"
                        }) { Text("Raw text") }
                    }
                    if (rawExportFormat == "json") {
                        RawTransferText("Raw JSON", jsonText, !busy) {
                            clipboard.setText(AnnotatedString(jsonText))
                            message = "JSON copied."
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy, modifier = Modifier.weight(1f), onClick = {
                            pendingExport = dailyText
                            fileBusy = true
                            createTextDocument.launch("calories-${LocalDate.now()}.txt")
                        }) { Text("Export .txt") }
                        TextButton(enabled = !busy, onClick = {
                            rawExportFormat = if (rawExportFormat == "txt") null else "txt"
                        }) { Text("Raw text") }
                    }
                    if (rawExportFormat == "txt") {
                        RawTransferText("Raw TXT", dailyText, !busy) {
                            clipboard.setText(AnnotatedString(dailyText))
                            message = "Daily text copied."
                        }
                    }
                } else {
                    Text("Open a JSON export or a TXT calorie / protein log. Old export formats are still supported.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                        fileBusy = true
                        openImportDocument.launch(arrayOf("application/json", "text/plain", "text/json"))
                    }) { Text("Open .json or .txt") }
                    TextButton(enabled = !busy, onClick = { rawImport = !rawImport }) {
                        Text(if (rawImport) "Hide raw text" else "Raw text import")
                    }
                    if (rawImport) {
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it; preview = null; previewToken = null; message = null },
                            enabled = !busy,
                            label = { Text("Paste JSON or TXT") },
                            placeholder = { Text("2026 Counter\nJanuary 1st: 1340, 53") },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 200.dp),
                            minLines = 5,
                            maxLines = 8,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonospaceFamily)
                        )
                    } else if (input.isNotBlank()) {
                        Text("Import data loaded. Preview before applying.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedTextField(
                        value = year,
                        onValueChange = { year = it; preview = null; previewToken = null; message = null },
                        enabled = !busy,
                        label = { Text("Year if no header") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(enabled = !busy && input.isNotBlank(), onClick = {
                        val referenceYear = year.toIntOrNull()
                        if (referenceYear == null || referenceYear !in 1980..2100) {
                            message = "Enter a year between 1980 and 2100"
                        } else {
                             parsing = true
                            previewToken = token
                            preview = null
                            message = null
                            scope.launch {
                                val result = withContext(Dispatchers.Default) {
                                    runCatching { CalorieTextImporter.parse(input, referenceYear) }
                                }
                                result.onSuccess { preview = it }
                                    .onFailure { message = it.message ?: "Could not read this log" }
                                parsing = false
                            }
                        }
                    }) { Text(if (parsing) "Reading…" else "Preview import") }
                    preview?.let { data ->
                        HorizontalDivider()
                        Text("${data.entries.size} entries · ${data.targets.size} targets · $conflicts conflicts", style = MaterialTheme.typography.titleSmall)
                        Text("${data.ignoredLines} headers, averages and weight rows ignored",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (data.entries.isNotEmpty()) {
                            LazyColumn(
                                Modifier.fillMaxWidth().heightIn(max = 160.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(data.entries) { entry ->
                                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                        Text(entry.date.toString(), style = MaterialTheme.typography.labelMedium)
                                        Text("${formatCalorieNumber(entry.calories)} kcal · ${formatCalorieNumber(entry.protein)} g protein",
                                            fontFamily = MonospaceFamily, style = MaterialTheme.typography.bodySmall)
                                        existingById[entry.id]?.let { old ->
                                            Text("Existing: ${formatCalorieNumber(old.calories)} kcal · ${formatCalorieNumber(old.protein)} g",
                                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                        if (conflicts > 0) Text("Existing entries and targets will stay unchanged unless you choose Replace conflicts.",
                            style = MaterialTheme.typography.bodySmall)
                        data.errors.take(5).forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        if (data.errors.size > 5) Text("${data.errors.size - 5} more errors", color = MaterialTheme.colorScheme.error)
                        if (data.errors.isNotEmpty()) Text("Correct the marked rows, then preview again. Nothing has been imported.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            if (!recovery && !exporting && canImport) {
                Column {
                    Button(onClick = {
                        val data = preview!!
                         importPreview(data, false)
                    }) { Text(if (conflicts > 0) "Skip conflicts" else "Import ${preview!!.entries.size} entries") }
                    if (conflicts > 0) TextButton(onClick = {
                        val data = preview!!
                         importPreview(data, true)
                    }) { Text("Replace conflicts") }
                }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Close") } }
    )
    selected?.let { revision ->
        AlertDialog(onDismissRequest = { if (!importing) selected = null },
            title = { Text("Restore selected revision?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This replaces the active history. Current raw data is preserved. Historical fractions are not automatically rounded. An absent original becomes equivalent empty history.")
                    restoreError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(enabled = !importing && recoveryAccessToken != null && recoveryToken != null && !previewRequired, onClick = {
                importing = true
                onRestoreRevision(revision.id, recoveryToken!!, importedBundle) { result ->
                    importing = false
                    result.onSuccess { selected = null; message = "Revision restored." }
                        .onFailure {
                            restoreError = "${it.message ?: "Restore failed."} Close and preview again."
                            previewRequired = true
                            recoveryToken = null
                        }
                }
            }) { Text("Restore") } },
            dismissButton = { TextButton(enabled = !importing, onClick = { selected = null }) { Text("Cancel") } })
    }
}

@Composable
private fun RawTransferText(label: String, contents: String, enabled: Boolean, onCopy: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = contents,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = { Text(label) },
            minLines = 3,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonospaceFamily)
        )
        TextButton(enabled = enabled, onClick = onCopy) { Text("Copy raw text") }
    }
}

/** One parseable line per day so the daily text export re-imports through [CalorieTextImporter]. */
fun calorieDailyText(entries: List<CalorieEntry>): String =
    entries.groupBy { it.date }
        .toSortedMap()
        .entries
        .joinToString("\n") { (date, foods) ->
            "$date: ${formatCalorieNumber(foods.sumOf { it.calories })}, ${formatCalorieNumber(foods.sumOf { it.protein })}"
        }
