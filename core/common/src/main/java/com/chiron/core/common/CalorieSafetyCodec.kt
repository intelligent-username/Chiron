package com.chiron.core.common

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal data class SafetyEvent(val kind: String, val inputToken: String, val before: String, val after: String)
internal data class SafetySnapshot(val id: String, val origin: String, val revision: String)
internal data class SafetyLink(val entry: CalorieEntry, val foodId: String)
internal data class SafetyLinks(val sourceRevision: String, val links: List<SafetyLink>)
internal data class SafetyArchive(
    val revisions: MutableMap<String, RawHistory> = linkedMapOf(),
    val events: MutableMap<String, SafetyEvent> = linkedMapOf(),
    val snapshots: MutableMap<String, SafetySnapshot> = linkedMapOf(),
    val importedBaselines: MutableSet<String> = linkedSetOf()
)

internal fun framedHash(vararg values: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    values.forEach {
        val bytes = it.toByteArray(Charsets.UTF_8)
        digest.update("${bytes.size}:".toByteArray(Charsets.UTF_8))
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}

internal fun strictKeys(json: JSONObject, vararg keys: String) {
    require(json.keys().asSequence().toSet() == keys.toSet()) { "Unexpected JSON fields" }
}

internal fun strictString(json: JSONObject, key: String): String =
    (json.get(key) as? String) ?: throw IllegalArgumentException("Expected string: $key")

internal fun strictVersion(json: JSONObject) {
    require(json.get("version") is Number && json.get("version").toString() == "1") {
        "Unsupported safety version"
    }
}

internal fun rawJson(raw: RawHistory): JSONObject = JSONObject()
    .put("present", raw.present).put("raw", raw.raw ?: JSONObject.NULL)

internal fun readRaw(json: JSONObject): RawHistory {
    strictKeys(json, "present", "raw")
    val present = json.get("present") as? Boolean ?: throw IllegalArgumentException("Invalid presence")
    val value = json.get("raw")
    require(value === JSONObject.NULL || value is String) { "Invalid raw history" }
    return RawHistory(present, value as? String)
}

internal fun SafetyArchive.addRevision(raw: RawHistory): String {
    val id = foodRevisionId(raw)
    val previous = revisions[id]
    require(previous == null || previous == raw) { "Conflicting revision" }
    revisions[id] = raw
    return id
}

internal fun SafetyArchive.addEvent(kind: String, token: String, before: String, after: String) {
    val event = SafetyEvent(kind, token, before, after)
    val id = framedHash(kind, token, before, after)
    val previous = events[id]
    require(previous == null || previous == event) { "Conflicting event" }
    events[id] = event
}

internal fun SafetyArchive.addSnapshot(snapshot: CalorieRecoverySnapshot) {
    val revision = addRevision(RawHistory(true, snapshot.originalJson))
    val value = SafetySnapshot(snapshot.id, snapshot.origin, revision)
    require(snapshots.values.none { it.id == value.id && it != value }) { "Conflicting snapshot ID" }
    val id = framedHash(value.id, value.origin, value.revision)
    val previous = snapshots[id]
    require(previous == null || previous == value) { "Conflicting snapshot" }
    snapshots[id] = value
}

private fun mapJson(values: Map<String, JSONObject>): JSONObject =
    JSONObject().apply { values.toSortedMap().forEach { (key, value) -> put(key, value) } }

internal fun archiveJson(archive: SafetyArchive): JSONObject = JSONObject()
    .put("version", 1)
    .put("revisions", mapJson(archive.revisions.mapValues { rawJson(it.value) }))
    .put("events", mapJson(archive.events.mapValues { (_, event) ->
        JSONObject().put("kind", event.kind).put("inputToken", event.inputToken)
            .put("before", event.before).put("after", event.after)
    }))
    .put("snapshots", mapJson(archive.snapshots.mapValues { (_, snapshot) ->
        JSONObject().put("id", snapshot.id).put("origin", snapshot.origin).put("revision", snapshot.revision)
    }))
    .put("importedBaselines", JSONArray(archive.importedBaselines.sorted()))

private fun readRevisions(json: JSONObject, archive: SafetyArchive) {
    json.keys().forEach { id ->
        val value = readRaw(json.getJSONObject(id))
        require(foodRevisionId(value) == id) { "Invalid revision hash" }
        archive.revisions[id] = value
    }
}

private fun readEvents(json: JSONObject, archive: SafetyArchive) {
    val kinds = setOf("save", "import", "backup_restore", "rollback", "legacy_observed")
    json.keys().forEach { id ->
        val row = json.getJSONObject(id)
        strictKeys(row, "kind", "inputToken", "before", "after")
        val event = SafetyEvent(strictString(row, "kind"), strictString(row, "inputToken"),
            strictString(row, "before"), strictString(row, "after"))
        require(event.inputToken.matches(Regex("[0-9a-f]{64}"))) { "Invalid event token" }
        require(event.kind in kinds && id == framedHash(event.kind, event.inputToken, event.before, event.after))
        require(event.before in archive.revisions && event.after in archive.revisions) { "Dangling event" }
        archive.events[id] = event
    }
}

private fun readSnapshots(json: JSONObject, archive: SafetyArchive) {
    json.keys().forEach { key ->
        val row = json.getJSONObject(key)
        strictKeys(row, "id", "origin", "revision")
        val value = SafetySnapshot(strictString(row, "id"), strictString(row, "origin"), strictString(row, "revision"))
        require(value.id.isNotBlank() && value.origin.isNotBlank())
        require(key == framedHash(value.id, value.origin, value.revision) && value.revision in archive.revisions)
        val raw = archive.revisions.getValue(value.revision)
        require(raw.present)
        JSONObject(raw.raw!!)
        require(archive.snapshots.values.none { it.id == value.id && it != value })
        archive.snapshots[key] = value
    }
}

internal fun readArchive(json: JSONObject): SafetyArchive {
    strictKeys(json, "version", "revisions", "events", "snapshots", "importedBaselines")
    strictVersion(json)
    val archive = SafetyArchive()
    readRevisions(json.getJSONObject("revisions"), archive)
    readEvents(json.getJSONObject("events"), archive)
    readSnapshots(json.getJSONObject("snapshots"), archive)
    val baselines = json.getJSONArray("importedBaselines")
    for (index in 0 until baselines.length()) {
        val id = baselines.get(index) as? String ?: throw IllegalArgumentException("Invalid baseline")
        require(id in archive.revisions && archive.importedBaselines.add(id)) { "Invalid baseline" }
    }
    return archive
}

internal fun SafetyArchive.union(other: SafetyArchive) {
    other.revisions.forEach { (id, raw) -> require(addRevision(raw) == id) }
    other.events.forEach { (id, value) ->
        require(events[id] == null || events[id] == value) { "Conflicting event" }
        events[id] = value
    }
    other.snapshots.forEach { (id, value) ->
        require(snapshots.values.none { it.id == value.id && it != value }) { "Conflicting snapshot ID" }
        require(snapshots[id] == null || snapshots[id] == value) { "Conflicting snapshot" }
        snapshots[id] = value
    }
    importedBaselines.addAll(other.importedBaselines)
}

private fun linkEntryJson(entry: CalorieEntry): JSONObject =
    JSONObject(serializeLegacyHistory(CalorieHistory(entries = listOf(entry.copy(foodId = null)))))
        .getJSONArray("entries").getJSONObject(0)

internal fun linksJson(links: SafetyLinks): JSONObject = JSONObject().put("version", 1)
    .put("sourceRevision", links.sourceRevision).put("links", JSONArray().apply {
        links.links.sortedBy { it.entry.id }.forEach {
            put(JSONObject().put("entry", linkEntryJson(it.entry)).put("foodId", it.foodId))
        }
    })

internal fun readLinks(json: JSONObject, archive: SafetyArchive): SafetyLinks {
    strictKeys(json, "version", "sourceRevision", "links")
    strictVersion(json)
    val source = strictString(json, "sourceRevision")
    require(source in archive.revisions) { "Dangling links" }
    val rows = json.getJSONArray("links")
    val links = (0 until rows.length()).map { index ->
        val row = rows.getJSONObject(index)
        strictKeys(row, "entry", "foodId")
        val entry = row.getJSONObject("entry")
        strictKeys(entry, "id", "date", "name", "calories", "protein", "servings", "description")
        val wrapped = JSONObject().put("version", 1).put("entries", JSONArray().put(entry))
            .put("targets", JSONArray())
        val parsed = CalorieHistory.parse(wrapped.toString()).entries.single()
        val foodId = strictString(row, "foodId")
        require(foodId.isNotBlank())
        SafetyLink(parsed, foodId)
    }
    require(links.map { it.entry.id }.distinct().size == links.size) { "Duplicate links" }
    return SafetyLinks(source, links)
}
