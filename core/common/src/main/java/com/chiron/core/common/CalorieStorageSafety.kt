package com.chiron.core.common

import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

const val LEGACY_HISTORY_KEY = "calorie_history"
const val SAFETY_BASELINE_KEY = "calorie_safety_baseline_v1"
const val SAFETY_ARCHIVE_KEY = "calorie_safety_archive_v1"
const val SAFETY_LINKS_KEY = "calorie_safety_links_v1"

data class RawHistory(val present: Boolean, val raw: String?) {
    init {
        require(present == (raw != null)) { "Invalid raw history presence" }
    }
}

internal fun foodRevisionId(history: RawHistory): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(if (history.present) 1.toByte() else 0.toByte())
    history.raw?.let { digest.update(it.toByteArray(Charsets.UTF_8)) }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

data class FoodRevisionSummary(
    val id: String, val isBaseline: Boolean, val isCurrent: Boolean,
    val present: Boolean, val restorable: Boolean, val origins: List<String>, val raw: String?
)

data class FoodReadState(
    val history: CalorieHistory?, val token: String?,
    val revisions: List<FoodRevisionSummary>, val needsUpgrade: Boolean, val error: String?
)

data class FoodRecoveryBundle(
    val current: RawHistory, val baseline: String?,
    val archiveJson: String?, val linksJson: String?
)

data class FoodImport(
    val history: CalorieHistory, val sourceRaw: String? = null,
    val recoveryBundle: FoodRecoveryBundle? = null
)

enum class FoodWriteKind { Save, Import, BackupRestore }

sealed interface FoodCommand {
    data object Upgrade : FoodCommand
    data class Save(
        val expectedToken: String, val kind: FoodWriteKind,
        val transform: (CalorieHistory) -> CalorieHistory,
        val incoming: FoodImport? = null
    ) : FoodCommand
    data class Restore(
        val expectedToken: String, val revisionId: String, val bundleJson: String? = null
    ) : FoodCommand
}

sealed interface FoodTransition {
    data class Success(val writes: Map<String, String>, val state: FoodReadState) : FoodTransition
    data class Blocked(val reason: String) : FoodTransition
}

private val foodKeys = listOf(LEGACY_HISTORY_KEY, SAFETY_BASELINE_KEY, SAFETY_ARCHIVE_KEY, SAFETY_LINKS_KEY)
private const val EMPTY_HISTORY = """{"version":1,"entries":[],"targets":[]}"""

private data class SafetyState(
    val current: RawHistory, val baseline: String?, val archive: SafetyArchive,
    val links: SafetyLinks?, val history: CalorieHistory, val needsUpgrade: Boolean,
    val ambiguousLegacy: Boolean = false
)

private class AmbiguousLegacyArchive : IllegalArgumentException(
    "Legacy food update has ambiguous archive identity; recover and review"
)

private fun currentRaw(values: Map<String, String>): RawHistory =
    RawHistory(values.containsKey(LEGACY_HISTORY_KEY), values[LEGACY_HISTORY_KEY])

private fun storageToken(values: Map<String, String>): String =
    framedHash(*foodKeys.flatMap { key ->
        listOf(key, if (values.containsKey(key)) "1" else "0", values[key] ?: "")
    }.toTypedArray())

private fun parseCurrent(raw: RawHistory): CalorieHistory =
    if (raw.present) CalorieHistory.parse(raw.raw!!) else CalorieHistory()

private fun project(history: CalorieHistory, raw: RawHistory, links: SafetyLinks?): CalorieHistory {
    val byId = links?.links?.associateBy { it.entry.id }.orEmpty()
    val attached = history.entries.map { entry ->
        val link = byId[entry.id]
        if (entry.foodId == null && link != null && entry.copy(foodId = null) == link.entry) {
            entry.copy(foodId = link.foodId)
        } else entry
    }
    val source = raw.raw ?: EMPTY_HISTORY
    return normalizeCalorieHistory(history.copy(entries = attached, recoverySnapshots = emptyList()), source)
        .copy(recoverySnapshots = emptyList())
}

private fun validateLinkSource(links: SafetyLinks, archive: SafetyArchive) {
    val source = parseCurrent(archive.revisions.getValue(links.sourceRevision))
    source.recoverySnapshots.forEach { snapshot ->
        val revision = foodRevisionId(RawHistory(true, snapshot.originalJson))
        require(archive.revisions[revision] == RawHistory(true, snapshot.originalJson))
        require(archive.snapshots.values.any {
            it.id == snapshot.id && it.origin == snapshot.origin && it.revision == revision
        }) { "Missing source snapshot" }
    }
    val entries = source.entries.associateBy { it.id }
    links.links.forEach { link ->
        val entry = entries[link.entry.id]
        require(entry != null && entry.copy(foodId = null) == link.entry) { "Invalid link source" }
        require(entry.foodId == null || entry.foodId == link.foodId) { "Conflicting link source" }
    }
}

private fun reconcileLegacyArchive(
    history: CalorieHistory, raw: RawHistory, links: SafetyLinks?, archive: SafetyArchive
): CalorieHistory {
    if (history.archiveStatusExplicit || links == null || links.sourceRevision == foodRevisionId(raw)) return history
    val sourceRaw = archive.revisions.getValue(links.sourceRevision)
    val source = project(parseCurrent(sourceRaw), sourceRaw, links)
    if (source.archivedFoodIds.isEmpty()) return history
    val archivedRows = source.entries.filter { it.foodId in source.archivedFoodIds }
    val archivedNames = archivedRows.map { foodNameKey(it.name) }.filter { it.isNotEmpty() }.toSet()
    val previous = source.entries.associateBy { it.id }
    val incomingIds = history.entries.map { it.id }.toSet()
    if (archivedRows.any { it.id !in incomingIds }) throw AmbiguousLegacyArchive()
    history.entries.forEach { entry ->
        val old = previous[entry.id]
        if (old?.foodId in source.archivedFoodIds || entry.foodId in source.archivedFoodIds ||
            foodNameKey(entry.name) in archivedNames) {
            if (old == null || entry.copy(foodId = null) != old.copy(foodId = null) ||
                (entry.foodId != null && entry.foodId != old.foodId)) throw AmbiguousLegacyArchive()
        }
    }
    return history.copy(archivedFoodIds = source.archivedFoodIds, archiveStatusExplicit = true)
}

private fun readSafety(values: Map<String, String>, recoveryOnly: Boolean = false): SafetyState {
    val current = currentRaw(values)
    val parsed = parseCurrent(current)
    val count = listOf(SAFETY_BASELINE_KEY, SAFETY_ARCHIVE_KEY, SAFETY_LINKS_KEY).count(values::containsKey)
    require(count == 0 || count == 3) { "Incomplete safety metadata" }
    val archive = if (count == 0) SafetyArchive() else readArchive(JSONObject(values.getValue(SAFETY_ARCHIVE_KEY)))
    val baseline = values[SAFETY_BASELINE_KEY]
    if (baseline != null) {
        require(baseline in archive.revisions) { "Missing baseline revision" }
        parseCurrent(archive.revisions.getValue(baseline))
    }
    val links = values[SAFETY_LINKS_KEY]?.let { readLinks(JSONObject(it), archive) }
    links?.let { validateLinkSource(it, archive) }
    val history = try {
        project(reconcileLegacyArchive(parsed, current, links, archive), current, links)
    } catch (error: AmbiguousLegacyArchive) {
        if (!recoveryOnly) throw error
        val source = archive.revisions.getValue(requireNotNull(links).sourceRevision)
        return SafetyState(current, baseline, archive, links, project(parseCurrent(source), source, links),
            needsUpgrade = true, ambiguousLegacy = true)
    }
    return SafetyState(current, baseline, archive, links, history,
        count == 0 || links?.sourceRevision != foodRevisionId(current))
}

private fun restorableRevision(raw: RawHistory, state: SafetyState): Boolean {
    val parsed = try {
        parseCurrent(raw)
    } catch (_: Exception) {
        return false
    }
    return try {
        restoreProjection(parsed, raw, listOf(state.links), state.ambiguousLegacy)
        true
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: org.json.JSONException) {
        false
    }
}

private fun summaries(state: SafetyState): List<FoodRevisionSummary> {
    val currentId = foodRevisionId(state.current)
    val revisions = state.archive.revisions.toMutableMap()
    revisions[currentId] = state.current
    val originsByRevision = mutableMapOf<String, MutableSet<String>>()
    state.archive.events.values.forEach { event ->
        originsByRevision.getOrPut(event.before) { mutableSetOf() }.add(event.kind)
        originsByRevision.getOrPut(event.after) { mutableSetOf() }.add(event.kind)
    }
    state.archive.snapshots.values.forEach { snapshot ->
        originsByRevision.getOrPut(snapshot.revision) { mutableSetOf() }.add(snapshot.origin)
    }
    return revisions.map { (id, raw) ->
        val origins = originsByRevision[id].orEmpty().sorted()
        val restorable = restorableRevision(raw, state)
        FoodRevisionSummary(id, id == state.baseline, id == currentId, raw.present,
            restorable, origins, raw.raw)
    }
}

fun inspectFoodState(values: Map<String, String>): FoodReadState = try {
    val state = readSafety(values)
    FoodReadState(state.history, storageToken(values), summaries(state), state.needsUpgrade, null)
} catch (error: AmbiguousLegacyArchive) {
    val state = readSafety(values, recoveryOnly = true)
    FoodReadState(null, storageToken(values), summaries(state), true, error.message)
} catch (error: Exception) {
    logFoodFailure("inspectFoodState", error)
    FoodReadState(null, null, emptyList(), false, error.message ?: "Invalid food safety data")
} catch (error: Throwable) {
    logFoodFailure("inspectFoodState", error)
    FoodReadState(null, null, emptyList(), false, error.message ?: "Invalid food safety data")
}

fun serializeLegacyHistory(history: CalorieHistory): String =
    history.copy(recoverySnapshots = emptyList()).toJson()

private fun buildLinks(raw: RawHistory, projected: CalorieHistory): SafetyLinks {
    val parsed = parseCurrent(raw)
    val projectedById = projected.entries.associateBy { it.id }
    val links = parsed.entries.mapNotNull { entry ->
        projectedById[entry.id]?.foodId?.let { SafetyLink(entry.copy(foodId = null), it) }
    }
    return SafetyLinks(foodRevisionId(raw), links)
}

private fun captureSnapshots(archive: SafetyArchive, history: CalorieHistory) {
    history.recoverySnapshots.forEach(archive::addSnapshot)
}

private fun stageUpgrade(values: MutableMap<String, String>, token: String): SafetyState {
    val state = readSafety(values)
    if (!state.needsUpgrade) {
        val storedArchive = values[SAFETY_ARCHIVE_KEY]
        if (archiveNeedsCleanup(state.archive, storedArchive)) {
            trimArchive(state.archive,
                setOfNotNull(state.baseline, foodRevisionId(state.current), state.links?.sourceRevision))
            values[SAFETY_ARCHIVE_KEY] = archiveJson(state.archive).toString()
        }
        return state
    }
    val archive = state.archive
    val currentId = archive.addRevision(state.current)
    captureSnapshots(archive, parseCurrent(state.current))
    val baseline = state.baseline ?: currentId
    if (state.links != null && state.links.sourceRevision != currentId) {
        archive.addEvent("legacy_observed", token, state.links.sourceRevision, currentId)
    }
    if (state.needsUpgrade) {
        val parsed = parseCurrent(state.current)
        val reconciledRaw = if (!parsed.archiveStatusExplicit && state.history.archiveStatusExplicit) {
            val json = JSONObject(state.current.raw ?: EMPTY_HISTORY)
            json.put("archivedFoodIds", JSONArray(state.history.archivedFoodIds.sorted()))
            RawHistory(true, json.toString()).also {
                val reconciledId = archive.addRevision(it)
                archive.addEvent("legacy_observed", token, currentId, reconciledId)
                values[LEGACY_HISTORY_KEY] = it.raw!!
            }
        } else state.current
        trimArchive(archive, setOfNotNull(state.baseline, currentId, foodRevisionId(reconciledRaw)))
        values[SAFETY_BASELINE_KEY] = baseline
        values[SAFETY_ARCHIVE_KEY] = archiveJson(archive).toString()
        values[SAFETY_LINKS_KEY] = linksJson(buildLinks(reconciledRaw, state.history)).toString()
    }
    return readSafety(values)
}

private fun validateBundle(bundle: FoodRecoveryBundle): Pair<SafetyArchive, SafetyLinks> {
    require(bundle.baseline != null && bundle.archiveJson != null && bundle.linksJson != null) {
        "Incomplete recovery bundle"
    }
    val archive = readArchive(JSONObject(bundle.archiveJson))
    val links = readLinks(JSONObject(bundle.linksJson), archive)
    require(bundle.baseline in archive.revisions) { "Missing recovery baseline" }
    require(archive.revisions[foodRevisionId(bundle.current)] == bundle.current) { "Missing recovery current" }
    require(links.sourceRevision == foodRevisionId(bundle.current)) { "Stale recovery links" }
    validateLinkSource(links, archive)
    project(parseCurrent(bundle.current), bundle.current, links)
    return archive to links
}

internal fun projectFoodRecovery(bundle: FoodRecoveryBundle): CalorieHistory {
    val (_, links) = validateBundle(bundle)
    return project(parseCurrent(bundle.current), bundle.current, links)
}

private fun mergeBundle(archive: SafetyArchive, bundle: FoodRecoveryBundle) {
    val (incoming, _) = validateBundle(bundle)
    archive.union(incoming)
    archive.importedBaselines.add(bundle.baseline!!)
}

private fun addImport(archive: SafetyArchive, incoming: FoodImport?) {
    if (incoming == null) return
    incoming.recoveryBundle?.let { mergeBundle(archive, it) }
    incoming.sourceRaw?.let {
        val history = CalorieHistory.parse(it)
        archive.addRevision(RawHistory(true, it))
        captureSnapshots(archive, history)
    }
    captureSnapshots(archive, incoming.history)
}

private fun validateCandidate(history: CalorieHistory): CalorieHistory {
    val raw = serializeLegacyHistory(history)
    val parsed = CalorieHistory.parse(raw)
    project(parsed, RawHistory(true, raw), null)
    return parsed
}

private fun applyMutation(
    values: MutableMap<String, String>, state: SafetyState, token: String,
    raw: RawHistory, kind: String, projected: CalorieHistory
) {
    require(raw.present)
    val before = state.archive.addRevision(state.current)
    val after = state.archive.addRevision(raw)
    state.archive.addEvent(kind, token, before, after)
    trimArchive(state.archive, setOfNotNull(state.baseline, after))
    values[LEGACY_HISTORY_KEY] = raw.raw!!
    values[SAFETY_ARCHIVE_KEY] = archiveJson(state.archive).toString()
    values[SAFETY_LINKS_KEY] = linksJson(buildLinks(raw, projected)).toString()
}

private fun saveFood(values: MutableMap<String, String>, state: SafetyState, token: String, command: FoodCommand.Save) {
    addImport(state.archive, command.incoming)
    val candidate = command.transform(state.history)
    captureSnapshots(state.archive, candidate)
    val validated = validateCandidate(candidate)
    val raw = RawHistory(true, serializeLegacyHistory(validated))
    val kind = when (command.kind) {
        FoodWriteKind.Save -> "save"
        FoodWriteKind.Import -> "import"
        FoodWriteKind.BackupRestore -> "backup_restore"
    }
    applyMutation(values, state, token, raw, kind, validated)
}

private fun restoreProjection(
    parsed: CalorieHistory, selected: RawHistory, candidates: List<SafetyLinks?>, ambiguousLegacy: Boolean
): Pair<CalorieHistory, Boolean> {
    val matches = candidates.filterNotNull().filter { it.sourceRevision == foodRevisionId(selected) }
    val links = matches.firstOrNull().takeIf {
        matches.map { candidate -> candidate.links.associateBy { link -> link.entry.id } }.distinct().size <= 1
    }
    val linkedRows = links?.links?.associateBy { it.entry.id }.orEmpty()
    val archiveUnknownStatus = ambiguousLegacy && !parsed.archiveStatusExplicit
    val needsArchiveIdentity = parsed.archiveStatusExplicit && parsed.archivedFoodIds.isNotEmpty()
    val uncertain = parsed.entries.filter { entry ->
        foodNameKey(entry.name).isNotEmpty() && entry.foodId == null &&
            linkedRows[entry.id]?.entry != entry.copy(foodId = null) &&
            (archiveUnknownStatus || needsArchiveIdentity || (matches.isNotEmpty() && links == null))
    }
    if (uncertain.isEmpty() && !archiveUnknownStatus) {
        return project(parsed, selected, links) to false
    }
    val uncertainIds = uncertain.associate { entry ->
        entry.id to UUID.nameUUIDFromBytes(
            "chiron:recovery:${foodRevisionId(selected)}:${entry.id}".toByteArray(Charsets.UTF_8)
        ).toString()
    }
    val attached = parsed.entries.map { entry ->
        val matched = linkedRows[entry.id]?.takeIf { it.entry == entry.copy(foodId = null) }?.foodId
        entry.copy(foodId = entry.foodId ?: matched ?: uncertainIds[entry.id])
    }
    val archived = parsed.archivedFoodIds + uncertainIds.values +
        if (archiveUnknownStatus) attached.mapNotNull { it.foodId } else emptyList()
    val recovered = parsed.copy(entries = attached, archivedFoodIds = archived.toSet(), archiveStatusExplicit = true)
    return project(recovered, selected, null) to true
}

private fun restoreFood(values: MutableMap<String, String>, state: SafetyState, token: String, command: FoodCommand.Restore) {
    val bundle = command.bundleJson?.let(::parseFoodRecovery)
    bundle?.let { mergeBundle(state.archive, it) }
    val selected = state.archive.revisions[command.revisionId]
        ?: throw IllegalArgumentException("Unknown revision")
    val parsed = parseCurrent(selected)
    captureSnapshots(state.archive, parsed)
    val (projected, recoveredUnknown) = restoreProjection(
        parsed, selected, listOf(state.links, bundle?.let { validateBundle(it).second }), state.ambiguousLegacy)
    val raw = if (recoveredUnknown) RawHistory(true, serializeLegacyHistory(projected))
        else if (selected.present) selected else RawHistory(true, EMPTY_HISTORY)
    applyMutation(values, state, token, raw, "rollback", projected)
}

private fun stageRecovery(values: MutableMap<String, String>, token: String): SafetyState {
    val state = readSafety(values, recoveryOnly = true)
    require(state.ambiguousLegacy) { "Food recovery state changed" }
    val currentId = state.archive.addRevision(state.current)
    captureSnapshots(state.archive, parseCurrent(state.current))
    state.archive.addEvent("legacy_observed", token, requireNotNull(state.links).sourceRevision, currentId)
    return state
}

fun planFoodTransition(values: Map<String, String>, command: FoodCommand): FoodTransition = try {
    val token = storageToken(values)
    when (command) {
        is FoodCommand.Save -> require(command.expectedToken == token) { "Food data changed; reopen and review" }
        is FoodCommand.Restore -> require(command.expectedToken == token) { "Food data changed; reopen and review" }
        FoodCommand.Upgrade -> Unit
    }
    val staged = values.toMutableMap()
    val state = try {
        stageUpgrade(staged, token)
    } catch (error: AmbiguousLegacyArchive) {
        if (command !is FoodCommand.Restore) throw error
        stageRecovery(staged, token)
    }
    when (command) {
        FoodCommand.Upgrade -> Unit
        is FoodCommand.Save -> saveFood(staged, state, token, command)
        is FoodCommand.Restore -> restoreFood(staged, state, token, command)
    }
    val result = inspectFoodState(staged)
    require(result.error == null) { result.error ?: "Invalid food state" }
    FoodTransition.Success(foodKeys.filter { staged[it] != values[it] && staged.containsKey(it) }
        .associateWith { staged.getValue(it) }, result)
} catch (error: Exception) {
    logFoodFailure("planFoodTransition", error)
    FoodTransition.Blocked(error.message ?: "Food operation failed")
} catch (error: Throwable) {
    logFoodFailure("planFoodTransition", error)
    FoodTransition.Blocked(error.message ?: "Food operation failed")
}

private fun bundleJson(bundle: FoodRecoveryBundle): JSONObject = JSONObject()
    .put("format", "chiron-food-recovery").put("version", 1)
    .put("current", rawJson(bundle.current)).put("baseline", bundle.baseline ?: JSONObject.NULL)
    .put("archive", bundle.archiveJson?.let(::JSONObject) ?: JSONObject.NULL)
    .put("links", bundle.linksJson?.let(::JSONObject) ?: JSONObject.NULL)

fun parseFoodRecovery(text: String): FoodRecoveryBundle {
    val json = JSONObject(text)
    strictKeys(json, "format", "version", "current", "baseline", "archive", "links")
    require(strictString(json, "format") == "chiron-food-recovery")
    strictVersion(json)
    val baseline = strictString(json, "baseline")
    val bundle = FoodRecoveryBundle(readRaw(json.getJSONObject("current")), baseline,
        json.getJSONObject("archive").toString(), json.getJSONObject("links").toString())
    validateBundle(bundle)
    return bundle
}

fun exportFoodRecovery(values: Map<String, String>): String = try {
    val staged = values.toMutableMap()
    val state = stageUpgrade(staged, storageToken(values))
    bundleJson(FoodRecoveryBundle(state.current, state.baseline,
        staged.getValue(SAFETY_ARCHIVE_KEY), staged.getValue(SAFETY_LINKS_KEY))).toString()
} catch (error: Throwable) {
    logFoodFailure("exportFoodRecovery", error)
    val raw = JSONObject()
    foodKeys.forEach { key -> raw.put(key, rawJson(RawHistory(values.containsKey(key), values[key]))) }
    JSONObject().put("format", "chiron-food-recovery").put("version", 1).put("rawOnly", raw).toString()
}
