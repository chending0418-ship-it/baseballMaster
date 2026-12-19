package cc.baseballmaster.core

import java.io.File
import java.util.Base64
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

internal object NativeScoreSnapshot {
    fun from(g: Game): JsonObject {
        val raw=GameJson.encodeToJsonElement(g).jsonObject
        val fields=listOf("inning","isTop","balls","strikes","outs","homeBatterIndex","awayBatterIndex","appearancePitches","extraFoulUsed","bases","homeRuns","awayRuns","homeRunsByInning","awayRunsByInning","homeHits","awayHits","homeErrors","awayErrors","homeOrder","awayOrder","isFinal","pendingDecision","halfEndedAwaitingDecision","walkResponsiblePitcherID","strikeoutResponsibleBatterID")
        val active=g.bases.filterNotNull().toSet()
        return buildJsonObject {
            fields.forEach {put(it,raw.getValue(it))};put("pitcherID",g.pitcher.id)
            for(key in listOf("batting","pitching","fielding")) put(key,JsonObject(raw.getValue(key).jsonObject.filterValues {it.jsonObject.values.any {n ->n.jsonPrimitive.int!=0}}))
            put("runnerPitcherIDs",GameJson.encodeToJsonElement(g.runnerPitcherIDs.filterKeys {it in active}))
            put("unearnedRunnerIDs",GameJson.encodeToJsonElement(g.unearnedRunnerIDs.filter {it in active}.sorted()))
            put("automaticRunnerIDs",GameJson.encodeToJsonElement(g.automaticRunnerIDs.filter {it in active}.sorted()))
            put("clockRunning",g.clockRunningSince!=null);put("statisticsIncomplete",g.statisticsIncomplete);put("correctionCount",g.historyRevisions.size)
            put("pitcherInningUsage",GameJson.encodeToJsonElement(g.pitcherInnings.mapValues {it.value.sorted()}))
        }
    }
}

class AppleStateProjectionTest {
    private val root get()=File(System.getProperty("parity.fixtures"))
    private fun fixture()=GameJson.parseToJsonElement(root.resolve("scoring/pro-groundOut-scoring.json").readText()).jsonObject.getValue("iosInitialPayload").jsonObject
    private val homePitcher = "b2000000-0000-0000-0000-000000000001"
    private val awayPitcher = "a2000000-0000-0000-0000-000000000001"
    private val reliever = "b2000000-0000-0000-0000-000000000002"
    private fun situation(inning: Int = 1, top: Boolean = true, home: String = homePitcher) = buildJsonObject {
        put("inning",inning); put("isTop",top); put("activeHomePitcherID",home); put("activeAwayPitcherID",awayPitcher)
        for (key in listOf("balls","strikes","outs","homeBatterIndex","awayBatterIndex")) put(key,0)
        for (key in listOf("homeRunsByInning","awayRunsByInning")) put(key,buildJsonArray { repeat(6) { add(0) } })
    }
    private fun event(category: String, notation: String, before: JsonObject, after: JsonObject = before,
                      thrown: Boolean? = null) = buildJsonObject {
        put("category",category); put("notation",notation); put("beforeSituation",before); put("afterSituation",after)
        put("inning",before.getValue("inning")); put("isTop",before.getValue("isTop")); put("title",notation)
        put("needsReview",false); put("runnerMovements",JsonArray(emptyList()))
        thrown?.let { put("illegalPitch",buildJsonObject { put("wasThrown",it) }) }
    }
    private fun readUsage(vararg events: JsonObject): AppleStateProjection {
        val base = fixture()
        val current = events.last().getValue("afterSituation").jsonObject
        val rows = events.mapIndexed { i, event ->
            val id = java.util.UUID.nameUUIDFromBytes("usage/$i".encodeToByteArray()).toString()
            JsonObject(event + mapOf("id" to JsonPrimitive(id),"timestamp" to JsonPrimitive(811692801 + i)))
        }
        val values = base.getValue("state").jsonObject + current + ("scoringEvents" to JsonArray(rows))
        val stored = JsonObject(base + ("state" to JsonObject(values)))
        val original = stored.toString()
        val projected = AppleStateProjection.read(stored)
        assertEquals(original,projected.stored.toString())
        return projected
    }
    @Test fun manualEditsAndCarriedLineupsDoNotChargeUnplayedInnings() {
        val top = situation()
        val bottom = situation(top=false)
        val second = situation(inning=2)
        val start = event("game","PLAY",top)
        val gap = readUsage(start,event("game","SITUATION",top,second))
        assertEquals(mapOf(homePitcher to setOf(1)),gap.view().pitcherInnings)
        assertTrue("pitcherInningHistoryIncomplete" in gap.warnings)
        val ended = event("battedBall","GO",top,bottom)
        val between = readUsage(start,ended)
        assertFalse("pitcherInningHistoryIncomplete" in between.warnings)
        assertEquals(mapOf(homePitcher to setOf(1)),between.view().pitcherInnings)
        val next = readUsage(start,ended,event("pitch","B",bottom,second))
        assertEquals(mapOf(homePitcher to setOf(1),awayPitcher to setOf(1)),next.view().pitcherInnings)
        val change = event("substitution","P",second,situation(2,home=reliever))
        val changed = readUsage(start,ended,event("game","HALF-END",bottom,second),change)
        assertEquals(mapOf(homePitcher to setOf(1),reliever to setOf(2)),changed.view().pitcherInnings)
    }
    @Test fun onlyConfirmedPhysicalPitchesAndMoundChangesCountTowardLimits() {
        val top = situation()
        val bottom = situation(top=false)
        val start = event("game","PLAY",top)
        val end = event("game","HALF-END",top,bottom)
        fun after(row: JsonObject) = readUsage(start,end,row)
        for (row in listOf(event("violation","IP-B",bottom,thrown=false),event("runner","CS",bottom),
            event("out","OUT",bottom),event("battedBall","IBB",bottom),event("battedBall","BB",bottom))) {
            assertEquals(mapOf(homePitcher to setOf(1)),after(row).view().pitcherInnings)
            assertFalse("pitcherInningHistoryIncomplete" in after(row).warnings)
        }
        val unknown = after(event("violation","IP-B",bottom))
        assertTrue("pitcherInningHistoryIncomplete" in unknown.warnings)
        assertEquals(mapOf(homePitcher to setOf(1)),unknown.view().pitcherInnings)
        for (row in listOf(event("violation","IP-B",bottom,thrown=true),event("runner","WP",bottom),
            event("runner","PB",bottom),event("runner","WP/PB?",bottom),event("out","K-BUNT",bottom),
            event("out","K 2-3",bottom))) {
            assertEquals(mapOf(homePitcher to setOf(1),awayPitcher to setOf(1)),after(row).view().pitcherInnings)
        }
    }
    @Test fun projectsAll109OriginalInitialStatesWithoutRewritingTheirWireData() {
        val files=root.walkTopDown().filter {it.isFile && it.name.endsWith("-scoring.json")}.toList();assertEquals(109,files.size)
        for(file in files) {
            val f=GameJson.parseToJsonElement(file.readText()).jsonObject;val stored=f.getValue("iosInitialPayload").jsonObject
            val original=stored.toString();val projection=AppleStateProjection.read(stored);val actual=NativeScoreSnapshot.from(projection.view())
            for((key,expected) in f.getValue("initial").jsonObject) assertEquals("${file.name}: $key",expected,actual[key])
            assertEquals(original,stored.toString());assertEquals(stored,projection.stored)
        }
    }
    @Test fun futureFieldsAndNestedHistoryStayOpaqueAndInspectionIsDetached() {
        val base=fixture();val state=base.getValue("state").jsonObject
        val future=buildJsonObject {put("id","preserve-whole-object");put("payload",buildJsonArray {add(1);add(true)})}
        val source=JsonObject(base+("state" to JsonObject(state+("futureGraph" to future))))
        val p=AppleStateProjection.read(source);assertTrue("futureGraph" in p.preservedOnlyFields)
        val view=p.view();view.home.players.first().name="不应覆盖来源";view.homeRuns=100
        assertEquals(future,p.state["futureGraph"]);assertNotEquals(view.home.players.first().name,p.view().home.players.first().name)
        assertEquals(source,p.stored)
    }
    @Test fun legacyWholeHalfTiebreakMarkerPreventsDuplicatePlacementAndOriginalMarkerIsRetained() {
        val base=fixture();val state=JsonObject(base.getValue("state").jsonObject+mapOf("tiebreakStartInning" to JsonPrimitive(1),"extraInningConfirmed" to JsonPrimitive(true),
            "tiebreakRunnerBases" to buildJsonArray {add(2);add(3)},"tiebreakPlacementKeys" to buildJsonArray {add("1-top")}))
        val p=AppleStateProjection.read(JsonObject(base+("state" to state)));val g=p.view()
        assertFalse(g.requiresTiebreakPlacement);assertTrue(g.tiebreakPlacementKeys.containsAll(setOf("1-top-base2","1-top-base3")))
        assertEquals(listOf(JsonPrimitive("1-top")),p.state.getValue("tiebreakPlacementKeys").jsonArray.toList())
    }
    @Test fun duplicateDictionaryKeysAreRejectedInsteadOfOverwritingAPlayersSavedLine() {
        val base=fixture();val state=base.getValue("state").jsonObject;val id=state.getValue("homeTeam").jsonObject.getValue("players").jsonArray.first().jsonObject.getValue("id")
        val lines=buildJsonArray {repeat(2) {add(id);add(GameJson.encodeToJsonElement(BattingLine()))}}
        val bad=JsonObject(base+("state" to JsonObject(state+("batting" to lines))))
        assertThrows(IllegalArgumentException::class.java) {AppleStateProjection.read(bad)}
    }
    @Test fun scoresBeyondNativeIntegerCapacityAreRejectedRatherThanWrappingToAPlausibleScore() {
        val base=fixture();val state=base.getValue("state").jsonObject
        val high=buildJsonArray {repeat(5000) {add(1_000_000)}};val zero=buildJsonArray {repeat(5000) {add(0)}}
        val bad=JsonObject(base+("state" to JsonObject(state+mapOf("homeRunsByInning" to high,"awayRunsByInning" to zero))))
        assertThrows(ArithmeticException::class.java) {AppleStateProjection.read(bad)}
        assertEquals(high,bad.getValue("state").jsonObject.getValue("homeRunsByInning"))
    }
}

/** Explicit return check after original Swift scenarios ran. It is excluded
 * from ordinary test: absent or mismatched artifacts must fail, never skip.
 */
class AppleCommandStateReturnTest {
    @Test fun readsEveryActualSwiftCurrentStateAndNonemptyCheckpointAgainstOriginalCanonicalValues() {
        val directory=File(System.getProperty("swift.command.directory").also {require(it.isNotBlank())})
        val receipts=AppleWireJson.parse(directory.resolve("results.json").readBytes()).jsonArray
        assertEquals(99,receipts.size);var currentStates=0;var checkpoints=0
        fun compare(label: String,p: AppleStateProjection,expected: JsonObject) {
            val actual=NativeScoreSnapshot.from(p.view())
            for((key,value) in expected) {
                if(key=="pitcherInningHistoryIncomplete") assertEquals(label,value.jsonPrimitive.boolean,"pitcherInningHistoryIncomplete" in p.warnings)
                else assertEquals("$label: $key",value,actual[key])
            }
        }
        for(receipt in receipts) {
            val r=receipt.jsonObject;assertTrue(r.getValue("passed").jsonPrimitive.boolean)
            val source=File(r.getValue("input").jsonPrimitive.content).readBytes()
            val sha=java.security.MessageDigest.getInstance("SHA-256").digest(source).joinToString("") {"%02x".format(it)}
            assertEquals("Changed source commands",r.getValue("sourceSha256").jsonPrimitive.content,sha)
            val report=AppleWireJson.parse(directory.resolve(r.getValue("report").jsonPrimitive.content).readBytes()).jsonObject
            for(raw in report.getValue("steps").jsonArray) {
                val step=raw.jsonObject;val stored=step.getValue("storedGame").jsonObject;val label="${report.getValue("scenario").jsonPrimitive.content} ${step.getValue("step")}"
                compare(label,AppleStateProjection.read(stored),step.getValue("actual").jsonObject);currentStates++
                step["checkpointCanonical"]?.jsonObject?.let {expected ->
                    val checkpoint=Base64.getDecoder().decode(stored.getValue("state").jsonObject.getValue("historyJournal").jsonObject.getValue("checkpoint").jsonPrimitive.content)
                    compare("$label checkpoint",AppleStateProjection.read(stored,AppleWireJson.parse(checkpoint).jsonObject),expected);checkpoints++
                }
            }
        }
        assertEquals(420,currentStates);assertEquals(419,checkpoints)
    }
}
