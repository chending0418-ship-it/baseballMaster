package cc.baseballmaster.scoring

import kotlinx.serialization.json.*

// These are the countable values on the two native game snapshots. Omitted
// counters stay unknown. Derived rates are never added or averaged by game.
private val battingKeys = setOf("plateAppearances", "atBats", "runs", "hits", "doubles", "triples", "homeRuns",
    "runsBattedIn", "walks", "hitByPitch", "strikeouts", "stolenBases", "caughtStealing", "sacrifices")
private val pitchingKeys = setOf("outsRecorded", "battersFaced", "hits", "runs", "earnedRuns", "walks",
    "hitByPitch", "strikeouts", "wildPitches", "pitches", "strikes")
private val fieldingKeys = setOf("putouts", "assists", "errors", "doublePlays", "catcherCaughtStealing", "passedBalls")

private class Counters(val keys: Set<String>) {
    private val sums = mutableMapOf<String, Long>()
    private val samples = mutableMapOf<String, Int>()
    private var rows = 0
    private var lastSource: String? = null
    var games = 0
        private set

    fun add(source: String, values: JsonObject?) {
        if (values.isNullOrEmpty()) return
        var seen = false
        for ((key, value) in values) {
            if (key !in keys) reject("UNSUPPORTED_FIELD")
            if (value is JsonNull) continue
            val count = value.integer()
            require(count in 0..1_000_000)
            sums[key] = (sums[key] ?: 0) + count
            samples[key] = (samples[key] ?: 0) + 1
            seen = true
        }
        if (!seen) return
        rows++
        if (lastSource != source) {
            games++
            lastSource = source
        }
    }

    fun raw(): JsonObject = buildJsonObject { for ((key, n) in sums) put(key, n) }

    // Do not divide a partial numerator by a complete denominator.
    operator fun get(key: String): Long? = sums[key]?.takeIf { samples[key] == rows }
}

private data class Rate(val top: Long, val bottom: Long) {
    fun text(): String? {
        if (bottom == 0L) return null
        val n = (top * 1000 + bottom / 2) / bottom
        return (if (n < 1000) "" else (n / 1000).toString()) + "." + (n % 1000).toString().padStart(3, '0')
    }

    // Bound input before multiplying. OPS is rounded once, after adding OBP and SLG.
    operator fun plus(other: Rate): Rate? {
        if (maxOf(top, bottom, other.top, other.bottom) > 60_000_000L) return null
        return Rate(top * other.bottom + other.top * bottom, bottom * other.bottom)
    }
}

internal class SeasonMetrics {
    private val batting = Counters(battingKeys)
    private val pitching = Counters(pitchingKeys)
    private val fielding = Counters(fieldingKeys)

    fun add(source: String, player: JsonObject) {
        val bat = player["batting"]?.jsonObject
        if (bat != null && bat["hits"] != null && bat["atBats"] != null) {
            val hits = bat.integer("hits")
            require(hits <= bat.integer("atBats"))
            require(listOf("doubles", "triples", "homeRuns").sumOf { bat[it]?.integer()?.toLong() ?: 0 } <= hits)
        }
        batting.add(source, bat)
        pitching.add(source, player["pitching"]?.jsonObject)
        fielding.add(source, player["fielding"]?.jsonObject)
    }

    private fun average(): Rate? {
        return Rate(batting["hits"] ?: return null, batting["atBats"] ?: return null)
    }

    private fun onBase(): Rate? {
        val free = (batting["walks"] ?: return null) + (batting["hitByPitch"] ?: return null)
        return Rate((batting["hits"] ?: return null) + free,
            (batting["atBats"] ?: return null) + free + (batting["sacrifices"] ?: return null))
    }

    private fun slugging(): Rate? {
        val hits = batting["hits"] ?: return null
        val doubles = batting["doubles"] ?: return null
        val triples = batting["triples"] ?: return null
        val homers = batting["homeRuns"] ?: return null
        return Rate(hits + doubles + 2 * triples + 3 * homers, batting["atBats"] ?: return null)
    }

    private fun percentage(): Rate? {
        val made = (fielding["putouts"] ?: return null) + (fielding["assists"] ?: return null)
        return Rate(made, made + (fielding["errors"] ?: return null))
    }

    fun values(): JsonObject = buildJsonObject {
        put("batting", batting.raw())
        put("pitching", pitching.raw())
        put("fielding", fielding.raw())
        putJsonObject("coverage") {
            put("batting", batting.games)
            put("pitching", pitching.games)
            put("fielding", fielding.games)
        }
        val obp = onBase()
        val slg = slugging()
        put("average", average()?.text())
        put("onBasePercentage", obp?.text())
        put("slugging", slg?.text())
        put("ops", if (obp != null && slg != null) (obp + slg)?.text() else null)
        put("innings", pitching["outsRecorded"]?.let { (it / 3).toString() + "." + it % 3 })
        put("fieldingPercentage", percentage()?.text())
    }
}

internal class SeasonPlayer(private val id: String, private val includeDetails: Boolean) {
    private val metrics = SeasonMetrics()
    private val sources = linkedSetOf<String>()
    private val lines = mutableListOf<JsonObject>()
    private val points = mutableListOf<JsonObject>()
    private var name = ""
    private var number = ""

    fun add(source: String, player: JsonObject) {
        if (!sources.add(source)) reject("PLAYER_CONFLICT")
        if (name.isEmpty()) name = player.textOrEmpty("name")
        if (number.isEmpty()) number = player.textOrEmpty("number")
        metrics.add(source, player)
        if (!includeDetails) return
        val single = SeasonMetrics().apply { add(source, player) }.values()
        lines += JsonObject(single + ("source" to JsonPrimitive(source)))
        for (item in player["points"]?.jsonArray.orEmpty()) {
            val point = item.jsonObject
            point.only("x", "y", "label")
            for (key in listOf("x", "y")) {
                val coordinate = point.field(key).jsonPrimitive
                require(!coordinate.isString && coordinate.double in 0.0..1.0)
            }
            point.id("label")
            points += JsonObject(point + ("source" to JsonPrimitive(source)))
        }
    }

    fun result(): JsonObject = buildJsonObject {
        put("id", id)
        put("name", name)
        put("number", number)
        put("games", sources.size)
        put("ids", sources.strings())
        put("lines", JsonArray(lines))
        put("points", JsonArray(points))
        for ((key, value) in metrics.values()) put(key, value)
    }
}
