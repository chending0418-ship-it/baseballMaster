package cc.baseballmaster.scoring

import kotlinx.serialization.json.*
import kotlin.time.TimeSource

/** Host throughput check for a season with 1,000 independently sourced games.
 * Build the input and check the output outside the timed evaluation.
 */
fun main() {
    val summary = System.getenv("BM_FULL_SEASON") != "1"
    val sample = Json.parseToJsonElement(SEASON).jsonObject["games"]!!.jsonArray
    val request = buildJsonObject {
        put("version", 1)
        putJsonObject("query") {
            put("team", "B")
            if (summary) put("summaryOnly", true)
        }
        putJsonArray("games") {
            repeat(1_000) { index ->
                val source = JsonPrimitive("fixture-$index")
                val row = sample[if (index % 2 == 0) 0 else 2].jsonObject
                add(JsonObject(row + mapOf("id" to source, "source" to source)))
            }
        }
    }.toString()
    val engine = SeasonEngine()
    val timings = mutableListOf<Long>()
    var reference: String? = null
    repeat(33) { iteration ->
        val start = TimeSource.Monotonic.markNow()
        val output = engine.evaluate(request)
        val micros = start.elapsedNow().inWholeMicroseconds
        if (reference == null) {
            reference = output
            val result = Json.parseToJsonElement(output).jsonObject["result"]!!.jsonObject
            check(result["ids"]!!.jsonArray.size == 1000)
            check(result["wins"]!!.jsonPrimitive.int == 500 && result["runs"]!!.jsonPrimitive.int == 3500)
            check(result["totals"]!!.jsonObject["average"]!!.jsonPrimitive.content == ".250")
            val batter = result["players"]!!.jsonArray.first { it.jsonObject["id"] == JsonPrimitive("B7") }.jsonObject
            check(batter["average"]!!.jsonPrimitive.content == ".400" && batter["ids"]!!.jsonArray.size == 1000)
            check(batter["lines"]!!.jsonArray.size == if (summary) 0 else 1000)
        } else check(output == reference)
        if (iteration >= 3) timings.add(micros)
    }
    val sorted = timings.sorted()
    println("BM_BENCH " + buildJsonObject {
        put("summaryOnly", summary)
        put("games", 1000)
        put("warmups", 3)
        put("inputBytes", request.encodeToByteArray().size)
        put("outputBytes", reference!!.encodeToByteArray().size)
        put("medianUs", (sorted[14] + sorted[15]) / 2.0)
        put("p95Us", sorted[28])
        put("measurementsUs", JsonArray(timings.map(::JsonPrimitive)))
    })
}
