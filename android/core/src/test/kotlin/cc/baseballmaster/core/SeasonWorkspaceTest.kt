package cc.baseballmaster.core

import java.time.Instant
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SeasonWorkspaceTest {
    private val hitter = Player("B7", "林澈", "7")
    private val away = Team("B", "海鹰", listOf(hitter), isOpponent = true)
    private val home = Team("A", "北岸", listOf(hitter.copy(id = "A7")))
    private val game = Game("1", home, away, Rules(), isFinal = true, ourTeamID = home.id,
        playedAt = Instant.parse("2026-12-31T16:10:00Z").toEpochMilli(), playedTimeZoneID = "Asia/Shanghai",
        awayRuns = 3, homeRuns = 1, batting = mutableMapOf("B7" to BattingLine(atBats = 3, hits = 2),
            "A7" to BattingLine(atBats = 4, hits = 1)),
        entries = listOf(PitchEntry("e1", text = "安打", kind = "play", batterID = hitter.id,
            outcome = Outcome.single, observation = Observation("line", "point", x = .2, y = .5)),
            PitchEntry("e2", text = "安打", kind = "play", batterID = "A7", outcome = Outcome.single)))
    private val prior = game.copy(id = "2", playedAt = game.playedAt!! - 86_400_000L,
        home = home.copy(isOpponent = true), ourTeamID = null, awayRuns = 2, homeRuns = 5)
    private val book = SeasonBook(listOf(SeasonCup("cup", "跨年杯", setOf("1", "2"))))
    private val query = SeasonQuery("B", "cup")

    @Test fun personalReportsFollowSelectedOpponentAcrossYearsWithoutRewritingTheGame() {
        val pristine = GameJson.encodeToString(listOf(game, prior))
        val facts = SeasonFacts.read(listOf(home), listOf(game, prior, prior.copy(id = "3")))
        val view = facts.overview(book, query)
        val summary = facts.summary(view, book)
        assertEquals("跨年杯", view.title)
        assertEquals(1, summary.wins)
        assertEquals(1, summary.losses)
        assertEquals(5, summary.runs)
        assertEquals(6, summary.runsAllowed)
        assertEquals(4, summary.batting.hits)
        assertEquals(6, summary.batting.atBats)
        assertEquals(hitter, summary.players.single().player)
        val player = PlayerStatisticsProjection.calculate(away, hitter, summary.games, year = null)
        assertEquals(listOf("1", "2"), player.selectedGames.map { it.id })
        assertEquals(summary.batting, player.statistics.batting)
        assertEquals(2, PlayerContactProjection.calculate(hitter.id, player.selectedGames).contacts.size)
        assertEquals(2, AnalysisSource.season(away, 0, summary, true, view.title).input.games.size)
        val range = query.copy(from = "2026-12-31", to = "2027-01-01")
        assertNull(range.calendarYear)
        assertEquals(view.ids, facts.overview(book, range).ids)
        assertEquals(listOf("2"), facts.overview(book, range.copy(to = range.from)).ids)
        val year = query.copy(from = "2027-01-01", to = "2027-12-31")
        assertEquals(2027, year.calendarYear)
        assertEquals(listOf("1"), facts.overview(book, year).ids)
        assertEquals(listOf("1"), PlayerStatisticsProjection.calculate(away, hitter, summary.games,
            year.calendarYear).selectedGames.map { it.id })
        assertEquals(0, facts.summary(facts.overview(book, year.copy(selected = setOf("2"))), book).games.size)
        assertEquals(pristine, GameJson.encodeToString(listOf(game, prior)))
    }

    @Test fun aliasAndTransferChangesInvalidateOnlyTheAuthorizedIndex() {
        val old = away.copy(id = "old", players = listOf(hitter.copy(id = "old7")))
        val historical = prior.copy(away = old, batting = mutableMapOf("old7" to BattingLine(atBats = 1, hits = 1)),
            entries = prior.entries.take(1).map { it.copy(batterID = "old7") })
        val facts = SeasonFacts.read(listOf(away), listOf(game, historical))
        val linked = book.copy(teamLinks = mapOf("old" to away.id), playerLinks = listOf(SeasonLink("B", "old7", "B7")))
        val stats = facts.summary(facts.overview(linked, query), linked)
        assertEquals(3, stats.players.single().batting.hits)
        assertEquals(3, PlayerStatisticsProjection.calculate(away, hitter, stats.games, null).statistics.batting.hits)
        assertEquals(2, PlayerContactProjection.calculate(hitter.id, stats.games).contacts.size)
        val other = SeasonCup("new", "春季赛", setOf("1"))
        assertThrows(IllegalArgumentException::class.java) { linked.save(other) }
        val changed = linked.save(other, confirmed = true)
        assertEquals(listOf("2"), facts.overview(changed, query).ids)
        assertEquals(listOf("1"), facts.overview(book, query).ids)
        assertEquals(2, facts.overview(linked, query).ids.size)
    }

    @Test fun coachPitchContributesBattingButNoPitchingEvenWithHistoricalTotals() {
        val dirty = game.copy(rules = Rules(GameMode.coachPitch),
            pitching = mutableMapOf("B7" to PitchingLine(pitches = 77, outsRecorded = 11)))
        val facts = SeasonFacts.read(listOf(away), listOf(dirty))
        val stats = facts.summary(facts.overview(book, query), book)
        assertEquals(2, stats.batting.hits)
        assertEquals(PitchingLine(), stats.pitching)
        val personal = PlayerStatisticsProjection.calculate(away, hitter, stats.games, year = null)
        assertTrue(personal.scope.coachPitchOnly)
        assertEquals(PitchingLine(), personal.statistics.pitching)
        assertEquals(77, dirty.pitching.getValue("B7").pitches)
    }

    private fun id() = UUID.randomUUID().toString()
    private val storage = RemoteTeam(id(), "存储球队", 1L, TeamRole.member, id(), 1L)
    private val directory = TeamDirectory(listOf(storage), id())
    private val awayID = id()
    private val homeID = id()
    private val awayBatter = id()
    private val homeBatter = id()
    private val archivedPlayer = id()
    private val device = id()
    private val matchID = id()

    private fun shared(spectator: Boolean): SharedMatchDocument {
        fun side(team: String, player: String) = buildJsonObject {
            put("id", team)
            put("name", if (team == awayID) "海鹰" else "北岸")
            putJsonArray("players") { addJsonObject {
                put("id", player); put("chineseName", "林澈"); put("englishName", "")
                put("primaryPosition", 1); putJsonArray("numbers") { add(7) }
            } }
        }
        return SharedMatchDocument(buildJsonObject {
            put("id", matchID); put("teamID", storage.id); put("writerDeviceID", device)
            put("serverRevision", 1); put("writerEpoch", 1); put("responsibleMemberID", storage.memberID)
            put("digest", "1".repeat(64)); put("deleted", false); put("canWrite", false); put("status", "completed")
            putJsonArray("playerLinks") { addJsonObject { put("sourceID", awayBatter); put("targetID", archivedPlayer) } }
            putJsonObject("payload") {
                put("id", matchID); put("status", 1); put("isSpectator", spectator); put("isHome", false)
                put("ourTeamID", if (spectator) storage.id else awayID)
                put("createdAt", 810000000); put("updatedAt", 810000000); put("playedAt", 810000000)
                put("playedTimeZoneID", "Asia/Shanghai")
                putJsonObject("rules") { put("mode", "standard") }
                putJsonObject("state") {
                    put("isFinal", true)
                    put("homeTeam", side(homeID, homeBatter)); put("awayTeam", side(awayID, awayBatter))
                    putJsonArray("homeRunsByInning") { add(2) }; putJsonArray("awayRunsByInning") { add(4) }
                    putJsonArray("homeBattingOrderIDs") { add(homeBatter) }
                    putJsonArray("awayBattingOrderIDs") { add(awayBatter) }
                    putJsonArray("batting") {
                        add(homeBatter); addJsonObject { put("hits", 1); put("atBats", 3) }
                        add(awayBatter); addJsonObject { put("hits", 2); put("atBats", 3) }
                    }
                }
            }
        })
    }

    private fun state(doc: SharedMatchDocument) = TeamDirectoryState(device, directory, matches =
        mapOf(matchID to CachedSharedMatch(doc, storage.memberID, storage.accessEpoch, directory.recoveryEpoch)))

    @Test fun sharedSpectatorStorageTeamDoesNotParticipateOrRenamePlayers() {
        val doc = shared(true)
        val state = state(doc)
        val facts = SeasonFacts.read(emptyList(), emptyList(), state)
        val book = SeasonBook()
        fun team(id: String) = facts.summary(facts.overview(book, SeasonQuery(id)), book)
        assertTrue(projectSharedStatistics(listOf(doc)).games.isEmpty())
        assertTrue(team(sharedStatisticsID(storage.id)).games.isEmpty())
        assertEquals(1, team(awayID).wins)
        assertEquals(awayBatter, team(awayID).players.single().player.id)
        assertEquals(2, team(awayID).batting.hits)
        assertEquals(1, team(homeID).losses)
        assertEquals(homeBatter, team(homeID).players.single().player.id)
        assertEquals(1, team(homeID).batting.hits)
        assertEquals(storage.id to doc.id, facts.archiveTarget(matchID))
        val same = projectSharedStatistics(listOf(doc), allTeams = true).games.single()
        assertNull(same.ourTeamID)
        val both = SeasonFacts.read(emptyList(), listOf(same), state)
        assertEquals(listOf(matchID), both.overview(book, SeasonQuery()).ids)
        assertNull(both.archiveTarget(matchID))
        val revoked = SeasonFacts.read(emptyList(), emptyList(), state.copy(credentialExpired = true))
        assertTrue(revoked.teams.isEmpty())
        assertNull(revoked.archiveTarget(matchID))
        assertThrows(IllegalArgumentException::class.java) { revoked.overview(book, SeasonQuery(homeID)) }
    }

    @Test fun publishedLocalFinalAndItsRemappedArchiveNeedNoTournament() {
        val originalID = id()
        val stored = shared(false)
        val doc = SharedMatchDocument(JsonObject(stored.raw +
            ("payload" to JsonObject(stored.payload!! + ("id" to JsonPrimitive(originalID))))))
        val remote = projectSharedStatistics(listOf(doc), allTeams = true).games.single()
        val local = remote.copy(id = originalID, ourTeamID = awayID,
            away = remote.away.copy(id = awayID, players = remote.away.players.map { it.copy(id = awayBatter) }),
            batting = remote.batting.mapKeys { if (it.key == archivedPlayer) awayBatter else it.key }.toMutableMap())
        val facts = SeasonFacts.read(listOf(local.away), listOf(local), state(doc))
        val empty = SeasonBook()
        assertEquals(listOf(originalID), facts.overview(empty, SeasonQuery()).ids)
        assertEquals(1, facts.overview(empty, SeasonQuery(awayID)).ids.size)
        assertEquals(1, facts.overview(empty, SeasonQuery(sharedStatisticsID(storage.id))).ids.size)
        assertEquals(1, facts.overview(empty, SeasonQuery(homeID)).ids.size)
        val club = sharedStatisticsID(storage.id)
        assertNull(facts.archiveTarget(originalID, awayID))
        assertEquals(storage.id to doc.id, facts.archiveTarget(originalID, club))
        assertEquals(2, facts.summary(facts.overview(empty, SeasonQuery(club)), empty).batting.hits)
        assertEquals(2, facts.summary(facts.overview(empty, SeasonQuery(awayID)), empty).batting.hits)
        val conflict = SeasonFacts.read(emptyList(), listOf(local.copy(homeRuns = 9), game), state(doc))
        val unaffected = conflict.overview(empty, SeasonQuery())
        assertEquals(1, unaffected.conflictingSources)
        assertEquals(listOf(game.id), unaffected.ids)
        val revoked = SeasonFacts.read(emptyList(), listOf(local), state(doc).copy(credentialExpired = true))
        assertNull(revoked.archiveTarget(originalID, club))
        assertEquals(listOf(originalID), revoked.overview(empty, SeasonQuery()).ids)
        assertFalse(club in revoked.teams)
    }

    @Test fun confirmedTeamAndRivalEachReceiveOnlyTheirOwnPlayers() {
        val originalID = id()
        val stored = shared(false)
        val distinctID = JsonObject(stored.payload!! + ("id" to JsonPrimitive(originalID)))
        val doc = SharedMatchDocument(JsonObject(stored.raw + ("payload" to distinctID)))
        val book = SeasonBook()
        val facts = SeasonFacts.read(emptyList(), emptyList(), state(doc))
        assertEquals(storage.id to doc.id, facts.archiveTarget(originalID))
        val owner = facts.overview(book, SeasonQuery(sharedStatisticsID(storage.id)))
        assertEquals(archivedPlayer, owner.players.single().seasonText("id"))
        val rival = facts.overview(book, SeasonQuery(homeID))
        assertEquals(homeBatter, rival.players.single().seasonText("id"))
        assertEquals(1, facts.summary(rival, book).batting.hits)
        assertEquals(setOf(archivedPlayer), projectSharedStatistics(listOf(doc)).games.single().batting.keys)
    }

    @Test fun correctedPinchRunnerAndPitcherWithTheSameNumberRemainDistinctInTournamentReports() {
        fun roster(label: String) = Team(label, label, (1..10).map { Player("$label-$it", "$label$it", "$it") })
        val visitors = roster("东岸")
        val hosts = roster("西岸").copy(isOpponent = true)
        var g = MatchFactory.create("mixed", hosts, visitors, Rules(), ourTeamID = visitors.id)
        fun play(c: Command) { g = MatchEngine.apply(g, c) }
        val first = g.pitcher.id
        val hitter = g.batter.id
        val runner = visitors.players.last()
        val relief = hosts.players.last()
        assertEquals(runner.number, relief.number)
        assertNotEquals(runner.id, relief.id)
        val short = g.fieldingPositions.getValue(6)
        play(Command("play", outcome = Outcome.single))
        play(Command("pinchRunner", playerID = runner.id, position = 1))
        val boundary = g.cursor
        play(Command("pitch", pitch = PitchAction.ball))
        val secondHitter = g.batter.id
        val hit = g.cursor
        play(Command("play", outcome = Outcome.single))
        play(Command("play", outcome = Outcome.homeRun))
        assertEquals(1, g.batting.getValue(secondHitter).hits)
        val draft = History.draft(g)
        val corrected = draft.records.toMutableList()
        val record = corrected[hit]
        assertEquals(Outcome.single, record.command.outcome)
        corrected[hit] = record.copy(edited = true, command = record.command.copy(
            outcome = Outcome.error, fielding = Fielding(errorPosition = 6)))
        val edit = History.insert(g, draft.copy(records = corrected), boundary, Command("pitcher", playerID = relief.id))
        g = History.commit(g, edit.copy(reason = "补记换投并把第二支安打改为游击手失误"))
        play(Command("finish", text = "scorerDecision"))
        val rows = LocalGameRows()
        val saved = rows.encode(g)
        assertEquals(GameJson.encodeToString(g), saved)
        val read = rows.read(saved)
        val replay = History.preview(read, History.draft(read))
        assertTrue(replay.conflict, replay.canSave)
        assertEquals(read.entries, replay.game!!.entries)
        assertEquals(read.pitching, replay.game!!.pitching)
        assertEquals(read.batting, replay.game!!.batting)
        val book = SeasonBook(listOf(SeasonCup("mixedCup", "两岸杯", setOf(read.id))))
        val facts = SeasonFacts.read(listOf(visitors), listOf(read))
        fun summary(team: Team) = facts.summary(facts.overview(book, SeasonQuery(team.id, "mixedCup")), book)
        val offense = summary(visitors)
        val defense = summary(hosts)
        assertEquals(3, offense.runs)
        assertEquals(3, defense.runsAllowed)
        assertEquals(1, offense.wins)
        assertEquals(1, defense.losses)
        assertEquals(1, offense.players.single { it.player.id == hitter }.batting.hits)
        assertEquals(0, offense.players.single { it.player.id == secondHitter }.batting.hits)
        assertEquals(2, offense.batting.hits)
        assertEquals(1, offense.players.single { it.player.id == runner.id }.batting.runs)
        assertEquals(1, defense.players.single { it.player.id == first }.pitching.runs)
        assertEquals(2, defense.players.single { it.player.id == relief.id }.pitching.runs)
        assertEquals(1, defense.players.single { it.player.id == short }.fielding.errors)
        assertFalse(offense.players.any { it.player.id == relief.id })
        assertFalse(defense.players.any { it.player.id == runner.id })
        assertEquals(1, PlayerStatisticsProjection.calculate(visitors, runner, offense.games, year = null).statistics.batting.runs)
        assertEquals(2, PlayerStatisticsProjection.calculate(hosts, relief, defense.games, year = null).statistics.pitching.runs)
    }
}
