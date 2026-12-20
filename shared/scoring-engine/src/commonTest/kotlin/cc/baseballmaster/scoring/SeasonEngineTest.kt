package cc.baseballmaster.scoring

import kotlinx.serialization.json.*
import kotlin.test.*

class SeasonEngineTest {
    private val engine = SeasonEngine()
    private val season = Json.parseToJsonElement(SEASON).jsonObject
    private val games = season.rows("games")
    private val cup = season.rows("cups").single()
    private val first = games.first()

    @Test fun preparedScopeMatchesFreshQueriesWithoutCarryingEarlierSelections() {
        val prepared = engine.prepare(JsonObject(season - "query").toString())
        val team = season.query("team" to "B")
        val tournament = team.query("team" to "B", "cup" to cup.id("id"))
        for (input in listOf(team, tournament, tournament.pick(), team, season.query())) {
            assertEquals(engine.evaluate(input.toString()), prepared.evaluate(input.field("query").toString()))
        }
        assertContains(prepared.evaluate("""{"team":"B","unknown":true}"""), "UNSUPPORTED_FIELD")
        assertContains(engine.prepare("""{"version":2}""").evaluate("{}"), "UNSUPPORTED_VERSION")
        assertContains(prepared.evaluate("[".repeat(40)), "INVALID_INPUT")
        val empty = engine.prepare(season.withGames().toString())
        assertContains(empty.evaluate("{}"), "\"matches\":[]")
    }

    private fun JsonObject.rows(key: String) = field(key).jsonArray.map { it.jsonObject }
    private fun JsonObject.change(key: String, value: JsonElement) = JsonObject(this + (key to value))
    private fun JsonObject.set(key: String, value: String) = change(key, JsonPrimitive(value))
    private fun JsonObject.player(id: String) = rows("players").single { it.id("id") == id }
    private fun JsonObject.withGames(vararg matches: JsonObject) = change("games", JsonArray(matches.toList()))
    private fun JsonObject.withCups(vararg cups: JsonObject) = change("cups", JsonArray(cups.toList()))
    private fun JsonObject.ids(key: String = "ids") = field(key).jsonArray.map { it.identifier() }
    private fun JsonObject.query(vararg terms: Pair<String, String>) =
        change("query", buildJsonObject { for ((k, v) in terms) put(k, v) })
    private fun JsonObject.pick(vararg ids: String) =
        change("query", field("query").jsonObject.change("selected", ids.toList().strings()))
    private fun JsonObject.newSource(id: String) = set("id", id).set("source", id)
    private fun JsonObject.answer(): JsonObject {
        val response = Json.parseToJsonElement(engine.evaluate(toString())).jsonObject
        assertEquals(JsonPrimitive(true), response["ok"], response["error"]?.toString())
        return response.field("result").jsonObject
    }

    private fun failure(input: String, expected: String = "INVALID_INPUT") {
        val response = Json.parseToJsonElement(engine.evaluate(input)).jsonObject
        assertEquals(setOf("ok", "error"), response.keys)
        assertEquals(JsonPrimitive(false), response["ok"])
        assertEquals(JsonPrimitive(expected), response["error"])
    }

    @Test fun privateAndSharedCupsOverlapWithoutCountingTwiceOrPublishingLocalGames() {
        val official = first.set("access", "confirmed")
        val published = cup.set("id", "team:A:event")
        val input = season.withGames(official, games[2])
            .change("sharedCups", JsonArray(listOf(published)))
        assertEquals(listOf("cup", "team:A:event"), engine.prepare(input.toString()).cupIds("B"))
        assertEquals(listOf("g1", "g3"), input.query("team" to "B").answer().ids())
        assertEquals(listOf("g1", "g3"), input.query("cup" to "cup").answer().ids())
        assertEquals(listOf("g1"), input.query("cup" to "team:A:event").answer().ids())
        for (access in listOf("revoked", "draft", "local")) {
            val denied = input.withGames(first, official.set("access", access))
            assertEquals(listOf("cup"), engine.prepare(denied.toString()).cupIds("B"))
            assertTrue(denied.query("cup" to "team:A:event").answer().ids().isEmpty())
        }
    }

    @Test fun unfinishedTeamMatchesBelongToTheCupWithoutEnteringTheRecord() {
        val live = first.set("access", "confirmed").set("status", "inProgress")
        val input = season.withGames(live).withCups()
            .change("sharedCups", JsonArray(listOf(cup.set("id", "team:A:event"))))
        val result = input.query("team" to "B", "cup" to "team:A:event").answer()
        assertEquals(listOf("g1"), result.ids("selectedIds"))
        assertEquals("inProgress", result.rows("excluded").single().id("reason"))
        assertTrue(result.ids().isEmpty())
        assertEquals(0, result.field("losses").jsonPrimitive.int)
    }

    @Test fun tournamentOptionsFollowEveryParticipantRegardlessOfTheCurrentFilter() {
        val second = cup.set("id", "other").change("members", listOf("g2", "g5").strings())
        val empty = cup.set("id", "empty").change("members", listOf("missing").strings())
        val input = season.withCups(cup, second, empty).query("team" to "D", "from" to "2040-01-01").pick()
        val index = engine.prepare(input.toString())
        assertEquals(setOf("cup", "other"), index.cupIds("B").toSet())
        assertEquals(listOf("other"), index.cupIds("E"))
        assertEquals(listOf("cup"), index.cupIds("C"))
        assertTrue(index.cupIds("G").isEmpty())
        val saved = index.participants(listOf("g5", "g6", "g5", "missing"), "B")
        assertEquals(setOf("D", "E", "F"), saved.teamIds.toSet())
        assertEquals("D", saved.suggestedTeam)
        assertEquals("E", index.participants(listOf("g5", "g6"), "E").suggestedTeam)
        assertNull(index.participants(listOf("g1", "g2"), "G").suggestedTeam)
        assertNull(index.participants(listOf("g2", "g5"), "C").suggestedTeam)
        assertTrue(index.participants(listOf("missing"), "B").teamIds.isEmpty())
        val moved = engine.prepare(season.withCups(second).toString())
        assertEquals(listOf("other"), moved.cupIds("B"))
        assertTrue(moved.cupIds("C").isEmpty())
    }

    @Test fun tournamentOptionsRespectAliasesRevocationAndIsolatedConflicts() {
        val archive = first.set("id", "shared").set("access", "confirmed").set("away", "published")
            .change("coverage", JsonArray(emptyList()))
        val input = season.withGames(first, archive).change("teamLinks", buildJsonObject { put("B", "merged") })
        val linked = engine.prepare(input.toString())
        assertEquals(setOf("A", "merged", "published"), linked.participants(listOf("g1"), "B").teamIds.toSet())
        assertEquals("merged", linked.participants(listOf("g1"), "B").suggestedTeam)
        for (id in listOf("A", "B", "merged", "published")) assertEquals(listOf("cup"), linked.cupIds(id))
        for (access in listOf("revoked", "draft")) {
            val revised = engine.prepare(input.withGames(first, archive.set("access", access)).toString())
            assertTrue(revised.cupIds("published").isEmpty())
            assertEquals(listOf("cup"), revised.cupIds("A"))
        }
        val conflict = input.withGames(first, archive.change("homeRuns", JsonPrimitive(998)))
            .change("isolateSourceConflicts", JsonPrimitive(true))
        val isolated = engine.prepare(conflict.toString())
        assertTrue(isolated.cupIds("A").isEmpty())
        assertTrue(isolated.participants(listOf("g1"), "B").teamIds.isEmpty())
    }

    @Test fun fourGameCupPreservesTheSixIndependentOracles() {
        val pilot = Json.parseToJsonElement(PILOT).jsonObject
        for (case in pilot.rows("statsCases")) {
            val query = JsonObject(case.field("query").jsonObject - "player")
            val result = season.change("query", query).answer()
            for ((k, expected) in case.field("expected").jsonObject) {
                val actual = when (k) {
                    "hits", "atBats" -> result.player("B7").field("batting").jsonObject[k]
                    "average" -> result.player("B7")[k]
                    else -> result[k]
                }
                assertEquals(expected, actual, case.id("name") + "/" + k)
            }
        }
    }

    @Test fun identicalCopiesCountOnceConflictingFactsNeverSilentlyWin() {
        val copy = first.set("id", "other").set("access", "confirmed").change("revision", JsonPrimitive(2))
        val combined = season.withGames(copy, first)
        assertEquals(season.withGames(first).answer(), combined.answer())
        assertEquals(combined.answer(), season.withGames(first, copy).answer())
        failure(season.withGames(first, copy.change("awayRuns", JsonPrimitive(3))).toString(), "SOURCE_CONFLICT")
        failure(season.withGames(first, first.set("source", "different")).toString(), "SOURCE_CONFLICT")
    }

    @Test fun noCupRequiredForPublishedLocalFinalWithDifferentRosterKeys() {
        val other = first.set("id", "upload").set("access", "confirmed").set("away", "club")
            .change("coverage", JsonArray(emptyList())).change("players", JsonArray(first.rows("players").map {
                if (it.id("team") == "A") it.set("team", "club").set("id", "remote-" + it.id("id")) else it
            }))
        val base = season.withCups().withGames(first, other)
        for (order in listOf(base, base.withGames(other, first))) {
            val all = order.query().answer()
            assertEquals(listOf("g1"), all.ids())
            assertTrue(all.rows("cups").isEmpty())
            assertEquals("g1", all.rows("matches").single().id("id"))
            for (team in listOf("A", "B", "club")) {
                val result = order.query("team" to team).answer()
                assertEquals(listOf("g1"), result.ids())
                assertEquals(if (team == "club") "upload" else "g1", result.rows("matches").single().id("id"))
            }
            assertEquals(base.withGames(other).query("team" to "club").answer().rows("players"),
                order.query("team" to "club").answer().rows("players"))
        }
        val revoked = base.withGames(first, other.set("access", "revoked"))
        assertTrue(revoked.query("team" to "club").answer().ids().isEmpty())
        val bad = other.change("homeRuns", JsonPrimitive(998))
        val pair = base.withGames(first, bad, games[1]).query()
        failure(pair.toString(), "SOURCE_CONFLICT")
        val partial = pair.change("isolateSourceConflicts", JsonPrimitive(true)).answer()
        assertEquals(listOf("g2"), partial.ids())
        assertEquals(1, partial.integer("conflictingSources"))
    }

    @Test fun sameDayDoubleheaderAndObservationCountByParticipant() {
        val b = season.query("team" to "B", "from" to "2026-12-30", "to" to "2026-12-30").answer()
        assertEquals(listOf("g1","g2"), b.ids())
        assertEquals(1, b.integer("losses"))
        assertEquals(1, b.integer("wins"))
        val both = season.query("team" to "E").answer()
        assertEquals(listOf("g5"), both.ids())
        assertEquals(1, both.integer("losses"))
        assertTrue(both.rows("matches").single().flag("observation"))
        assertEquals(1, season.query("team" to "D").answer().integer("wins"))
        assertTrue(season.query("team" to "G").answer().ids().isEmpty())
        assertEquals("东港", both.rows("teams").single { it.id("id") == "G" }.id("name"))
    }

    @Test fun revokedAndDraftDoNotLeakThroughNamesSourcesOrConflicts() {
        for (access in listOf("draft", "revoked")) {
            val hidden = first.newSource("hidden").set("access", access).set("away", "private")
            val badCopy = first.set("access", access).set("home", "private")
            val request = season.withGames(hidden, badCopy, first).withCups(
                cup.change("members", listOf("g1","hidden").strings()))
            val result = request.answer()
            assertEquals(listOf("g1"), result.ids())
            assertFalse("private" in result.toString() || "hidden" in result.toString())
            assertEquals(listOf("g1"), result.rows("cups").single().ids("members"))
        }
        failure(season.withGames(first.set("access", "unknown")).toString(), "INVALID_ACCESS")
        val shared = first.set("access", "confirmed")
        assertEquals(listOf("g1"), season.withGames(shared).answer().ids())
        val after = season.withGames(shared.set("access", "revoked")).answer()
        assertTrue(after.ids().isEmpty() && after.rows("players").isEmpty())
    }

    @Test fun scoreOnlyAndHollowDetailsAreNotInventedZeros() {
        val only = season.query("team" to "F").answer()
        assertEquals(1, only.integer("incomplete"))
        assertEquals(1, only.integer("wins"))
        assertTrue(only.rows("players").isEmpty())
        assertEquals(JsonNull, only.field("totals").jsonObject["average"])
        val empty = buildJsonObject { put("id", "x"); put("team", "B"); putJsonObject("batting") {} }
        val r = season.withGames(first.change("players", JsonArray(listOf(empty)))).answer()
        assertEquals(1, r.integer("incomplete"))
        assertEquals(0, r.player("x").field("coverage").jsonObject.integer("batting"))
        assertEquals(1, r.player("x").integer("games"))
    }

    @Test fun explicitTeamAndPlayerLinksCanBeRemovedWithoutChangingFacts() {
        val historical = first.newSource("past").set("home", "old")
            .change("coverage", listOf("old").strings())
            .change("players", JsonArray(listOf(first.player("B7").set("team", "old").set("id", "other"))))
        val original = season.query("team" to "B").withGames(first, historical)
        val linked = original.change("teamLinks", buildJsonObject { put("old", "B") })
        assertEquals(1, original.answer().ids().size)
        val before = linked.answer()
        assertEquals(2, before.ids().size)
        assertEquals("7", before.player("other").id("number"))
        assertEquals(1, before.player("B7").integer("games"))
        val people = linked.change("playerLinks", buildJsonArray {
            addJsonObject { put("team", "B"); put("from", "other"); put("to", "B7") }
        })
        assertEquals(2, people.answer().player("B7").integer("games"))
        assertEquals(before, linked.answer())
        assertEquals(listOf("g1"), original.answer().ids())
        val sameNames = original.change("teams", buildJsonArray {
            for (id in listOf("B", "old")) addJsonObject { put("id", id); put("name", "海鹰") }
        })
        assertEquals(2, sameNames.answer().rows("teams").count { it["name"] == JsonPrimitive("海鹰") })
        assertEquals(1, sameNames.answer().ids().size)
    }

    @Test fun rejectCircularOrOverlappingIdentities() {
        failure(season.change("teamLinks", buildJsonObject { put("a","b"); put("b","a") }).toString(), "IDENTITY_CYCLE")
        failure(season.change("teamLinks", buildJsonObject { put("A","B") }).toString(), "IDENTITY_CONFLICT")
        val overlap = season.change("playerLinks", buildJsonArray {
            addJsonObject { put("team","B"); put("from","B9"); put("to","B7") }
        })
        failure(overlap.toString(), "PLAYER_CONFLICT")
    }

    @Test fun venueMidnightAndClockSourceAreIndependentOfViewerZone() {
        val original = first.change("actualMs", JsonPrimitive(1798732860000L)) // 2026-12-31 16:01 UTC
            .change("plannedMs", JsonPrimitive(1798592400000L))
        fun day(game: JsonObject) = season.withGames(game).answer().rows("matches").single().id("date")
        assertEquals("2027-01-01", day(original))
        assertEquals("2026-12-31", day(original.set("zone","America/Los_Angeles")))
        assertEquals("2026-12-30", day(original.set("status","scheduled")))
        val revised = original.change("actualMs",JsonPrimitive(1798866000000L))
        assertEquals("2027-01-02", day(revised))
        val leap = JsonObject(first - setOf("actualMs","zone")).set("date","2024-02-29")
        assertEquals("2024-02-29",day(leap))
        failure(season.query("from" to "2026-02-29").toString())
        failure(season.query("from" to "2026-02-03","to" to "2026-02-02").toString())
    }

    @Test fun unresolvedTimeRemainsVisibleUnlessDateBounded() {
        for (g in listOf(first.set("zone","Unknown/Venue"), first.set("zone","+08:00"), JsonObject(first - "zone"),
            JsonObject(first - setOf("actualMs","zone")).set("date","2026-02-29"))) {
            val request = season.withGames(g)
            val result = request.answer()
            assertEquals(listOf("g1"),result.ids())
            assertNull(result.rows("matches").single()["date"])
            assertTrue(request.query("from" to "2020-01-01").answer().ids().isEmpty())
        }
    }

    @Test fun explicitEmptyIsDistinctFromResetAndFiltersIntersect() {
        val before = season.answer()
        assertEquals(listOf("g1","g3"),before.ids())
        val none = season.pick().answer()
        assertTrue(none.ids().isEmpty() && none.ids("selectedIds").isEmpty())
        assertEquals(2, none.rows("matches").size)
        assertEquals(listOf("g1"), season.pick("g2","g1","unavailable").answer().ids())
        assertEquals(before, season.answer())
        val mode = games[2].set("mode", "slowPitch")
        val restricted = season.withGames(first, mode).query("team" to "B","cup" to "cup","mode" to "slowPitch")
        assertEquals(listOf("g3"), restricted.answer().ids())
    }

    @Test fun alreadyInCupScheduledThenFinalAndManualEdits() {
        val planned = first.set("status", "scheduled")
        val partial = season.withGames(planned, games[2]).answer()
        assertEquals(listOf("g1","g3"), partial.ids("selectedIds"))
        assertEquals(listOf("g3"), partial.ids())
        assertEquals("scheduled", partial.rows("excluded").single().id("reason"))
        assertEquals(listOf("g1","g3"), season.answer().ids())
        val before = season.answer()
        val renamed = season.withCups(cup.set("name", "新年杯")).answer()
        assertEquals(before["players"], renamed["players"])
        assertEquals("新年杯", renamed.rows("cups").single().id("name"))
        val moved = cup.set("id","second").change("members",listOf("g1").strings())
        failure(season.withCups(cup,moved).toString(), "CUP_CONFLICT")
        assertEquals(before, season.answer()) // cancel, no side effects
        val committed = season.withCups(cup.change("members", listOf("g3","g4").strings()), moved)
        assertEquals(listOf("g3"), committed.answer().ids())
        assertEquals(listOf("g1"), committed.query("cup" to "second").answer().ids())
        val deleted = committed.withCups()
        assertTrue(deleted.answer().ids().isEmpty())
        assertEquals(listOf("g1","g2","g3"), deleted.query("team" to "B").answer().ids())
        assertEquals(season["games"], deleted["games"])
    }

    @Test fun pendingUnfinishedAndScorelessSnapshotsStayOutOfOfficialTotals() {
        val noScore = JsonObject(first.newSource("noScore") - "homeRuns")
        val rows = listOf("scheduled", "inProgress", "practice").map { first.newSource(it).set("status", it) }
        val game = first.change("pending",JsonPrimitive(2)).change("incomplete",JsonPrimitive(true))
        val result = season.withGames(*(rows + noScore + game).toTypedArray()).query("team" to "B").answer()
        assertEquals(5, result.ids("selectedIds").size)
        assertEquals(listOf("g1"), result.ids())
        assertEquals(listOf("scheduled","inProgress","practice","missingScore"),result.rows("excluded").map { it.id("reason") })
        assertEquals(2, result.integer("pending"))
        assertEquals(1, result.integer("incomplete"))
        assertEquals(3, result.integer("runs"))
    }

    @Test fun completeBoxScoreAndRatesUseAggregateCounts() {
        val result = season.answer()
        val totals = result.field("totals").jsonObject
        val bat = totals.field("batting").jsonObject
        val pitch = totals.field("pitching").jsonObject
        val defense = totals.field("fielding").jsonObject
        assertEquals(listOf(50,44,11,6,10), listOf("plateAppearances","atBats","hits","walks","strikeouts").map(bat::integer))
        assertEquals(listOf(".250",".340",".341",".681"),listOf("average","onBasePercentage","slugging","ops").map(totals::id))
        assertEquals(listOf(36,176,112,50,10,4,6,4),
            listOf("outsRecorded","pitches","strikes","battersFaced","hits","walks","runs","earnedRuns").map(pitch::integer))
        assertEquals("12.0",totals.id("innings"))
        assertEquals("8.0",result.player("B18").id("innings"))
        assertEquals("4.0",result.player("B2").id("innings"))
        assertEquals(1,result.player("B2").integer("games"))
        assertEquals(listOf(36,14,2,1,1,0), listOf("putouts","assists","errors","doublePlays",
            "catcherCaughtStealing","passedBalls").map(defense::integer))
        assertEquals(".962",totals.id("fieldingPercentage"))
        assertEquals(0, result.integer("incomplete"))
    }

    @Test fun drillDownAndSprayChartUseTheSameIdsAsTeamAndReports() {
        val cupB = season.answer()
        val player = cupB.player("B7")
        assertEquals(cupB.ids(), player.ids())
        assertEquals(listOf(".400",".500",".600","1.100"),listOf("average","onBasePercentage","slugging","ops").map(player::id))
        assertEquals(listOf(".500",".333"),player.rows("lines").map { it.id("average") })
        assertEquals(player.ids(), player.rows("lines").map { it.id("source") })
        assertEquals(5, player.rows("points").size)
        assertEquals(player.ids().toSet(), player.rows("points").map { it.id("source") }.toSet())
        val day = season.pick("g1").answer()
        assertEquals(day.ids(), day.player("B7").ids())
        assertTrue(day.player("B7").rows("points").all { it.id("source") == "g1" })
        assertTrue(day.rows("players").none { it.id("id") == "B2" })
    }

    @Test fun historicalSubstitutesAndOutsAreNotDecimalInnings() {
        val left = first.player("B7").change("pitching", buildJsonObject { put("outsRecorded",2) })
        val runner = buildJsonObject {
            put("id","historical")
            put("team","B")
            putJsonObject("batting") { put("runs",1); put("hits",0); put("atBats",0) }
        }
        val game = first.change("players",JsonArray(listOf(left,runner)))
        val result = season.withGames(game,game.newSource("next")).query("team" to "B").answer()
        assertEquals("1.1",result.player("B7").id("innings"))
        assertEquals("0.2",result.player("B7").rows("lines")[0].id("innings"))
        assertEquals(2,result.player("historical").integer("games"))
        assertEquals(JsonNull,result.player("historical")["average"])
        assertEquals(2,result.player("historical").field("batting").jsonObject.integer("runs"))
        assertEquals(JsonNull,result.player("historical")["innings"])
    }

    @Test fun partialNumeratorDoesNotLowerTheReportedRate() {
        val partial = first.player("B7").change("batting", buildJsonObject { put("atBats",7) })
        val game = first.change("players", JsonArray(listOf(partial)))
        val result = season.withGames(game, games[2]).answer()
        assertEquals(JsonNull,result.player("B7")["average"])
        assertEquals(JsonNull,result.player("B7").rows("lines")[0]["average"])
        assertEquals(".333",result.player("B7").rows("lines")[1].id("average"))
        val half = partial.change("batting",buildJsonObject { put("hits",1); put("atBats",16) })
        assertEquals(".063",season.withGames(first.change("players",JsonArray(listOf(half)))).answer().player("B7").id("average"))
    }

    @Test fun correctingOneGameDoesNotReuseEarlierResults() {
        val before = season.answer()
        val updated = first.change("revision",JsonPrimitive(23)).change("homeRuns",JsonPrimitive(6))
        val after = season.withGames(updated, games[2]).answer()
        assertEquals(before.ids(),after.ids())
        assertEquals(10, after.integer("runs"))
        assertEquals(2, after.integer("wins"))
        assertEquals(23, after.rows("matches").first().integer("revision"))
        assertEquals(before,season.answer())
    }

    @Test fun summaryAndRequestedPlayerRetainEveryAggregateAndSource() {
        val all = season.answer()
        val query = season.field("query").jsonObject
        val dashboard = season.change("query", query.change("summaryOnly", JsonPrimitive(true))).answer()
        val detail = season.change("query", query.set("detailPlayer", "B7")).answer()
        for (r in listOf(dashboard, detail)) {
            assertEquals(all - "players", r - "players")
            for (player in r.rows("players")) {
                val original = all.player(player.id("id"))
                val omitted = setOf("lines","points")
                assertEquals(original - omitted, player - omitted)
                if (r === detail && player.id("id") == "B7") assertEquals(original, player)
                else assertTrue(player.rows("lines").isEmpty() && player.rows("points").isEmpty())
            }
        }
        failure(season.change("query",query.set("detailPlayer","B7").change("summaryOnly",JsonPrimitive(true))).toString())
    }

    @Test fun malformedInputsReturnOnlyErrors() {
        for (raw in listOf("", "null","[[]]","{", "[".repeat(24)+"]".repeat(24))) failure(raw)
        failure(season.change("version",JsonPrimitive(37)).toString(),"UNSUPPORTED_VERSION")
        failure(season.set("unrecognized","data").toString(),"UNSUPPORTED_FIELD")
        failure(season.withGames(first.set("status","unknown")).toString())
        failure(season.withGames(first.change("homeRuns",JsonPrimitive(-1))).toString())
        val row = first.player("B7").change("batting",buildJsonObject { put("hits",2); put("atBats",1) })
        failure(season.withGames(first.change("players",JsonArray(listOf(row)))).toString())
    }
}
