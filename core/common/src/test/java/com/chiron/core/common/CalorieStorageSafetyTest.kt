package com.chiron.core.common

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class CalorieStorageSafetyTest {
    private val raw = """ { "version":1, "unknown":"café", "entries":[{"id":"a","date":"2024-01-02","name":"Oats","calories":100,"protein":5,"servings":1.25,"description":"plain"}], "targets":[] } """
    private val initial = mapOf(LEGACY_HISTORY_KEY to raw, "unrelated" to "keep")

    private fun apply(values: Map<String, String>, command: FoodCommand): Map<String, String> {
        val result = planFoodTransition(values, command) as FoodTransition.Success
        return values + result.writes
    }

    private fun upgrade(values: Map<String, String>) = apply(values, FoodCommand.Upgrade)
    private fun token(values: Map<String, String>) = requireNotNull(inspectFoodState(values).token)
    private fun save(values: Map<String, String>, kind: FoodWriteKind = FoodWriteKind.Save,
                     incoming: FoodImport? = null, transform: (CalorieHistory) -> CalorieHistory) =
        apply(values, FoodCommand.Save(token(values), kind, transform, incoming))
    private fun revision(values: Map<String, String>, value: String?) =
        inspectFoodState(values).revisions.first { it.raw == value }.id
    private fun restore(values: Map<String, String>, id: String, bundle: String? = null) =
        apply(values, FoodCommand.Restore(token(values), id, bundle))

    private fun assertUpgradeBlocked(values: Map<String, String>) {
        val original = values.toMap()
        assertTrue(planFoodTransition(values, FoodCommand.Upgrade) is FoodTransition.Blocked)
        assertEquals(original, values)
    }

    private fun editArchive(values: Map<String, String>, edit: (JSONObject) -> Unit): Map<String, String> {
        val archive = JSONObject(values.getValue(SAFETY_ARCHIVE_KEY))
        edit(archive)
        return values + (SAFETY_ARCHIVE_KEY to archive.toString())
    }

    @Test fun upgradeIsAdditiveExactAndIdempotent() {
        val upgraded = upgrade(initial)
        assertEquals(raw, upgraded[LEGACY_HISTORY_KEY])
        assertEquals(initial, mapOf(LEGACY_HISTORY_KEY to raw, "unrelated" to "keep"))
        assertEquals(1.25, inspectFoodState(upgraded).history!!.entries.single().servings, 0.0)
        assertEquals(upgraded, upgrade(upgraded))
        assertEquals(raw, inspectFoodState(upgraded).revisions.single { it.isBaseline }.raw)
    }

    @Test fun savesArchiveBeforeImagesAndRollbackRestoresExactFractionThenNewer() {
        val first = upgrade(initial)
        val original = revision(first, raw)
        val saved = save(first) { it.copy(targets = listOf(CalorieTarget(LocalDate.parse("2024-01-02"), 2000.0, null))) }
        val savedRaw = saved.getValue(LEGACY_HISTORY_KEY)
        assertEquals(1.25, CalorieHistory.parse(savedRaw).entries.single().servings, 0.0)
        assertFalse(JSONObject(savedRaw).has("recoverySnapshots"))
        val newer = revision(saved, savedRaw)
        val rolled = restore(saved, original)
        assertEquals(raw, rolled[LEGACY_HISTORY_KEY])
        assertEquals(savedRaw, restore(rolled, newer)[LEGACY_HISTORY_KEY])
        assertEquals(first[SAFETY_BASELINE_KEY], rolled[SAFETY_BASELINE_KEY])
    }

    @Test fun everyMutationKeepsItsBeforeImage() {
        var values = upgrade(initial)
        val seen = mutableListOf(raw)
        val operations: List<(CalorieHistory) -> CalorieHistory> = listOf(
            { it.copy(entries = emptyList()) },
            { it.copy(targets = listOf(CalorieTarget(LocalDate.parse("2024-01-03"), 1800.0, 90.0))) },
            { it.copy(targets = emptyList()) }
        )
        for (operation in operations) {
            values = save(values, transform = operation)
            seen += values.getValue(LEGACY_HISTORY_KEY)
        }
        for (kind in listOf(FoodWriteKind.Import, FoodWriteKind.BackupRestore)) {
            val source = """{"version":1,"entries":[],"targets":[],"source":"$kind"}"""
            values = save(values, kind, FoodImport(CalorieHistory.parse(source), source)) { it }
            assertTrue(inspectFoodState(values).revisions.any { it.raw == source })
            seen += values.getValue(LEGACY_HISTORY_KEY)
        }
        assertTrue(seen.all { before -> inspectFoodState(values).revisions.any { it.raw == before } })
        val archive = JSONObject(values.getValue(SAFETY_ARCHIVE_KEY))
        val kinds = archive.getJSONObject("events").let { events ->
            events.keys().asSequence().map { events.getJSONObject(it).getString("kind") }.toSet()
        }
        assertTrue(kinds.containsAll(setOf("save", "import", "backup_restore")))
    }

    @Test fun missingBaselineRestoresCompatibleEmptyWithoutRemovingKey() {
        val first = upgrade(emptyMap())
        val baseline = inspectFoodState(first).revisions.single { it.isBaseline }
        assertFalse(baseline.present)
        val changed = save(first) {
            it.copy(targets = listOf(CalorieTarget(LocalDate.parse("2024-01-01"), 1000.0, null)))
        }
        val restored = restore(changed, baseline.id)
        assertTrue(restored.containsKey(LEGACY_HISTORY_KEY))
        // Restoring the absent legacy baseline uses the compatible, pre-archive empty payload.
        assertEquals(CalorieHistory(archiveStatusExplicit = false),
            CalorieHistory.parse(restored.getValue(LEGACY_HISTORY_KEY)))
        assertEquals(first[SAFETY_BASELINE_KEY], restored[SAFETY_BASELINE_KEY])
    }

    @Test fun failedOperationsAndDiscardedPatchLeaveInputUnchanged() {
        val values = upgrade(initial)
        val snapshot = values.toMap()
        val failed = planFoodTransition(values, FoodCommand.Save(token(values), FoodWriteKind.Save, {
            throw IllegalArgumentException("synthetic failure")
        }))
        assertTrue(failed is FoodTransition.Blocked)
        assertTrue(planFoodTransition(values, FoodCommand.Save(token(values), FoodWriteKind.Save, { it })) is FoodTransition.Success)
        assertEquals(snapshot, values)
    }

    @Test fun invalidMetadataAndCurrentHistoryBlockWithoutPatches() {
        val good = upgrade(initial)
        val invalid = listOf(
            initial + (LEGACY_HISTORY_KEY to "{"),
            initial + (LEGACY_HISTORY_KEY to """{"version":99,"entries":[],"targets":[]}"""),
            good - SAFETY_LINKS_KEY,
            good + (SAFETY_ARCHIVE_KEY to "{"),
            good + (SAFETY_LINKS_KEY to """{"version":99,"sourceRevision":"missing","links":{}}"""),
            good + (SAFETY_BASELINE_KEY to "missing")
        )
        invalid.forEach { values ->
            val copy = values.toMap()
            assertTrue(planFoodTransition(values, FoodCommand.Upgrade) is FoodTransition.Blocked)
            assertEquals(copy, values)
        }
    }

    @Test fun staleTokensRejectRawAndSidecarChangesForSaveAndRestore() {
        val values = upgrade(initial)
        val oldToken = token(values)
        val id = revision(values, raw)
        val variants = listOf(
            values + (LEGACY_HISTORY_KEY to raw.replace("1.25", "1.50")),
            values - LEGACY_HISTORY_KEY,
            values + (SAFETY_ARCHIVE_KEY to (values.getValue(SAFETY_ARCHIVE_KEY) + " ")),
            values + (SAFETY_LINKS_KEY to (values.getValue(SAFETY_LINKS_KEY) + " "))
        )
        variants.forEach { changed ->
            assertTrue(planFoodTransition(changed, FoodCommand.Save(oldToken, FoodWriteKind.Save, { it })) is FoodTransition.Blocked)
            assertTrue(planFoodTransition(changed, FoodCommand.Restore(oldToken, id)) is FoodTransition.Blocked)
        }
    }

    @Test fun recoveryRoundTripUnionsArchivesWithoutReplacingLocalBaseline() {
        val foreign = save(upgrade(initial)) { it.copy(entries = emptyList()) }
        val bundleText = exportFoodRecovery(foreign)
        val bundle = parseFoodRecovery(bundleText)
        assertEquals(foreign[LEGACY_HISTORY_KEY], bundle.current.raw)
        val local = upgrade(emptyMap())
        val merged = save(local, FoodWriteKind.Import, FoodImport(CalorieHistory(), recoveryBundle = bundle)) { it }
        assertEquals(local[SAFETY_BASELINE_KEY], merged[SAFETY_BASELINE_KEY])
        assertTrue(inspectFoodState(merged).revisions.any { it.raw == raw })
        assertTrue(inspectFoodState(merged).revisions.any { it.raw == foreign[LEGACY_HISTORY_KEY] })
        assertEquals(foreign, foreign.toMap())
    }

    @Test fun embeddedSnapshotsRemainOpaqueAndRepeatedImportDoesNotNestArchives() {
        val opaque = """{"nested":{"value":"original"}}"""
        val embedded = JSONObject(raw).put("recoverySnapshots", JSONArray().put(
            JSONObject().put("id", "snapshot").put("origin", "legacy").put("originalJson", opaque)
        )).toString()
        var values = upgrade(mapOf(LEGACY_HISTORY_KEY to embedded))
        assertTrue(inspectFoodState(values).revisions.any { it.raw == opaque && !it.restorable })
        val source = FoodImport(CalorieHistory.parse(embedded), embedded)
        values = save(values, FoodWriteKind.Import, source) { it }
        val first = JSONObject(values.getValue(SAFETY_ARCHIVE_KEY)).getJSONObject("revisions").length()
        values = save(values, FoodWriteKind.Import, source) { it }
        assertEquals(first, JSONObject(values.getValue(SAFETY_ARCHIVE_KEY)).getJSONObject("revisions").length())
        assertEquals(opaque, inspectFoodState(values).revisions.first { it.raw == opaque }.raw)
    }

    @Test fun corruptedRevisionPayloadAndDigestAreRejected() {
        val values = upgrade(initial)
        val changedPayload = editArchive(values) { archive ->
            val revisions = archive.getJSONObject("revisions")
            val id = revisions.keys().next()
            revisions.getJSONObject(id).put("raw", raw + " ")
        }
        val changedDigest = editArchive(values) { archive ->
            val revisions = archive.getJSONObject("revisions")
            val id = revisions.keys().next()
            val revision = revisions.remove(id)
            revisions.put("0".repeat(64), revision)
        }
        assertUpgradeBlocked(changedPayload)
        assertUpgradeBlocked(changedDigest)
    }

    @Test fun danglingEventAndSnapshotRevisionReferencesAreRejected() {
        val saved = save(upgrade(initial)) { it.copy(entries = emptyList()) }
        val badEvent = editArchive(saved) { archive ->
            val events = archive.getJSONObject("events")
            events.getJSONObject(events.keys().next()).put("before", "0".repeat(64))
        }
        val snapshotRaw = JSONObject(raw).put("recoverySnapshots", JSONArray().put(
            JSONObject().put("id", "snapshot").put("origin", "legacy").put("originalJson", "{}")
        )).toString()
        val withSnapshot = upgrade(mapOf(LEGACY_HISTORY_KEY to snapshotRaw))
        val badSnapshot = editArchive(withSnapshot) { archive ->
            val snapshots = archive.getJSONObject("snapshots")
            snapshots.getJSONObject(snapshots.keys().next()).put("revision", "0".repeat(64))
        }
        assertUpgradeBlocked(badEvent)
        assertUpgradeBlocked(badSnapshot)
    }

    @Test fun conflictingHistoricalSnapshotIdsBlockImportWithoutWrites() {
        fun historyWithSnapshot(original: String): String =
            JSONObject(raw).put("recoverySnapshots", JSONArray().put(
                JSONObject().put("id", "shared").put("origin", "legacy").put("originalJson", original)
            )).toString()
        val values = upgrade(mapOf(LEGACY_HISTORY_KEY to historyWithSnapshot("{}")))
        val incomingRaw = historyWithSnapshot("""{"different":true}""")
        val incoming = FoodImport(CalorieHistory.parse(incomingRaw), incomingRaw)
        val before = values.toMap()
        val result = planFoodTransition(values, FoodCommand.Save(token(values), FoodWriteKind.Import, { it }, incoming))
        assertTrue(result is FoodTransition.Blocked)
        assertEquals(before, values)
    }

    @Test fun unsupportedAndRawOnlyBundlesBlockRestoreWithoutWrites() {
        val values = upgrade(initial)
        val id = revision(values, raw)
        val valid = JSONObject(exportFoodRecovery(values))
        val future = JSONObject(valid.toString()).put("version", 99).toString()
        val rawOnly = JSONObject().put("format", "chiron-food-recovery").put("version", 1)
            .put("rawOnly", JSONObject().put(LEGACY_HISTORY_KEY, raw)).toString()
        for (bundle in listOf(future, rawOnly)) {
            val before = values.toMap()
            val result = planFoodTransition(values, FoodCommand.Restore(token(values), id, bundle))
            assertTrue(result is FoodTransition.Blocked)
            assertEquals(before, values)
        }
    }

    @Test fun editorSaveRejectsExcessPrecisionWithoutWrites() {
        val values = upgrade(initial)
        val before = values.toMap()
        val result = planFoodTransition(values, FoodCommand.Save(token(values), FoodWriteKind.Save, { history ->
            val entry = history.entries.single()
            applyCalorieEditorSave(history, CalorieEditorSave(
                listOf(entry.copy(servings = 1.234)), setOf(entry.id)))
        }))
        assertTrue(result is FoodTransition.Blocked)
        assertEquals(before, values)
    }
}
