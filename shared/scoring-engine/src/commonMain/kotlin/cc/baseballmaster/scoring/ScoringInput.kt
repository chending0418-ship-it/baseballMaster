package cc.baseballmaster.scoring

import kotlinx.serialization.json.*

// Keep pathological nesting away from the platform parsers, including Kotlin/Native.
// The JSON parser itself checks bracket matching, quoting and escapes.
internal fun String.hasBoundedDepth(): Boolean {
    var quoted = false
    var escaped = false
    var depth = 0
    for (c in this) {
        if (escaped) escaped = false
        else if (quoted && c == '\\') escaped = true
        else if (c == '"') quoted = !quoted
        else if (!quoted && (c == '{' || c == '[')) {
            if (++depth > 12) return false
        } else if (!quoted && (c == '}' || c == ']')) {
            if (--depth < 0) return false
        }
    }
    return depth == 0
}

internal class ProbeRejection(val code: String) : IllegalArgumentException(code)
internal fun reject(code: String): Nothing = throw ProbeRejection(code)

internal fun JsonObject.only(vararg fields: String) {
    if (keys.any { it !in fields }) reject("UNSUPPORTED_FIELD")
}
internal fun JsonObject.field(key: String): JsonElement = requireNotNull(this[key])
internal fun JsonElement.identifier(): String = jsonPrimitive.run {
    require(isString && content.isNotBlank() && content.length <= 128)
    content
}
internal fun JsonObject.id(key: String) = field(key).identifier()
internal fun JsonObject.optionalId(key: String) = this[key]?.identifier()
internal fun JsonElement.integer(): Int = jsonPrimitive.run {
    require(!isString)
    requireNotNull(intOrNull)
}
internal fun JsonObject.integer(key: String) = field(key).integer()

internal fun localDate(value: String): String {
    require(value.length == 10 && value[4] == '-' && value[7] == '-')
    require(value.withIndex().all { (i, c) -> i == 4 || i == 7 || c in '0'..'9' })
    val year = value.take(4).toInt()
    val month = value.substring(5, 7).toInt()
    val day = value.takeLast(2).toInt()
    require(year > 0 && month in 1..12)
    val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
    val days = when (month) {
        2 -> if (leap) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }
    require(day in 1..days)
    return value
}
