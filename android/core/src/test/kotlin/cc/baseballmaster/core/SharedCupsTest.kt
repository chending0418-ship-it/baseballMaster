package cc.baseballmaster.core

import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SharedCupsTest {
    private fun uuid() = UUID.randomUUID().toString()
    private val user = RemoteTeam(uuid(), "北岸", 1, TeamRole.admin, uuid(), 1)
    private val device = uuid()
    private val epoch = uuid()
    private val rival = uuid()
    private val team = sharedStatisticsID(user.id)
    private val official = uuid()
    private val running = uuid()
    private val finalSource = "abcde123-4567-4567-8a00-123456789abc"
    private val runningSource = uuid()
    private val cup = uuid()
    private val published = "team:${user.id}:$cup"
    private val local = SeasonBook(listOf(SeasonCup("mine", "我的比赛", setOf(finalSource, runningSource))))
    private fun document(game: String, source: String, status: Int, label: String, draft: Boolean = false): CachedSharedMatch {
        val original = uuid()
        fun side(id: String, name: String) = buildJsonObject {
            put("id", id); put("name", name); putJsonArray("players") {}
        }
        val match = SharedMatchDocument(buildJsonObject {
            put("id", game); put("teamID", user.id); put("writerDeviceID", device)
            put("serverRevision", 1); put("writerEpoch", 1); put("responsibleMemberID", user.memberID)
            put("digest", "a".repeat(64)); put("deleted", false); put("canWrite", true); put("status", label)
            putJsonObject("payload") {
                put("id", source); put("status", status); put("ourTeamID", original); put("isHome", false)
                put("isDraft", draft)
                put("createdAt", 800000000); put("updatedAt", 800000000); put("playedAt", 800000000)
                putJsonObject("rules") { put("mode", "standard") }
                putJsonObject("state") {
                    put("isFinal", status == 1)
                    put("homeTeam", side(rival, "飞鹰"))
                    put("awayTeam", side(original, user.name))
                    putJsonArray("homeRunsByInning") { add(2) }
                    putJsonArray("awayRunsByInning") { add(3) }
                }
            }
        })
        return CachedSharedMatch(match, user.memberID, user.accessEpoch, epoch)
    }
    private val input = listOf(
        document(official, finalSource, 1, "completed"), document(running, runningSource, 0, "ongoing"),
        document(uuid(), uuid(), 2, "scheduled"), document(uuid(), uuid(), 0, "draft"),
        document(uuid(), uuid(), 0, "ongoing", true),
    ).associateBy { it.document.id }
    private val state = TeamDirectoryState(device, TeamDirectory(listOf(user), epoch), matches = input)
    private val remote = AuthorizedCups(TeamCupList(user.id, listOf(
        SharedTeamCup(cup, "春季赛", input.keys.toList(), 1)), emptyList()), user, device, epoch)
    private fun facts(grant: TeamDirectoryState = state, page: AuthorizedCups = remote) =
        SeasonFacts.read(emptyList(), emptyList(), grant, sharedCups = listOf(page))

    @Test fun sameSourcesInPersonalAndTeamGroupsFilterEitherSideButNeverCountLiveGames() {
        val facts = facts()
        assertEquals(mapOf(official to finalSource, running to runningSource), facts.confirmedSources(user.id))
        assertEquals(listOf("mine"), local.cups.map { it.id })
        assertEquals(listOf("球队 · 春季赛"), facts.publishedCups.map { it.name })
        for (id in listOf(team, rival)) {
            for (key in listOf("mine", published, null)) {
                val (view, choices) = facts.teamOverview(local, SeasonQuery(team = id, cup = key))
                assertEquals(listOf("mine", published), choices.map { it.id })
                assertEquals(key, view.query.cup)
                assertEquals(setOf(finalSource, runningSource), view.selected.toSet())
                assertEquals(listOf(finalSource), view.ids)
                assertEquals(mapOf(runningSource to "inProgress"), view.excluded)
                val summary = facts.summary(view, local)
                assertEquals(1, summary.games.size)
                assertEquals(if (id == team) 1 else 0, summary.wins)
            }
        }
        assertEquals(listOf(official), projectSharedStatistics(input.values.map { it.document }).games.map { it.id })
    }
    @Test fun identicalOriginalAndAuthorizedArchiveCountExactlyOnceForEveryCupAndEachRealSide() {
        val copy = projectSharedStatistics(listOf(input.getValue(official).document), allTeams = true).games.single()
        val origin = copy.away.copy(id = uuid(), source = "local")
        val game = copy.copy(id = finalSource, away = origin, ourTeamID = origin.id)
        val facts = SeasonFacts.read(listOf(origin), listOf(game), state, sharedCups = listOf(remote))
        for (side in listOf(origin.id, rival, team)) {
            for (key in listOf("mine", published, null)) {
                val (view, choices) = facts.teamOverview(local, SeasonQuery(team = side, cup = key))
                assertEquals(key, view.query.cup)
                assertEquals(setOf("mine", published), choices.map { it.id }.toSet())
                assertEquals(0, view.conflictingSources)
                assertEquals(listOf(finalSource), view.ids)
                assertEquals(1, facts.summary(view, local).games.size)
            }
        }
        val revoked = SeasonFacts.read(listOf(origin), listOf(game), state.copy(credentialExpired = true), sharedCups = listOf(remote))
        assertTrue(revoked.publishedCups.isEmpty())
        assertEquals(listOf(finalSource), revoked.overview(local, SeasonQuery(origin.id, "mine")).ids)
    }

    @Test fun upperCaseAppleSourceAndLowerCaseImportedOriginalShareOneTournamentAndOneResult() {
        val apple = document(official, finalSource.uppercase(), 1, "completed")
        val copy = projectSharedStatistics(listOf(apple.document), allTeams = true).games.single()
        val origin = copy.away.copy(id = uuid(), source = "local")
        val game = copy.copy(id = finalSource, away = origin, ourTeamID = origin.id)
        val facts = SeasonFacts.read(listOf(origin), listOf(game), state.copy(matches = mapOf(official to apple)),
            sharedCups = listOf(remote))
        val uppercase = SeasonBook(listOf(SeasonCup("mine", "从前的赛会", setOf(finalSource.uppercase()))))
        for (book in listOf(local, uppercase)) {
            for (side in listOf(rival, origin.id, team)) {
                val (view, choices) = facts.teamOverview(book, SeasonQuery(side))
                assertEquals(listOf(finalSource), view.ids)
                assertEquals(setOf("mine", published), choices.map { it.id }.toSet())
                assertEquals(listOf(finalSource), facts.overview(book, SeasonQuery(side, "mine")).ids)
            }
            assertEquals(setOf(rival, origin.id, team), facts.participants(book, book.cups.single(), null).teamIds.toSet())
        }
    }

    @Test fun grantsDoNotFollowAnotherAccountOrRevokedTeamAndMissingDocumentsCannotBeSubstituted() {
        for (grant in listOf(state.copy(credentialExpired = true), state.copy(requiresRecoveryReview = true),
            state.copy(deviceID = uuid()), state.copy(directory = TeamDirectory(listOf(user.copy(accessEpoch = 2)), epoch)),
            state.copy(directory = TeamDirectory(listOf(user), uuid())), state.copy(directory = null))) {
            assertTrue(facts(grant).publishedCups.isEmpty())
        }
        assertTrue(facts(state.copy(matches = emptyMap())).publishedCups.isEmpty())
        assertTrue(facts(page = remote.copy(list = remote.list.copy(teamID = uuid()))).publishedCups.isEmpty())
        val damaged = state.copy(matches = input.mapValues { (_, value) -> value.copy(memberID = uuid()) })
        assertTrue(facts(damaged).publishedCups.isEmpty())
        assertTrue(facts(damaged).overview(local, SeasonQuery()).matches.isEmpty())
    }
    @Test fun aNewPeriodOrModeClearsStaleChecksOnlyWhenChangingScope() {
        val selected = SeasonQuery(team, published, "2025-01-01", "2025-12-31", selected = emptySet())
        assertEquals(selected, selected.forPeriod(selected.from, selected.to))
        val next = selected.forPeriod("2026-01-01", "2026-12-31")
        assertEquals(published, next.cup)
        assertNull(next.selected)
        assertNull(selected.forMode("baseball").selected)
        assertNull(selected.forPeriod(null, null).selected)
    }
    @Test fun rejectMixedResponsesWrongTeamsAndUnsafeIDsBeforeWriting() {
        assertThrows(IllegalArgumentException::class.java) { remote.list.copy(addableGameIDs = listOf(official)) }
        assertThrows(IllegalArgumentException::class.java) { remote.list.copy(addableGameIDs = listOf("1-2-3-4-5")) }
        assertThrows(IllegalArgumentException::class.java) { remote.mutation(cup, "春季赛", setOf(uuid())) }
        assertThrows(IllegalArgumentException::class.java) { remote.mutation(cup, "球".repeat(81), emptySet()) }
    }
}
