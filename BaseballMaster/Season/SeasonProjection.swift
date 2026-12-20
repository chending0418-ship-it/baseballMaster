import Foundation

private extension UUID {
    var seasonKey: String { uuidString.lowercased() }
}

struct SeasonSnapshot: Equatable {
    struct Official: Equatable {
        let source: UUID?
        let revision: Int
    }

    let games: [StoredGame]
    private(set) var sharedCups: [SeasonCup]
    let directory: [SeasonClub]
    let rosters: [UUID: Team]
    let origins: [String: String]
    let acknowledged: [UUID: Official]
    private let teamAccess: [UUID: SharedTeamRole]

    @MainActor init(_ store: GameStore) {
        // Practice innings live only in store.game. Edits and revoked documents are
        // excluded by the same access gate as the legacy official statistics.
        let shared = store.teamSharing
        sharedCups = store.sharedSeasonCups
        let coordinator = store.sharedMatches
        let verified = !shared.credentialExpired && !shared.state.requiresRecoveryReview
            && !coordinator.state.requiresRecoveryReview
        let permitted = verified ? Set(shared.teams.map(\.id)) : []
        teamAccess = verified ? Dictionary(shared.teams.map { ($0.id, $0.role) }, uniquingKeysWith: { first, _ in first }) : [:]
        games = store.officialStatisticsGames.filter { game in
            game.sharedTeamID.map(permitted.contains) ?? true
        }
        var documents = [UUID: Official]()
        for match in coordinator.state.matches where permitted.contains(match.teamID) && !match.deleted {
            documents[match.id] = Official(source: match.historySourceID ?? match.wireLocalID, revision: match.serverRevision)
        }
        acknowledged = documents
        var clubs = [SeasonClub]()
        var roles = [String: String]()
        func add(_ id: UUID, _ name: String, _ role: String) {
            let key = id.seasonKey
            guard roles[key] == nil else { return }
            roles[key] = role
            clubs.append(SeasonClub(id: key, name: name))
        }
        for team in store.teams { add(team.id, team.name, "本队") }
        for team in store.opponentTeams { add(team.id, team.name, "对手") }
        for team in store.archivedTeams { add(team.id, team.name, "历史") }
        for team in shared.teams where permitted.contains(team.id) { add(team.id, team.name, "共享") }
        for game in games.sorted(by: { $0.updatedAt > $1.updatedAt }) {
            add(game.seasonTeamID, game.ourTeam.name, game.isObservation ? "观赛" : "历史")
            add(game.seasonOpponentID, game.opponent.name, game.isObservation ? "观赛" : "历史")
        }
        let available = store.teams + store.opponentTeams + store.archivedTeams
            + shared.sharedRosterTeams.filter { permitted.contains($0.id) }
        rosters = Dictionary(available.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        directory = clubs
        origins = roles
    }

    // The first list of shared cups arrives asynchronously. It can only add
    // menu choices to an ungrouped snapshot. Keep the current controls mounted
    // during that evaluation, but never reuse data after a removal or access change.
    func canKeepShowing(_ previous: Self) -> Bool {
        if previous.sharedCups.isEmpty && !sharedCups.isEmpty {
            var base = self
            base.sharedCups = []
            return base == previous
        }
        return self == previous
    }

    func project(_ book: SeasonBook, query: SeasonQuery) -> SeasonRequest {
        let visible = Set(directory.map(\.id))
        let facts = games.map { game in
            game.seasonGame(game.sharedGameID.flatMap { acknowledged[$0] })
        }
        let sources = Set(facts.map(\.source))
        let cups = book.cups.map { SeasonCup(id: $0.id, name: $0.name, members: $0.members.filter(sources.contains)) }
        let links = book.teamLinks.filter { visible.contains($0.key) && visible.contains($0.value) }
        let people = book.playerLinks.filter { visible.contains($0.team) }
        return SeasonRequest(teams: directory, cups: cups, sharedCups: sharedCups.isEmpty ? nil : sharedCups,
                             games: facts, teamLinks: links, playerLinks: people,
                             isolateSourceConflicts: true, query: query)
    }
}

extension StoredGame {
    // A club may store an observation of two other teams. Its archive and
    // roster mappings confer access but do not make it a participant.
    fileprivate var seasonTeamID: UUID {
        isObservation ? ourTeam.id : sharedTeamID ?? ourTeamID ?? ourTeam.id
    }
    fileprivate var seasonOpponentID: UUID {
        isObservation ? opponent.id : opponentTeamID ?? opponent.id
    }

    func seasonPlayerID(_ player: UUID, home: Bool) -> UUID {
        !isObservation && home == isHome ? statisticsIdentity(for: player) : player
    }

    func seasonGame(_ document: SeasonSnapshot.Official?) -> SeasonGame {
        let source = (historySourceID ?? document?.source ?? id).seasonKey
        let ours = seasonTeamID.seasonKey
        let other = seasonOpponentID.seasonKey
        let home = isHome ? ours : other
        let away = isHome ? other : ours
        let countPitching = rules.gameMode != .coachPitch
        let details = state.reportFielding
        let events = state.scoringEvents ?? []
        let contacts = Dictionary(grouping: events.filter { $0.category == .battedBall && $0.battedBall?.hasLocation == true },
                                  by: { $0.primaryPlayerID ?? $0.plateAppearanceBatterID })
        func participants(_ team: Team, asHome: Bool) -> [SeasonAppearance] {
            let ownSide = asHome == isHome
            let assignments = ownSide ? lineup : (secondaryLineup ?? [])
            var ids = Set(asHome ? state.homeBattingOrderIDs : state.awayBattingOrderIDs)
            ids.formUnion(assignments.map(\.playerID))
            ids.formUnion(assignments.compactMap(\.designatedHitterID))
            ids.formUnion((asHome ? state.homeExitedPlayerIDs : state.awayExitedPlayerIDs) ?? [])
            ids.formUnion((asHome ? state.homeFieldingPlayerIDs : state.awayFieldingPlayerIDs) ?? [])
            ids.formUnion(state.batting.keys)
            if countPitching { ids.formUnion(state.pitching.keys) }
            ids.formUnion(details.keys)
            return team.players.compactMap { player in
                let key = player.id
                guard ids.contains(key) else { return nil }
                let id = seasonPlayerID(key, home: asHome)
                let points = (contacts[key] ?? []).compactMap { event -> SeasonPoint? in
                    guard event.isTop != asHome, let point = event.battedBall?.illustration else { return nil }
                    return SeasonPoint(x: point.x, y: point.y, label: event.seasonContactLabel)
                }
                return SeasonAppearance(team: asHome ? home : away, id: id.seasonKey, name: player.name, number: player.numberText,
                    batting: state.batting[key], pitching: countPitching ? state.pitching[key] : nil, fielding: details[key],
                    points: points.isEmpty ? nil : points)
            }
        }

        let players = participants(state.awayTeam, asHome: false) + participants(state.homeTeam, asHome: true)
        let coverage = [away, home].filter { side in
            let entries = players.filter { $0.team == side }
            return entries.contains { $0.batting != nil }
                && (!countPitching || entries.contains { $0.pitching != nil })
                && entries.contains { $0.fielding != nil }
        }
        let zone = playedTimeZoneID.flatMap(TimeZone.init(identifier:))
        let actual = status == .scheduled ? nil : effectivePlayedAt
        let mode = rules.gameMode == .standard ? "baseball" : rules.gameMode.rawValue
        let statusCode = status == .scheduled ? "scheduled" : (status == .completed ? "final" : "inProgress")
        return SeasonGame(id: id.seasonKey, source: source, revision: max(0, document?.revision ?? revision ?? 0),
                          access: document == nil ? "local" : "confirmed", date: nil, zone: zone?.identifier,
                          actualMs: actual.map { Int64($0.timeIntervalSince1970 * 1000) },
                          plannedMs: scheduledAt.map { Int64($0.timeIntervalSince1970 * 1000) },
                          mode: mode, status: statusCode, observation: isObservation, away: away, home: home,
                          awayRuns: status == .scheduled ? nil : state.awayScore, homeRuns: status == .scheduled ? nil : state.homeScore,
                          pending: events.filter(\.needsReview).count, incomplete: state.statisticsIncomplete,
                          coverage: coverage, players: players.isEmpty ? nil : players)
    }
}

// Type, precision and the scorer's ruling stay in the original native snapshot.
// The JSON projection carries only the location, label and source.
struct SeasonContactKey: Hashable {
    let source: String
    let x, y: Double
    let label: String
}

extension ScoringEventRecord {
    var seasonContactLabel: String {
        let text = title.trimmingCharacters(in: .whitespacesAndNewlines)
        return text.isEmpty ? "击球" : String(text.prefix(60))
    }
}

extension SeasonSnapshot {
    func contactDetails(result: SeasonResult, player: SeasonFigures,
                        input: SeasonRequest) -> [SeasonContactKey: ScoringEventRecord] {
        guard let club = input.query.team, let person = player.id else { return [:] }
        func resolved(_ id: String, _ links: [String: String]) -> String {
            var alias = id
            var seen = Set<String>()
            while let next = links[alias], seen.insert(alias).inserted { alias = next }
            return alias
        }
        let team = resolved(club, input.teamLinks ?? [:])
        var mapping = [String: String]()
        for link in input.playerLinks ?? [] where resolved(link.team, input.teamLinks ?? [:]) == team {
            mapping[link.from] = link.to
        }
        let appearances = Set(player.ids ?? [])
        let selected = Dictionary(grouping: result.counted.filter { appearances.contains($0.source) }, by: \.source)
        var indexed = [SeasonContactKey: [ScoringEventRecord]]()
        for game in games {
            let official = game.sharedGameID.flatMap { acknowledged[$0] }
            let source = (game.historySourceID ?? official?.source ?? game.id).seasonKey
            guard let matches = selected[source], matches.count == 1, let match = matches.first,
                  match.id == game.id.seasonKey, team == match.home || team == match.away else { continue }
            let home = match.home == team
            let roster = (home ? game.state.homeTeam : game.state.awayTeam).players
            let ids = Set(roster.filter { member in
                let id = game.seasonPlayerID(member.id, home: home)
                return resolved(id.seasonKey, mapping) == person
            }.map(\.id))
            for event in game.state.scoringEvents ?? [] where event.category == .battedBall && event.isTop != home {
                guard let batter = event.primaryPlayerID ?? event.plateAppearanceBatterID, ids.contains(batter),
                      let point = event.battedBall?.illustration else { continue }
                let key = SeasonContactKey(source: source, x: point.x, y: point.y, label: event.seasonContactLabel)
                indexed[key, default: []].append(event)
            }
        }
        // Two contacts may share a location and a result. Never assign one of them by array order.
        return indexed.compactMapValues { $0.count == 1 ? $0.first : nil }
    }
}

// Preserve the original SwiftUI rows, sort metrics, roster search and charts.
// Team totals and individual numbers come directly from the same KMP query.
extension TeamSeasonStatistics {
    init(snapshot: SeasonSnapshot, team: Team?, result: SeasonResult, book: SeasonBook) throws {
        func decode<T: Decodable>(_ counts: [String: Int], empty: T) throws -> T {
            guard !counts.isEmpty else { return empty }
            return try JSONDecoder().decode(T.self, from: JSONEncoder().encode(counts))
        }
        let source = Dictionary(snapshot.games.map { ($0.id.seasonKey, $0) }, uniquingKeysWith: { first, _ in first })
        games = result.counted.compactMap { source[$0.id] }.sorted { $0.effectivePlayedAt > $1.effectivePlayedAt }
        wins = result.wins
        losses = result.losses
        runs = result.runs
        runsAllowed = result.allowed
        pendingCount = result.pending
        hasIncompleteGames = result.incomplete > 0
        batting = try decode(result.totals.batting, empty: BattingLine())
        pitching = try decode(result.totals.pitching, empty: PitchingLine())
        fielding = try decode(result.totals.fielding, empty: FieldingLine())

        let linked = Set(book.playerLinks.filter { $0.team == team?.id.seasonKey }.map(\.from))
        var rows = [UUID: PlayerSeasonStatistics]()
        for member in team?.players ?? [] where !linked.contains(member.id.seasonKey) {
            rows[member.id] = PlayerSeasonStatistics(player: member)
        }
        for person in result.players {
            guard let id = person.id.flatMap(UUID.init(uuidString:)) else { continue }
            let current = rows[id]?.player
            var player = current ?? Player(id: id, name: person.name ?? "", number: Int(person.number ?? "") ?? 0,
                                           primaryPosition: .pitcher)
            if current == nil, let number = person.number { player.jerseyNumbers = [number] }
            rows[id] = PlayerSeasonStatistics(player: player, isCurrentRoster: current != nil, gamesPlayed: person.games ?? 0,
                batting: try decode(person.batting, empty: BattingLine()), pitching: try decode(person.pitching, empty: PitchingLine()),
                fielding: try decode(person.fielding, empty: FieldingLine()))
        }
        players = Array(rows.values)
    }
}
