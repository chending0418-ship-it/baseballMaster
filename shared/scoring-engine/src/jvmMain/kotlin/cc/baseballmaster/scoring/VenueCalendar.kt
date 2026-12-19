package cc.baseballmaster.scoring

import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId

internal actual class VenueCalendar actual constructor() {
    private val zones = mutableMapOf<String, ZoneId>()

    actual fun day(epochMillis: Long, zone: String): String? = try {
        val tz = zones.getOrPut(zone) { ZoneId.of(zone) }
        Instant.ofEpochMilli(epochMillis).atZone(tz).toLocalDate().toString()
    } catch (_: DateTimeException) {
        null
    }
}
