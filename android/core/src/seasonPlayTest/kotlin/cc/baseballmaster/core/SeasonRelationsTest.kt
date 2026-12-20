package cc.baseballmaster.core

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

// A rehearsal sidecar, never a permission or an extension of either shipping backup format.
@Serializable
private data class TeamPair(val source: String, val local: String? = null)

@Serializable
private data class CupMembers(val id: String, val title: String, val teamIds: List<String>, val gameIds: List<String>)

@Serializable
private data class Relations(val version: Int, val teams: List<TeamPair>, val cups: List<CupMembers>) {
    init {
        require(version == 1)
        require(teams.all { it.source.isNotBlank() } && teams.distinctBy { it.source }.size == teams.size)
        require(cups.distinctBy { it.id }.size == cups.size)
        val games = cups.flatMap { it.gameIds }
        require(games.distinct().size == games.size)
    }

    companion object {
        fun export(book: SeasonBook, participants: Map<String, Set<String>>) = Relations(1,
            book.teamLinks.map { TeamPair(it.key, it.value) },
            book.cups.map { cup -> CupMembers(cup.id, cup.name,
                cup.members.flatMap(participants::getValue).distinct().sorted(), cup.members.sorted()) })
    }

    fun preview(before: SeasonBook, participants: Map<String, Set<String>>, available: Set<String>,
                confirmed: Map<String, String> = emptyMap()): Preview {
        var updated = before
        val conflicts = mutableSetOf<String>()
        val missing = mutableSetOf<String>()
        for (cup in cups) {
            val existing = before.cups.singleOrNull { it.id == cup.id }
            val incoming = SeasonCup(cup.id, cup.title, cup.gameIds.toSet())
            if (before.conflicting(incoming).isNotEmpty() || existing != null && existing.name != cup.title)
                conflicts.add(cup.id)
            else if (cup.gameIds.any { it !in participants } || cup.teamIds.any { it !in available } ||
                cup.gameIds.flatMap { participants.getValue(it) }.toSet() != cup.teamIds.toSet())
                missing.add(cup.id)
            else updated = updated.save(incoming.copy(members = incoming.members + existing?.members.orEmpty()))
        }
        val links = before.teamLinks.toMutableMap()
        for (pair in teams) {
            val target = confirmed[pair.source] ?: pair.local
            when {
                target.isNullOrBlank() || target !in available || pair.source !in available -> missing.add(pair.source)
                pair.source == target || links[pair.source]?.let { it != target } == true ||
                    target in links || pair.source in links.values -> conflicts.add(pair.source)
                else -> links[pair.source] = target
            }
        }
        val after = if (conflicts.isEmpty() && missing.isEmpty()) updated.copy(teamLinks = links) else null
        return Preview(before, after, conflicts, missing)
    }
}

private data class Preview(val before: SeasonBook, val after: SeasonBook?,
    val conflicts: Set<String>, val missing: Set<String>) {
    fun confirm(current: SeasonBook, accepted: Boolean): SeasonBook {
        if (!accepted) return current
        check(before == current && after != null) { "关联有变化，请重新核对" }
        return after
    }
}

class SeasonRelationsTest {
    private val sample = Json.parseToJsonElement(File(System.getProperty("relations.fixtures"), "season.json").readText()).jsonObject
    private val participants = sample.seasonRows("games").associate { game ->
        requireNotNull(game.seasonText("source")) to setOf(requireNotNull(game.seasonText("home")), requireNotNull(game.seasonText("away")))
    }
    private val available = participants.values.flatten().toSet() + "club-B"
    private val original = SeasonBook(sample.seasonRows("cups").map {
        SeasonCup(requireNotNull(it.seasonText("id")), requireNotNull(it.seasonText("name")), it.seasonIds("members").toSet())
    }, mapOf("B" to "club-B"))
    private val empty = SeasonBook()
    private val outgoing = Relations.export(original, participants)

    @Test fun exchangeChecksAllLinksBeforeAnyCommitAndReopensTheWholeBook() {
        val json = Json.encodeToString(outgoing)
        System.getenv("BM_G_OUTPUT")?.let { path ->
            File(path).mkdirs()
            File(path, "android-cups.json").writeText(json)
        }
        val files = listOf("Android" to json) + System.getenv("BM_G_APPLE")?.let { path ->
            val devices = System.getenv("BM_G_DEVICE")?.let(::listOf) ?: listOf("phone","pad")
            devices.map { it to File(path, "$it/apple-cups.json").readText() }
        }.orEmpty()
        for ((name, content) in files) {
            val wire = Json.decodeFromString<Relations>(content)
            val plan = wire.preview(empty, participants, available)
            assertEquals(name, empty, plan.confirm(empty, false))
            assertEquals(name, original, plan.confirm(empty, true))
            val dir = Files.createTempDirectory("relations")
            try {
                val pending = Files.writeString(dir.resolve("pending"), Json.encodeToString(plan.confirm(empty,true)))
                val file = Files.move(pending,dir.resolve("book"),StandardCopyOption.ATOMIC_MOVE)
                val reopened = Json.decodeFromString<SeasonBook>(Files.readString(file))
                assertEquals(name, original, reopened)
                assertEquals(name, original, wire.preview(reopened,participants,available).confirm(reopened,true))
                assertEquals(name, "club-B", reopened.team("B"))
                assertEquals(name, setOf("g1","g3","g4"), reopened.cups.single().members)
            } finally { dir.toFile().deleteRecursively() }
            println("BM_RELATIONS source=$name accepted=true reopened=true repeat=unchanged team=B games=g1,g3,g4")
        }
    }

    @Test fun ambiguousOrChangedDestinationsStayUntouched() {
        val conflict = SeasonBook(listOf(SeasonCup("local","本机杯",setOf("g1"))),mapOf("B" to "other"))
        val plan = outgoing.preview(conflict,participants,available)
        assertEquals(setOf("cup","B"), plan.conflicts)
        assertEquals(conflict,plan.confirm(conflict,false))
        assertThrows(IllegalStateException::class.java) { plan.confirm(conflict,true) }
        val incomplete = outgoing.copy(teams = listOf(TeamPair("B")))
        assertEquals(setOf("B"),incomplete.preview(empty,participants,available).missing)
        assertEquals(setOf("B"),outgoing.preview(empty,participants,available - "club-B").missing)
        assertEquals(setOf("cup"),outgoing.preview(empty,participants - "g4",available).missing)
        val resolved = incomplete.preview(empty,participants,available,mapOf("B" to "club-B"))
        assertEquals(original,resolved.confirm(empty,true))
        assertThrows(IllegalStateException::class.java) { resolved.confirm(conflict,true) }
        assertThrows(IllegalArgumentException::class.java) { outgoing.copy(version = 2) }
        assertThrows(IllegalArgumentException::class.java) { outgoing.copy(cups = outgoing.cups + outgoing.cups) }
    }
}
