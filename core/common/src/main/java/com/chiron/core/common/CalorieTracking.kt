package com.chiron.core.common

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil

data class CalorieEntry(
    val id: String,
    val date: LocalDate,
    val name: String,
    val caloriesPerServing: Double,
    val proteinPerServing: Double,
    val servings: Double,
    val description: String = "",
    val foodId: String? = null
) {
    init {
        require(id.isNotBlank())
        require(foodId == null || foodId.isNotBlank())
        require(caloriesPerServing.isFinite() && caloriesPerServing >= 0)
        require(proteinPerServing.isFinite() && proteinPerServing >= 0)
        require(servings.isFinite() && servings > 0)
        require((caloriesPerServing * servings).isFinite() && (proteinPerServing * servings).isFinite())
    }
    val calories: Double get() = caloriesPerServing * servings
    val protein: Double get() = proteinPerServing * servings
}

fun foodNameKey(name: String): String =
    name.filterNot { it.isWhitespace() || Character.isSpaceChar(it) }.lowercase(Locale.ROOT)

fun sameFoodNutrition(first: CalorieEntry, second: CalorieEntry): Boolean =
    first.caloriesPerServing == second.caloriesPerServing &&
        first.proteinPerServing == second.proteinPerServing

fun sameFoodDetails(first: CalorieEntry, second: CalorieEntry): Boolean =
    first.description == second.description && sameFoodNutrition(first, second)

data class FoodNutritionConflict(
    val nameKey: String,
    val variants: List<List<CalorieEntry>>
)

fun foodNutritionConflicts(entries: List<CalorieEntry>): List<FoodNutritionConflict> =
    entries.filter { foodNameKey(it.name).isNotEmpty() && !isImportedDailyTotal(it) }
        .groupBy { foodNameKey(it.name) }
        .mapNotNull { (nameKey, group) ->
            val variants = group.groupBy {
                Pair(
                    if (it.caloriesPerServing == 0.0) 0.0 else it.caloriesPerServing,
                    if (it.proteinPerServing == 0.0) 0.0 else it.proteinPerServing
                )
            }.values.map { variant ->
                variant.sortedWith(compareBy<CalorieEntry> { it.date }.thenBy { it.id })
            }.sortedWith(compareBy<List<CalorieEntry>> { it.first().caloriesPerServing }
                .thenBy { it.first().proteinPerServing })
            if (variants.size > 1) FoodNutritionConflict(nameKey, variants) else null
        }.sortedBy { it.nameKey }

fun foodNutritionConflicts(history: CalorieHistory): List<FoodNutritionConflict> =
    foodNutritionConflicts(history.entries.filter { it.foodId !in history.archivedFoodIds })

fun conflictingFoodNames(entries: List<CalorieEntry>): Set<String> =
    foodNutritionConflicts(entries).mapTo(linkedSetOf()) { it.nameKey }

private fun isImportedDailyTotal(entry: CalorieEntry): Boolean =
    foodNameKey(entry.name) == "dailytotal" && entry.id == UUID.nameUUIDFromBytes(
        "chiron:nutrition-notebook:${entry.date}".toByteArray(Charsets.UTF_8)
    ).toString()

fun roundedServings(entry: CalorieEntry): Double {
    val rounded = ceil(entry.servings)
    require(rounded.isFinite() && rounded >= 1.0 && rounded + 1.0 > rounded)
    require((entry.caloriesPerServing * rounded).isFinite())
    require((entry.proteinPerServing * rounded).isFinite())
    return rounded
}

fun changeWholeServings(servings: Double, delta: Int): Double {
    return changeDecimalServings(servings, delta)
}

fun requireDecimalServings(servings: Double) {
    require(servings.isFinite() && servings >= 0.01 &&
        BigDecimal.valueOf(servings).stripTrailingZeros().scale() <= 2) {
        "Servings must be at least 0.01 with at most two decimal places"
    }
}

fun changeDecimalServings(servings: Double, delta: Int): Double {
    require(servings.isFinite() && servings >= 0.0)
    require(delta == -1 || delta == 1)
    val value = BigDecimal.valueOf(servings).add(BigDecimal.valueOf(delta.toLong()))
    if (value < BigDecimal.valueOf(0.01)) return 0.0
    val result = value.toDouble()
    require(result.isFinite() && BigDecimal.valueOf(result).compareTo(value) == 0 && result != servings)
    return result
}

data class CalorieRecoverySnapshot(val id: String, val origin: String, val originalJson: String) {
    init {
        require(id.isNotBlank() && origin.isNotBlank())
        JSONObject(originalJson)
    }
}

fun rankFoodSearch(foods: List<CalorieEntry>, query: String): List<CalorieEntry> {
    val key = foodNameKey(query)
    if (key.isEmpty()) return foods
    val queryGrams = key.windowed(2).toSet()
    return foods.mapNotNull { food ->
        val name = foodNameKey(food.name)
        if (name.isEmpty()) return@mapNotNull null
        val priority = when {
            name == key -> 3
            name.startsWith(key) -> 2
            name.contains(key) -> 1
            else -> 0
        }
        val nameGrams = name.windowed(2).toSet()
        val overlap = queryGrams.intersect(nameGrams).size
        val union = queryGrams.size + nameGrams.size - overlap
        val similarity = if (union == 0) 0.0 else overlap.toDouble() / union
        if (priority == 0 && (key.length < 3 || similarity < 0.2)) null
        else Triple(food, priority, similarity)
    }.sortedWith(compareByDescending<Triple<CalorieEntry, Int, Double>> { it.second }
        .thenByDescending { it.third }.thenBy { foodNameKey(it.first.name) }
        .thenBy { it.first.foodId })
        .map { it.first }
}

fun foodSuggestions(history: List<CalorieEntry>, query: String): List<CalorieEntry> {
    if (foodNameKey(query).isEmpty()) return emptyList()
    val variants = history.asSequence()
        .filter { foodNameKey(it.name).isNotEmpty() && it.name != "Daily total" }
        .groupBy { listOf(foodNameKey(it.name), it.foodId, it.description,
            it.caloriesPerServing, it.proteinPerServing) }
        .values.map { entries ->
            entries.maxWithOrNull(compareBy<CalorieEntry> { it.date }.thenBy { it.id })!!
        }
    return rankFoodSearch(variants, query)
}

fun foodSuggestions(history: CalorieHistory, query: String): List<CalorieEntry> =
    foodSuggestions(history.entries.filter { it.foodId !in history.archivedFoodIds }, query)

data class CalorieTarget(val date: LocalDate, val calories: Double?, val protein: Double?) {
    init {
        require(calories == null || calories.isFinite() && calories > 0)
        require(protein == null || protein.isFinite() && protein > 0)
    }
}

data class CalorieHistory(
    val entries: List<CalorieEntry> = emptyList(),
    val targets: List<CalorieTarget> = emptyList(),
    val recoverySnapshots: List<CalorieRecoverySnapshot> = emptyList(),
    val archivedFoodIds: Set<String> = emptySet(),
    val archiveStatusExplicit: Boolean = true
) {
    init {
        require(archivedFoodIds.all { it.isNotBlank() })
        require(archiveStatusExplicit || archivedFoodIds.isEmpty())
    }
    fun targetFor(date: LocalDate): CalorieTarget? = targets.filter { it.date <= date }.maxByOrNull { it.date }
    fun globalTarget(): CalorieTarget? = targets.maxByOrNull { it.date }

    fun toJson(): String = JSONObject().apply {
        put("version", 1)
        if (archiveStatusExplicit) put("archivedFoodIds", JSONArray().apply {
            archivedFoodIds.sorted().forEach { put(it) }
        })
        put("entries", JSONArray().apply {
            entries.forEach { entry ->
                put(JSONObject().put("id", entry.id).put("date", entry.date.toString())
                    .put("name", entry.name).put("calories", entry.caloriesPerServing)
                    .put("protein", entry.proteinPerServing).put("servings", entry.servings)
                    .put("description", entry.description).apply {
                        entry.foodId?.let { put("foodId", it) }
                    })
            }
        })
        put("targets", JSONArray().apply {
            targets.forEach { target ->
                put(JSONObject().put("date", target.date.toString())
                    .put("calories", target.calories ?: JSONObject.NULL)
                    .put("protein", target.protein ?: JSONObject.NULL))
            }
        })
        if (recoverySnapshots.isNotEmpty()) put("recoverySnapshots", JSONArray().apply {
            recoverySnapshots.forEach { snapshot ->
                put(JSONObject().put("id", snapshot.id).put("origin", snapshot.origin)
                    .put("originalJson", snapshot.originalJson))
            }
        })
    }.toString()

    companion object {
        fun parse(text: String): CalorieHistory {
            val json = JSONObject(text.trim().removePrefix("\uFEFF").trim())
            require(json.get("version") is Number && json.get("version").toString() == "1") {
                "Unsupported calorie history version"
            }
            val entries = json.getJSONArray("entries")
            val targets = json.getJSONArray("targets")
            val result = CalorieHistory(
                entries = (0 until entries.length()).map {
                    val row = entries.getJSONObject(it)
                    require(listOf("id", "date", "name").all { key -> row.get(key) is String })
                    require(listOf("calories", "protein", "servings").all { key -> row.get(key) is Number })
                    require(!row.has("description") || row.get("description") is String)
                    CalorieEntry(row.getString("id"), LocalDate.parse(row.getString("date")),
                        row.getString("name"), row.getDouble("calories"), row.getDouble("protein"),
                         row.getDouble("servings"), row.optString("description", ""),
                         parseFoodId(row))
                },
                targets = (0 until targets.length()).map {
                    val row = targets.getJSONObject(it)
                    require(row.get("date") is String)
                    require(listOf("calories", "protein").all { key ->
                        row.has(key) && (row.isNull(key) || row.get(key) is Number)
                    })
                    CalorieTarget(LocalDate.parse(row.getString("date")),
                        if (row.isNull("calories")) null else row.getDouble("calories"),
                        if (row.isNull("protein")) null else row.getDouble("protein"))
                },
                recoverySnapshots = parseSnapshots(json),
                archivedFoodIds = parseArchivedFoodIds(json),
                archiveStatusExplicit = json.has("archivedFoodIds")
            )
            require(result.entries.map { it.id }.distinct().size == result.entries.size) { "Duplicate calorie entry IDs" }
            require(result.targets.map { it.date }.distinct().size == result.targets.size) { "Duplicate target dates" }
            require(result.recoverySnapshots.map { it.id }.distinct().size == result.recoverySnapshots.size) {
                "Duplicate recovery snapshot IDs"
            }
            return result
        }

        private fun parseArchivedFoodIds(json: JSONObject): Set<String> {
            if (!json.has("archivedFoodIds")) return emptySet()
            val array = json.getJSONArray("archivedFoodIds")
            val ids = (0 until array.length()).map {
                val value = array.get(it)
                require(value is String && value.isNotBlank()) { "Invalid archived food ID" }
                value
            }
            require(ids.distinct().size == ids.size) { "Duplicate archived food IDs" }
            return ids.toSet()
        }

        private fun parseFoodId(row: JSONObject): String? {
            if (!row.has("foodId") || row.isNull("foodId")) return null
            val value = row.get("foodId")
            require(value is String && value.isNotBlank())
            return value
        }

        private fun parseSnapshots(json: JSONObject): List<CalorieRecoverySnapshot> {
            if (!json.has("recoverySnapshots")) return emptyList()
            val snapshots = json.getJSONArray("recoverySnapshots")
            return (0 until snapshots.length()).map {
                val row = snapshots.getJSONObject(it)
                val id = row.get("id")
                val origin = row.get("origin")
                val originalJson = row.get("originalJson")
                require(id is String && origin is String && originalJson is String)
                CalorieRecoverySnapshot(id, origin, originalJson)
            }
        }
    }
}
