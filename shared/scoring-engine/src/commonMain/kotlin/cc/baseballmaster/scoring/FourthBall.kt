package cc.baseballmaster.scoring

import kotlinx.serialization.json.*

private data class Walk(
    val bases: List<String?>,
    val scored: List<String>,
    val rbi: Int,
    val wildPitch: Boolean,
    val passedBall: Boolean
)

// This slice supports bases loaded and the 3-ball count only. The original runner
// index (0 = batter) is retained across both forced and additional advances.
private fun resolveWalk(people: List<String>, operation: JsonObject): Walk {
    val cause = operation.optionalId("pitchCase")
    if (cause != null && cause != "fourthBallWP" && cause != "fourthBallPB")
        reject("UNSUPPORTED_RULING")
    val moves = operation["pitchAdvances"]?.jsonArray.orEmpty()
    require(moves.isEmpty() || cause != null)
    require(moves.size <= 8 && moves.size % 2 == 0)
    val forced = people.indices.map { it + 1 }
    val destinations = forced.toMutableList()
    val seen = mutableSetOf<Int>()
    for (pair in moves.chunked(2)) {
        val origin = pair[0].integer()
        val destination = pair[1].integer()
        require(origin in people.indices && seen.add(origin))
        require(destination > forced[origin] && destination <= 4)
        destinations[origin] = destination
    }
    require(destinations.zipWithNext().all { (behind, ahead) -> ahead == 4 || behind < ahead })
    val bases = MutableList<String?>(3) { null }
    val scored = mutableListOf<String>()
    for (origin in people.indices.reversed()) {
        val destination = destinations[origin]
        if (destination == 4) scored += people[origin] else bases[destination - 1] = people[origin]
    }
    return Walk(
        bases, scored, forced.count { it == 4 },
        moves.isNotEmpty() && cause == "fourthBallWP",
        moves.isNotEmpty() && cause == "fourthBallPB"
    )
}

private fun step(id: String, walk: Walk, strikes: Int) = buildJsonObject {
    put("id", id)
    put("pitches", 1 + strikes)
    put("plateAppearances", 1)
    put("walks", 1)
    put("rbi", walk.rbi)
    put("runs", walk.scored.size)
    put("wp", if (walk.wildPitch) 1 else 0)
    put("pb", if (walk.passedBall) 1 else 0)
    put("balls", 0)
    put("strikes", strikes)
    putJsonArray("bases") { walk.bases.forEach { add(JsonPrimitive(it)) } }
    putJsonArray("scored") { walk.scored.forEach { add(it) } }
}

// Re-evaluate an edited ruling from the original checkpoint. History actions
// select an effective outcome, never an additional pitch or plate appearance.
internal fun replayFourthBall(request: JsonObject): JsonObject {
    request.only("version", "kind", "start", "operations")
    val start = request.field("start").jsonObject
    start.only("balls", "strikes", "bases", "batter")
    val runners = start.field("bases").jsonArray.map { it.identifier() }
    if (start.integer("balls") != 3 || start.integer("strikes") !in 0..2 || runners.size != 3)
        reject("UNSUPPORTED_CHECKPOINT")
    val people = listOf(start.id("batter")) + runners
    require(people.toSet().size == people.size)
    val operations = request.field("operations").jsonArray
    require(operations.size in 1..64)
    val seen = mutableSetOf<String>()
    val effective = mutableListOf<Pair<String, Walk>>()
    val steps = mutableListOf<JsonObject>()
    var strikes = 0
    for (entry in operations) {
        val operation = entry.jsonObject
        val id = operation.id("id")
        if (!seen.add(id)) reject("DUPLICATE_ID")
        when (operation.id("type")) {
            "ball" -> {
                operation.only("id", "type", "pitchCase", "pitchAdvances")
                require(effective.isEmpty())
                effective += id to resolveWalk(people, operation)
            }
            "correct" -> {
                operation.only("id", "type", "target", "pitchCase", "pitchAdvances")
                if (operation.id("target") != effective.firstOrNull()?.first) reject("HISTORY_CONFLICT")
                effective += id to resolveWalk(people, operation)
            }
            "revert" -> {
                operation.only("id", "type", "target")
                if (effective.size <= 1 || operation.id("target") != effective.last().first)
                    reject("HISTORY_CONFLICT")
                effective.removeAt(effective.lastIndex)
            }
            "calledStrike" -> {
                operation.only("id", "type")
                require(effective.isNotEmpty() && strikes == 0)
                strikes++
            }
            else -> reject("UNSUPPORTED_OPERATION")
        }
        steps += step(id, effective.last().second, strikes)
    }
    return buildJsonObject { put("steps", JsonArray(steps)) }
}
