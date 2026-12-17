package cc.baseballmaster.core

import java.io.File
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class Build38AppleReturnTest {
    private fun sample(): ByteArray {
        val file = System.getenv("BM_038_IOS")?.let { File(it, "ios-rulings.bmbackup") }
        assumeTrue("Set BM_038_IOS to run the iPhone exchange", file?.isFile == true)
        return requireNotNull(file).readBytes()
    }
    private fun id(key: String) = UUID.nameUUIDFromBytes("build-38-apple/$key".encodeToByteArray()).toString()
    private fun AppleSourceBackup.game(id: String) = games().single { it.id == id }

    @Test fun versionAndRulingMustBeUnderstood() {
        val legacy = Command("play", outcome = Outcome.single)
        val wire = GameJson.encodeToJsonElement(legacy).jsonObject
        assertFalse("playRuling" in wire || "earnedRunVersion" in wire)
        for (bad in listOf(
            """{"playRuling":{"thirdOut":"newRule"}}""",
            """{"playRuling":{"battingCall":"sacrificeError","extra":true}}""",
            """{"playRuling":{"pitchCase":"rundownBack","pitchRoute":[10]}}""",
            """{"earnedRunVersion":2}""",
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                GameJson.decodeFromJsonElement<Command>(JsonObject(wire + GameJson.parseToJsonElement(bad).jsonObject))
            }
        }
    }

    @Test fun sourceCorrectionsKeepBothEarlierJournalsAndAfterHalfScore() {
        val input = sample()
        var source = AppleSourceBackup.prepare(input)
        val originalID = source.digest
        val prior = source.games().associateBy { it.id }
        val corrected = prior.values.filter { it.historyRevisions.isNotEmpty() }
        assertEquals(2, corrected.size)
        for (game in corrected) {
            val changed = game.historyRevisions.single().previousRecords.last().command
            val tag = changed.playRuling?.thirdOut == "tag"
            val name = if (tag) "C13" else "C08"
            source = source.correct(game.id, game.cursor - 1, changed, "复核$name", id(name), game.updatedAt + 120_000)
            val after = source.game(game.id)
            assertEquals(name, if (tag) 1 else 2, after.awayRuns)
            assertEquals(name, game.journal, after.historyRevisions.last().previousRecords)
            assertEquals(name, 2, after.historyRevisions.size)
            if (tag) {
                assertFalse(after.isTop)
                assertEquals(0, after.outs)
                val raw = AppleBackupEnvelope.inspect(source.export()).snapshot.getValue("games").jsonArray
                    .single { it.jsonObject.getValue("id").jsonPrimitive.content.equals(after.id, true) }
                    .jsonObject.getValue("state").jsonObject
                assertNull(raw["runnerPitcherIDs"])
                assertNull(raw["unearnedRunnerIDs"])
                val events = raw.getValue("scoringEvents").jsonArray
                val scoring = events[events.lastIndex - 1].jsonObject
                assertEquals(1, scoring.getValue("effectiveScorerIDs").jsonArray.size)
                assertTrue(scoring.getValue("afterSituation").jsonObject.getValue("isTop").jsonPrimitive.boolean)
                assertEquals(1, events.last().jsonObject.getValue("afterSituation").jsonObject
                    .getValue("awayRunsByInning").jsonArray.first().jsonPrimitive.int)
            } else assertEquals(1, after.homeErrors)
            source = source.appendPitch(game.id, PitchAction.ball, id("$name-ball"), after.updatedAt + 1_000L)
            assertEquals(1, source.game(game.id).balls)
        }
        val result = AppleSourceBackup.validateLineage(input, source.export())
        assertEquals(prior.filterValues { it.historyRevisions.isEmpty() },
            result.games(originalID).filter { it.historyRevisions.isEmpty() }.associateBy { it.id })
        System.getenv("BM_038_OUTPUT")?.let { File(it, "ios-c08-c13-revised.bmbackup").writeBytes(result.export()) }
    }

    @Test fun importedFourthBallCanBeReducedToOnlyForcedAdvances() {
        val input = sample()
        val source = AppleSourceBackup.prepare(input)
        val g = source.games().single { it.journal.last().command.playRuling?.pitchCase == "fourthBallWP" }
        val changed = source.correct(g.id, g.cursor - 1, g.journal.last().command.copy(playRuling = null),
            "取消额外推进", id("forced"), g.updatedAt + 120_000L)
        val result = AppleSourceBackup.validateLineage(input, changed.export()).game(g.id)
        assertEquals(g.totalPitches, result.totalPitches)
        assertEquals(1, result.awayRuns)
        assertEquals(1, result.batting.values.sumOf { it.runsBattedIn })
        assertNull(result.journal.last().command.playRuling)
        assertTrue(result.bases.all { it != null })
        val undo = changed.correct(g.id, result.cursor - 1, g.journal.last().command, "恢复暴投推进",
            id("restore-wp"), g.updatedAt + 180_000)
        val restored = AppleSourceBackup.validateLineage(input, undo.export()).game(g.id)
        assertEquals(g.situation(), restored.situation())
        assertEquals(2, restored.historyRevisions.size)
        assertEquals(g.totalPitches, restored.totalPitches)
        System.getenv("BM_038_OUTPUT")?.let { File(it, "ios-c02-forced.bmbackup").writeBytes(changed.export()) }
    }

    @Test fun importedFourthBallCanReceiveManualEarnedRunReview() {
        val input = sample()
        val source = AppleSourceBackup.prepare(input)
        val game = source.games().single { it.journal.last().command.playRuling?.pitchCase == "fourthBallWP" }
        val ruling = StatisticsRuling(1, mapOf(game.pitcher.id to 1))
        val record = game.journal.last().copy(edited = true, statisticsRuling = ruling)
        val amended = source.correctRecord(game.id, game.cursor - 1, record, "复核暴投自责分", id("stat"), game.updatedAt + 120_000)
        val result = AppleSourceBackup.validateLineage(input, amended.export()).game(game.id)
        assertEquals(1, result.pitching.getValue(game.pitcher.id).earnedRuns)
        assertEquals(2, result.awayRuns)
        assertEquals(1, result.batting.values.sumOf { it.runsBattedIn })
        assertEquals(ruling, result.journal.last().statisticsRuling)
        assertEquals(game.journal, result.historyRevisions.single().previousRecords)
        System.getenv("BM_038_OUTPUT")?.let { File(it, "ios-c02-reviewed.bmbackup").writeBytes(amended.export()) }
    }

    @Test fun walkOffTouchBeforeFinalTagSurvivesReturnContinueAndReopen() {
        val time = 1_798_000_000_000L
        fun team(label: String, other: Boolean) = Team(id(label), label, (1..9).map {
            Player(id("$label-$it"), "$label$it", it.toString(), position = it)
        }, isOpponent = other)
        val home = team("守", true)
        val away = team("攻", false)
        var g = MatchFactory.create(id("combined"), home, away, Rules(innings = 1), away.id).copy(createdAt = time)
        for (outcome in List(5) { Outcome.flyOut } + listOf(Outcome.single, Outcome.double))
            g = MatchEngine.apply(g, Command("play", outcome = outcome, at = g.updatedAt.coerceAtLeast(time) + 1_000),
                id("hit-${g.cursor}"))
        val input = AppleExportPrototype.encode(g)
        val source = AppleSourceBackup.prepare(input)
        val tag = Command("play", outcome = Outcome.single, at = g.updatedAt + 1_000, decisions = listOf(
            Decision(g.bases[2]!!, 3, 4, scoredBeforeThirdOut = true),
            Decision(g.bases[1]!!, 2, 4, scoredBeforeThirdOut = false), Decision(g.batter.id, 0, 1)),
            timingRunCounts = true, playRuling = PlayRuling(thirdOut = "tag"),
            followUps = listOf(PlayAction(ActionKind.tagOut, listOf(AdvanceLeg(0, 1, -1)), listOf(9, 4), 2)))
        val pending = source.appendCommand(g.id, tag, id("tag"))
        assertTrue(pending.game(g.id).halfEndedAwaitingDecision)
        assertEquals("walkOff", pending.game(g.id).pendingDecision)
        val plain = source.appendCommand(g.id, Command("play", outcome = Outcome.double, at = tag.at), id("plain"))
        assertEquals(1, plain.game(g.id).journal.last().command.playRuling?.walkOffBases)
        for (finish in listOf(true, false)) {
            var result = pending.appendCommand(g.id, Command("decision", flag = finish, at = tag.at + 1000), id("decision-$finish"))
            if (finish) {
                assertEquals("walkOff", result.game(g.id).endReason)
                result = result.appendCommand(g.id, Command("reopen", at = tag.at + 2000), id("reopen"))
            }
            val next = AppleSourceBackup.validateLineage(input, result.export()).game(g.id)
            assertEquals(2, next.inning)
            assertTrue(next.isTop)
            assertEquals(1, next.homeRuns)
            assertEquals(0, next.outs)
            assertFalse(next.halfEndedAwaitingDecision)
            assertNull(next.pendingDecision)
        }
    }

    @Test fun ordinaryWalkOffAndFenceHomeRunCanFinishOrContinue() {
        val input = sample()
        val source = AppleSourceBackup.prepare(input)
        val games = source.games().filter { it.pendingDecision == "walkOff" }
        assertEquals(2, games.size)
        for (game in games) {
            for (finish in listOf(true, false)) {
                val decision = Command("decision", flag = finish, at = game.updatedAt + 120_000L)
                val saved = source.appendCommand(game.id, decision, id("finish-${game.id}-$finish"))
                val result = AppleSourceBackup.validateLineage(input, saved.export()).game(game.id)
                assertEquals(game.homeRuns, result.homeRuns)
                assertEquals(finish, result.isFinal)
                assertNull(result.pendingDecision)
                if (!finish) saved.requireContinuable(game.id)
            }
        }
    }

    @Test fun explicitCatcherPickoffCanAmendAnImportedOrdinaryPitch() {
        val root = System.getenv("BM_IOS_FIXTURES")
        assumeTrue(!root.isNullOrEmpty())
        val input = File(root, "ios-seasons.bmbackup").readBytes()
        val source = AppleSourceBackup.prepare(input)
        val game = source.games().single { !it.isFinal }
        val at = game.updatedAt + 60_000
        val doubled = source.appendCommand(game.id, Command("play", outcome = Outcome.double, at = at), id("double"))
        val pitched = doubled.appendPitch(game.id, PitchAction.ball, id("ball"), at + 1_000)
        val before = pitched.game(game.id)
        val amend = Command("runner", runnerKind = "defensiveErrorAdvance", pitch = requireNotNull(before.attachablePitch()),
            includesPitch = true, decisions = listOf(Decision(requireNotNull(before.bases[1]), 2, 0)),
            followUps = listOf(PlayAction(ActionKind.throwingError, listOf(AdvanceLeg(2, 2, 4)), listOf(2), 2, 2, true)))
        val returned = pitched.correct(game.id, before.cursor - 1, amend, "补入捕手牵制", id("amend"), at + 2_000)
        val after = AppleSourceBackup.validateLineage(input, returned.export()).game(game.id)
        assertEquals(before.totalPitches, after.totalPitches)
        assertEquals(before.balls, after.balls)
        assertEquals(before.cursor, after.cursor)
        assertEquals(1, after.awayRuns)
        assertEquals(1, after.homeErrors)
        assertEquals(id("ball"), after.journal.last().id)
        assertEquals(before.journal, after.historyRevisions.last().previousRecords)
    }
}
