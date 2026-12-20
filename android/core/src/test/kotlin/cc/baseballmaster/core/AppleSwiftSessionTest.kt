package cc.baseballmaster.core

import java.io.File
import java.math.BigDecimal
import java.security.MessageDigest
import java.util.UUID
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Explicit development check, never a substitute for iOS App/device testing.
 * The child runs the unchanged Swift action/correction/undo implementations
 * with the documented Linux memory adapters. No service is contacted.
 */
class AppleSwiftSessionTest {
    private fun uid(value: String)=value.uppercase()
    private fun sha(bytes: ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {"%02x".format(it)}
    private fun date(at: Long)=JsonPrimitive(BigDecimal.valueOf(at).movePointLeft(3).subtract(BigDecimal("978307200")))
    private fun journal(stored: JsonObject)=stored.getValue("state").jsonObject["historyJournal"]?.takeUnless {it==JsonNull}?.jsonObject
    private fun operations(stored: JsonObject)=journal(stored)?.getValue("operations")?.jsonArray ?: JsonArray(emptyList())
    private fun revisions(stored: JsonObject)=stored.getValue("state").jsonObject["correctionRevisions"]?.takeUnless {it==JsonNull}?.jsonArray ?: JsonArray(emptyList())

    // Wrap the Swift-produced record in a test envelope, leaving the source intact.
    private fun backup(stored: JsonObject): ByteArray {
        val state=stored.getValue("state").jsonObject
        val our=stored.getValue("ourTeamID")
        val home=state.getValue("homeTeam").jsonObject;val away=state.getValue("awayTeam").jsonObject
        val payload=buildJsonObject {
            put("teams",buildJsonArray {add(if(home.getValue("id")==our) home else away)})
            put("opponentTeams",buildJsonArray {add(if(home.getValue("id")==our) away else home)})
            put("currentTeamID",our);put("games",buildJsonArray {add(stored)})
            for(key in listOf("seasons","playerGameRecords","archivedTeams")) put(key,JsonArray(emptyList()))
        }.toString().toByteArray()
        return buildJsonObject {
            put("format","BaseballMaster Backup");put("version",7);put("createdAt",stored.getValue("createdAt"))
            put("payload",Base64.getEncoder().encodeToString(payload));put("checksum",sha(payload))
        }.toString().toByteArray()
    }

    private class Session(binary: File,errors: File): AutoCloseable {
        private val child=ProcessBuilder(binary.absolutePath,"--session").redirectError(errors).start()
        private val input=child.outputStream.bufferedWriter()
        private val output=child.inputStream.bufferedReader()
        fun send(request: JsonObject): JsonObject {
            input.write(request.toString());input.newLine();input.flush()
            val line=output.readLine() ?: error("Original Swift session ended without a response")
            val response=GameJson.parseToJsonElement(line).jsonObject
            check(response.getValue("ok").jsonPrimitive.boolean) {"Original Swift: ${response["error"]}"}
            return response
        }
        override fun close() {
            input.close()
            if(!child.waitFor(5,TimeUnit.SECONDS)) {child.destroyForcibly();error("Swift session failed to exit")}
            check(child.exitValue()==0) {"Swift session exit ${child.exitValue()}"}
        }
    }

    /** Recreate the old envelope from the unmodified source audit. This is
     * additional negative coverage after every fresh session has passed. */
    private fun verifyLegacyPitcherReplay(output: File) {
        val response = GameJson.parseToJsonElement(
            output.resolve("history-history-lineup-after-missed-pitcher-scoring.json").readText()
        ).jsonArray.last().jsonObject
        val stored = response.getValue("storedGame").jsonObject
        val state = stored.getValue("state").jsonObject
        val revision = revisions(stored).single().jsonObject
        val previous = revision.getValue("previousJournal").jsonObject.getValue("operations").jsonArray
        val source = previous.single { "lineup" in it.jsonObject.getValue("command").jsonObject }.jsonObject
        val current = operations(stored).single { it.jsonObject["id"] == source["id"] }.jsonObject
        assertEquals(source["timestamp"], current["timestamp"])
        assertNotEquals(source["command"], current["command"])
        val stale = JsonObject(current + ("command" to source.getValue("command")))
        fun legacy(op: JsonObject = stale, changes: Map<String, JsonElement> = emptyMap()): JsonObject {
            val ops = JsonArray(operations(stored).map { if (it == current) op else it })
            val journal = JsonObject(journal(stored)!! + ("operations" to ops))
            return JsonObject(stored + ("state" to JsonObject(state + ("historyJournal" to journal) + changes)))
        }
        val expected = NativeScoreSnapshot.from(AppleReplayPrototype.replay(stored))
        fun verify(bytes: ByteArray, export: File? = null) {
            val original = bytes.copyOf()
            val plan = AppleSourceBackup.prepare(bytes)
            val game = plan.games().single()
            assertEquals(expected, NativeScoreSnapshot.from(game))
            val twice = History.run(game, game.journal, game.cursor, strict = true)
            assertTrue(twice.conflict, twice.canSave)
            assertEquals(expected, NativeScoreSnapshot.from(twice.game!!))
            plan.requireContinuable(game.id)
            val at = maxOf(game.updatedAt, game.historyRevisions.last().at) + 1000L
            val continued = plan.appendPitch(game.id, PitchAction.ball, UUID.randomUUID().toString(), at)
            val next = AppleSourceBackup.prepare(continued.export()).games().single()
            assertEquals(game.pitcher.id, next.pitcher.id)
            assertEquals(2, next.pitching.getValue(game.pitcher.id).pitches)
            assertEquals(2, next.balls)
            assertEquals(1, next.strikes)
            fun read(raw: ByteArray) = AppleBackupEnvelope.inspect(raw).snapshot.getValue("games").jsonArray.single().jsonObject
            val before = read(original)
            val after = read(continued.export())
            assertEquals(revisions(before), revisions(after))
            assertEquals(operations(before), JsonArray(operations(after).dropLast(1)))
            assertEquals(journal(before)!!["checkpoint"], journal(after)!!["checkpoint"])
            export?.writeBytes(continued.export())
            assertArrayEquals(original, plan.export())
            assertArrayEquals(original, bytes)
        }
        verify(backup(legacy()))
        // Optionally recheck an unmodified synthetic backup produced by the old Swift binary.
        System.getenv("BM_SWIFT_LEGACY_REPLAY")?.let {
            verify(File(it).readBytes(), output.resolve("legacy-pitcher-continued.bmbackup"))
        }
        fun reject(record: JsonObject) {
            val bytes = backup(record)
            val pristine = bytes.copyOf()
            assertThrows(Exception::class.java) { AppleReplayPrototype.replay(record) }
            assertThrows(Exception::class.java) { AppleSourceBackup.prepare(bytes) }
            assertArrayEquals(pristine, bytes)
        }
        // Preserve sub-millisecond evidence, which the native timestamp cannot represent.
        val at = BigDecimal(stale.getValue("timestamp").jsonPrimitive.content)
        reject(legacy(JsonObject(stale + ("timestamp" to JsonPrimitive(at + BigDecimal("0.0001"))))))
        reject(legacy(JsonObject(stale + ("acceptsNewContext" to JsonPrimitive(true)))))
        reject(legacy(changes = mapOf("correctionRevisions" to JsonArray(emptyList()))))
        val lineup = stale.getValue("command").jsonObject.getValue("lineup").jsonObject.getValue("_0").jsonObject
        val changed = JsonObject(lineup + ("changes" to buildJsonArray { add("明确换回") }))
        val command = buildJsonObject { put("lineup", buildJsonObject { put("_0", changed) }) }
        reject(legacy(JsonObject(stale + ("command" to command))))
        val pitching = state.getValue("pitching").jsonArray.toMutableList()
        pitching[1] = JsonObject(pitching[1].jsonObject + ("pitches" to JsonPrimitive(99)))
        reject(legacy(changes = mapOf("pitching" to JsonArray(pitching))))
    }

    @Test(timeout=180_000) fun allFrozenScenariosExecuteWithActualSwiftIdentitiesAndRetainedCorrectionHistory() {
        val binary=File(System.getProperty("swift.core.binary").also {require(it.isNotBlank())})
        require(binary.isFile && binary.canExecute()) {"Compile the original Swift reference first"}
        val compiled=GameJson.parseToJsonElement(binary.parentFile.resolve("binary.json").readText()).jsonObject
        assertEquals(compiled.getValue("sha256").jsonPrimitive.content,sha(binary.readBytes()))
        val root=File(System.getProperty("parity.fixtures"))
        val repository=root.parentFile.parentFile.parentFile
        val sources=GameJson.parseToJsonElement(binary.parentFile.resolve("sources.json").readText()).jsonArray
        for(raw in sources) {
            val source=raw.jsonObject
            val path=source.getValue("path").jsonPrimitive.content
            val original=repository.resolve(path)
            require(original.canonicalFile.toPath().startsWith(repository.canonicalFile.toPath()))
            assertEquals("Recompile the changed Swift reference: $path",source.getValue("sha256").jsonPrimitive.content,sha(original.readBytes()))
        }
        val output=(System.getenv("BM_SWIFT_SESSION_OUTPUT")?.let(::File)
            ?: repository.resolve("output/validation/android/an04-interactive/sessions")).apply {mkdirs()}
        val changes = GameJson.parseToJsonElement(repository.resolve("scripts/android/swift-core/earned-v1.json").readText()).jsonArray
        val applied = mutableListOf<JsonElement>()
        fun current(name: String,index: Int,stored: JsonObject, legacy: JsonObject): JsonObject {
            var expected = legacy
            for (raw in changes) {
                val rule = raw.jsonObject
                if (rule.getValue("fixture").jsonPrimitive.content != name || rule.getValue("step").jsonPrimitive.int != index) continue
                val version = operations(stored).last().jsonObject.getValue("earnedRunVersion").jsonPrimitive.int
                assertEquals("Only version 1 operations use the current expectation",1,version)
                val path = rule.getValue("path").jsonArray.map { it.jsonPrimitive.content }
                fun patch(before: JsonObject, level: Int): JsonObject {
                    val key = path[level]
                    val previous = before.getValue(key)
                    val value = if (level == path.lastIndex) {
                        assertEquals("Original expectation changed: $name $index $path",rule["legacy"],previous)
                        rule.getValue("v1")
                    } else patch(previous.jsonObject,level+1)
                    return JsonObject(before + (key to value))
                }
                expected = patch(expected,0)
                applied.add(raw)
            }
            return expected
        }
        val files=root.walkTopDown().filter {it.isFile && it.name.endsWith("-scoring.json")}.sortedBy {it.relativeTo(root).path}.toList()
        assertEquals(109,files.size)
        var frames=0;var actions=0;var historyActions=0;var reviews=0;var undos=0;var replayChecks=0;var kotlinJournalChecks=0;var sourceImportChecks=0
        var nativeReplayChecks=0
        val failures=mutableListOf<String>();val results=mutableListOf<JsonObject>()
        for(file in files) {
            val name=file.relativeTo(root).path
            val rows=mutableListOf<JsonObject>()
            try {
                val fixture=GameJson.parseToJsonElement(file.readText()).jsonObject
                var game=GameJson.decodeFromJsonElement<Game>(fixture.getValue("initialGame"))
                val initial=fixture.getValue("iosInitialPayload").jsonObject
                val created=BigDecimal(initial.getValue("createdAt").jsonPrimitive.content).add(BigDecimal("978307200")).movePointRight(3).toLong()
                val wireIDs=mutableMapOf<String,String>()
                fun checkFrame(label: String,response: JsonObject,expected: JsonObject) {
                    val native=NativeScoreSnapshot.from(game)
                    val source=response.getValue("actual").jsonObject
                    for((key,value) in expected) {
                        assertEquals("$name $label Kotlin $key",value,native[key])
                        assertEquals("$name $label Swift $key",value,source[key])
                    }
                    val stored = response.getValue("storedGame").jsonObject
                    val replay = response["replayed"]?.jsonObject
                    assertEquals("$name $label Swift replay availability", journal(stored) != null, replay != null)
                    if (replay != null) {
                        // A detached replay carries the game state. Audit counts live in the outer archive.
                        assertEquals("$name $label Swift replay", JsonObject(source - "correctionCount"), replay)
                        replayChecks++
                    }
                    // The source audit graph is opaque to the read-only view.
                    val projection=AppleStateProjection.read(response.getValue("storedGame").jsonObject)
                    val projected=NativeScoreSnapshot.from(projection.view())
                    for((key,value) in source) when(key) {
                        "correctionCount"->Unit
                        "pitcherInningHistoryIncomplete"->assertEquals("$name $label incomplete",value.jsonPrimitive.boolean,"pitcherInningHistoryIncomplete" in projection.warnings)
                        else->assertEquals("$name $label projection $key",value,projected[key])
                    }
                    if (journal(stored) != null) {
                        val nativeReplay = History.run(game, game.journal, game.cursor, strict = true)
                        assertTrue("$name $label native replay: ${nativeReplay.conflict}", nativeReplay.canSave)
                        val replayed = NativeScoreSnapshot.from(nativeReplay.game!!)
                        for ((key, value) in expected) assertEquals("$name $label native replay $key", value, replayed[key])
                        nativeReplayChecks++
                        val importedReplay = NativeScoreSnapshot.from(AppleReplayPrototype.replay(stored))
                        for ((key, value) in expected) assertEquals("$name $label Kotlin journal $key", value, importedReplay[key])
                        kotlinJournalChecks++
                        val bytes = backup(stored)
                        val plan = AppleSourceBackup.prepare(bytes)
                        assertArrayEquals("$name $label source bytes", bytes, plan.export())
                        val imported = NativeScoreSnapshot.from(plan.games().single())
                        for ((key, value) in expected) assertEquals("$name $label source import $key", value, imported[key])
                        sourceImportChecks++
                    }
                    frames++
                }
                Session(binary,output.resolve(file.parentFile.name+"-"+file.name+".stderr")).use {session ->
                    var response=session.send(buildJsonObject {put("action","init");put("stored",initial)})
                    checkFrame("initial",response,fixture.getValue("initial").jsonObject)
                    rows+=response
                    fixture.getValue("steps").jsonArray.forEachIndexed {index,raw ->
                        val command=raw.jsonObject.getValue("command").jsonObject
                        val kind=command.getValue("kind").jsonPrimitive.content
                        val previous=response.getValue("storedGame").jsonObject
                        val oldOps=operations(previous)
                        val at=created+(index+1)*1000L
                        var newID: String?=null
                        val request=buildJsonObject {
                            put("timestamp",date(at))
                            when(kind) {
                                "undo","redo"->{game=if(kind=="undo") MatchEngine.undo(game) else MatchEngine.redo(game);put("action",kind);undos++}
                                "historyRevert"->{game=History.commit(game,History.revertingDraft(game));put("action","revert");historyActions++}
                                "historyInsert","historyInsertMany"->{
                                    var draft=History.draft(game)
                                    val insertions=if(kind=="historyInsert") listOf(command) else command.getValue("insertions").jsonArray.map {it.jsonObject}
                                    put("action","insert");put("reason","补记")
                                    put("insertions",buildJsonArray {
                                        for(item in insertions) {
                                            val position=item.getValue("index").jsonPrimitive.int
                                            val before=History.stateBefore(game,draft,position)
                                            val c=GameJson.decodeFromJsonElement<Command>(item.getValue("insert")).copy(at=at)
                                            draft=History.insert(game,draft,position,c)
                                            val record=draft.records[position]
                                            // These replacement actions have
                                            // no runner-move payload. A re-entry
                                            // is valid only once the whole
                                            // correction draft is assembled.
                                            require(c.kind in setOf("pitcher","position","pinchRunner"))
                                            wireIDs[record.id]=uid(record.id)
                                            add(buildJsonObject {
                                                put("index",position);put("id",uid(record.id));put("timestamp",date(at))
                                                put("command",AppleHistoryCommandCodec.encodeAction(c,before,before,emptyList()))
                                            })
                                        }
                                    })
                                    game=History.commit(game,draft.copy(reason="补记"));historyActions++
                                }
                                "historyAmend"->{
                                    val draft=History.draft(game);val position=command.getValue("index").jsonPrimitive.int
                                    val records=draft.records.toMutableList();val old=records[position]
                                    val errors=command["errors"]?.let {GameJson.decodeFromJsonElement<List<ErrorCredit>>(it)}
                                    val ruling=command["ruling"]?.let {GameJson.decodeFromJsonElement<StatisticsRuling>(it)}
                                    val sourceID=wireIDs.getValue(old.id)
                                    val sourceIndex=oldOps.indexOfFirst {it.jsonObject.getValue("id").jsonPrimitive.content==sourceID}
                                    require(sourceIndex>=0)
                                    put("action","amend");put("index",sourceIndex);put("reason","人工复核")
                                    errors?.let {items ->put("errors",buildJsonArray {items.forEachIndexed {i,e ->add(buildJsonObject {
                                        put("id",uid(UUID.nameUUIDFromBytes((name+"/$index/$i").toByteArray()).toString()))
                                        put("playerID",uid(e.playerID));put("count",e.count);put("note",e.note)
                                    })}})}
                                    ruling?.let {r ->put("statisticsRuling",buildJsonObject {
                                        put("runsBattedIn",r.runsBattedIn);put("earnedRuns",buildJsonArray {r.earnedRuns.forEach {(id,n)->add(uid(id));add(n)}})
                                        put("unearnedRunnerIDs",buildJsonArray {r.unearnedRunnerIDs.forEach {add(uid(it))}})
                                    })}
                                    records[position]=old.copy(edited=true,additionalErrors=errors ?: old.additionalErrors,statisticsRuling=ruling ?: old.statisticsRuling)
                                    game=History.commit(game,draft.copy(records=records,reason="人工复核"));historyActions++
                                }
                                else->{
                                    val before=game
                                    var c=GameJson.decodeFromJsonElement<Command>(command).copy(at=at)
                                    var reviewEvent: JsonObject?=null
                                    if(kind=="review") {
                                        val owner=before.entries[requireNotNull(c.position)].id
                                        c=c.copy(eventID=owner)
                                        val sourceID=wireIDs.getValue(owner)
                                        val op=oldOps.single {it.jsonObject.getValue("id").jsonPrimitive.content==sourceID}.jsonObject
                                        val eventIDs=op.getValue("eventIDs").jsonArray.map {it.jsonPrimitive.content}.toSet()
                                        reviewEvent=previous.getValue("state").jsonObject.getValue("scoringEvents").jsonArray.map {it.jsonObject}.single {
                                            it.getValue("id").jsonPrimitive.content in eventIDs && it["needsReview"]?.jsonPrimitive?.boolean==true
                                        }
                                        reviews++
                                    }
                                    val id=UUID.nameUUIDFromBytes((name+"/$index").toByteArray()).toString();newID=id
                                    game=MatchEngine.apply(before,c,id)
                                    val entry=game.entries.last {it.id==id}
                                    put("action","command");put("command",AppleHistoryCommandCodec.encodeAction(c,before,game,entry.decisions,reviewEvent))
                                    AppleHistoryCommandCodec.observation(entry)?.let {put("observation",it)}
                                }
                            }
                        }
                        response=session.send(request)
                        val stored=response.getValue("storedGame").jsonObject
                        newID?.let {nativeID ->
                            val oldIDs=oldOps.map {it.jsonObject.getValue("id").jsonPrimitive.content}.toSet()
                            val added=operations(stored).filter {it.jsonObject.getValue("id").jsonPrimitive.content !in oldIDs}
                            if(added.isNotEmpty()) {assertEquals(1,added.size);wireIDs[nativeID]=added.single().jsonObject.getValue("id").jsonPrimitive.content}
                            else assertEquals("Only pregame lineup resets capture", "lineup",kind)
                        }
                        if(kind.startsWith("history")) {
                            val audits=revisions(stored);val priorAudits=revisions(previous)
                            assertEquals(priorAudits.size+1,audits.size)
                            assertEquals(priorAudits.map {it.jsonObject.getValue("id")},audits.dropLast(1).map {it.jsonObject.getValue("id")})
                            val archived=audits.last().jsonObject.getValue("previousJournal").jsonObject
                            assertEquals("Checkpoint bytes retained",journal(previous)!!.getValue("checkpoint"),archived.getValue("checkpoint"))
                            val archivedOps=archived.getValue("operations").jsonArray
                            assertEquals(oldOps.size,archivedOps.size)
                            for(i in oldOps.indices) for(key in listOf("id","eventIDs","logIDs","nextAppearanceID"))
                                assertEquals("$name audit operation $i $key",oldOps[i].jsonObject[key],archivedOps[i].jsonObject[key])
                        }
                        rows+=response
                        checkFrame("$index $kind",response,current(name,index,stored,raw.jsonObject.getValue("expected").jsonObject));actions++
                    }
                }
                results+=buildJsonObject {put("fixture",name);put("sha256",sha(file.readBytes()));put("passed",true);put("frames",rows.size)}
            } catch(failure: Throwable) {
                failures+="$name: ${failure.message}"
                results+=buildJsonObject {put("fixture",name);put("passed",false);put("error",failure.message ?: failure.javaClass.name)}
            } finally {
                output.resolve(file.parentFile.name+"-"+file.name).writeText(JsonArray(rows).toString())
            }
        }
        output.resolve("results.json").writeText(buildJsonObject {
            put("results",JsonArray(results));put("frames",frames);put("actions",actions);put("historyActions",historyActions);put("reviews",reviews);put("undoRedo",undos);put("replayChecks",replayChecks)
            put("kotlinJournalChecks",kotlinJournalChecks)
            put("sourceImportChecks",sourceImportChecks)
            put("swiftBinarySHA256",compiled.getValue("sha256"));put("scope","Original Swift core with Linux memory adapters; no App/CoreData/UI/device execution")
            put("sources",sources)
            put("nativeReplayChecks",nativeReplayChecks)
            put("earnedRunV1Expectations",JsonArray(applied))
        }.toString())
        assertTrue(failures.joinToString("\n"),failures.isEmpty())
        verifyLegacyPitcherReplay(output)
        assertEquals(14,applied.size)
        assertEquals(changes.toSet(),applied.toSet())
        assertEquals(598, frames)
        assertEquals(488, replayChecks)
        assertEquals(replayChecks, nativeReplayChecks)
        assertEquals(replayChecks, kotlinJournalChecks)
        assertEquals(replayChecks, sourceImportChecks)
        assertEquals(files.sumOf {GameJson.parseToJsonElement(it.readText()).jsonObject.getValue("steps").jsonArray.size},actions)
    }
}
