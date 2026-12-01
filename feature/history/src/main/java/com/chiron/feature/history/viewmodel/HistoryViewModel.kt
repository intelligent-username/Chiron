package com.chiron.feature.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.chiron.core.common.UserSettingsRepository
import com.chiron.core.database.ChironRepository
import com.chiron.core.model.Exercise
import com.chiron.core.model.ExerciseEntry
import com.chiron.core.model.SequenceType
import com.chiron.core.model.SetEntry
import com.chiron.core.model.WorkoutSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class HistoryViewModel(
    private val repository: ChironRepository,
    private val settingsRepository: UserSettingsRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(HistoryUiState())
    val uiState: StateFlow<HistoryUiState> = _uiState.asStateFlow()
    private var debounceJob: Job? = null
    private val debounceDelayMs = 750L

    private val _lastDeleted = MutableStateFlow<DeletedItem?>(null)
    val lastDeleted: StateFlow<DeletedItem?> = _lastDeleted.asStateFlow()

    private val _scrollTarget = MutableStateFlow<WorkoutScrollTarget?>(null)
    val scrollTarget: StateFlow<WorkoutScrollTarget?> = _scrollTarget.asStateFlow()

    /**
     * Deep-link from a PR row: resolve the set's workout/entry/setIndex and open the
     * workout editor scrolled to that exact set.
     */
    fun openWorkoutFromPr(setId: Long) {
        viewModelScope.launch {
            val ctx = repository.getWorkoutContextForSet(setId) ?: return@launch
            _scrollTarget.value = WorkoutScrollTarget(entryId = ctx.entryId, setIndex = ctx.setIndex)
            openEditor(ctx.workoutId)
        }
    }

    /**
     * Deep-link from a volume-graph tap: resolve the most recent set for [exerciseId]
     * performed on [date] and open the workout editor scrolled to that exact set.
     */
    fun openWorkoutFromDate(exerciseId: Long, date: LocalDate) {
        viewModelScope.launch {
            val zone = ZoneId.systemDefault()
            val startUtc = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val endUtc = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val ctx = repository.getWorkoutContextForExerciseOnDate(exerciseId, startUtc, endUtc)
                ?: return@launch
            _scrollTarget.value = WorkoutScrollTarget(entryId = ctx.entryId, setIndex = ctx.setIndex)
            openEditor(ctx.workoutId)
        }
    }

    /**
     * Deep-link from a volume-graph tap on a day: resolve the last workout performed
     * on [date] and open the workout editor for it.
     */
    fun openLastWorkoutOnDate(date: LocalDate, onFound: (() -> Unit)? = null) {
        viewModelScope.launch {
            val zone = ZoneId.systemDefault()
            val startUtc = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val endUtc = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val dateIso = date.toString()

            val allWorkouts = _uiState.value.workouts.ifEmpty {
                runCatching { repository.workoutsFlow.first() }.getOrDefault(emptyList())
            }
            val matchingWorkout = allWorkouts.filter {
                it.dateIso == dateIso || (it.dateUtc in startUtc until endUtc)
            }.maxByOrNull { it.endTimeUtc ?: it.dateUtc }
                ?: _uiState.value.archivedWorkouts.filter {
                    it.dateIso == dateIso || (it.dateUtc in startUtc until endUtc)
                }.maxByOrNull { it.endTimeUtc ?: it.dateUtc }

            if (matchingWorkout != null) {
                openEditor(matchingWorkout.id)
                onFound?.invoke()
            }
        }
    }

    fun clearLastDeleted() {
        _lastDeleted.value = null
    }

    fun undoLastDeleted() {
        val item = _lastDeleted.value ?: return
        viewModelScope.launch {
            runCatching {
                when (item) {
                    is DeletedItem.Set -> {
                        val existing = repository.getSetsForEntry(item.entryId).first()
                        val targetIndex = item.set.setIndex.coerceIn(1, existing.size + 1)
                        repository.makeSpaceForSetIndex(item.entryId, targetIndex)
                        repository.insertSetAndEvaluateHistoricalPr(
                            item.set.copy(id = 0L, setIndex = targetIndex)
                        )
                        val entry = repository.getExerciseEntryById(item.entryId)
                        if (entry != null) {
                            repository.rebuildPrsForExercise(entry.exerciseId)
                        }
                    }
                    is DeletedItem.ExerciseEntries -> {
                        val existing = repository.getEntriesForWorkout(item.workoutId).first()
                        val minSlot = item.entries.minOfOrNull { it.first.slotIndex } ?: 1
                        val targetSlot = minSlot.coerceIn(1, existing.size + 1)
                        val count = item.entries.size
                        repository.makeSpaceForSlotIndices(item.workoutId, targetSlot, count)

                        val oldToNewEntryId = mutableMapOf<Long, Long>()
                        val sortedEntries = item.entries.sortedBy { it.first.slotIndex }
                        for ((index, pair) in sortedEntries.withIndex()) {
                            val (entry, sets) = pair
                            val newSlot = targetSlot + index
                            val newEntryId = repository.insertExerciseEntry(
                                entry.copy(id = 0L, slotIndex = newSlot, groupId = null)
                            )
                            oldToNewEntryId[entry.id] = newEntryId
                            for (set in sets) {
                                repository.insertSet(set.copy(id = 0L, exerciseEntryId = newEntryId))
                            }
                        }
                        // Restore superset group mappings if any
                        for ((entry, _) in item.entries) {
                            val oldGroupId = entry.groupId ?: continue
                            val newEntryId = oldToNewEntryId[entry.id] ?: continue
                            val newGroupId = oldToNewEntryId[oldGroupId] ?: continue
                            val currentEntry = repository.getExerciseEntryById(newEntryId)
                            if (currentEntry != null) {
                                repository.updateExerciseEntry(currentEntry.copy(groupId = newGroupId))
                            }
                        }
                        // Rebuild PRs for restored exercises
                        for ((entry, sets) in item.entries) {
                            if (sets.isNotEmpty()) {
                                repository.rebuildPrsForExercise(entry.exerciseId)
                            }
                        }
                    }
                    is DeletedItem.WorkoutSessionWithEntries -> {
                        val newWorkoutId = repository.insertWorkout(item.workout.copy(id = 0L))
                        val oldToNewEntryId = mutableMapOf<Long, Long>()
                        for (entry in item.entries) {
                            val newEntryId = repository.insertExerciseEntry(
                                entry.copy(id = 0L, workoutId = newWorkoutId, groupId = null)
                            )
                            oldToNewEntryId[entry.id] = newEntryId
                            val sets = item.sets[entry.id] ?: emptyList()
                            for (set in sets) {
                                repository.insertSet(set.copy(id = 0L, exerciseEntryId = newEntryId))
                            }
                        }
                        // Restore superset group mappings if any
                        for (entry in item.entries) {
                            val oldGroupId = entry.groupId ?: continue
                            val newEntryId = oldToNewEntryId[entry.id] ?: continue
                            val newGroupId = oldToNewEntryId[oldGroupId] ?: continue
                            val currentEntry = repository.getExerciseEntryById(newEntryId)
                            if (currentEntry != null) {
                                repository.updateExerciseEntry(currentEntry.copy(groupId = newGroupId))
                            }
                        }
                        for (entry in item.entries) {
                            repository.rebuildPrsForExercise(entry.exerciseId)
                        }
                    }
                }
            }
            _lastDeleted.value = null
        }
    }

    init {
        viewModelScope.launch {
            if (!settingsRepository.hasBackfilled1rm()) {
                repository.backfill1rmEstimates()
                settingsRepository.setBackfilled1rm(true)
            }
        }
        viewModelScope.launch {
            repository.workoutsFlow.collect { w ->
                val locations = w.map { it.locationTag }.filter { it.isNotBlank() }.distinct().sorted()
                _uiState.update { it.copy(workouts = w, locationTags = locations) }
            }
        }
        viewModelScope.launch { repository.dayTagsFlow.collect { tags ->
            _uiState.update { it.copy(dayTags = tags.map { t -> t.ifBlank { "Untitled Workout" } }.distinct().sorted()) }
        }}
        viewModelScope.launch { repository.archivedWorkoutsFlow.collect { w -> _uiState.update { it.copy(archivedWorkouts = w) } } }
        viewModelScope.launch { settingsRepository.displayInKgFlow.collect { v -> _uiState.update { it.copy(displayInKg = v) } } }
        viewModelScope.launch {
            settingsRepository.showWorkoutVolumeFlow.distinctUntilChanged().collectLatest { show ->
                if (show) {
                    repository.getVolumeSummaryByWorkoutFlow().distinctUntilChanged().collect { volumes ->
                        // Publish visibility and loaded totals together; never flash placeholder zeros.
                        _uiState.update { it.copy(showWorkoutVolume = true, workoutVolumesLbs = volumes) }
                    }
                } else {
                    _uiState.update { it.copy(showWorkoutVolume = false) }
                }
            }
        }
        viewModelScope.launch { settingsRepository.distanceUnitFlow.collect { v -> _uiState.update { it.copy(distanceUnit = v) } } }
        viewModelScope.launch {
            settingsRepository.editingWorkoutIdFlow.collect { id ->
                _uiState.update { it.copy(isEditorOpen = id != null, editingWorkoutId = id) }
            }
        }
    }

    // ── Workout operations ────────────────────────────────────────────────────
    fun filterByDayTag(dayTag: String?) = _uiState.update { it.copy(selectedDayTag = dayTag) }
    fun filterByLocationTag(locationTag: String?) = _uiState.update { it.copy(selectedLocationTag = locationTag) }
    fun setShowArchivedWorkouts(show: Boolean) = _uiState.update { it.copy(showArchivedWorkouts = show, selectedDayTag = null, selectedLocationTag = null) }
    fun openEditor(workoutId: Long?) {
        forceSync()
        _uiState.update { it.copy(isEditorOpen = workoutId != null, editingWorkoutId = workoutId) }
        viewModelScope.launch {
            settingsRepository.setEditingWorkoutId(workoutId)
        }
    }
    fun closeEditor() {
        forceSync()
        _scrollTarget.value = null
        _uiState.update { it.copy(isEditorOpen = false, editingWorkoutId = null) }
        viewModelScope.launch {
            settingsRepository.setEditingWorkoutId(null)
        }
    }

    fun createNewWorkout(dayTag: String, locationTag: String, dateIso: String? = null) {
        viewModelScope.launch {
            val now = Instant.now()
            val todayIso = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
            val targetDateIso = dateIso ?: todayIso
            val targetDateUtc = if (targetDateIso == todayIso) {
                now.toEpochMilli()
            } else {
                try {
                    LocalDate.parse(targetDateIso).atTime(LocalTime.now()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                } catch (e: Exception) {
                    now.toEpochMilli()
                }
            }
            val id = repository.insertWorkout(
                WorkoutSession(
                    dayTag = dayTag,
                    dateIso = targetDateIso,
                    dateUtc = targetDateUtc,
                    locationTag = locationTag
                )
            )
            openEditor(id)
        }
    }

    data class WorkoutTimingReset(
        val startDate: String,
        val startTime: String,
        val endDate: String,
        val endTime: String
    )

    suspend fun getResetTimingForWorkout(workoutId: Long): WorkoutTimingReset? {
        val workout = repository.getWorkoutById(workoutId) ?: return null
        val firstSetTime = repository.getFirstSetTimestampForWorkout(workoutId)
        val lastSetTime = repository.getLastSetTimestampForWorkout(workoutId)

        val zone = ZoneId.systemDefault()
        val creationZdt = Instant.ofEpochMilli(workout.dateUtc).atZone(zone)
        val isMidnight = creationZdt.hour == 0 && creationZdt.minute == 0 && creationZdt.second == 0

        val effectiveStartEpoch = if (isMidnight && firstSetTime != null) {
            firstSetTime
        } else {
            workout.dateUtc
        }

        val effectiveEndEpoch = lastSetTime ?: workout.endTimeUtc ?: effectiveStartEpoch

        val startZdt = Instant.ofEpochMilli(effectiveStartEpoch).atZone(zone)
        val endZdt = Instant.ofEpochMilli(effectiveEndEpoch).atZone(zone)

        val dateFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")
        val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")

        return WorkoutTimingReset(
            startDate = startZdt.format(dateFormatter),
            startTime = startZdt.format(timeFormatter),
            endDate = endZdt.format(dateFormatter),
            endTime = endZdt.format(timeFormatter)
        )
    }

    private var pendingWorkout: WorkoutSession? = null

    fun updateWorkout(workout: WorkoutSession) {
        pendingWorkout = workout
        debounceJob?.cancel()
        debounceJob = viewModelScope.launch {
            delay(debounceDelayMs)
            saveWorkoutImmediate(workout)
        }
    }

    fun saveWorkoutImmediate(workout: WorkoutSession) {
        pendingWorkout = null
        debounceJob?.cancel()
        viewModelScope.launch {
            runCatching { repository.updateWorkout(workout) }
        }
    }

    fun forceSync() {
        val pending = pendingWorkout
        if (pending != null) {
            saveWorkoutImmediate(pending)
        } else {
            debounceJob?.cancel()
        }
    }
    fun archiveWorkout(workoutId: Long) { viewModelScope.launch { repository.archiveWorkout(workoutId) } }
    fun unarchiveWorkout(workoutId: Long) { viewModelScope.launch { repository.unarchiveWorkout(workoutId) } }
    fun permanentlyDeleteWorkout(workoutId: Long) {
        viewModelScope.launch {
            val baseWorkouts = _uiState.value.workouts + _uiState.value.archivedWorkouts
            val workoutToDelete = baseWorkouts.find { it.id == workoutId }
            if (workoutToDelete != null) {
                val entries = repository.getEntriesForWorkout(workoutId).first()
                val setsMap = mutableMapOf<Long, List<SetEntry>>()
                for (entry in entries) {
                    setsMap[entry.id] = repository.getSetsForEntry(entry.id).first()
                }
                repository.permanentlyDeleteWorkout(workoutId)
                _lastDeleted.value = DeletedItem.WorkoutSessionWithEntries(workoutToDelete, entries, setsMap)
            }
        }
    }
    fun duplicateWorkout(workoutId: Long, onDuplicated: (Long) -> Unit = {}) {
        viewModelScope.launch { val newId = repository.duplicateWorkout(workoutId); if (newId > 0) onDuplicated(newId) }
    }

    // ── Exercise Entry operations ─────────────────────────────────────────────
    fun getEntriesForWorkout(workoutId: Long): Flow<List<ExerciseEntry>> = repository.getEntriesForWorkout(workoutId)

    fun addExerciseEntry(workoutId: Long, exerciseId: Long) {
        viewModelScope.launch {
            repository.insertExerciseEntry(ExerciseEntry(workoutId = workoutId, exerciseId = exerciseId, slotIndex = repository.getNextSlotIndex(workoutId), sequenceType = SequenceType.NONE.name))
        }
    }

    suspend fun addExerciseEntrySuspend(workoutId: Long, exerciseId: Long): Long =
        repository.insertExerciseEntry(ExerciseEntry(workoutId = workoutId, exerciseId = exerciseId, slotIndex = repository.getNextSlotIndex(workoutId), sequenceType = SequenceType.NONE.name))

    fun updateExerciseEntry(entry: ExerciseEntry) { viewModelScope.launch { runCatching { repository.updateExerciseEntry(entry) } } }

    suspend fun addSupersetExercise(workoutId: Long, parentEntryId: Long, exerciseId: Long) {
        val current = repository.getEntriesForWorkout(workoutId).first()
        val parent = current.find { it.id == parentEntryId } ?: return
        val groupId = parent.groupId ?: parent.id
        val members = current.filter { it.id == parent.id || it.groupId == groupId }
            .sortedWith(compareBy<ExerciseEntry> { it.id != parent.id }.thenBy { it.slotIndex })
        if (members.size >= 5 || members.any { it.exerciseId == exerciseId }) return
        val count = members.size + 1
        val newEntry = ExerciseEntry(
            workoutId = workoutId,
            exerciseId = exerciseId,
            slotIndex = repository.getNextSlotIndex(workoutId),
            groupId = groupId,
            sequenceType = "SUPERSET_END",
            numExercisesInSuperset = count
        )
        repository.insertExerciseEntry(newEntry)
        members.forEachIndexed { index, member ->
            repository.updateExerciseEntry(
                member.copy(
                    groupId = groupId,
                    sequenceType = if (index == 0) "SUPERSET_START" else "SUPERSET_MIDDLE",
                    numExercisesInSuperset = count
                )
            )
        }
    }

    suspend fun reduceSuperset(parentEntryId: Long, workoutId: Long) {
        val current = repository.getEntriesForWorkout(workoutId).first()
        val parent = current.find { it.id == parentEntryId } ?: return
        val groupId = parent.groupId ?: parent.id
        val members = current.filter { it.id == parent.id || it.groupId == groupId }
            .sortedWith(compareBy<ExerciseEntry> { it.id != parent.id }.thenBy { it.slotIndex })
        if (members.size < 2) return
        val remaining = members.dropLast(1)
        // Unlink rather than delete the removed exercise and its logged sets.
        repository.updateExerciseEntry(
            members.last().copy(groupId = null, sequenceType = "NONE", numExercisesInSuperset = 1)
        )
        remaining.forEachIndexed { index, member ->
            repository.updateExerciseEntry(
                member.copy(
                    groupId = if (remaining.size == 1) null else groupId,
                    sequenceType = when {
                        remaining.size == 1 -> "NONE"
                        index == 0 -> "SUPERSET_START"
                        index == remaining.lastIndex -> "SUPERSET_END"
                        else -> "SUPERSET_MIDDLE"
                    },
                    numExercisesInSuperset = remaining.size
                )
            )
        }
    }
    suspend fun replaceWorkoutExercise(entryId: Long, expectedExerciseId: Long, replacementId: Long) =
        repository.replaceWorkoutExercise(entryId, expectedExerciseId, replacementId)
    fun deleteExerciseEntry(workoutId: Long, entryId: Long) {
        viewModelScope.launch {
            val entries = repository.getEntriesForWorkout(workoutId).first()
            val entryToDelete = entries.find { it.id == entryId }
            if (entryToDelete != null) {
                val sets = repository.getSetsForEntry(entryId).first()
                repository.deleteExerciseEntry(workoutId, entryId)
                _lastDeleted.value = DeletedItem.ExerciseEntries(workoutId, listOf(entryToDelete to sets))
            }
        }
    }
    fun deleteExerciseEntries(workoutId: Long, entryIds: List<Long>) {
        viewModelScope.launch {
            val entries = repository.getEntriesForWorkout(workoutId).first()
            val toDelete = entries.filter { it.id in entryIds }
            val pairs = mutableListOf<Pair<ExerciseEntry, List<SetEntry>>>()
            for (entry in toDelete) {
                val sets = repository.getSetsForEntry(entry.id).first()
                pairs.add(entry to sets)
                repository.deleteExerciseEntry(workoutId, entry.id)
            }
            if (pairs.isNotEmpty()) {
                _lastDeleted.value = DeletedItem.ExerciseEntries(workoutId, pairs)
            }
        }
    }
    suspend fun getExerciseName(exerciseId: Long): String? = repository.getExerciseById(exerciseId)?.name
    suspend fun getExerciseById(exerciseId: Long): Exercise? = repository.getExerciseById(exerciseId)
    suspend fun getAllExercises(): List<Exercise> = repository.getAllExercises()
    suspend fun getLastSessionPreview(exerciseId: Long, currentWorkoutId: Long): ChironRepository.LastSessionPreview? = repository.getLastSessionPreview(exerciseId, currentWorkoutId)
    suspend fun getLastSessionSupersetPreview(exerciseId: Long, currentWorkoutId: Long): ChironRepository.LastSessionSupersetPreview? = repository.getLastSessionSupersetPreview(exerciseId, currentWorkoutId)
    suspend fun getLastSessionCombinedPreview(exerciseId: Long, currentWorkoutId: Long): Pair<ChironRepository.LastSessionPreview?, ChironRepository.LastSessionSupersetPreview?> = repository.getLastSessionCombinedPreview(exerciseId, currentWorkoutId)

    // ── Set operations ────────────────────────────────────────────────────────
    fun getSetsForEntry(entryId: Long): Flow<List<SetEntry>> = repository.getSetsForEntry(entryId)

    fun addSet(entryId: Long, weightLbs: Double? = null, reps: Int? = null) {
        viewModelScope.launch {
            repository.insertSetAndEvaluateHistoricalPr(SetEntry(exerciseEntryId = entryId, setIndex = repository.getNextSetIndex(entryId), weightLbs = weightLbs, reps = reps, timestampUtc = System.currentTimeMillis()))
        }
    }

    fun updateSet(set: SetEntry) {
        viewModelScope.launch { runCatching { repository.updateSet(set) } }
    }

    fun deleteSet(entryId: Long, setId: Long) {
        viewModelScope.launch {
            val sets = repository.getSetsForEntry(entryId).first()
            val setToDelete = sets.find { it.id == setId }
            if (setToDelete != null) {
                repository.deleteSet(entryId, setId)
                _lastDeleted.value = DeletedItem.Set(entryId, setToDelete)
            }
        }
    }
    suspend fun getAutofillSuggestion(exerciseId: Long): SetEntry? = repository.getLastSetForExercise(exerciseId)
    fun updateSetAndCheckPr(set: SetEntry) { viewModelScope.launch { runCatching { repository.updateSetAndEvaluateHistoricalPr(set) } } }
    suspend fun getAllPrsForExercise(exerciseId: Long) = repository.getAllPrsForExercise(exerciseId)
    fun getPrsForExerciseFlow(exerciseId: Long) = repository.getPrsForExerciseFlow(exerciseId)
    fun getSettingsRepository(): UserSettingsRepository = settingsRepository

    class Factory(private val repository: ChironRepository, private val settingsRepository: UserSettingsRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = HistoryViewModel(repository, settingsRepository) as T
    }
}
