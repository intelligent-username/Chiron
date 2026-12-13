package com.chiron.feature.history

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.chiron.core.common.DistanceUnit
import com.chiron.core.database.ChironRepository
import com.chiron.core.model.Exercise
import com.chiron.core.model.ExerciseEntry
import com.chiron.core.ui.components.ExerciseAsyncIcon
import com.chiron.core.ui.components.SetPill

/**
 * A single exercise column inside a [SupersetCard].
 *
 * Shows the exercise icon, name, and its set pills in a compact vertical layout.
 * Supports the press-and-hold last-session preview via [LastSessionPreviewButton].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SupersetExerciseColumn(
    entry: ExerciseEntry,
    viewModel: HistoryViewModel,
    displayInKg: Boolean,
    distanceUnit: DistanceUnit,
    workoutId: Long,
    modifier: Modifier = Modifier,
    onSetClick: (Int) -> Unit,
    onAddSet: () -> Unit,
    onOpenPrForExercise: (Long) -> Unit,
    onOpenExerciseDetail: (Long) -> Unit,
    onOpenSetInWorkout: (Long) -> Unit = {},
    isEditable: Boolean,
    highlighted: Boolean = false,
    highlightedSetIndex: Int? = null
) {
    val setsFlow = remember(viewModel, entry.id) { viewModel.getSetsForEntry(entry.id) }
    val sets by setsFlow.collectAsState(initial = emptyList())
    var exercise by remember(viewModel, entry.exerciseId) { mutableStateOf<Exercise?>(null) }
    var showReplaceExercise by remember(entry.id) { mutableStateOf(false) }
    var isPreviewingLastSession by remember(entry.exerciseId, workoutId) { mutableStateOf(false) }
    var lastSessionPreview by remember(viewModel, entry.exerciseId, workoutId) {
        mutableStateOf<ChironRepository.LastSessionPreview?>(null)
    }
    val hasHistory = lastSessionPreview != null

    LaunchedEffect(viewModel, entry.exerciseId) {
        exercise = viewModel.getExerciseById(entry.exerciseId)
    }
    LaunchedEffect(viewModel, entry.exerciseId, workoutId) {
        lastSessionPreview = viewModel.getLastSessionPreview(entry.exerciseId, workoutId)
    }

    if (showReplaceExercise && isEditable) {
        ReplaceWorkoutExerciseDialog(entry, exercise, viewModel, onDismiss = { showReplaceExercise = false })
    }

    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .background(
                if (isPreviewingLastSession)
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                else
                    Color.Transparent
            )
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Exercise name — fixed height so sets don't shift
        Text(
            text = exercise?.name ?: "Loading…",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .combinedClickable(
                    onClick = { onOpenPrForExercise(entry.exerciseId) },
                    onLongClickLabel = "Replace exercise",
                    onLongClick = if (isEditable) ({ showReplaceExercise = true }) else null
                )
        )

        ExerciseAsyncIcon(
            iconName = exercise?.iconName,
            contentDescription = exercise?.name,
            modifier = Modifier
                .size(40.dp)
                .combinedClickable(
                    onClick = { onOpenExerciseDetail(entry.exerciseId) },
                    onLongClickLabel = "Replace exercise",
                    onLongClick = if (isEditable) ({ showReplaceExercise = true }) else null
                ),
            tint = Color.Unspecified
        )

        // Sets (or previous session's sets)
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (isPreviewingLastSession && lastSessionPreview != null) {
                lastSessionPreview!!.sets.forEach { set ->
                    SetPill(
                        set = set,
                        displayInKg = displayInKg,
                        distanceUnit = distanceUnit,
                        isPr = set.isPr == 1,
                        compact = true,
                        onClick = { onOpenSetInWorkout(set.id) },
                        modifier = Modifier.fillMaxWidth().height(24.dp)
                    )
                }
            } else {
                sets.forEachIndexed { index, set ->
                    val isHighlighted = highlighted && (index + 1) == highlightedSetIndex
                    val isBlank = set.weightLbs == null && set.reps == null &&
                        set.durationSeconds == null && set.distanceMeters == null
                    val setModifier = if (isBlank) {
                        Modifier.size(width = 48.dp, height = 24.dp)
                    } else {
                        Modifier.fillMaxWidth().height(24.dp)
                    }
                    if (exercise != null) {
                        SetPill(
                            set = set,
                            exercise = exercise!!,
                            displayInKg = displayInKg,
                            distanceUnit = distanceUnit,
                            isPr = set.isPr == 1,
                            compact = true,
                            highlighted = isHighlighted,
                            onClick = { onSetClick(index + 1) },
                            modifier = setModifier
                        )
                    } else {
                        SetPill(
                            set = set,
                            displayInKg = displayInKg,
                            distanceUnit = distanceUnit,
                            isPr = set.isPr == 1,
                            compact = true,
                            highlighted = isHighlighted,
                            onClick = { if (isEditable) onSetClick(index + 1) },
                            modifier = setModifier
                        )
                    }
                }

                if (isEditable) {
                    OutlinedButton(
                        onClick = onAddSet,
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier
                            .height(24.dp)
                            .width(48.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.primary
                        )
                    ) {
                        Icon(Icons.Default.Add, "Add", modifier = Modifier.size(12.dp))
                    }
                }
            }

            if (hasHistory) {
                LastSessionPreviewButton(
                    size = 22,
                    dotSize = 8,
                    onPreviewActive = { isPreviewingLastSession = it }
                )
                if (isPreviewingLastSession && lastSessionPreview != null) {
                    Text(
                        text = lastSessionPreview!!.dateLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}
