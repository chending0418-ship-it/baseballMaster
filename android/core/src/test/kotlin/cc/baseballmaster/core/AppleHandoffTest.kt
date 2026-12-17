package cc.baseballmaster.core

import java.io.File
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class AppleHandoffTest {
    private fun source(name: String): ByteArray {
        val directory = System.getenv("BM_IOS_FIXTURES")
        assumeTrue("需要 iOS 3.2 双向移交样例", !directory.isNullOrEmpty())
        return File(directory, "$name.bmbackup").readBytes()
    }
    private fun AppleSourceBackup.exportSample(name: String) {
        System.getenv("BM_HANDOFF_RESULTS")?.let { root ->
            File(root, "$name.bmbackup").writeBytes(export())
        }
    }
    private val at = 1_810_000_000_000L
    private fun uuid() = UUID.randomUUID().toString()
    private fun AppleSourceBackup.current() = games().single { !it.isFinal }

    @Test fun allRunningSourcesAcceptOnePitchWithoutChangingEarlierOperations() {
        for (name in listOf("ios-e9", "ios-resumed", "ios-seasons", "ipad-seasons")) {
            val original = source(name)
            val before = AppleSourceBackup.prepare(original)
            val game = before.current()
            before.requireContinuable(game.id)
            val next = before.appendPitch(game.id, PitchAction.calledStrike, uuid(), at)
            val after = AppleSourceBackup.validateLineage(original, next.export()).current()
            assertEquals(game.journal, after.journal.dropLast(1))
            assertEquals(game.bases, after.bases)
            assertEquals(game.historyRevisions, after.historyRevisions)
            assertEquals(game.fielding, after.fielding)
            assertEquals(game.runnerPitcherIDs, after.runnerPitcherIDs)
            assertEquals(game.strikes + 1, after.strikes)
            assertEquals(game.totalPitches + 1, after.totalPitches)
            assertArrayEquals(original, before.export())
        }
    }

    @Test fun e9CorrectionPreservesOperationAndRestoresFromItsActualPreEditJournal() {
        val original = source("ios-e9")
        val initial = AppleSourceBackup.prepare(original)
        val game = initial.current()
        val before = initial.appendPitch(game.id, PitchAction.calledStrike, uuid(), at)
        val old = game.journal.first()
        val changed = old.command.copy(followUps = listOf(old.command.followUps.single().copy(errorPosition = 8)))
        val revisionID = uuid()
        val corrected = before.correct(game.id, 0, changed, "右外野改判为中外野", revisionID, at + 10)
        val result = corrected.appendPitch(game.id, PitchAction.ball, uuid(), at + 20)
        val next = AppleSourceBackup.validateLineage(original, result.export()).current()
        assertEquals(1, next.awayHits)
        assertEquals(1, next.homeErrors)
        assertEquals(game.bases, next.bases)
        assertEquals(1, next.fielding[next.homePositions!![8]]!!.errors)
        assertEquals(0, next.fielding[next.homePositions!![9]]?.errors ?: 0)
        assertEquals(old.id, next.journal.first().id)
        assertEquals(old.command.at, next.journal.first().command.at)
        assertEquals(changed.copy(earnedRunVersion = 1), next.journal.first().command)
        assertEquals(revisionID, next.historyRevisions.single().id)
        assertEquals(before.current().journal, next.historyRevisions.single().previousRecords)
        assertEquals(before.current().journal.map { it.id }, next.historyRevisions.single().appliedOperationIDs.toList())
        assertEquals(1, next.balls)
        assertEquals(1, next.strikes)
        assertArrayEquals(original, initial.export())
    }

    @Test fun substitutionsAndRepeatedHandoffMaintainIndependentPitcherAndDh() {
        for (name in listOf("ios-seasons", "ipad-seasons")) for (lineup in listOf(false, true)) {
            val original = source(name)
            val source = AppleSourceBackup.prepare(original)
            val start = source.current()
            val newPitcher = start.home.players.first { it.id !in start.homePositions!!.values && it.id !in start.homeOrder!! }.id
            val newDh = start.away.players.first { it.id !in start.awayPositions!!.values && it.id !in start.awayOrder!! }.id
            val oldDh = requireNotNull(start.awayDesignatedHitterID)
            val relieved = source.appendCommand(start.id, Command("pitcher", playerID = newPitcher, at = at), uuid())
            val change = if (lineup) Command("lineup", homeSide = false, at = at + 10,
                order = start.awayOrder!!.map { if (it == oldDh) newDh else it }, positions = start.awayPositions,
                designatedHitterID = newDh, lineupReplacements = mapOf(oldDh to newDh))
                else Command("batter", playerID = newDh, at = at + 10)
            val swapped = relieved.appendCommand(start.id, change, uuid())
            val latest = swapped.appendPitch(start.id, PitchAction.calledStrike, uuid(), at + 20)
            val result = AppleSourceBackup.validateLineage(original, latest.export())
            if (lineup) result.exportSample("$name-lineup")
            val game = result.current()
            assertEquals(start.homeOrder, game.homeOrder)
            assertEquals(start.homeDesignatedHitterID, game.homeDesignatedHitterID)
            assertEquals(start.awayPitcherID, game.awayPitcherID)
            assertEquals(newPitcher, game.homePitcherID)
            assertEquals(newDh, game.awayDesignatedHitterID)
            assertEquals(newDh, game.batter.id)
            assertEquals(1, game.pitching[start.pitcher.id]!!.pitches)
            assertEquals(1, game.pitching[newPitcher]!!.strikes)
            assertEquals(setOf(start.pitcher.id, oldDh), game.exitedPlayers)
            assertEquals(source.games().single { it.isFinal }.copy(appleSourceID = result.digest), result.games().single { it.isFinal })
        }
    }

    @Test fun resumedGameCanChangeEarlierErrorAgainAndRetainCatcherAndBothAudits() {
        val original = source("ios-resumed")
        val source = AppleSourceBackup.prepare(original)
        val game = source.current()
        val old = game.journal.last().command
        val changed = old.copy(followUps = listOf(old.followUps.single().copy(errorPosition = 7)))
        val corrected = source.correct(game.id, 2, changed, "再核对责任", uuid(), at)
        val current = corrected.appendPitch(game.id, PitchAction.calledStrike, uuid(), at + 1)
        val after = AppleSourceBackup.validateLineage(original, current.export()).current()
        assertEquals(2, after.historyRevisions.size)
        assertEquals(game.historyRevisions.single(), after.historyRevisions.first())
        assertEquals(2, after.homeErrors)
        assertEquals(2, after.awayHits)
        assertEquals(1, after.awayRuns)
        assertEquals(game.bases, after.bases)
        assertEquals(game.runnerPitcherIDs, after.runnerPitcherIDs)
        assertEquals(1, after.fielding[game.homePositions!![2]]!!.errors)
        assertEquals(1, after.fielding[game.homePositions!![7]]!!.errors)
    }

    @Test fun appendOriginalPitchPassedBallThrowAndHitWithErrorThenContinue() {
        for (attached in listOf(false, true)) {
            val original = source("ios-seasons")
            val source = AppleSourceBackup.prepare(original)
            val id = source.current().id
            val doubled = source.appendCommand(id, Command("play", outcome = Outcome.double, at = at), uuid())
            val start = doubled.current()
            val catcher = start.fieldingPositions.getValue(2)
            val runner = requireNotNull(start.bases[1])
            val command = Command("runner", runnerKind = "passedBall", at = at + 10,
                pitch = if (attached) PitchAction.ball else null, includesPitch = attached,
                decisions = listOf(Decision(runner, 2, 3, runnerDefense = RunnerDefenseCredit.PassedBall(catcher))),
                followUps = listOf(PlayAction(ActionKind.throwingError, listOf(AdvanceLeg(2, 3, 4)), listOf(2, 5), 3, 2)))
            val scored = doubled.appendCommand(id, command, uuid())
            assertEquals(command.copy(earnedRunVersion = 1), scored.current().journal.last().command)
            assertEquals(if (attached) 1 else 0, scored.current().balls)
            val hit = Command("play", outcome = Outcome.single, at = at + 20,
                decisions = listOf(Decision(start.batter.id, 0, 1)),
                followUps = listOf(PlayAction(ActionKind.fieldingError, listOf(AdvanceLeg(0, 1, 3)), errorPosition = 9)))
            val advanced = scored.appendCommand(id, hit, uuid())
            val returned = advanced.appendPitch(id, PitchAction.calledStrike, uuid(), at + 30)
            val result = AppleSourceBackup.validateLineage(original, returned.export()).current()
            assertEquals(1, result.awayRuns)
            assertEquals(2, result.awayHits)
            assertEquals(2, result.homeErrors)
            assertEquals(start.batter.id, result.bases.last())
            assertEquals(command.copy(earnedRunVersion = 1), result.journal[2].command)
            assertEquals(hit.copy(earnedRunVersion = 1), result.journal[3].command)
            assertEquals(1, result.reportFielding[catcher]!!.passedBalls)
            assertEquals(1, result.fielding[catcher]!!.errors)
            assertEquals(1, result.fielding[start.fieldingPositions.getValue(9)]!!.errors)
            assertEquals(if (attached) 5 else 4, result.totalPitches)
            returned.exportSample("same-play-$attached")
        }
    }

    private fun changeEvent(bytes: ByteArray, transform: (JsonObject) -> JsonObject): ByteArray {
        fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))
        val snapshot = AppleBackupEnvelope.inspect(bytes).snapshot
        val game = snapshot.getValue("games").jsonArray.single().jsonObject
        val state = game.getValue("state").jsonObject
        val events = state.getValue("scoringEvents").jsonArray.toMutableList()
        events[1] = transform(events[1].jsonObject)
        val updated = game.with("state", state.with("scoringEvents", JsonArray(events)))
        val payload = snapshot.with("games", JsonArray(listOf(updated))).toString().toByteArray()
        return AppleWireJson.parse(bytes).jsonObject
            .with("checksum", JsonPrimitive(AppleLifecycleAppend.hash(payload)))
            .with("payload", JsonPrimitive(Base64.getEncoder().encodeToString(payload))).toString().toByteArray()
    }

    @Test fun preserveUnknownEventMetadataAndRejectRehashedTampering() {
        val metadata = buildJsonObject { put("note", "现场复核"); put("version", 3) }
        val original = changeEvent(source("ios-e9")) { JsonObject(it + ("reviewMetadata" to metadata)) }
        val before = AppleSourceBackup.prepare(original)
        val game = before.current()
        val old = game.journal.first().command
        val command = old.copy(followUps = listOf(old.followUps.single().copy(errorPosition = 8)))
        val after = before.correct(game.id, 0, command, "复核", uuid(), at).export()
        val verified = AppleSourceBackup.validateLineage(original, after)
        changeEvent(verified.export()) { assertEquals(metadata, it["reviewMetadata"]); it }
        val changed = changeEvent(after) { JsonObject(it - "reviewMetadata") }
        assertThrows(IllegalArgumentException::class.java) { AppleSourceBackup.validateLineage(original, changed) }
        val conflicting = changeEvent(original) { JsonObject(it - "followUps") }
        assertThrows(IllegalArgumentException::class.java) { AppleSourceBackup.prepare(conflicting).requireContinuable(game.id) }
        assertThrows(IllegalArgumentException::class.java) { before.correct(game.id, 0, command, "复核", game.journal.first().id, at) }
        assertArrayEquals(original, before.export())
    }
}
