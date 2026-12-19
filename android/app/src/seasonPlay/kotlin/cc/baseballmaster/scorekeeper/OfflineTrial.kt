package cc.baseballmaster.scorekeeper

import android.content.Context
import android.util.AtomicFile
import cc.baseballmaster.scoring.OfflineMatch
import java.io.File
import kotlinx.serialization.json.*

/**
 * Single owner of one synthetic match. No converter to production Room, publisher, network, or export.
 * An immutable candidate can be discarded. Only this owner may replace the durable record.
 */
internal class OfflineTrial(context: Context, private val permission: () -> JsonObject) {
    private val disk = AtomicFile(File(context.noBackupFilesDir, "internal-match.record"))
    private val engine = OfflineMatch()

    fun record(): String? = synchronized(lock) {
        val raw = try { disk.readFully() } catch (missing: java.io.FileNotFoundException) {
            if (disk.baseFile.exists() || File("${disk.baseFile.path}.bak").exists()) throw missing
            return@synchronized null
        }
        require(raw.size <= 16_777_216)
        raw.decodeToString(throwOnInvalidSequence = true)
    }

    fun prepare(input: JsonObject): JsonObject = synchronized(lock) {
        require("record" !in input)
        val request = buildJsonObject {
            input.forEach { (key, value) -> put(key, value) }
            put("access", permission())
            record()?.let { put("record", it) }
        }
        Json.parseToJsonElement(engine.evaluate(request.toString())).jsonObject
    }

    fun commit(candidate: JsonObject, afterFlush: () -> Unit = {}): Boolean = synchronized(lock) {
        val checked = engine.checkCommit(buildJsonObject {
            put("candidate", candidate)
            record()?.let { put("current", it) }
            put("access", permission())
        }.toString())
        val decision = Json.parseToJsonElement(checked).jsonObject
        check(decision.getValue("ok").jsonPrimitive.boolean) { decision.getValue("error").jsonPrimitive.content }
        if (!decision.getValue("write").jsonPrimitive.boolean) return@synchronized false

        val data = candidate.getValue("record").jsonPrimitive.content
        val stream = disk.startWrite()
        try {
            stream.write(data.encodeToByteArray())
            stream.fd.sync()
            afterFlush()
            disk.finishWrite(stream)
        } catch (failure: Throwable) {
            disk.failWrite(stream)
            throw failure
        }
        check(record() == data)
        true
    }

    // Hosts are re-created within the same process. Cross-process access is strictly sequential.
    private companion object { val lock = Any() }
}
