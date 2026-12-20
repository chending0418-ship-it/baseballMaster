package cc.baseballmaster.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SeasonBackupWireTest {
    private val a = "ABCDEFAB-1234-4BCD-ABCD-ABCD01234567"
    private val b = "55555555-ABCD-4BCD-ABCD-ABCD01234567"
    private val person = "AAAAAA00-1234-4BCD-ABCD-ABCD01234567"
    private val game = "55555555-1111-4B00-ABCD-ABCD01234567"
    private val book = SeasonBook(listOf(SeasonCup("Cup-A", "跨年杯", setOf(game, "Next"))),
        mapOf(b to a), listOf(SeasonLink(a, "Alias-7", person)))
    private val scope = SeasonSubjects(
        mapOf(a to setOf(person, "sameSide"), b to setOf("Alias-7"), "visitor" to setOf("visitor-1")),
        mapOf(game to SeasonMatchSides(SeasonSide(a, setOf(person, "sameSide")), SeasonSide("visitor", setOf("visitor-1"))),
            "Next" to SeasonMatchSides(SeasonSide("visitor", setOf("visitor-1")), SeasonSide(b, setOf("Alias-7"))))
    )

    @Test fun uuidCaseRoundTripsAgainstActualIdsWithoutFoldingOpaqueIds() {
        val wire = SeasonBackup.encode(book)
        assertTrue(wire.getValue("teamLinks").jsonObject.containsKey(b.lowercase()))
        assertEquals(a.lowercase(), wire.getValue("playerLinks").jsonArray.single().jsonObject.getValue("team").jsonPrimitive.content)
        assertEquals(book, scope.resolve(SeasonBackup.decode(wire)))
        assertEquals("NotUUID", "NotUUID".seasonKey())
        assertTrue(runCatching { scope.resolve(book.copy(cups = listOf(SeasonCup("Cup-A", "赛会", setOf("NEXT"))))) }.isFailure)
        assertTrue(runCatching { scope.copy(rosters = scope.rosters + (a.lowercase() to emptySet())) }.isFailure)
    }

    @Test fun rejectPlayerFromOtherTeamOrSameGameAndTeamsPlayingEachOther() {
        fun blocked(next: SeasonBook) = assertTrue(runCatching { scope.resolve(next) }.isFailure)
        blocked(book.copy(teamLinks = mapOf("visitor" to a), playerLinks = emptyList()))
        blocked(book.copy(playerLinks = listOf(SeasonLink(a, "visitor-1", person))))
        blocked(book.copy(playerLinks = listOf(SeasonLink(a, "sameSide", person))))
        blocked(book.copy(playerLinks = listOf(SeasonLink(b, "Alias-7", "unknown"))))
        assertEquals(book, scope.resolve(book.copy(playerLinks = listOf(SeasonLink(b, "Alias-7", person)))))
    }

    @Test fun strictUntrustedShapeBlocksAuthorityUnknownFieldsCyclesAndMissingKeys() {
        val raw = SeasonBackup.encode(book)
        for (key in raw.keys) assertTrue(runCatching { SeasonBackup.decode(JsonObject(raw - key)) }.isFailure)
        fun blocked(key: String, value: JsonElement) = assertTrue(runCatching { SeasonBackup.decode(JsonObject(raw + (key to value))) }.isFailure)
        blocked("writer", JsonPrimitive("grant"))
        blocked("version", JsonPrimitive("1"))
        blocked("version", JsonPrimitive(1.0))
        blocked("teamLinks", buildJsonObject { put(a,b); put(b,a) })
        blocked("teamLinks", buildJsonObject { put(a,b); put(a.lowercase(),b) })
        blocked("teamLinks", buildJsonObject { put("shared:extra",b) })
        blocked("playerLinks", buildJsonArray { add(raw["playerLinks"]!!.jsonArray.single()); add(raw["playerLinks"]!!.jsonArray.single()) })
        blocked("cups", buildJsonArray { add(raw["cups"]!!.jsonArray.single()); add(raw["cups"]!!.jsonArray.single()) })
    }

    @Test fun privateOrUnselectedSubjectsNeverResurfaceThroughGrouping() {
        val filtered = SeasonSubjects(scope.rosters - b, scope.games - "Next")
        val scoped = filtered.resolve(book, strict = false)
        assertEquals(SeasonBook(listOf(book.cups.single().copy(members = setOf(game)))), scoped)
        assertTrue(runCatching { filtered.resolve(book) }.isFailure)
        assertEquals(SeasonBook(), SeasonSubjects(emptyMap(), emptyMap()).resolve(book, strict = false))
    }
}
