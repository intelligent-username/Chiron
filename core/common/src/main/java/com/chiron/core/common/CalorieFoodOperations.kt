package com.chiron.core.common

import java.util.UUID
import java.math.BigDecimal

enum class FoodEditMode { CreateNew, OverwriteExisting, ArchiveAndCreate }

data class CalorieFoodEdit(
    val entryId: String, val mode: FoodEditMode, val expectedFoodId: String?,
    val nutritionConfirmed: Boolean = false
)

enum class FoodManagementAction { Change, Unarchive }

data class CalorieFoodManagement(
    val sourceFoodId: String, val targetFoodId: String? = null, val newName: String? = null,
    val action: FoodManagementAction = FoodManagementAction.Change,
    val description: String? = null, val caloriesPerServing: Double? = null,
    val proteinPerServing: Double? = null, val nutritionConfirmed: Boolean = false
)

data class CalorieEditorSave(
    val entries: List<CalorieEntry>,
    val originalIds: Set<String>? = null,
    val foodEdits: List<CalorieFoodEdit> = emptyList(),
    val expectedEntries: List<CalorieEntry>? = null,
    val expectedStorageToken: String? = null,
    val management: CalorieFoodManagement? = null
)

private fun stableId(vararg parts: String): String {
    val value = parts.joinToString("") { "${it.toByteArray(Charsets.UTF_8).size}:$it" }
    return UUID.nameUUIDFromBytes(value.toByteArray(Charsets.UTF_8)).toString()
}

private fun variantId(entry: CalorieEntry): String = stableId(
    "chiron-food", foodNameKey(entry.name), entry.description,
    entry.caloriesPerServing.toString(), entry.proteinPerServing.toString()
)

private fun sameVariant(a: CalorieEntry, b: CalorieEntry): Boolean =
    foodNameKey(a.name) == foodNameKey(b.name) && sameFoodDetails(a, b)

private fun validateHistory(history: CalorieHistory) {
    require(history.entries.map { it.id }.distinct().size == history.entries.size) { "Duplicate calorie entry IDs" }
    require(history.targets.map { it.date }.distinct().size == history.targets.size) { "Duplicate target dates" }
    require(history.recoverySnapshots.map { it.id }.distinct().size == history.recoverySnapshots.size) {
        "Duplicate recovery snapshot IDs"
    }
    history.entries.filter { it.foodId != null }.groupBy { it.foodId }.forEach { (_, rows) ->
        require(rows.all { sameVariant(rows.first(), it) }) { "Food ID has conflicting details" }
    }
}

fun normalizeCalorieHistory(history: CalorieHistory, originalJson: String): CalorieHistory {
    validateHistory(history)
    val linked = history.entries.filter { it.foodId != null && foodNameKey(it.name).isNotEmpty() }
    val entries = history.entries.map { entry ->
        val key = foodNameKey(entry.name)
        val id = when {
            key.isEmpty() -> null
            entry.foodId != null -> entry.foodId
            else -> resolveLegacyFoodId(entry, linked, history.archivedFoodIds)
        }
        entry.copy(foodId = id)
    }
    val normalized = history.copy(entries = entries)
    validateHistory(normalized)
    if (entries == history.entries) return normalized
    val snapshot = CalorieRecoverySnapshot(stableId("chiron-recovery", originalJson), "normalization", originalJson)
    val existing = history.recoverySnapshots.find { it.id == snapshot.id }
    require(existing == null || existing == snapshot) { "Conflicting recovery snapshot ID" }
    return normalized.copy(recoverySnapshots = history.recoverySnapshots + listOfNotNull(snapshot.takeIf { existing == null }))
}

private fun resolveLegacyFoodId(entry: CalorieEntry, linked: List<CalorieEntry>, archived: Set<String>): String {
    val matches = linked.filter { sameVariant(it, entry) }.mapNotNull { it.foodId }.distinct()
    require(matches.none { it in archived }) { "Legacy food identity conflicts with an archived version" }
    val id = matches.minOrNull() ?: variantId(entry)
    require(id !in archived) { "Legacy food identity conflicts with an archived version" }
    return id
}

private fun copyDetails(entry: CalorieEntry, details: CalorieEntry, foodId: String?): CalorieEntry =
    entry.copy(name = details.name, description = details.description,
        caloriesPerServing = details.caloriesPerServing, proteinPerServing = details.proteinPerServing, foodId = foodId)

private fun requireAvailableName(
    entry: CalorieEntry, rows: List<CalorieEntry>, allowedId: String? = null, archived: Set<String> = emptySet()
) {
    val key = foodNameKey(entry.name)
    require(key.isEmpty() || rows.none {
        it.foodId !in archived && foodNameKey(it.name) == key && (allowedId == null || it.foodId != allowedId)
    }) {
        "Food name already exists; review or rename the food"
    }
}

private fun updateLinkedFood(
    rows: List<CalorieEntry>, id: String, replacement: CalorieEntry,
    archived: Set<String>, nutritionConfirmed: Boolean
): List<CalorieEntry> {
    val original = rows.firstOrNull { it.foodId == id }
        ?: throw IllegalArgumentException("Food no longer exists; reopen the food list.")
    require(foodNameKey(replacement.name).isNotEmpty()) { "Enter a food name." }
    require(sameFoodNutrition(original, replacement) || nutritionConfirmed) {
        "Confirm retroactive nutrition changes"
    }
    requireAvailableName(replacement, rows, id, archived)
    return rows.map { if (it.foodId == id) copyDetails(it, replacement, id) else it }
}

private fun resolveNew(entry: CalorieEntry, rows: List<CalorieEntry>, archived: Set<String>): CalorieEntry {
    val key = foodNameKey(entry.name)
    if (key.isEmpty()) return entry.copy(foodId = null)
    val matches = rows.filter { it.foodId !in archived && foodNameKey(it.name) == key }
    require(matches.all { sameVariant(it, entry) }) { "Food name has conflicting details; review or rename" }
    val id = matches.mapNotNull { it.foodId }.distinct().singleOrNull()
    require(matches.isEmpty() || id != null) { "Food name has multiple variants; review or rename" }
    return entry.copy(foodId = id ?: UUID.randomUUID().toString())
}

private fun validateRequest(history: CalorieHistory, request: CalorieEditorSave) {
    validateHistory(history)
    validateSnapshot(history, request)
    require(request.entries.map { it.id }.distinct().size == request.entries.size) { "Duplicate calorie entry IDs" }
    require(request.foodEdits.map { it.entryId }.distinct().size == request.foodEdits.size) { "Duplicate food edits" }
    val current = history.entries.associateBy { it.id }
    request.entries.forEach { entry ->
        if (current[entry.id]?.servings != entry.servings) requireDecimalServings(entry.servings)
    }
    require(request.originalIds.orEmpty().all { it in current }) { "A food log was deleted; reopen the editor" }
    require(request.foodEdits.all { edit -> request.entries.any { it.id == edit.entryId } }) {
        "Food edit source no longer exists"
    }
    request.foodEdits.forEach { edit ->
        val source = current[edit.entryId]
        if (source != null) require(source.foodId == edit.expectedFoodId) { "Food linkage changed; reopen the editor" }
        if (edit.mode != FoodEditMode.CreateNew || source == null) {
            val id = edit.expectedFoodId
            require(id != null && id !in history.archivedFoodIds && history.entries.any { it.foodId == id }) {
                "Food source changed; reopen the editor"
            }
            if (source == null) require(request.entries.first { it.id == edit.entryId }.foodId == id) {
                "Selected food linkage changed; reopen the editor"
            }
        }
        if (edit.expectedFoodId != null) {
            require(request.expectedEntries != null || request.expectedStorageToken != null) {
                "Food source snapshot required"
            }
        }
    }
    request.entries.forEach { entry ->
        if (entry.id in current) require(request.originalIds?.contains(entry.id) == true) {
            "Food log already exists; reopen the editor"
        }
    }
}

private fun validateSnapshot(history: CalorieHistory, request: CalorieEditorSave) {
    val expected = request.expectedEntries ?: return
    val current = history.entries.associateBy { it.id }
    val prior = expected.associateBy { it.id }
    require(request.originalIds.orEmpty().all { prior[it] != null && current[it] == prior[it] }) {
        "Food logs changed; reopen the editor and review."
    }
    request.foodEdits.filter { it.expectedFoodId != null }.forEach { edit ->
        val id = edit.expectedFoodId
        require(expected.any { it.foodId == id } && expected.filter { it.foodId == id }.associateBy { it.id } ==
            history.entries.filter { it.foodId == id }.associateBy { it.id }) {
            "Linked food logs changed; reopen the editor and review."
        }
    }
}

private fun applyOverwrites(history: CalorieHistory, request: CalorieEditorSave): List<CalorieEntry> {
    val proposals = request.foodEdits.filter { it.mode == FoodEditMode.OverwriteExisting }
        .groupBy { edit ->
            edit.expectedFoodId ?: throw IllegalArgumentException("Unnamed food cannot be overwritten")
        }
    var rows = history.entries
    proposals.forEach { (id, edits) ->
        val details = edits.map { edit ->
            request.entries.firstOrNull { it.id == edit.entryId }
                ?: throw IllegalArgumentException("Food edit source no longer exists")
        }
        require(details.all { sameVariant(details.first(), it) && it.name == details.first().name }) {
            "Conflicting overwrite proposals for the same food"
        }
        val replacement = details.first()
        rows = updateLinkedFood(rows, id, replacement, history.archivedFoodIds,
            edits.all { it.nutritionConfirmed })
    }
    return rows
}

private fun applyManagement(history: CalorieHistory, action: CalorieFoodManagement): CalorieHistory {
    val id = action.sourceFoodId
    val source = history.entries.firstOrNull { it.foodId == id }
        ?: throw IllegalArgumentException("Food no longer exists; reopen the food list.")
    val unarchive = action.action == FoodManagementAction.Unarchive
    require((id in history.archivedFoodIds) == unarchive) { "Food archive status changed; reopen the food list." }
    if (action.targetFoodId != null) {
        require(!unarchive && action.targetFoodId != id && action.newName == null)
        require(action.targetFoodId !in history.archivedFoodIds) { "Replacement food is archived." }
        val target = history.entries.lastOrNull { it.foodId == action.targetFoodId }
            ?: throw IllegalArgumentException("Replacement food no longer exists.")
        return history.copy(entries = history.entries.map {
            if (it.foodId == id) copyDetails(it, target, action.targetFoodId) else it
        }).also(::validateHistory)
    }
    val name = action.newName?.trim() ?: source.name
    require(foodNameKey(name).isNotEmpty()) { "Enter a food name." }
    require(!unarchive || (action.description == null && action.caloriesPerServing == null &&
        action.proteinPerServing == null)) { "Unarchive cannot change nutrition or description." }
    val replacement = source.copy(name = name, description = action.description ?: source.description,
        caloriesPerServing = action.caloriesPerServing ?: source.caloriesPerServing,
        proteinPerServing = action.proteinPerServing ?: source.proteinPerServing)
    val updated = updateLinkedFood(history.entries, id, replacement, history.archivedFoodIds,
        action.nutritionConfirmed)
    return history.copy(entries = updated,
        archivedFoodIds = if (unarchive) history.archivedFoodIds - id else history.archivedFoodIds,
        archiveStatusExplicit = history.archiveStatusExplicit || unarchive).also(::validateHistory)
}

private fun descriptionCompletions(history: CalorieHistory, request: CalorieEditorSave): List<CalorieFoodEdit> {
    val edited = request.foodEdits.map { it.entryId }.toSet()
    val current = history.entries.associateBy { it.id }
    return request.entries.mapNotNull { entry ->
        if (entry.id in edited) return@mapNotNull null
        val id = current[entry.id]?.foodId ?: entry.foodId ?: return@mapNotNull null
        if (id in history.archivedFoodIds) return@mapNotNull null
        val source = history.entries.firstOrNull { it.foodId == id } ?: return@mapNotNull null
        if (source.description.isBlank() && entry.description.isNotBlank() &&
            source.name == entry.name && sameFoodNutrition(source, entry)) {
            CalorieFoodEdit(entry.id, FoodEditMode.OverwriteExisting, id)
        } else null
    }
}

fun applyCalorieEditorSave(history: CalorieHistory, request: CalorieEditorSave): CalorieHistory {
    request.management?.let { action ->
        validateHistory(history)
        require(request.entries.isEmpty() && request.originalIds == null && request.foodEdits.isEmpty())
        return applyManagement(history, action)
    }
    val completions = descriptionCompletions(history, request)
    if (completions.isNotEmpty()) {
        return applyCalorieEditorSaveValidated(history, request.copy(foodEdits = request.foodEdits + completions))
    }
    return applyCalorieEditorSaveValidated(history, request)
}

private fun applyCalorieEditorSaveValidated(history: CalorieHistory, request: CalorieEditorSave): CalorieHistory {
    validateRequest(history, request)
    val current = history.entries.associateBy { it.id }
    val edits = request.foodEdits.associateBy { it.entryId }
    val archiveEdits = request.foodEdits.filter { it.mode == FoodEditMode.ArchiveAndCreate }
    val archivedIds = archiveEdits.map { edit ->
        requireNotNull(edit.expectedFoodId) { "Missing archived food source" }
        edit.expectedFoodId
    }
    require(archivedIds.distinct().size == archivedIds.size) { "Duplicate archive source" }
    require(request.foodEdits.none { it.mode == FoodEditMode.OverwriteExisting && it.expectedFoodId in archivedIds }) {
        "Conflicting food edit choices"
    }
    val archived = history.archivedFoodIds + archivedIds
    val overwritten = applyOverwrites(history.copy(archivedFoodIds = archived,
        archiveStatusExplicit = history.archiveStatusExplicit || archivedIds.isNotEmpty()), request)
    val updatedById = overwritten.associateBy { it.id }
    val rows = overwritten.filterNot { it.id in request.originalIds.orEmpty() }.toMutableList()
    request.entries.forEach { proposed ->
        val source = current[proposed.id]
        val edit = edits[proposed.id]
        val resolved = when {
            edit?.mode == FoodEditMode.CreateNew -> {
                requireAvailableName(proposed, overwritten + rows, archived = archived)
                proposed.copy(foodId = if (foodNameKey(proposed.name).isEmpty()) null else UUID.randomUUID().toString())
            }
            edit?.mode == FoodEditMode.ArchiveAndCreate -> {
                require(foodNameKey(proposed.name).isNotEmpty()) { "Enter a food name." }
                val archives = current.values.filter { it.foodId == edit.expectedFoodId }
                require(archives.isNotEmpty() && proposed.name == archives.first().name) {
                    "Use a new food for a different name"
                }
                requireAvailableName(proposed, overwritten + rows, archived = archived)
                proposed.copy(foodId = UUID.randomUUID().toString())
            }
            edit?.mode == FoodEditMode.OverwriteExisting -> {
                val target = overwritten.firstOrNull { it.foodId == edit.expectedFoodId }
                    ?: throw IllegalArgumentException("Food no longer exists; reopen the food list.")
                copyDetails(proposed, target, edit.expectedFoodId)
            }
            source != null -> {
                val independentUnnamed = source.foodId == null && proposed.foodId == null &&
                    foodNameKey(source.name).isEmpty() && foodNameKey(proposed.name).isEmpty()
                require(independentUnnamed || (proposed.foodId == source.foodId &&
                    proposed.name == source.name && sameFoodDetails(proposed, source))) {
                    "Food details changed without an edit choice"
                }
                if (independentUnnamed) proposed
                else {
                    val updated = updatedById[proposed.id]
                        ?: throw IllegalArgumentException("Food log changed; reopen the editor")
                    copyDetails(proposed, updated, source.foodId)
                }
            }
            else -> {
                if (proposed.foodId != null) {
                    require(request.expectedEntries != null || request.expectedStorageToken != null) {
                        "Food source snapshot required"
                    }
                    val selected = history.entries.firstOrNull { it.foodId == proposed.foodId }
                    require(selected != null && proposed.foodId !in archived && sameVariant(selected, proposed)) {
                        "Selected food changed; reopen the editor"
                    }
                    request.expectedEntries?.let { expected ->
                        require(expected.filter { it.foodId == proposed.foodId }.associateBy { it.id } ==
                            history.entries.filter { it.foodId == proposed.foodId }.associateBy { it.id }) {
                            "Selected food changed; reopen the editor"
                        }
                    }
                }
                resolveNew(proposed, overwritten + rows, archived)
            }
        }
        val existingIndex = if (request.originalIds == null && resolved.foodId != null) {
            rows.indexOfFirst { it.date == resolved.date && it.foodId == resolved.foodId }
        } else -1
        if (existingIndex >= 0) {
            val existing = rows[existingIndex]
            val sum = BigDecimal.valueOf(existing.servings).add(BigDecimal.valueOf(resolved.servings))
            val servings = sum.toDouble()
            require(servings.isFinite() && BigDecimal.valueOf(servings).compareTo(sum) == 0 &&
                (existing.caloriesPerServing * servings).isFinite() &&
                (existing.proteinPerServing * servings).isFinite()) {
                "Combined servings cannot be represented safely"
            }
            rows[existingIndex] = existing.copy(servings = servings)
        } else {
            rows.add(resolved)
        }
    }
    return history.copy(entries = rows, archivedFoodIds = archived,
        archiveStatusExplicit = history.archiveStatusExplicit || archivedIds.isNotEmpty()).also(::validateHistory)
}

fun mergeCalorieHistory(
    current: CalorieHistory, incoming: CalorieHistory, replaceConflicts: Boolean
): CalorieHistory {
    val left = normalizeCalorieHistory(current, current.toJson())
    val right = normalizeCalorieHistory(incoming, incoming.toJson())
    val snapshots = (left.recoverySnapshots + right.recoverySnapshots).groupBy { it.id }.map { (_, values) ->
        require(values.all { it == values.first() }) { "Conflicting recovery snapshot ID" }
        values.first()
    }
    val first = if (replaceConflicts) right else left
    val second = if (replaceConflicts) left else right
    val archived = reconcileArchiveStatus(left, right)
    return CalorieHistory(
        entries = (first.entries + second.entries).distinctBy { it.id },
        targets = (first.targets + second.targets).distinctBy { it.date },
        recoverySnapshots = snapshots,
        archivedFoodIds = archived,
        archiveStatusExplicit = left.archiveStatusExplicit || right.archiveStatusExplicit
    ).also(::validateHistory)
}

private fun reconcileArchiveStatus(left: CalorieHistory, right: CalorieHistory): Set<String> {
    val leftIds = left.entries.mapNotNull { it.foodId }.toSet() + left.archivedFoodIds
    val rightIds = right.entries.mapNotNull { it.foodId }.toSet() + right.archivedFoodIds
    if (left.archiveStatusExplicit && right.archiveStatusExplicit) {
        require((leftIds intersect rightIds).all { (it in left.archivedFoodIds) == (it in right.archivedFoodIds) }) {
            "Food archive status conflicts; import cancelled"
        }
    }
    return left.archivedFoodIds + right.archivedFoodIds
}
