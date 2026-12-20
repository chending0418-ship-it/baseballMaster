package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.*
import java.util.UUID
import kotlinx.serialization.json.*

/** Same facts as season.json, materialized through native Game and the confirmed-match wire format. */
internal class SeasonRoomFixture(private val source: JsonObject) {
    private val games = source.seasonRows("games")
    private val names = source.seasonRows("teams").associate { it.display("id") to it.display("name") }
    // Confirmed documents require UUIDs. Materialize each source ID once for both Room and the wire.
    private val wireIDs = games.filter { it.display("access") == "confirmed" }
        .flatMap { listOf(it.display("away"), it.display("home")) }.distinct()
        .associateWith { UUID.nameUUIDFromBytes("statistics-c/team/$it".encodeToByteArray()).toString() }
    private val byWireID = wireIDs.entries.associate { (id, wire) -> wire to id }
    fun nativeID(id: String) = wireIDs[id] ?: id
    fun sourceID(id: String) = byWireID[id.removePrefix("shared:")] ?: id

    private fun roster(id: String, rows: List<JsonObject>) = Team(nativeID(id), names.getValue(id),
        rows.filter { it.display("team") == id }.distinctBy { it.display("id") }.map {
            Player(it.display("id"),it.display("name"),it.display("number"))
        }, isOpponent = id != "A")
    val teams = names.keys.filterNot { it == "F" }.map { id -> roster(id, games.flatMap { it.seasonRows("players") }) }

    val local = games.filter { it.display("access") == "local" }.map { row ->
        val id = row.display("id")
        val players = row.seasonRows("players")
        val away = roster(row.display("away"), players)
        val home = roster(row.display("home"), players)
        val timestamp = row.getValue("actualMs").jsonPrimitive.long
        val entries = players.flatMap { player ->
            player.seasonRows("points").mapIndexed { n, point ->
                val result = Outcome.entries.single { it.title == point.display("label") }
                // Synthetic observations match the Apple fixture. Production reads saved observations only.
                val kind = when (result) {
                    Outcome.single -> "line"
                    Outcome.double -> "hardGround"
                    Outcome.groundOut -> "ground"
                    Outcome.flyOut -> "fly"
                    else -> "unknown"
                }
                PitchEntry("$id-${player.display("id")}-$n", text = result.title, kind = "play",
                    notation = result.notation, batterID = player.display("id"), outcome = result,
                    observation = Observation(kind, "point", x = point.getValue("x").jsonPrimitive.double,
                        y = point.getValue("y").jsonPrimitive.double),
                    isTop = away.id == nativeID(player.display("team")))
            }
        }
        Game(id, home, away, Rules(), homeRuns = row.seasonInt("homeRuns"), awayRuns = row.seasonInt("awayRuns"),
            revision = 1L, isFinal = true, ourTeamID = "A".takeIf { row.display("observation") != "true" },
            entries = entries, createdAt = timestamp, playedAt = timestamp, updatedAt = timestamp,
            playedTimeZoneID = row.display("zone")).apply {
            players.forEach { p ->
                val key = p.display("id")
                p["batting"]?.let { batting[key] = Json.decodeFromJsonElement(it) }
                p["pitching"]?.let { pitching[key] = Json.decodeFromJsonElement(it) }
                p["fielding"]?.let { fielding[key] = Json.decodeFromJsonElement(it) }
            }
            validate()
        }
    }

    fun authorized(): TeamDirectoryState {
        fun uuid() = UUID.randomUUID().toString()
        val row = games.single { it.display("access") == "confirmed" }
        val device = uuid()
        val original = uuid()
        val sample = uuid()
        val member = RemoteTeam(nativeID(row.display("away")), names.getValue(row.display("away")), 1L, TeamRole.member, uuid(), 1L)
        val directory = TeamDirectory(listOf(member), uuid())
        val time = row.getValue("actualMs").jsonPrimitive.long / 1000 - 978307200L
        fun side(id: String, name: String) = buildJsonObject {
            put("id", id); put("name", name); putJsonArray("players") {}
        }
        val match = SharedMatchDocument(buildJsonObject {
            put("id", sample); put("teamID", member.id); put("writerDeviceID", device)
            put("serverRevision", 1); put("writerEpoch", 1); put("responsibleMemberID", member.memberID)
            put("digest", "1".repeat(64)); put("deleted", false); put("canWrite", false); put("status", "completed")
            putJsonObject("payload") {
                put("id", sample); put("status", 1); put("ourTeamID", original); put("isHome", false)
                put("createdAt", time); put("updatedAt", time); put("playedAt", time)
                put("playedTimeZoneID", row.display("zone"))
                putJsonObject("rules") { put("mode", "standard") }
                putJsonObject("state") {
                    put("isFinal", true)
                    put("homeTeam", side(nativeID(row.display("home")), names.getValue(row.display("home"))))
                    put("awayTeam", side(original, member.name))
                    putJsonArray("homeRunsByInning") { add(row.seasonInt("homeRuns")) }
                    putJsonArray("awayRunsByInning") { add(row.seasonInt("awayRuns")) }
                }
            }
        })
        return TeamDirectoryState(device, directory, matches =
            mapOf(sample to CachedSharedMatch(match, member.memberID, member.accessEpoch, directory.recoveryEpoch)))
    }
}
