package com.chiron.core.common

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CalorieSafetyCompatibilityTest {
    private val raw = """{"version":1,"entries":[{"id":"a","date":"2024-01-02","name":"Oats","calories":100,"protein":5,"servings":1.5,"description":"plain","foodId":"linked"},{"id":"b","date":"2024-01-02","name":"Rice","calories":120,"protein":3,"servings":1,"description":"","foodId":"rice"}],"targets":[]}"""
    private fun apply(values: Map<String, String>, command: FoodCommand): Map<String, String> =
        values + (planFoodTransition(values, command) as FoodTransition.Success).writes
    private fun upgrade(values: Map<String, String>) = apply(values, FoodCommand.Upgrade)
    private fun token(values: Map<String, String>) = requireNotNull(inspectFoodState(values).token)

    private fun oldReader(text: String): Pair<List<String>, Int> {
        val json = JSONObject(text)
        require(json.getInt("version") == 1)
        val entries = json.getJSONArray("entries")
        return (0 until entries.length()).map { entries.getJSONObject(it).getString("id") } to
            json.getJSONArray("targets").length()
    }

    private fun oldWriter(text: String): JSONObject {
        val source = JSONObject(text)
        val entries = source.getJSONArray("entries")
        val rebuilt = JSONArray()
        for (index in 0 until entries.length()) {
            val row = entries.getJSONObject(index)
            val clean = JSONObject()
            listOf("id", "date", "name", "calories", "protein", "servings", "description").forEach {
                if (row.has(it)) clean.put(it, row.get(it))
            }
            rebuilt.put(clean)
        }
        return JSONObject().put("version", 1).put("entries", rebuilt)
            .put("targets", source.getJSONArray("targets"))
    }

    @Test fun oldReaderUnderstandsOriginalSaveAndExactRollback() {
        val first = upgrade(mapOf(LEGACY_HISTORY_KEY to raw))
        val saved = apply(first, FoodCommand.Save(token(first), FoodWriteKind.Save, { it }))
        assertEquals(listOf("a", "b"), oldReader(raw).first)
        assertEquals(listOf("a", "b"), oldReader(saved.getValue(LEGACY_HISTORY_KEY)).first)
        val baseline = inspectFoodState(saved).revisions.single { it.isBaseline }.id
        val restored = apply(saved, FoodCommand.Restore(token(saved), baseline))
        assertEquals(raw, restored[LEGACY_HISTORY_KEY])
        assertEquals(listOf("a", "b"), oldReader(restored.getValue(LEGACY_HISTORY_KEY)).first)
    }

    @Test fun oldWriterChangesRemainAuthoritativeAndExactLinksReattach() {
        val first = upgrade(mapOf(LEGACY_HISTORY_KEY to raw))
        val old = oldWriter(raw)
        val rows = old.getJSONArray("entries")
        rows.remove(1)
        rows.put(JSONObject().put("id", "c").put("date", "2024-01-03").put("name", "Pear")
            .put("calories", 40).put("protein", 1).put("servings", 3).put("description", ""))
        old.getJSONArray("targets").put(JSONObject().put("date", "2024-01-03")
            .put("calories", 1900).put("protein", JSONObject.NULL))
        val oldRaw = old.toString()
        val returned = first + (LEGACY_HISTORY_KEY to oldRaw)
        val oldToken = token(returned)
        val reconciled = upgrade(returned)
        assertNotEquals(oldToken, token(reconciled))
        assertTrue(planFoodTransition(reconciled, FoodCommand.Save(oldToken, FoodWriteKind.Save, { it }))
            is FoodTransition.Blocked)
        assertTrue(planFoodTransition(reconciled, FoodCommand.Restore(oldToken,
            inspectFoodState(reconciled).revisions.single { it.isBaseline }.id)) is FoodTransition.Blocked)
        assertEquals(oldRaw, reconciled[LEGACY_HISTORY_KEY])
        val history = inspectFoodState(reconciled).history!!
        assertEquals(setOf("a", "c"), history.entries.map { it.id }.toSet())
        assertEquals("linked", history.entries.first { it.id == "a" }.foodId)
        assertEquals(3.0, history.entries.first { it.id == "c" }.servings, 0.0)
        assertEquals(1, history.targets.size)
        assertTrue(inspectFoodState(reconciled).revisions.any { it.raw == oldRaw })
        assertEquals(first[SAFETY_BASELINE_KEY], reconciled[SAFETY_BASELINE_KEY])
    }

    @Test fun changedDetailsOrFractionNeverReuseStaleLink() {
        val first = upgrade(mapOf(LEGACY_HISTORY_KEY to raw))
        for ((field, value) in listOf("description" to "changed", "servings" to 1.75)) {
            val old = oldWriter(raw)
            old.getJSONArray("entries").getJSONObject(0).put(field, value)
            val returned = upgrade(first + (LEGACY_HISTORY_KEY to old.toString()))
            val entry = inspectFoodState(returned).history!!.entries.first { it.id == "a" }
            assertNotEquals("linked", entry.foodId)
        }
    }

    @Test fun legacyRewritePreservesArchivedIdentityAndRecovery() {
        val original = JSONObject(raw).put("archivedFoodIds", JSONArray().put("linked").put("orphan"))
        val first = upgrade(mapOf(LEGACY_HISTORY_KEY to original.toString()))
        val old = oldWriter(original.toString())
        old.getJSONArray("entries").getJSONObject(1).put("servings", 2)
        val oldRaw = old.toString()
        val returned = first + (LEGACY_HISTORY_KEY to oldRaw)
        val reconciled = upgrade(returned)
        assertEquals(setOf("linked", "orphan"),
            CalorieHistory.parse(reconciled.getValue(LEGACY_HISTORY_KEY)).archivedFoodIds)
        val history = inspectFoodState(reconciled).history!!
        assertEquals(setOf("linked", "orphan"), history.archivedFoodIds)
        assertEquals("linked", history.entries.first { it.id == "a" }.foodId)
        assertEquals(2.0, history.entries.first { it.id == "b" }.servings, 0.0)
        assertTrue(inspectFoodState(reconciled).revisions.any { it.raw == oldRaw })
        assertEquals(history, projectFoodRecovery(parseFoodRecovery(exportFoodRecovery(reconciled))))
        assertEquals(reconciled, upgrade(reconciled))
    }

    @Test fun ambiguousLegacyArchiveChangesBlockWithoutWrites() {
        val original = JSONObject(raw).put("archivedFoodIds", JSONArray().put("linked"))
        val first = upgrade(mapOf(LEGACY_HISTORY_KEY to original.toString()))
        for (field in listOf("servings", "name")) {
            val old = oldWriter(original.toString())
            old.getJSONArray("entries").getJSONObject(0).put(field, if (field == "name") "Other" else 2)
            val returned = first + (LEGACY_HISTORY_KEY to old.toString())
            val before = returned.toMap()
            assertTrue(planFoodTransition(returned, FoodCommand.Upgrade) is FoodTransition.Blocked)
            assertEquals(before, returned)
        }
        val old = oldWriter(original.toString())
        val duplicate = JSONObject(old.getJSONArray("entries").getJSONObject(0).toString()).put("id", "new")
        old.getJSONArray("entries").put(duplicate)
        val returned = first + (LEGACY_HISTORY_KEY to old.toString())
        assertTrue(planFoodTransition(returned, FoodCommand.Upgrade) is FoodTransition.Blocked)
        assertTrue(JSONObject(exportFoodRecovery(returned)).has("rawOnly"))
    }

    @Test fun legacyDeletionOfArchivedRowBlocksWithoutWrites() {
        val original = JSONObject(raw).put("archivedFoodIds", JSONArray().put("linked"))
        val first = upgrade(mapOf(LEGACY_HISTORY_KEY to original.toString()))
        val old = oldWriter(original.toString())
        old.getJSONArray("entries").remove(0)
        val returned = first + (LEGACY_HISTORY_KEY to old.toString())
        val before = returned.toMap()
        assertTrue(planFoodTransition(returned, FoodCommand.Upgrade) is FoodTransition.Blocked)
        assertEquals(before, returned)
        assertNotNull(inspectFoodState(returned).token)
    }

    @Test fun restoringUnlinkedArchiveRevisionArchivesUnverifiableFoods() {
        val original = JSONObject(raw).put("archivedFoodIds", JSONArray().put("linked"))
        val first = upgrade(mapOf(LEGACY_HISTORY_KEY to original.toString()))
        val unlinked = oldWriter(original.toString()).put("archivedFoodIds", JSONArray().put("linked"))
        val values = upgrade(first + (LEGACY_HISTORY_KEY to unlinked.toString()))
        val revision = inspectFoodState(values).revisions.single { it.isCurrent }.id
        val restored = apply(values, FoodCommand.Restore(token(values), revision))
        assertEquals("linked", inspectFoodState(restored).history!!.entries.first { it.id == "a" }.foodId)
        assertEquals(setOf("linked"), inspectFoodState(restored).history!!.archivedFoodIds)
        val saved = apply(restored, FoodCommand.Save(token(restored), FoodWriteKind.Save, { it }))
        val recovered = apply(saved, FoodCommand.Restore(token(saved), revision))
        val history = inspectFoodState(recovered).history!!
        assertEquals(listOf("a", "b"), history.entries.map { it.id })
        assertTrue(history.entries.filter { it.name.isNotBlank() }.all { it.foodId in history.archivedFoodIds })
        assertTrue(inspectFoodState(recovered).revisions.any { it.id == revision })
    }

    @Test fun ambiguousLegacyHistoryAllowsIntentionalExplicitRevisionRecovery() {
        val original = JSONObject(raw).put("archivedFoodIds", JSONArray().put("linked").put("orphan"))
        val first = upgrade(mapOf(LEGACY_HISTORY_KEY to original.toString()))
        val old = oldWriter(original.toString())
        old.getJSONArray("entries").getJSONObject(0).put("servings", 2)
        val oldRaw = old.toString()
        val returned = first + (LEGACY_HISTORY_KEY to oldRaw)
        val state = inspectFoodState(returned)
        assertNotNull(state.error)
        assertNull(state.history)
        val revision = state.revisions.single { it.isBaseline }
        assertTrue(revision.restorable)
        assertTrue(state.revisions.single { it.isCurrent }.restorable)
        val currentId = state.revisions.single { it.isCurrent }.id
        val recoveredCurrent = apply(returned, FoodCommand.Restore(token(returned), currentId))
        val recoveredHistory = inspectFoodState(recoveredCurrent).history!!
        assertTrue(recoveredHistory.entries.filter { it.name.isNotBlank() }
            .all { it.foodId in recoveredHistory.archivedFoodIds })
        assertTrue(inspectFoodState(recoveredCurrent).revisions.any { it.raw == oldRaw })
        assertTrue(planFoodTransition(returned, FoodCommand.Save(token(returned), FoodWriteKind.Save, { it })) is FoodTransition.Blocked)
        assertTrue(planFoodTransition(returned, FoodCommand.Restore("stale", revision.id)) is FoodTransition.Blocked)
        val restored = apply(returned, FoodCommand.Restore(token(returned), revision.id))
        val recovered = inspectFoodState(restored)
        assertNull(recovered.error)
        assertEquals(setOf("linked", "orphan"), recovered.history!!.archivedFoodIds)
        assertTrue(recovered.revisions.any { it.raw == oldRaw })
        assertEquals(original.toString(), restored[LEGACY_HISTORY_KEY])
        assertEquals(returned[LEGACY_HISTORY_KEY], oldRaw)
    }

    @Test fun oldBackupStripsSafetyMetadataWhileRowsRemainReadable() {
        val values = upgrade(mapOf(LEGACY_HISTORY_KEY to raw))
        val backup = JSONObject().put("version", 1)
            .put("calorie_history", JSONObject(raw))
            .put("calorie_safety", JSONObject(exportFoodRecovery(values)))
        val stripped = JSONObject().put("version", backup.getInt("version"))
            .put("calorie_history", oldWriter(backup.getJSONObject("calorie_history").toString()))
        assertEquals(listOf("a", "b"), oldReader(stripped.getJSONObject("calorie_history").toString()).first)
        assertFalse(stripped.has("calorie_safety"))
        assertFalse(stripped.getJSONObject("calorie_history").has("recoverySnapshots"))
    }
}
