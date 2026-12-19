package cc.baseballmaster.scoring

import kotlinx.serialization.json.*

// Deliberately no timezone fallback to the device or to UTC. Resolve only instants
// with a known venue zone. A pre-resolved historical local day also stands alone.
internal expect class VenueCalendar() {
    fun day(epochMillis: Long, zone: String): String?
}

internal fun JsonObject.longValue(key: String): Long? = get(key)?.jsonPrimitive?.run {
    require(!isString)
    requireNotNull(content.toLongOrNull())
}

internal fun VenueCalendar.matchDay(row: JsonObject, scheduled: Boolean): String? {
    val actual = row.longValue("actualMs")
    val planned = row.longValue("plannedMs")
    val stamp = if (scheduled) planned ?: actual else actual ?: planned
    val zone = row.optionalId("zone")
    // Abbreviations and bare numeric offsets resolve inconsistently across Foundation and java.time.
    if (zone != null && zone != "UTC" && zone != "GMT" && '/' !in zone) return null
    if (stamp != null) {
        if (zone == null || stamp !in -62_135_596_800_000L..253_402_300_799_999L) return null
        return day(stamp, zone)?.let { runCatching { localDate(it) }.getOrNull() }
    }
    if (zone != null && day(0, zone) == null) return null
    return row.optionalId("date")?.let { runCatching { localDate(it) }.getOrNull() }
}
