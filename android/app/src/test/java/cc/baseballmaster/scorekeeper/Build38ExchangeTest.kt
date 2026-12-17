package cc.baseballmaster.scorekeeper

import androidx.room.Room
import cc.baseballmaster.core.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Synthetic games only. Use the production Room writer and the actual full-device exporter. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class Build38ExchangeTest {
    private fun id(key: String) = UUID.nameUUIDFromBytes("bm-038/$key".encodeToByteArray()).toString()
    private fun team(label: String, opponent: Boolean) = Team(id(label), label, (1..12).map {
        Player(id("$label-$it"), "$label$it", it.toString(), position = (it - 1) % 9 + 1)
    }, isOpponent = opponent)
    private val home = team("合成守方", true)
    private val away = team("合成攻方", false)
    private val output = System.getenv("BM_038_OUTPUT")?.let(::File)
    private val reportJson = Json { prettyPrint = true }
    private val context get() = RuntimeEnvironment.getApplication()
    private val time = 1_797_500_000_000L

    private suspend fun <T> database(name: String, block: suspend GameRepository.() -> T): T {
        val db = Room.databaseBuilder(context, LocalDatabase::class.java, name).build()
        return try { GameRepository(db).block() } finally { db.close() }
    }

    private inner class Example(val name: String, val repo: GameRepository, val start: Long) {
        lateinit var game: Game
        suspend fun record(input: Command) {
            val before = game
            val command = input.copy(at = start + (before.revision + 1) * 1000)
            val op = id("$name-${before.revision}")
            game = repo.command(before.id, command, before.revision, op)
            val entry = game.entries.last()
            assertEquals(name, game.journal.last().command.playRuling, entry.playRuling)
            assertEquals(name, if (input.kind == "pitcher") null else 1, game.journal.last().command.earnedRunVersion)
            assertEquals(name, before.cursor + 1, game.cursor)
            assertEquals(name, op, entry.id)
        }
        suspend fun hit(outcome: Outcome = Outcome.single) = record(Command("play", outcome = outcome))
        suspend fun pitch(action: PitchAction) = record(Command("pitch", pitch = action))
        fun move(origin: Int, target: Int) =
            Decision(if (origin == 0) game.batter.id else requireNotNull(game.bases[origin - 1]), origin, target)
        suspend fun occupySecondAndThird() {
            hit()
            hit(Outcome.double)
        }
        suspend fun ordinaryHit(vararg actions: PlayAction, ruling: PlayRuling? = null) =
            record(Command("play", outcome = Outcome.single, decisions = MatchEngine.suggested(game, Outcome.single),
                followUps = actions.toList(), playRuling = ruling))
        suspend fun loose(passed: Boolean, receiver: Boolean = false) {
            hit(Outcome.double)
            val credit = if (passed) RunnerDefenseCredit.PassedBall(game.fieldingPositions.getValue(2)) else null
            record(Command("runner", runnerKind = if (passed) "passedBall" else "wildPitch",
                decisions = listOf(move(2, 3).copy(runnerDefense = credit)),
                followUps = listOf(PlayAction(if (receiver) ActionKind.receivingError else ActionKind.throwingError,
                    listOf(AdvanceLeg(2, 3, 4)), listOf(2, 5), 3, if (receiver) 5 else 2))))
        }
        fun verify() {
            val restored = GameJson.decodeFromString<Game>(GameJson.encodeToString(game))
            val replay = MatchEngine.redo(MatchEngine.undo(restored))
            assertEquals(name, game.situation(), replay.situation())
            assertEquals(name, game.pitching, replay.pitching)
            assertEquals(name, game.batting, replay.batting)
            assertEquals(name, game.reportFielding, replay.reportFielding)
            assertEquals(name, game.runnerPitcherIDs, replay.runnerPitcherIDs)
            val frame = LiveProjection.create(restored, includeBoxScore = true)
            val details = frame.getValue("entries").jsonArray.flatMap { it.jsonObject.getValue("details").jsonArray }
            assertEquals(name, game.entries.map { it.id }, details.map { it.jsonObject.getValue("id").jsonPrimitive.content })
            assertEquals(name, game.entries.last().text, details.last().jsonObject.getValue("text").jsonPrimitive.content)
        }
    }

    @Test fun nativeGameMatrixSurvivesUndoReopenAndDeviceBackup() = runBlocking {
        val dbName = "bm-038-${UUID.randomUUID()}.db"
        val games = linkedMapOf<String, Game>()
        try {
            database(dbName) {
                importRosters(listOf(home, away))
                suspend fun example(name: String, expected: Int, block: suspend Example.() -> Unit) {
                    val start = time + games.size * 60_000L
                    val sample = Example(name, this, start)
                    sample.game = createPreparedGame(MatchFactory.create(id(name), home, away,
                        Rules(innings = if (name.startsWith("C14")) 1 else 6), away.id).copy(createdAt = start))
                    try {
                        sample.block()
                        val g = sample.game
                        assertEquals(name, expected, g.homeRuns + g.awayRuns)
                        sample.verify()
                        games[name] = g
                    } catch (failure: Throwable) {
                        throw AssertionError("$name · ${failure.message}", failure)
                    }
                }
                fun e9(vararg legs: AdvanceLeg) = PlayAction(ActionKind.fieldingError, legs.toList(), errorPosition = 9)
                example("A1", 1) { loose(true) }
                example("A2", 1) { loose(true, receiver = true) }
                example("B", 0) { ordinaryHit(e9(AdvanceLeg(0, 1, 3))) }
                example("C01", 1) { loose(false) }
                example("C02", 2) {
                    repeat(3) { hit() }
                    repeat(3) { pitch(PitchAction.ball) }
                    record(Command("pitch", pitch = PitchAction.ball, playRuling = PlayRuling(
                        pitchCase = "fourthBallWP", pitchAdvances = listOf(2, 4))))
                    assertEquals(1, game.batting.values.sumOf { it.runsBattedIn })
                }
                example("C03", 0) {
                    repeat(2) { pitch(PitchAction.calledStrike) }
                    record(Command("droppedThirdStrike", decisions = listOf(move(0, 1)),
                        playRuling = PlayRuling(pitchCase = "thirdStrikePB")))
                    assertEquals(1, game.reportFielding.values.sumOf { it.passedBalls ?: 0 })
                }
                example("C04", 0) {
                    hit()
                    record(Command("runner", runnerKind = "stolenBase", decisions = listOf(move(1, 2)),
                        followUps = listOf(PlayAction(ActionKind.throwingError, listOf(AdvanceLeg(1, 2, 3)), listOf(2, 6), 2, 2))))
                }
                example("C05", 0) {
                    hit(); hit()
                    record(Command("runner", runnerKind = "doubleSteal", decisions = listOf(
                        move(2, -1).copy(runnerDefense = RunnerDefenseCredit.CaughtStealing(
                            game.fieldingPositions.getValue(2), game.fieldingPositions.getValue(5), 3)), move(1, 2))))
                }
                example("C06", 0) {
                    hit()
                    record(Command("runner", runnerKind = "pickoff", decisions = listOf(move(1, -1)),
                        playRuling = PlayRuling(pitchCase = "rundownBack", pitchOrigin = 1, pitchRoute = listOf(1, 3, 6, 3))))
                    assertEquals(1, game.totalPitches)
                }
                example("C06b", 1) {
                    hit(Outcome.double)
                    record(Command("runner", runnerKind = "defensiveErrorAdvance", pitch = PitchAction.ball,
                        includesPitch = true, decisions = listOf(move(2, 0)), followUps = listOf(PlayAction(
                            ActionKind.throwingError, listOf(AdvanceLeg(2, 2, 4)), listOf(2), 2, 2, pickoff = true))))
                    assertEquals(1, game.balls)
                    assertEquals(2, game.totalPitches)
                }
                example("C07", 0) {
                    hit()
                    record(Command("play", outcome = Outcome.single, decisions = listOf(move(1, 3), move(0, 1)),
                        followUps = listOf(PlayAction(ActionKind.relay, listOf(AdvanceLeg(0, 1, 2)), listOf(9, 5), 3))))
                }
                example("C08", 2) {
                    occupySecondAndThird()
                    ordinaryHit(e9(AdvanceLeg(2, 3, 4), AdvanceLeg(0, 1, 2)))
                    assertEquals(1, game.homeErrors)
                    assertEquals(1, game.batting.values.sumOf { it.runsBattedIn })
                }
                example("C09", 1) {
                    hit()
                    record(Command("play", outcome = Outcome.single, decisions = listOf(move(1, 3), move(0, 1))))
                    record(Command("play", outcome = Outcome.fieldersChoice, decisions = listOf(move(3, 4), move(1, -1), move(0, 1)),
                        playRuling = PlayRuling(battingCall = "doublePlayDrop", battingRoute = listOf(6, 4, 3), battingError = 3)))
                }
                example("C10", 1) {
                    hit(Outcome.triple)
                    record(Command("play", outcome = Outcome.sacrificeFly, decisions = listOf(move(3, 4), move(0, 1)),
                        playRuling = PlayRuling(battingCall = "sacrificeError", battingRoute = listOf(9), battingError = 9)))
                }
                example("C11", 0) {
                    ordinaryHit(ruling = PlayRuling(battingCall = "awardAtPitch", battingRoute = listOf(6), battingError = 6))
                }
                example("C12", 0) {
                    hit(Outcome.flyOut); hit(Outcome.triple)
                    record(Command("play", outcome = Outcome.flyOut, decisions = listOf(move(3, 4), move(0, -1)),
                        playRuling = PlayRuling(battingCall = "interferenceAward", battingError = 2)))
                }
                example("C13", 1) {
                    repeat(2) { hit(Outcome.flyOut) }
                    occupySecondAndThird()
                    record(Command("play", outcome = Outcome.single, decisions = listOf(
                        move(3, 4).copy(scoredBeforeThirdOut = true), move(2, 4).copy(scoredBeforeThirdOut = false), move(0, 1)),
                        timingRunCounts = true, playRuling = PlayRuling(thirdOut = "tag"),
                        followUps = listOf(PlayAction(ActionKind.tagOut, listOf(AdvanceLeg(0, 1, -1)), listOf(9, 4), 2))))
                    assertFalse(game.isTop)
                }
                for (homer in listOf(false, true)) example(if (homer) "C14-HR" else "C14", if (homer) 3 else 1) {
                    repeat(3) { hit(Outcome.flyOut) }
                    occupySecondAndThird()
                    hit(if (homer) Outcome.homeRun else Outcome.double)
                    assertEquals("walkOff", game.pendingDecision)
                    assertEquals(if (homer) 4 else 1, game.journal.last().command.playRuling?.walkOffBases)
                }
                example("ER", 2) {
                    ordinaryHit(e9(AdvanceLeg(0, 1, 3))); hit(Outcome.homeRun)
                    assertEquals(2, game.pitching.values.sumOf { it.earnedRuns })
                }
            }
            val device = database(dbName) { exportDeviceBackup(away.id) }
            val decoded = AndroidDeviceBackup.decode(device)
            val byID = decoded.games.associate { it.id to GameJson.decodeFromString<Game>(it.payload) }
            assertEquals(games.values.associateBy { it.id }, byID)
            output?.let { dir ->
                dir.mkdirs()
                File(dir, "android-build38.bmandroid").writeBytes(device)
                val index = buildJsonObject {
                    games.forEach { (label, g) ->
                        put(label, buildJsonObject {
                            put("id", g.id); put("situation", GameJson.encodeToJsonElement(g.situation()))
                            put("entry", GameJson.encodeToJsonElement(g.entries.last()))
                            put("command", GameJson.encodeToJsonElement(g.journal.last().command))
                            put("pitching", GameJson.encodeToJsonElement(g.pitching))
                            put("batting", GameJson.encodeToJsonElement(g.batting))
                            put("fielding", GameJson.encodeToJsonElement(g.reportFielding))
                        })
                        val one = decoded.copy(games = decoded.games.filter { it.id == g.id },
                            operations = decoded.operations.filter { it.gameID == g.id })
                        File(dir, "$label.bmandroid").writeBytes(AndroidDeviceBackup.encode(one))
                    }
                }
                File(dir, "cases.json").writeText(reportJson.encodeToString(index))
            }
            val apple = System.getenv("BM_038_IOS")?.let { File(it, "apple-after-android.bmbackup") }
            if (apple?.isFile == true) verifyContinuation(dbName, apple.readBytes(), games.getValue("C02"), byID)
        } finally {
            context.deleteDatabase(dbName)
        }
        Unit
    }
    private suspend fun verifyContinuation(name: String, input: ByteArray, c02: Game, before: Map<String, Game>) {
        val root = kotlin.io.path.createTempDirectory("build38-recovery").toFile()
        try {
            val others = database(name) {
                val dao = db.dao()
                val untouched = dao.allGames().filterNot { it.id == c02.id }.associateBy { it.id }
                val teams = dao.allTeams().associateBy { it.id }
                val local = exportDeviceBackup(away.id)
                val preview = previewDeviceMerge(input, away.id)
                val incoming = AppleSourceBackup.prepare(input).games().single { it.id == c02.id }
                val altered = incoming.journal.toMutableList()
                val first = altered.first()
                val different = requireNotNull(first.command.decisions).map { it.copy(cause = "error", errorPosition = 9) }
                altered[0] = first.copy(command = first.command.copy(decisions = different))
                assertEquals(MergeStatus.CONFLICT, compareHistory(c02, incoming.copy(journal = altered)))
                val report = preview.rows.joinToString("\n") { "${it.id} ${it.status} ${it.reason}" }
                output?.let { File(it, "c02-merge.txt").writeText(report) }
                assertEquals(report, before.keys, preview.rows.map { it.id }.toSet())
                assertEquals(report, 19, preview.rows.count { it.status == MergeStatus.DUPLICATE })
                val selected = setOf(c02.id)
                assertEquals(report, selected, preview.rows.filter { it.status == MergeStatus.CONTINUATION }.map { it.id }.toSet())
                assertTrue(runCatching { mergeDeviceBackup(input, away.id, preview, selected, root) }.isFailure)
                assertArrayEquals(local, exportDeviceBackup(away.id))
                assertEquals(1, mergeDeviceBackup(input, away.id, preview, selected, root, confirmed = selected))
                assertArrayEquals(local, MergeRecovery.files(root).single().readBytes())
                assertEquals(teams, dao.allTeams().associateBy { it.id })
                assertEquals(untouched, dao.allGames().filterNot { it.id == c02.id }.associateBy { it.id })
                assertTrue(previewDeviceMerge(input, away.id).rows.all { it.status == MergeStatus.DUPLICATE })
                untouched
            }
            val next = database(name) {
                val rows = db.dao().allGames()
                assertEquals(20, rows.size)
                val g = GameRepository.decode(rows.single { it.id == c02.id })
                assertEquals(c02.cursor + 1, g.cursor)
                assertEquals(c02.totalPitches + 1, g.totalPitches)
                assertEquals(PitchAction.calledStrike, g.journal.last().command.pitch)
                assertEquals(1, g.strikes)
                assertEquals(2, g.awayRuns)
                assertEquals(c02.batting.values.sumOf { it.runsBattedIn }, g.batting.values.sumOf { it.runsBattedIn })
                command(g.id, Command("pitch", pitch = PitchAction.ball, at = g.updatedAt + 60_000L),
                    g.revision, id("c02-after-iphone-ball"))
            }
            database(name) {
                val all = db.dao().allGames()
                assertEquals(others, all.filterNot { it.id == c02.id }.associateBy { it.id })
                assertEquals(next, GameRepository.decode(all.single { it.id == c02.id }))
                assertEquals(1, next.strikes)
                assertEquals(1, next.balls)
                val result = exportDeviceBackup(away.id)
                assertEquals(20, AndroidDeviceBackup.decode(result).games.size)
                output?.let { File(it, "android-c02-resumed.bmandroid").writeBytes(result) }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun nativeProMixedRunnerDetails() = runBlocking {
        val name = "bm-038-pro-${UUID.randomUUID()}.db"
        try {
            database(name) {
                importRosters(listOf(home, away))
                val sample = Example("Pro-95", this, time)
                sample.game = createPreparedGame(MatchFactory.create(id("Pro-95"), home, away,
                    Rules(recordingMethod = "situation"), away.id).copy(createdAt = time))
                with(sample) {
                    hit()
                    record(Command("play", outcome = Outcome.single, recordingMethod = "situation",
                        decisions = listOf(move(1, -1).copy(cause = "tag", route = listOf(9, 5)), move(0, 1)),
                        observation = Observation("line", "region", "right", fielding = Fielding(listOf(9, 5)))))
                    verify()
                    assertEquals(1, game.outs)
                    assertEquals(2, game.awayHits)
                    assertEquals(1, game.reportFielding.getValue(game.fieldingPositions.getValue(5)).putouts)
                    assertEquals(1, game.reportFielding.getValue(game.fieldingPositions.getValue(9)).assists)
                }
            }
            val bytes = database(name) { exportDeviceBackup(away.id) }
            assertEquals(1, AndroidDeviceBackup.decode(bytes).games.size)
            output?.let { File(it.parentFile, "pro").apply { mkdirs() }.resolve("android-pro-95.bmandroid").writeBytes(bytes) }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test fun previousBuildSourceBackupsStillRestore() = runBlocking {
        val old = output?.parentFile?.parentFile?.resolve("f09/returns")
        org.junit.Assume.assumeTrue("Requires Build 37 exchange files", old?.isDirectory == true)
        val files = requireNotNull(old).walk().filter { it.name == "whole.bmandroid" }.toList()
        assertTrue(files.isNotEmpty())
        for (file in files) {
            val name = "bm-037-${UUID.randomUUID()}.db"
            try {
                val team = database(name) { restoreDeviceBackup(file.readBytes()) }
                database(name) {
                    val before = AndroidDeviceBackup.decode(file.readBytes())
                    val after = AndroidDeviceBackup.decode(exportDeviceBackup(team))
                    assertEquals(file.parent, before.games.associateBy { it.id }, after.games.associateBy { it.id })
                    assertEquals(file.parent, before.appleBackups, after.appleBackups)
                }
            } finally {
                context.deleteDatabase(name)
            }
        }
        Unit
    }

    /** BM_038_IOS contains the iPhone-generated 17-game fixture, including two corrections. */
    // The cancelled homer remains in the operation journal. The award was issued
    // after it, but must charge the batter and runners from before the homer.
    private fun checkCancelledDouble(game: Game) {
        val homer = game.journal.single { it.command.outcome == Outcome.homeRun }
        val award = game.journal.single { it.command.adjudication?.previousPlay == "cancel" }
        val event = game.entries.single { it.id == award.id }
        assertEquals(2, requireNotNull(homer.context).batterIndex)
        assertEquals(3, requireNotNull(award.context).batterIndex)
        assertTrue(award.bases.all { it == null })
        assertNotEquals(homer.batterID, award.batterID)
        assertEquals(homer.batterID, event.batterID)
        assertEquals(homer.bases, requireNotNull(event.before).bases)
        assertEquals(2, homer.bases.filterNotNull().size)
        assertFalse(game.entries.any { it.id == homer.id })
        assertEquals(1, award.command.adjudication?.earnedRuns)
        assertEquals(Outcome.double, event.outcome)
        assertEquals(listOf(null, homer.batterID, null), game.bases)
        assertEquals(2, game.awayRuns)
        assertEquals(1, game.awayHits)
        assertEquals(1, game.batting.getValue(homer.batterID).doubles)
        assertEquals(0, game.batting.values.sumOf { it.homeRuns })
        assertEquals(2, game.batting.getValue(homer.batterID).runsBattedIn)
        assertEquals(2, game.batting.values.sumOf { it.runsBattedIn })
        assertEquals(listOf(1, 1), event.earnedReviewLimits.values.toList())
        event.earnedReviewLimits.keys.forEach { assertEquals(1, game.pitching.getValue(it).runs) }
        if (award.statisticsRuling == null) {
            assertTrue(event.needsSplitEarnedReview)
            assertTrue(game.historyRevisions.isEmpty())
        } else {
            assertFalse(event.needsReview)
            val audit = game.historyRevisions.single()
            assertEquals(audit.previousRecords.map { it.id }.toSet(), audit.appliedOperationIDs)
            val prior = game.journal.take(audit.previousRecords.size).map {
                if (it.id == award.id) it.copy(edited = false, statisticsRuling = null) else it
            }
            assertEquals(audit.previousRecords, prior)
        }
    }

    @Test fun nativeSplitAwardRetainsTheOriginalCommandAcrossCorrection() = runBlocking {
        nativeSplitAward(cancel = false)
    }

    @Test fun nativeCancelledHomerKeepsItsJournalAndAssignsTheDoubleToTheRightBatter() = runBlocking {
        nativeSplitAward(cancel = true)
    }

    private suspend fun nativeSplitAward(cancel: Boolean) {
        val scenario = if (cancel) "cancel" else "split"
        val name = "manual-" + UUID.randomUUID() + ".db"
        try {
            val pending = database(name) {
                importRosters(listOf(home, away))
                val sample = Example(scenario, this, time)
                sample.game = createPreparedGame(MatchFactory.create(id(scenario), home, away, Rules(), away.id).copy(createdAt = time))
                with(sample) {
                    record(Command("intentionalWalk"))
                    record(Command("pitcher", playerID = home.players.last().id))
                    record(Command("intentionalWalk"))
                    val advances = listOf(move(2, 4), move(1, 4), move(0, 2))
                    if (cancel) {
                        hit(Outcome.homeRun)
                        assertEquals(3, game.awayRuns)
                    }
                    record(Command("adjudication", runnerKind = "catcherInterference",
                        decisions = advances,
                        adjudication = Ruling(previousPlay = if (cancel) "cancel" else "notApplicable",
                            plateAppearance = "batterFirst", countsAsAtBat = true,
                            battingCredit = "double", runsBattedIn = 2, earnedRuns = 1, ballStatus = "delayedDead")))
                    verify()
                    game
                }
            }
            if (cancel) checkCancelledDouble(pending)
            val event = pending.entries.last()
            assertTrue(event.needsSplitEarnedReview)
            assertEquals(0, pending.pitching.values.sumOf { it.earnedRuns })
            suspend fun GameRepository.exportPhase(phase: String, expected: Game) {
                val bytes = exportDeviceBackup(away.id)
                assertEquals(expected, GameRepository.decode(db.dao().allGames().single()))
                assertEquals(1, AndroidDeviceBackup.decode(bytes).games.size)
                output?.let { it.mkdirs(); File(it, "android-$scenario-$phase.bmandroid").writeBytes(bytes) }
            }
            val corrected = database(name) {
                if (!cancel) exportPhase("pending", pending)
                val draft = History.draft(pending)
                val allocation = event.earnedReviewLimits.mapValues { if (it.key == pending.pitcher.id) 0 else 1 }
                val reviewed = draft.records.last().copy(edited = true, statisticsRuling = StatisticsRuling(2, allocation))
                val next = draft.copy(reason = "逐投手指定", records = draft.records.dropLast(1) + reviewed)
                val preview = History.preview(pending, next)
                assertTrue(preview.conflict, preview.canSave)
                val game = saveCorrection(next, id("review-$scenario"))
                assertEquals(1, game.pitching.values.sumOf { it.earnedRuns })
                assertEquals(1, game.pitching.getValue(home.players.first().id).earnedRuns)
                assertEquals(0, game.pitching.getValue(pending.pitcher.id).earnedRuns)
                assertEquals(pending.journal, game.historyRevisions.single().previousRecords)
                assertEquals(pending.journal.last().command, game.journal.last().command)
                assertFalse(game.entries.last().needsReview)
                game
            }
            val result = if (cancel) database(name) {
                assertEquals(corrected, GameRepository.decode(db.dao().allGames().single()))
                val continued = command(corrected.id, Command("pitch", pitch = PitchAction.calledStrike,
                    at = corrected.updatedAt + 60_000L), corrected.revision, id("cancel-strike"))
                assertEquals(1, continued.strikes)
                assertEquals(corrected.journal, continued.journal.dropLast(1))
                assertEquals(corrected.historyRevisions, continued.historyRevisions)
                checkCancelledDouble(continued)
                continued
            } else corrected
            database(name) {
                exportPhase("reviewed", result)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun iPhoneSplitAwardsKeepTheTotalAndOnlyAssignItAfterReview() = runBlocking {
        iPhoneSplitAwards(cancel = false)
    }

    @Test fun iPhoneCancelledHomerPreservesTheAwardContextThroughBothReturnFormats() = runBlocking {
        iPhoneSplitAwards(cancel = true)
    }

    private suspend fun iPhoneSplitAwards(cancel: Boolean) {
        val scenario = if (cancel) "split-cancel" else "split"
        for (pending in listOf(true, false)) {
            val phase = if (pending) "pending" else "reviewed"
            val file = System.getenv("BM_038_IOS")?.let { File(it, "ios-$scenario-$phase.bmbackup") }
            org.junit.Assume.assumeTrue("Set BM_038_IOS to run both split awards", file?.isFile == true)
            val input = requireNotNull(file).readBytes()
            val name = "split-" + UUID.randomUUID() + ".db"
            val restored = "restored-$name"
            suspend fun GameRepository.current() = GameRepository.decode(db.dao().allGames().single())
            try {
                val receipt = database(name) { importAppleBackup(input) }
                val original = database(name) { current() }
                if (cancel) checkCancelledDouble(original)
                val record = original.journal.single { it.command.kind == "adjudication" }
                val event = original.entries.single { it.id == record.id }
                val b = requireNotNull(event.pitcherID)
                val a = event.earnedReviewLimits.keys.single { it != b }
                assertEquals(1, record.command.adjudication?.earnedRuns)
                assertEquals(2, original.awayRuns)
                assertTrue(original.openingPitchRecorded)
                assertEquals(pending, event.needsSplitEarnedReview)
                assertEquals(pending, record.statisticsRuling == null)
                assertEquals(1, original.pitching.getValue(a).runs)
                assertEquals(1, original.pitching.getValue(b).runs)
                assertEquals(if (pending) 0 else 1, original.pitching.getValue(a).earnedRuns)
                assertEquals(0, original.pitching.getValue(b).earnedRuns)
                val revised = if (pending) database(name) {
                    val draft = History.draft(original)
                    val reviewed = record.copy(edited = true, statisticsRuling = StatisticsRuling(2, mapOf(a to 0, b to 1)))
                    val next = draft.copy(reason = "复核换投后的责任", records = draft.records.dropLast(1) + reviewed)
                    val preview = History.preview(original, next)
                    assertTrue(preview.conflict, preview.canSave)
                    saveCorrection(next, id("$scenario-confirm"))
                } else original
                val continued = database(name) {
                    assertEquals(revised, current())
                    command(original.id, Command("pitch", pitch = PitchAction.calledStrike, at = revised.updatedAt + 60_000L),
                        revised.revision, id("$scenario-strike-$phase"))
                }
                if (cancel) checkCancelledDouble(continued)
                assertEquals(revised.journal, continued.journal.dropLast(1))
                assertEquals(revised.historyRevisions, continued.historyRevisions)
                assertEquals(1, continued.strikes)
                assertEquals(if (pending) 0 else 1, continued.balls)
                assertEquals(if (pending) 0 else 1, continued.pitching.getValue(a).earnedRuns)
                assertEquals(if (pending) 1 else 0, continued.pitching.getValue(b).earnedRuns)
                assertEquals(record.command, continued.journal.single { it.id == record.id }.command)
                assertFalse(continued.entries.single { it.id == record.id }.needsReview)
                val (apple, android) = database(name) {
                    assertEquals(continued, current())
                    assertArrayEquals(input, exportAppleBackup(receipt.id, original = true))
                    exportAppleBackup(receipt.id) to exportDeviceBackup(receipt.currentTeamID)
                }
                assertEquals(continued, AppleSourceBackup.validateLineage(input, apple).games(receipt.id).single())
                database(restored) {
                    restoreDeviceBackup(android)
                    assertEquals(continued, current())
                    assertArrayEquals(apple, exportAppleBackup(receipt.id))
                }
                output?.let { dir ->
                    dir.mkdirs()
                    File(dir, "ios-$scenario-$phase-return.bmbackup").writeBytes(apple)
                    File(dir, "ios-$scenario-$phase-return.bmandroid").writeBytes(android)
                }
            } finally {
                context.deleteDatabase(name)
                context.deleteDatabase(restored)
            }
        }
    }

    @Test fun iPhoneRulingsRestoreContinueAndReturnAfterDatabaseReopen() = runBlocking {
        val file = System.getenv("BM_038_IOS")?.let { File(it, "ios-rulings.bmbackup") }
        org.junit.Assume.assumeTrue("Set BM_038_IOS to run the iPhone exchange", file?.isFile == true)
        val input = requireNotNull(file).readBytes()
        val dbName = "bm-038-ios-${UUID.randomUUID()}.db"
        val returnedName = "bm-038-return-${UUID.randomUUID()}.db"
        suspend fun GameRepository.library() = db.dao().allGames().associate { it.id to GameRepository.decode(it) }
        try {
            val (receipt, initial) = database(dbName) {
                val receipt = importAppleBackup(input)
                assertEquals(17, receipt.gameCount)
                assertArrayEquals(input, exportAppleBackup(receipt.id))
                receipt to library()
            }
            assertEquals(17, initial.size)
            assertEquals(2, initial.values.count { it.historyRevisions.isNotEmpty() })
            val walk = initial.values.single { it.journal.last().command.playRuling?.pitchCase == "fourthBallWP" }
            assertEquals(2, walk.awayRuns)
            assertEquals(1, walk.batting.values.sumOf { it.runsBattedIn })
            val next = database(dbName) {
                assertEquals(initial, library())
                assertTrue(importAppleBackup(input).alreadyPresent)
                command(walk.id, Command("pitch", pitch = PitchAction.calledStrike, at = walk.updatedAt + 60_000L),
                    walk.revision, id("ios-c02-strike"))
            }
            assertEquals(1, next.strikes)
            assertEquals(walk.totalPitches + 1, next.totalPitches)
            assertEquals(walk.journal, next.journal.dropLast(1))
            val final = initial + (next.id to next)
            val (apple, android) = database(dbName) {
                assertEquals(final, library())
                assertArrayEquals(input, exportAppleBackup(receipt.id, original = true))
                exportAppleBackup(receipt.id) to exportDeviceBackup(receipt.currentTeamID)
            }
            assertEquals(final, AppleSourceBackup.validateLineage(input, apple).games(receipt.id).associateBy { it.id })
            database(returnedName) {
                restoreDeviceBackup(android)
                assertEquals(final, library())
                assertArrayEquals(apple, exportAppleBackup(receipt.id))
            }
            output?.let { dir ->
                dir.mkdirs()
                File(dir, "ios-rulings-return.bmbackup").writeBytes(apple)
                File(dir, "ios-rulings-return.bmandroid").writeBytes(android)
            }
        } finally {
            context.deleteDatabase(dbName)
            context.deleteDatabase(returnedName)
        }
        Unit
    }
}
