package cc.baseballmaster.scorekeeper

import android.Manifest
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.TrafficStats
import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cc.baseballmaster.core.Game
import cc.baseballmaster.core.GameJson
import cc.baseballmaster.scoring.ScoringRoutes
import cc.baseballmaster.scoring.SeasonEngine
import cc.baseballmaster.scoring.rules.ResponsibilityEngine
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineTrialDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val process = Process.myPid()
    private val uid = Process.myUid()
    private val prefix = File(context.noBackupFilesDir, "first-process")
    private val snapshot = File(context.noBackupFilesDir, "first-digest")
    private lateinit var access: JsonObject
    private val owner = OfflineTrial(context) { access }

    private fun JsonObject.bool(key: String) = getValue(key).jsonPrimitive.boolean
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.patch(key: String, value: JsonElement) = JsonObject(this + (key to value))

    private fun route(id: String, source: String, enabled: Boolean, saved: String? = null,
                      reader: Int = 1, write: Boolean = true, creating: Boolean = saved == null): String {
        val input = buildJsonObject {
            put("version",1); put("gameID",id); put("source",source); put("reader",reader)
            put("new",creating); put("canWrite",write)
            putJsonObject("switches") { put("localTrial",enabled); put("imports",true); put("shared",true) }
            if (saved != null) put("record", saved)
        }
        return Json.parseToJsonElement(ScoringRoutes().evaluate(input.toString())).jsonObject.text("writer")
    }

    private fun verifyFinal(request: JsonObject, expected: JsonObject) {
        val before = owner.record()
        val read = request.patch("steps", JsonArray(emptyList())).patch("revision", expected.getValue("revision"))
            .patch("includeState",JsonPrimitive(true))
        val final = OfflineTrial(context) { access }.prepare(read)
        assertTrue(final.bool("ok"))
        assertEquals(before, final.text("record"))
        assertEquals(expected,JsonObject(expected.keys.associateWith(final.getValue("result").jsonObject::getValue)))
        val state = final.getValue("state")
        val native = GameJson.decodeFromJsonElement<Game>(state)
        assertEquals(300, native.pitching.values.sumOf { it.pitches })
        assertEquals(1, native.pitching.values.sumOf { it.runs })
        assertEquals(1, native.batting.values.sumOf { it.runs })
        assertEquals(1, native.pitching.getValue("B9").runs)
        assertEquals(0, native.pitching.getValue("B10").runs)
        val input = buildJsonObject { put("version",1); put("state",state); put("access","local") }
        val answer = Json.parseToJsonElement(ResponsibilityEngine().evaluate(input.toString())).jsonObject
        assertTrue("responsibility: ${answer["error"]}", answer.bool("ok"))
        val facts = answer.getValue("result").jsonObject
        val game = facts.getValue("game").jsonObject
        assertEquals(18, facts.getValue("halves").jsonArray.size)
        for (side in listOf("away","home")) {
            val query = buildJsonObject {
                put("version",1)
                putJsonArray("teams") {
                    for (id in listOf("away","home")) addJsonObject { put("id",id); put("name",id) }
                }
                putJsonArray("games") { add(game) }
                put("cups",JsonArray(emptyList()))
                putJsonObject("query") { put("team",side) }
            }
            val summary = Json.parseToJsonElement(SeasonEngine().evaluate(query.toString())).jsonObject
            assertTrue("statistics: ${summary["error"]}",summary.bool("ok"))
            val result = summary.getValue("result").jsonObject
            assertEquals(1,result.getValue("ids").jsonArray.size)
            assertEquals(if (side == "away") "1" else "0",result.text("wins"))
            val total = facts.getValue("teams").jsonArray.single { it.jsonObject.text("team") == side }
            assertEquals(total.jsonObject["totals"],result["totals"])
        }
        assertEquals(before,owner.record())
        Log.i("BMGame","BM_RESPONSIBILITY halves=18 pitches=300 runs=1 B9=1 B10=0 seasonBoth=true replay=complete")
    }
    private fun digest() = MessageDigest.getInstance("SHA-256").digest(requireNotNull(owner.record()).encodeToByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun refused(candidate: JsonObject, code: String) {
        val before = owner.record()
        val error = runCatching { owner.commit(candidate) }.exceptionOrNull()
        assertEquals(code, error?.message)
        assertEquals(before, owner.record())
    }

    private fun interrupted(request: JsonObject, candidate: JsonObject) {
        val before = owner.record()
        val current = access
        for (change in listOf(current.patch("epoch",JsonPrimitive(2)), current.patch("canWrite",JsonPrimitive(false)))) {
            access = change
            refused(candidate, "ACCESS_DENIED")
        }
        assertEquals("ACCESS_DENIED", owner.prepare(request).text("error"))
        access = current
        val preview = owner.prepare(request.patch("preview", JsonPrimitive(true)))
        assertTrue(preview.bool("ok") && preview.bool("preview") && "record" !in preview)
        refused(preview, "INVALID_RECORD")
        val interrupted = runCatching {
            owner.commit(candidate) { throw IOException("interrupted after fsync, before rename") }
        }.exceptionOrNull()
        assertTrue(interrupted is IOException)
        assertEquals(before, OfflineTrial(context) { access }.record())
        assertEquals(before, owner.record())
        Log.i("BMGame", "BM_TRANSACTION changedEpoch=denied revoked=denied preview=noWrite diskFailure=preserved")
    }

    /** Start a second, independent file and durably commit *each* action, including corrections.
     * The grouped two-process test stays intact and supplies the comparison trace and exact bytes. */
    private fun verifySingleSteps(series: List<JsonObject>, reference: List<JsonElement>) {
        val original = requireNotNull(owner.record())
        val folder = File(context.noBackupFilesDir,"step-by-step")
        check(folder.mkdir())
        val sandbox = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir() = folder
        }
        var single = OfflineTrial(sandbox) { access }
        assertNull(single.record())
        var count = 0
        var restores = 0
        var retries = 0
        val trace = mutableListOf<JsonElement>()
        val then = android.os.SystemClock.elapsedRealtime()
        for (sample in series) {
            val request = sample.getValue("request").jsonObject
            access = request.getValue("access").jsonObject
            assertEquals(count,request.getValue("revision").jsonPrimitive.int)
            val steps = request.getValue("steps").jsonArray
            if (steps.isEmpty()) {
                val previous = requireNotNull(single.record())
                single = OfflineTrial(sandbox) { access }
                assertEquals(previous,single.record())
                val recovered = single.prepare(request)
                assertTrue(recovered.bool("ok"))
                assertTrue(recovered.getValue("trace").jsonArray.isEmpty())
                assertFalse(single.commit(recovered))
                assertEquals(previous,single.record())
                val expected = sample.getValue("expected").jsonObject
                assertEquals(expected,JsonObject(expected.keys.associateWith(recovered.getValue("result").jsonObject::getValue)))
                restores++
            }
            for (step in steps) {
                val one = buildJsonObject {
                    for ((key,value) in request) {
                        if (key == "revision" || key == "steps" || key == "opening" && count > 0) continue
                        put(key,value)
                    }
                    put("revision",count)
                    put("steps",JsonArray(listOf(step)))
                }
                val candidate = single.prepare(one)
                val label = step.jsonObject.text("id")
                assertTrue("$label failed: ${candidate["error"]}",candidate.bool("ok"))
                val event = candidate.getValue("trace").jsonArray.single()
                assertEquals(label,reference[count],event)
                assertTrue(label,single.commit(candidate))
                assertEquals(label,candidate.text("record"),single.record())
                trace.add(event)
                count++
                if (step.jsonObject.text("action") == "correct") {
                    val retry = single.prepare(one)
                    assertTrue(retry.bool("retry"))
                    assertTrue(retry.getValue("trace").jsonArray.isEmpty())
                    assertFalse(single.commit(retry))
                    assertEquals(label,candidate.text("record"),single.record())
                    retries++
                }
            }
        }
        assertEquals(305,count)
        assertEquals(1,restores)
        assertEquals(1,retries)
        assertEquals(original,OfflineTrial(sandbox) { access }.record())
        assertEquals(original,owner.record())
        File(folder,"trace.json").writeText(JsonArray(trace).toString())
        Log.i("BMGame","BM_SINGLE commits=$count restored=$restores retries=$retries trace=equal record=equal " +
            "elapsedMs=${android.os.SystemClock.elapsedRealtime()-then}")
    }

    @Test fun offlineSingleOwner() {
        val leg = args.getString("isolatedSeries")
        require(leg == "start" || leg == "resume")
        check(context.packageName == "cc.baseballmaster.scorekeeper.preview.seasonplay")
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.HARDWARE.startsWith("ranchu"))
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.INTERNET))
        val before = TrafficStats.getUidTxBytes(uid)
        val official = context.getDatabasePath("baseballmaster.db")
        assertFalse(official.exists())
        val series = instrumentation.context.assets.open("series.json").bufferedReader().use {
            Json.parseToJsonElement(it.readText()).jsonArray.map { item -> item.jsonObject }
        }
        val split = series.indexOfFirst { it.text("name") == "restored" }
        check(split > 0 && series[split-1].text("name") == "pitch120")
        val first = leg == "start"
        if (first) {
            assertNull(owner.record())
            prefix.writeText(process.toString())
        } else {
            assertNotEquals(prefix.readText(), process.toString())
            assertEquals(snapshot.readText(), digest())
        }

        val trace = mutableListOf<JsonElement>()
        var writes = 0
        var initialCandidate: JsonObject? = null
        val selected = if (first) series.take(split) else series.drop(split)
        for (sample in selected) {
            val name = sample.text("name")
            val request = sample.getValue("request").jsonObject
            access = request.getValue("access").jsonObject
            val expected = sample.getValue("expected").jsonObject
            if (name == "firstWalk") {
                val id = request.text("gameID")
                assertEquals("native",route(id,"local",false))
                assertEquals("native",route(id,"local",true,creating=false))
                assertEquals("kmp-local",route(id,"local",true))
                assertEquals("protected",route(id,"local",true,write=false))
                for (source in listOf("apple","android","shared","assignment"))
                    assertEquals("native",route(id,source,true))
                val current = access
                access = current.patch("allowNew", JsonPrimitive(false))
                assertEquals("NEW_DISABLED",owner.prepare(request).text("error"))
                access = current
                for ((key, value) in listOf("source" to JsonPrimitive("apple"),
                    "source" to JsonPrimitive("shared"), "route" to JsonPrimitive("legacy"), "rulesVersion" to JsonPrimitive(99))) {
                    val other = request.patch("opening",request.getValue("opening").jsonObject.patch(key,value))
                    assertFalse(owner.prepare(other).bool("ok"))
                }
                assertNull(owner.record())
            }

            val then = android.os.SystemClock.elapsedRealtime()
            val candidate = owner.prepare(request)
            assertTrue("$name failed: ${candidate["error"]}", candidate.bool("ok"))
            val result = candidate.getValue("result").jsonObject
            val actual = JsonObject(expected.keys.associateWith(result::getValue))
            assertEquals(name, expected, actual)
            val added = candidate.getValue("trace").jsonArray
            assertEquals(name,request.getValue("steps").jsonArray.size, added.size)
            trace.addAll(added)
            when (name) {
                "firstWalk" -> initialCandidate = candidate
                "substitutions" -> interrupted(request,candidate)
                "restored" -> {
                    assertEquals(snapshot.readText(), digest())
                    assertFalse(access.bool("allowNew"))
                    val id = request.text("gameID")
                    assertEquals("kmp-local",route(id,"local",false,owner.record()))
                    assertEquals("protected",route(id,"local",false,owner.record(),reader=0))
                    assertEquals("protected",route(id,"local",false,owner.record() + "x"))
                    Log.i("BMGame","BM_ROUTE localNew=optIn native=preserved resume=allowed oldReader=protected damaged=protected")
                }
            }
            val written = owner.commit(candidate)
            assertEquals(name, name != "restored", written)
            if (written) writes++
            assertEquals(name, candidate.text("record"), owner.record())
            Log.i("BMGame", "BM_GAME $name $actual")
            Log.i("BMGame", "BM_HOST $name elapsedMs=${android.os.SystemClock.elapsedRealtime()-then} trace=${added.size} diskWrite=$written")
            if (name == "substitutions") {
                val duplicate = owner.prepare(request)
                assertTrue(duplicate.bool("retry"))
                assertTrue(duplicate.getValue("trace").jsonArray.isEmpty())
                assertFalse(owner.commit(duplicate))
                refused(requireNotNull(initialCandidate), "STALE_REVISION")
                assertEquals(candidate.text("record"), owner.record())
            }
            if (name == "final") verifyFinal(request,expected)
        }
        if (first) snapshot.writeText(digest())
        File(context.noBackupFilesDir, "trace-$leg.json").writeText(JsonArray(trace).toString())
        if (!first) {
            val previous = File(context.noBackupFilesDir, "trace-start.json").readText()
            verifySingleSteps(series,Json.parseToJsonElement(previous).jsonArray + trace)
        }
        val sent = TrafficStats.getUidTxBytes(uid)
        if (before != TrafficStats.UNSUPPORTED.toLong()) assertEquals(before, sent)
        assertFalse(official.exists())
        Log.i("BMGame", "BM_OWNER leg=$leg pid=$process writes=$writes count=${trace.size} digest=${digest()} " +
            "internet=denied bytesBefore=$before bytesAfter=$sent official=absent")
    }
}
