package com.chiron.core.common

import java.util.UUID
import kotlin.math.ceil

enum class FoodEditMode { CreateNew, OverwriteExisting }

data class CalorieFoodEdit(val entryId: String, val mode: FoodEditMode, val expectedFoodId: String?)

data class CalorieFoodManagement(val sourceFoodId: String, val targetFoodId: String? = null, val newName: String? = null)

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
            else -> linked.filter { sameVariant(it, entry) }.mapNotNull { it.foodId }.minOrNull() ?: variantId(entry)
        }
        entry.copy(servings = roundedServings(entry), foodId = id)
    }
    val normalized = history.copy(entries = entries)
    validateHistory(normalized)
    if (entries == history.entries) return normalized
    val snapshot = CalorieRecoverySnapshot(stableId("chiron-recovery", originalJson), "normalization", originalJson)
    val existing = history.recoverySnapshots.find { it.id == snapshot.id }
    require(existing == null || existing == snapshot) { "Conflicting recovery snapshot ID" }
    return normalized.copy(recoverySnapshots = history.recoverySnapshots + listOfNotNull(snapshot.takeIf { existing == null }))
}

private fun copyDetails(entry: CalorieEntry, details: CalorieEntry, foodId: String?): CalorieEntry =
    entry.copy(name = details.name, description = details.description,
        caloriesPerServing = details.caloriesPerServing, proteinPerServing = details.proteinPerServing, foodId = foodId)

private fun requireWhole(entry: CalorieEntry) {
    require(entry.servings == ceil(entry.servings) && entry.servings >= 1 && roundedServings(entry) == entry.servings) {
        "Servings must be a safe whole number of at least 1"
    }
}

private fun requireAvailableName(entry: CalorieEntry, rows: List<CalorieEntry>, allowedId: String? = null) {
    val key = foodNameKey(entry.name)
    require(key.isEmpty() || rows.none { foodNameKey(it.name) == key && it.foodId != allowedId }) {
        "Food name already exists; review or rename the food"
    }
}

private fun resolveNew(entry: CalorieEntry, rows: List<CalorieEntry>): CalorieEntry {
    val key = foodNameKey(entry.name)
    if (key.isEmpty()) return entry.copy(foodId = null)
    val matches = rows.filter { foodNameKey(it.name) == key }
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
    request.entries.forEach(::requireWhole)
    val current = history.entries.associateBy { it.id }
    require(request.originalIds.orEmpty().all { it in current }) { "A food log was deleted; reopen the editor" }
    require(request.foodEdits.all { edit -> request.entries.any { it.id == edit.entryId } && current.containsKey(edit.entryId) }) {
        "Food edit source no longer exists"
    }
    request.foodEdits.forEach { edit ->
        require(current[edit.entryId]?.foodId == edit.expectedFoodId) { "Food linkage changed; reopen the editor" }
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
    request.foodEdits.filter { it.mode == FoodEditMode.OverwriteExisting }.forEach { edit ->
        val id = edit.expectedFoodId
        require(expected.filter { it.foodId == id }.associateBy { it.id } ==
            history.entries.filter { it.foodId == id }.associateBy { it.id }) {
            "Linked food logs changed; reopen the editor and review."
        }
    }
}

private fun applyOverwrites(history: CalorieHistory, request: CalorieEditorSave): List<CalorieEntry> {
    val proposals = request.foodEdits.filter { it.mode == FoodEditMode.OverwriteExisting }
        .groupBy { it.expectedFoodId ?: throw IllegalArgumentException("Unnamed food cannot be overwritten") }
    var rows = history.entries
    proposals.forEach { (id, edits) ->
        val details = edits.map { edit -> request.entries.first { it.id == edit.entryId } }
        require(details.all { sameVariant(details.first(), it) && it.name == details.first().name }) {
            "Conflicting overwrite proposals for the same food"
        }
        val replacement = details.first()
        require(foodNameKey(replacement.name).isNotEmpty()) { "Overwrite requires a named food" }
        requireAvailableName(replacement, rows, id)
        rows = rows.map { if (it.foodId == id) copyDetails(it, replacement, id) else it }
    }
    return rows
}

fun applyCalorieEditorSave(history: CalorieHistory, request: CalorieEditorSave): CalorieHistory {
    request.management?.let { action ->
        validateHistory(history)
        require(request.entries.isEmpty() && request.originalIds == null && request.foodEdits.isEmpty())
        val source = history.entries.filter { it.foodId == action.sourceFoodId }
        require(source.isNotEmpty()) { "Food no longer exists; reopen the food list." }
        val targetId = action.targetFoodId
        val updated = if (targetId != null) {
            require(targetId != action.sourceFoodId && action.newName == null)
            val target = history.entries.lastOrNull { it.foodId == targetId }
                ?: throw IllegalArgumentException("Replacement food no longer exists.")
            history.entries.map { if (it.foodId == action.sourceFoodId) copyDetails(it, target, targetId) else it }
        } else {
            val name = action.newName?.trim().orEmpty()
            require(foodNameKey(name).isNotEmpty()) { "Enter a food name." }
            val replacement = source.first().copy(name = name)
            requireAvailableName(replacement, history.entries, action.sourceFoodId)
            history.entries.map { if (it.foodId == action.sourceFoodId) it.copy(name = name) else it }
        }
        return history.copy(entries = updated).also(::validateHistory)
    }
    validateRequest(history, request)
    val current = history.entries.associateBy { it.id }
    val edits = request.foodEdits.associateBy { it.entryId }
    val overwritten = applyOverwrites(history, request)
    val updatedById = overwritten.associateBy { it.id }
    val rows = overwritten.filterNot { it.id in request.originalIds.orEmpty() }.toMutableList()
    request.entries.forEach { proposed ->
        val source = current[proposed.id]
        val edit = edits[proposed.id]
        val resolved = when {
            edit?.mode == FoodEditMode.CreateNew -> {
                requireAvailableName(proposed, overwritten + rows)
                proposed.copy(foodId = if (foodNameKey(proposed.name).isEmpty()) null else UUID.randomUUID().toString())
            }
            edit?.mode == FoodEditMode.OverwriteExisting -> copyDetails(proposed, updatedById.getValue(proposed.id), edit.expectedFoodId)
            source != null -> {
                require(proposed.foodId == source.foodId && proposed.name == source.name && sameFoodDetails(proposed, source)) {
                    "Food details changed without an edit choice"
                }
                copyDetails(proposed, updatedById.getValue(proposed.id), source.foodId)
            }
            else -> resolveNew(proposed, overwritten + rows)
        }
        requireWhole(resolved)
        val existingIndex = if (request.originalIds == null && resolved.foodId != null) {
            rows.indexOfFirst { it.date == resolved.date && it.foodId == resolved.foodId }
        } else -1
        if (existingIndex >= 0) {
            val existing = rows[existingIndex]
            val combined = existing.copy(servings = existing.servings + resolved.servings)
            requireWhole(combined)
            rows[existingIndex] = combined
        } else {
            rows.add(resolved)
        }
    }
    return history.copy(entries = rows).also(::validateHistory)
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
    return CalorieHistory(
        entries = (first.entries + second.entries).distinctBy { it.id },
        targets = (first.targets + second.targets).distinctBy { it.date },
        recoverySnapshots = snapshots
    ).also(::validateHistory)
}
