package cc.baseballmaster.scorekeeper

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cc.baseballmaster.core.Command
import cc.baseballmaster.core.GameMode
import cc.baseballmaster.core.History
import cc.baseballmaster.core.PitchAction
import cc.baseballmaster.core.Rules
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/** Installed only in the benchmark's instrumentation APK. Both builds use this exact binary. */
@RunWith(AndroidJUnit4::class)
class RepositoryLatencyTest {
    @Test fun scoreReopenReplayAndCorrect() {
        val args = InstrumentationRegistry.getArguments()
        val group = requireNotNull(args.getString("isolatedBenchmarkGroup")).toInt()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(group in 1..8 && context.packageName == "cc.baseballmaster.scorekeeper.preview")
        val name = "repository-latency-$group.db"
        check(!context.getDatabasePath(name).exists())
        val results = mutableListOf("iteration,pitch_ns,reopen_ns,replay_ns,preview_ns,undo_ns")
        var db = LocalDatabase.open(context, name)
        try {
            runBlocking {
                val initial = GameRepository(db)
                fun roster(side: String) = (1..12).joinToString("\n") { "$side 球员$it,$it" }
                val home = initial.createTeam("合成主队", roster("主队"))
                var game = initial.createGame(home, "合成客队", roster("客队"),
                    GameMode.standard, true, Rules(recordingMethod = "situation"))
                // One pitch, a fielding change and four six-pitch strikeouts.
                game = initial.pitch(game.id, PitchAction.ball, game.revision)
                val old = requireNotNull(game.homePositions)
                val change = Command("lineup", homeSide = true, order = game.homeOrder,
                    positions = old + mapOf(4 to old.getValue(6), 6 to old.getValue(4)))
                game = initial.command(game.id, change, game.revision)
                repeat(4) {
                    repeat(2) { game = initial.pitch(game.id, PitchAction.calledStrike, game.revision) }
                    repeat(3) { game = initial.pitch(game.id, PitchAction.foul, game.revision) }
                    game = initial.pitch(game.id, PitchAction.calledStrike, game.revision)
                }
                val reliever = game.home.players[11].id
                check(reliever !in game.homeOrder!! && !game.practice)
                val initialPitching = game.pitching
                val baseID = game.id
                // Each sample starts with the same visible 25 pitches and 26 commands.
                // Run 8 warmups and 12 measured samples in every group.
                for (iteration in -7..12) {
                    check(game.id == baseID && game.cursor == 26 && game.totalPitches == 25)
                    check(!game.isTop && game.inning == 1 && game.outs == 1 && game.balls == 0 && game.strikes == 0)
                    val repo = if (iteration == -7) initial else GameRepository(db)
                    var start = SystemClock.elapsedRealtimeNanos()
                    val scored = repo.pitch(baseID, PitchAction.ball, game.revision)
                    val pitch = SystemClock.elapsedRealtimeNanos() - start
                    check(scored.totalPitches == 26 && scored.revision == game.revision + 1 && scored.balls == 1)
                    db.close()
                    start = SystemClock.elapsedRealtimeNanos()
                    db = LocalDatabase.open(context, name)
                    val read = GameRepository.decode(requireNotNull(db.dao().game(baseID)))
                    val reopen = SystemClock.elapsedRealtimeNanos() - start
                    check(read.id == scored.id && read.revision == scored.revision && read.journal == scored.journal)
                    check(read.totalPitches == 26 && read.balls == 1 && read.strikes == 0 && read.pitching == scored.pitching)
                    start = SystemClock.elapsedRealtimeNanos()
                    val draft = History.draft(read)
                    val replay = SystemClock.elapsedRealtimeNanos() - start
                    check(draft.records.size == 27 && draft.records.last().id == read.journal.last().id)
                    val insert = History.insert(read, draft, 1, Command("pitcher", playerID = reliever))
                        .copy(reason = "补记换投")
                    start = SystemClock.elapsedRealtimeNanos()
                    val preview = History.preview(read, insert)
                    val previewTime = SystemClock.elapsedRealtimeNanos() - start
                    check(preview.canSave) { preview.conflict.orEmpty() }
                    val amended = checkNotNull(preview.game)
                    check(amended.totalPitches == 26 && amended.homePositions!![1] == reliever)
                    check(amended.pitching.getValue(reliever).pitches == 18)
                    check(amended.pitching.getValue(old.getValue(1)).pitches == 1 && amended.balls == 1)
                    val reopened = GameRepository(db)
                    start = SystemClock.elapsedRealtimeNanos()
                    game = reopened.undo(baseID, read.revision)
                    val undo = SystemClock.elapsedRealtimeNanos() - start
                    check(game.pitching == initialPitching && game.balls == 0 && game.totalPitches == 25)
                    check(game.revision == read.revision + 1 && game.homePositions!![1] == old.getValue(1))
                    results += listOf(iteration, pitch, reopen, replay, previewTime, undo).joinToString(",")
                }
            }
            File(context.cacheDir, "repository-latency-$group.csv").writeText(results.joinToString("\n", postfix = "\n"))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
