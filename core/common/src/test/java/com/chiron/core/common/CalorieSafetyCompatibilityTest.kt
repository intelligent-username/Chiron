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
        val reconciled = upgrade(returned)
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
