package cc.baseballmaster.scoring.rules

import kotlinx.serialization.json.*
import kotlin.test.assertEquals

internal expect fun fixtureText(path: String): String

internal const val GAME_START = 1_790_000_000_001L

/** Standard non-DH starters, ordered exactly as in the synthetic Android drills. */
internal fun starterGame(
    id: String,
    home: Team,
    away: Team,
    rules: Rules,
    ourTeamID: String? = null,
): Game = MatchFactory.create(id, home, away, rules, ourTeamID, createdAt = GAME_START)
    .copy(updatedAt = GAME_START)

internal fun playCommand(game: Game, command: Command, preserveVersion: Boolean = false): Game {
    val next = game.revision + 1
    return MatchEngine.apply(
        game, command.copy(at = GAME_START + 1_000L * next), "play-$next", preserveVersion = preserveVersion,
    )
}

internal fun ruleCase(group: String, name: String, assertions: () -> Unit) {
    assertions()
    println("BM_CASE|$group|$name|ok")
}

// Object ordering differs across runtimes. Array order, numbers, nulls and string contents must match.
private fun ordered(value: JsonElement): JsonElement = when (value) {
    is JsonObject -> buildJsonObject { value.keys.sorted().forEach { put(it, ordered(value.getValue(it))) } }
    is JsonArray -> JsonArray(value.map(::ordered))
    else -> value
}

/** Full structural comparison is the oracle. The checksum just makes logs compact and reproducible. */
internal fun compareStep(group: String, case: String, step: Int, expected: JsonObject, actual: JsonObject) {
    val location = "$group/$case step $step"
    assertEquals(expected.keys, actual.keys, location)
    for ((key, value) in expected) assertEquals(value, actual.getValue(key), "$location $key")
    val checksum = ordered(actual).toString().encodeToByteArray().fold(2166136261u) { acc, byte ->
        (acc xor byte.toUByte().toUInt()) * 16777619u
    }
    println("BM_PARITY|$group|$case|$step|${actual.size}|${checksum.toString(16).padStart(8, '0')}")
}
