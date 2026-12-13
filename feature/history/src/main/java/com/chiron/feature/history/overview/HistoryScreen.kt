package com.chiron.feature.history

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.chiron.core.model.WorkoutSession
import com.chiron.core.ui.theme.SolidSlate
import com.chiron.core.ui.theme.ThinOutline
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

private const val WorkoutHeaderAnimationMillis = 180

internal class WorkoutHeaderTransition(
    val workoutId: Long,
    val origins: Map<String, Offset>
) {
    // Each opening starts at its origin immediately, including rapid reopen/cancel cases.
    val progress = Animatable(0f)
    val layoutReady = CompletableDeferred<Unit>()
}

internal class WorkoutHeaderMotion {
    private val positions = mutableMapOf<Pair<Long, String>, Offset>()
    private val creationPositions = mutableMapOf<String, Offset>()
    private var creationOrigins by mutableStateOf<Map<String, Offset>?>(null)
    var transition by mutableStateOf<WorkoutHeaderTransition?>(null)
        private set
    var hiddenPreviewId by mutableStateOf<Long?>(null)
        private set

    fun capture(id: Long, part: String, position: Offset) {
        positions[id to part] = position
    }

    fun release(id: Long, part: String) {
        positions.remove(id to part)
    }

    fun begin(id: Long) {
        creationOrigins = null
        val origins = buildMap {
            listOf("title", "date", "location", "volume").forEach { part ->
                positions[id to part]?.let { put(part, it) }
            }
        }
        hiddenPreviewId = id
        transition = origins.takeIf { it.isNotEmpty() }?.let { WorkoutHeaderTransition(id, it) }
    }

    fun captureCreation(part: String, position: Offset) {
        creationPositions[part] = position
    }

    fun prepareCreation() {
        creationOrigins = creationPositions.toMap().takeIf { it.isNotEmpty() }
        creationPositions.clear()
    }

    fun beginCreated(id: Long) {
        val origins = creationOrigins ?: return
        creationOrigins = null
        transition = WorkoutHeaderTransition(id, origins)
    }

    fun clearCreation() {
        creationOrigins = null
        creationPositions.clear()
    }

    fun isOpening(id: Long): Boolean = transition?.workoutId == id || creationOrigins != null

    fun finish(expected: WorkoutHeaderTransition) {
        // A cancelled coroutine must not clear the next opening's animation.
        if (transition === expected) transition = null
    }

    fun cancel() {
        transition = null
        hiddenPreviewId = null
        clearCreation()
    }
}

internal val LocalWorkoutHeaderMotion = staticCompositionLocalOf<WorkoutHeaderMotion?> { null }

@Composable
internal fun Modifier.workoutPreviewAnchor(id: Long, part: String): Modifier {
    val motion = LocalWorkoutHeaderMotion.current ?: return this
    DisposableEffect(motion, id, part) {
        onDispose { motion.release(id, part) }
    }
    return onGloballyPositioned { motion.capture(id, part, it.positionOnScreen()) }
        .graphicsLayer {
            // Keep the outgoing card, but draw each moving header part only once.
            alpha = if (motion.hiddenPreviewId == id) 0f else 1f
        }
}

@Composable
internal fun Modifier.workoutCreationAnchor(part: String): Modifier {
    val motion = LocalWorkoutHeaderMotion.current ?: return this
    return onGloballyPositioned { motion.captureCreation(part, it.positionOnScreen()) }
}

@Composable
internal fun Modifier.workoutDetailAnchor(id: Long, part: String): Modifier {
    val motion = LocalWorkoutHeaderMotion.current ?: return this
    val transition = motion.transition?.takeIf { it.workoutId == id } ?: return this
    val start = transition.origins[part] ?: return this
    var destination by remember(transition, part) { mutableStateOf<Offset?>(null) }
    return onGloballyPositioned {
        // Screen coordinates include graphicsLayer translation. Capture the untransformed
        // destination once; feeding later positions back here creates a frame-by-frame loop.
        if (destination == null) {
            val position = it.positionOnScreen()
            if (position.x.isFinite() && position.y.isFinite()) {
                destination = position
                transition.layoutReady.complete(Unit)
            }
        }
    }
        .graphicsLayer {
            val end = destination
            if (end != null) {
                val remaining = 1f - transition.progress.value
                translationX = (start.x - end.x) * remaining
                translationY = (start.y - end.y) * remaining
            }
        }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel,
    onOpenWorkout: (Long?) -> Unit,
    onOpenPrForExercise: (Long) -> Unit = {},
    onOpenExerciseDetail: (Long) -> Unit = {},
    onOpenSetInWorkout: (Long) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    var showCreateDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var workoutToDelete by remember { mutableStateOf<WorkoutSession?>(null) }
    var expandedWorkoutId by remember { mutableStateOf<Long?>(null) }
    var deleteMode by remember { mutableStateOf("archive") }

    val listState = rememberLazyListState()
    val editingId = if (state.isEditorOpen) state.editingWorkoutId else null
    val target = editingId ?: Long.MIN_VALUE
    val headerMotion = remember { WorkoutHeaderMotion() }
    val targetAvailable = target != Long.MIN_VALUE &&
        (state.workouts.any { it.id == target } || state.archivedWorkouts.any { it.id == target })
    LaunchedEffect(target, targetAvailable) {
        if (target == Long.MIN_VALUE) headerMotion.cancel()
        else if (targetAvailable) headerMotion.beginCreated(target)
    }
    val transition = headerMotion.transition
    LaunchedEffect(target, targetAvailable, transition) {
        if (transition == null) return@LaunchedEffect
        try {
            if (!targetAvailable || target != transition.workoutId) return@LaunchedEffect
            // A missing/offscreen header must never leave the editor waiting indefinitely.
            val ready = withTimeoutOrNull(WorkoutHeaderAnimationMillis.toLong()) {
                transition.layoutReady.await()
            }
            if (ready != null) {
                withFrameNanos { }
                transition.progress.animateTo(1f, tween(WorkoutHeaderAnimationMillis))
            }
        } finally {
            headerMotion.finish(transition)
        }
    }

    CompositionLocalProvider(LocalWorkoutHeaderMotion provides headerMotion) {
    Crossfade(
        targetState = target,
        animationSpec = tween(WorkoutHeaderAnimationMillis),
        modifier = modifier.fillMaxSize(),
        label = "history-workout"
    ) { shownId ->
        if (shownId != Long.MIN_VALUE) {
            val workout = state.workouts.find { it.id == shownId }
                ?: state.archivedWorkouts.find { it.id == shownId }
            if (workout != null) {
                key(shownId) {
                    WorkoutEditor(
                        workout = workout,
                        viewModel = viewModel,
                        onClose = { viewModel.closeEditor() },
                        onOpenPrForExercise = onOpenPrForExercise,
                        onOpenExerciseDetail = onOpenExerciseDetail,
                        onOpenSetInWorkout = onOpenSetInWorkout,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            return@Crossfade
        }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            // Day tag filters (whole row for more space)
            if (state.dayTags.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item {
                        LocationChip(
                            label = "All",
                            selected = state.selectedDayTag == null,
                            onClick = { viewModel.filterByDayTag(null) },
                            isLarge = true
                        )
                    }
                    items(state.dayTags) { tag ->
                        LocationChip(
                            label = tag,
                            selected = state.selectedDayTag == tag,
                            onClick = { viewModel.filterByDayTag(tag) },
                            isLarge = true
                        )
                    }
                }
            }

            // Location + Active/Archived segmented controller row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left half: Locations
                Box(modifier = Modifier.weight(1f)) {
                    if (state.locationTags.isNotEmpty()) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item {
                                LocationChip(
                                    label = "All",
                                    selected = state.selectedLocationTag == null,
                                    onClick = { viewModel.filterByLocationTag(null) }
                                )
                            }
                            items(state.locationTags) { loc ->
                                LocationChip(
                                    label = loc,
                                    selected = state.selectedLocationTag == loc,
                                    onClick = { viewModel.filterByLocationTag(loc) }
                                )
                            }
                        }
                    }
                }

                // Right half: Active/Archived segmented controller
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(SolidSlate)
                        .border(1.dp, ThinOutline, RoundedCornerShape(8.dp))
                ) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButtonItem(
                            label = "Active",
                            selected = !state.showArchivedWorkouts,
                            onClick = { viewModel.setShowArchivedWorkouts(false) },
                            modifier = Modifier.weight(1f)
                        )
                        SegmentedButtonItem(
                            label = "Archived",
                            selected = state.showArchivedWorkouts,
                            onClick = { viewModel.setShowArchivedWorkouts(true) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            val baseWorkouts = if (state.showArchivedWorkouts) state.archivedWorkouts else state.workouts
            val filteredWorkouts = remember(baseWorkouts, state.selectedDayTag, state.selectedLocationTag) {
                baseWorkouts.filter { workout ->
                    val dayMatch = state.selectedDayTag == null ||
                        (state.selectedDayTag == "Untitled Workout" && (workout.dayTag == "Untitled Workout" || workout.dayTag.isBlank())) ||
                        workout.dayTag == state.selectedDayTag
                    val locMatch = state.selectedLocationTag == null || workout.locationTag == state.selectedLocationTag
                    dayMatch && locMatch
                }
            }

            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 80.dp)
            ) {
                items(filteredWorkouts, key = { it.id }) { workout ->
                    Box {
                        WorkoutCard(
                            workout = workout,
                            onClick = { headerMotion.begin(workout.id); viewModel.openEditor(workout.id) },
                            onLongClick = { expandedWorkoutId = workout.id },
                            volumeLbs = if (state.showWorkoutVolume) state.workoutVolumesLbs[workout.id] ?: 0.0 else null,
                            displayInKg = state.displayInKg
                        )
                        DropdownMenu(expanded = expandedWorkoutId == workout.id, onDismissRequest = { expandedWorkoutId = null }) {
                            if (state.showArchivedWorkouts) {
                                DropdownMenuItem(text = { Text("Unarchive") }, onClick = { expandedWorkoutId = null; viewModel.unarchiveWorkout(workout.id) })
                                DropdownMenuItem(
                                    text = { Text("Delete Permanently", color = MaterialTheme.colorScheme.error) },
                                    onClick = { expandedWorkoutId = null; deleteMode = "permanent"; workoutToDelete = workout; showDeleteDialog = true },
                                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) }
                                )
                            } else {
                                DropdownMenuItem(
                                    text = { Text("Archive", color = MaterialTheme.colorScheme.error) },
                                    onClick = { expandedWorkoutId = null; deleteMode = "archive"; workoutToDelete = workout; showDeleteDialog = true },
                                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) }
                                )
                            }
                        }
                    }
                }
            }
        }

        if (!state.showArchivedWorkouts) {
            FloatingActionButton(onClick = { showCreateDialog = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
                Icon(Icons.Default.Add, contentDescription = "New workout")
            }
        }

        if (showCreateDialog && !state.showArchivedWorkouts) {
            val existingLocations = remember(state.workouts) { state.workouts.map { it.locationTag }.distinct() }
            WorkoutCreationDialog(
                onDismiss = { headerMotion.clearCreation(); showCreateDialog = false },
                onCreate = { dayTag, locationTag, dateIso -> 
                    headerMotion.prepareCreation()
                    showCreateDialog = false
                    viewModel.createNewWorkout(dayTag, locationTag, dateIso) 
                },
                settingsRepository = viewModel.getSettingsRepository(),
                existingLocations = existingLocations,
                existingDayTags = state.dayTags
            )
        }

        UndoSnackbar(
            viewModel = viewModel,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    val workout = workoutToDelete
    if (showDeleteDialog && workout != null) {
        WorkoutDeleteDialog(
            workout = workout,
            mode = deleteMode,
            onConfirm = {
                if (deleteMode == "permanent") viewModel.permanentlyDeleteWorkout(workout.id)
                else viewModel.archiveWorkout(workout.id)
                showDeleteDialog = false
                workoutToDelete = null
            },
            onDismiss = { showDeleteDialog = false; workoutToDelete = null }
        )
    }
    }
    }
}
