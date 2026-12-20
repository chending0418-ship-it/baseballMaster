package cc.baseballmaster.scoring

import platform.Foundation.*

internal actual class VenueCalendar actual constructor() {
    private val formatters = mutableMapOf<String, NSDateFormatter>()

    actual fun day(epochMillis: Long, zone: String): String? {
        val formatter = formatters.getOrPut(zone) {
            val tz = NSTimeZone.timeZoneWithName(zone) ?: return null
            NSDateFormatter().apply {
                locale = NSLocale(localeIdentifier = "en_US_POSIX")
                timeZone = tz
                dateFormat = "yyyy-MM-dd"
            }
        }
        return formatter.stringFromDate(NSDate.dateWithTimeIntervalSince1970(epochMillis / 1000.0))
    }
}
