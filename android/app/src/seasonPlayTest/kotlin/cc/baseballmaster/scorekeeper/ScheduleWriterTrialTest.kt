package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.*
import java.io.IOException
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

/** Exercises the shipped local writer and Room transactions. Only the remote transport is simulated. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ScheduleWriterTrialTest {
    private fun id() = UUID.randomUUID().toString()
    private val context get() = RuntimeEnvironment.getApplication()
    private val scorer = id()
    private val editor = id()
    private val dbName = "writer-${id()}.db"
    private fun team(label:String) = Team(id(), label, (1..9).map { Player(id(),"球员$it",it.toString(),position=it) })
    private val home = team("海鹰")
    private val away = team("北岸")
    private val gameID = id()
    private val notice = TeamScheduleNotice(home.id,gameID,System.currentTimeMillis()+60_000,away.name,home.name,"球场",false,1)
    private var field = ScheduleField.opening(MatchFactory.create(gameID,home,away,Rules(),home.id,notice.startsAt))
    private var started = false
    private var confirmed = false
    private var proposal: JsonObject? = null
    private var handoff: JsonObject? = null
    private var transfer: ScheduleTransfer? = null
    private var accessRevoked = false
    private var lastID: String? = null
    private var revision = 1L
    private var epoch = 1L
    private var dropAcknowledgement = false
    private val frames = mutableListOf<String>()

    private inner class Identity(val member: String) : TeamDirectoryStorage {
        override val monitor = Any()
        var state = TeamDirectoryState(id(),TeamDirectory(listOf(RemoteTeam(home.id,home.name,1,TeamRole.scorer,member,1)),id()))
        override fun load() = state
        override fun save(state: TeamDirectoryState) { this.state = state }
        fun session() = TeamDirectorySession(TeamDirectoryClient { method, path, body ->
            if (accessRevoked) throw TeamServiceFault(403, "revoked")
            if (method == "GET") {
                when {
                    path.endsWith("/checkpoint") -> buildJsonObject { put("game",requireNotNull(handoff)) }
                    "/scoring" in path -> buildJsonObject {
                        val role = if (member == editor) "lineup" else "scorer"
                        put("epoch",epoch); put("role",role); put("active",started); put("closed",false)
                        put("holdsDevice",true); put("openingConfirmed",confirmed); put("scorer",scorer)
                        put("lineup",editor); put("version",revision); put("frame",GameJson.encodeToJsonElement(field))
                        put("hasCheckpoint",handoff != null)
                        lastID?.let { put("lastFrameID",it) }
                        transfer?.let { put("transfer",GameJson.encodeToJsonElement(it)) }
                        proposal?.let { put("proposal",it) }
                    }
                    else -> error("Unexpected read $path")
                }
            } else {
                check(method == "POST")
                val message = requireNotNull(body)
                check(message.getValue("epoch").jsonPrimitive.long == epoch)
                val op = message.getValue("operationID").jsonPrimitive.content
                when (path.substringAfterLast('/')) {
                    "start" -> started = true
                    "confirmOpening" -> confirmed = true
                    "propose" -> {
                        check(member == editor && proposal == null)
                        proposal = message.getValue("proposal").jsonObject
                    }
                    "reserve" -> check(proposal?.get("id") == message["appliedID"])
                    "frame" -> {
                        check(member == scorer && op !in frames)
                        check(message.getValue("version").jsonPrimitive.long == revision)
                        frames.add(op)
                        lastID = op
                        field = GameJson.decodeFromJsonElement(message.getValue("frame"))
                        revision++
                        proposal = null
                        if (dropAcknowledgement) throw IOException("accepted, reply lost")
                    }
                    "release" -> {
                        check(message["transferID"] == JsonPrimitive(requireNotNull(transfer).id))
                        handoff = message.getValue("document").jsonObject.getValue("payload").jsonObject
                        field = GameJson.decodeFromJsonElement(message.getValue("frame"))
                        transfer = null
                        epoch++
                    }
                    "received" -> check(handoff != null)
                    else -> error("Unexpected write $path")
                }
                buildJsonObject { put("ok",true) }
            }
        },this,"隔离设备")
    }

    private suspend fun open(name: String, user: Identity, body: suspend (GameRepository, ScheduleWriter) -> Unit) {
        val db = LocalDatabase.open(context,name)
        try {
            body(GameRepository(db,writerIdentity=user::load), ScheduleWriter(db,user.session()))
        } finally { db.close() }
    }
    private suspend fun GameRepository.read() = GameRepository.decode(requireNotNull(db.dao().game(gameID)))

    @Test fun splitRosterAndDeviceTransferRecoverLostAckWithoutRepublishing() = runBlocking {
        val first = Identity(scorer)
        val second = Identity(scorer)
        val target = "target-$dbName"
        val bench = Player(id(),"替补","88",position=2)
        try {
            open(dbName,first) { repo,writer ->
                val start = writer.enter(notice)
                assertTrue(runCatching { repo.pitch(gameID,PitchAction.ball,start.revision) }.isFailure)
                writer.confirm(notice)
                val bad = Command("lineup",homeSide=false,order=start.awayOrder,
                    positions=start.awayPositions,benchAdditions=listOf(bench))
                val result = runCatching { repo.command(gameID,bad,start.revision) }.exceptionOrNull()
                assertTrue(result?.message.orEmpty().contains("阵容记录员"))
                assertEquals(start, repo.read())

                val operation = id()
                val pitched = repo.pitch(gameID,PitchAction.ball,start.revision,operation)
                assertEquals(pitched,repo.pitch(gameID,PitchAction.ball,start.revision,operation))
                assertTrue(runCatching { repo.pitch(gameID,PitchAction.foul,start.revision,operation) }.isFailure)
                assertEquals(1,pitched.totalPitches)
                assertEquals(1,pitched.pitching.values.sumOf { it.pitches })
                assertTrue(frames.isEmpty())
                dropAcknowledgement = true
                assertTrue(runCatching { writer.sync(notice) }.exceptionOrNull() is IOException)
                assertNotNull(repo.db.dao().writer(gameID)?.outbox)
                assertEquals(1,frames.size)
            }
            open(dbName,first) { repo,writer ->
                dropAcknowledgement = false
                writer.sync(notice)
                assertNull(repo.db.dao().writer(gameID)?.outbox)
                writer.sync(notice)
                assertEquals(1,frames.size)
                val lineup = Identity(editor).session()
                val view = lineup.scoringDetail(notice,false)
                val before = repo.read()
                lineup.saveLineupDraft(notice,view,Command("lineup",homeSide=false,
                    order=before.awayOrder,positions=before.awayPositions,benchAdditions=listOf(bench)))
                lineup.sendLineupDraft(notice)
                lineup.sendLineupDraft(notice)
                assertEquals(before,repo.read())
                writer.sync(notice)
                assertEquals(2,frames.size)
                val changed = repo.read()
                assertEquals(1,changed.away.players.count { it.id == bench.id })
                assertEquals(1,changed.totalPitches)
                transfer = ScheduleTransfer(id(),"下一台")
                writer.release(notice)
                assertNotNull(handoff)
                assertNull(writer.cached(gameID))
                assertTrue(runCatching { repo.pitch(gameID,PitchAction.ball,changed.revision) }.isFailure)
                assertEquals(changed,repo.read())
            }
            open(target,second) { repo,writer ->
                val received = writer.enter(notice)
                assertEquals(1,received.away.players.count { it.id == bench.id })
                assertEquals(1,received.totalPitches)
                val next = repo.pitch(gameID,PitchAction.calledStrike,received.revision)
                assertEquals(2,next.totalPitches)
                assertEquals(2,next.pitching.values.sumOf { it.pitches })
                writer.sync(notice)
                assertEquals(3,frames.size)
                accessRevoked = true
                assertTrue(runCatching { writer.status(notice) }.exceptionOrNull() is TeamServiceFault)
            }
            open(target,second) { repo,writer ->
                val current = repo.read()
                assertNull(writer.cached(gameID))
                assertTrue(runCatching { repo.pitch(gameID,PitchAction.foul,current.revision) }.isFailure)
                assertEquals(current,repo.read())
                assertEquals(3,frames.size)
            }
            println("BM_ASSIGNMENT split=guarded lostAck=deduplicated lineup=once handoff=restored oldWriter=blocked revoked=blocked")
        } finally { context.deleteDatabase(dbName); context.deleteDatabase(target) }
        Unit
    }
}
