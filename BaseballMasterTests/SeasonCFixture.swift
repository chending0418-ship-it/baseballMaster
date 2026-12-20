#if DEBUG
import Foundation
import CryptoKit

// Test-only reverse projection. Even the screenshots enter through a GameStore and the real bridge.
@MainActor enum SeasonCFixture {
    private struct Directory: TeamDirectoryStorage {
        let value: TeamDirectoryState
        func load() throws -> TeamDirectoryState { value }
        func save(_ state: TeamDirectoryState) throws {}
    }
    private struct Documents: SharedMatchStorage {
        let value: SharedMatchLocalState
        func load() throws -> SharedMatchLocalState { value }
        func save(_ state: SharedMatchLocalState) throws {}
    }

    static func uuid(_ text: String) -> UUID {
        let bytes = Array(SHA256.hash(data: Data(("season-c." + text).utf8)))
        return UUID(uuid: (bytes[0], bytes[1], bytes[2], bytes[3], bytes[4], bytes[5], bytes[6], bytes[7],
                           bytes[8], bytes[9], bytes[10], bytes[11], bytes[12], bytes[13], bytes[14], bytes[15]))
    }
    static func key(_ token: String) -> String { uuid(token).uuidString.lowercased() }
    private static var request: SeasonRequest!
    static var book: SeasonBook {
        SeasonBook(cups: request.cups.map { SeasonCup(id: $0.id, name: $0.name, members: $0.members.map(key)) })
    }

    static func load(_ store: GameStore, data: Data) throws {
        request = try JSONDecoder().decode(SeasonRequest.self, from: data)
        func roster(_ id: String, _ appearances: [SeasonAppearance]) -> Team {
            let name = request.teams.first { $0.id == id }!.name
            var seen = Set<String>()
            let players = appearances.filter { $0.team == id && seen.insert($0.id).inserted }.map { item in
                var player = Player(id: uuid(item.id), name: item.name, number: Int(item.number) ?? 0,
                                    primaryPosition: item.pitching != nil ? .pitcher : .shortstop)
                player.jerseyNumbers = [item.number]
                return player
            }
            return Team(id: uuid(id), name: name, shortName: name, city: "", players: players)
        }
        let rosterRows = request.games.flatMap { $0.players ?? [] }
        store.teams = [roster("A", rosterRows)]
        store.currentTeam = store.teams.first
        store.opponentTeams = ["B", "C", "G"].map { roster($0, rosterRows) }
        store.archivedTeams = []
        store.playerGameRecords = []
        var games = [StoredGame]()
        var directory = TeamDirectoryState()
        var documents = SharedMatchLocalState()
        documents.isolatedCopiesVersion = 1
        for game in request.games {
            let rows = game.players ?? []
            let away = roster(game.away, rows), home = roster(game.home, rows)
            var state = GameState(homeTeam: home, awayTeam: away)
            state.awayRunsByInning[0] = game.awayRuns ?? 0
            state.homeRunsByInning[0] = game.homeRuns ?? 0
            state.isFinal = game.status == "final"
            var events = [ScoringEventRecord]()
            for row in rows {
                let id = uuid(row.id)
                state.batting[id] = row.batting
                state.pitching[id] = row.pitching
                state.fielding[id] = row.fielding
                for point in row.points ?? [] {
                    // Test-only observations for the five synthetic B7 contacts. No production
                    // path infers a ball type from a hit, label, location or player's number.
                    var type = BattedBallType.unknown
                    if row.id == "B7" {
                        switch (game.id, point.label) {
                        case ("g1", "一垒安打"): type = .line
                        case ("g3", "二垒安打"): type = .hardGround
                        case ("g1", "滚地出局"), ("g3", "滚地出局"): type = .ground
                        case ("g3", "飞球出局"): type = .fly
                        default: break
                        }
                    }
                    var contact = ScoringEventRecord(inning: 1, isTop: row.team == game.away, category: .battedBall,
                                                     title: point.label, primaryPlayerID: id, resolvedOutcome: PlayOutcome(rawValue: point.label))
                    contact.battedBall = BattedBallObservation(type: type, precision: .point, x: point.x, y: point.y)
                    events.append(contact)
                }
            }
            state.scoringEvents = events
            let instant = Date(timeIntervalSince1970: Double(game.actualMs!) / 1000)
            let isHome = game.home == "A"
            let ours = isHome ? home : away, opponent = isHome ? away : home
            let item = StoredGame(id: uuid(game.id), createdAt: instant, updatedAt: instant, startedAt: instant,
                playedAt: instant, playedTimeZoneID: game.zone, seasonID: String(game.date!.prefix(4)),
                ourTeamID: game.observation ? nil : ours.id, opponentTeamID: opponent.id, isHome: isHome,
                isSpectator: game.observation, rules: GameRules(), lineup: [], status: .completed, state: state)
            if game.access == "confirmed" {
                directory.teams.append(SharedTeamSummary(id: ours.id, name: ours.name, revision: 1, role: .member, memberID: uuid("member")))
                documents.matches.append(SharedMatch(id: item.id, teamID: ours.id, serverRevision: game.revision,
                    writerEpoch: 0, writerDeviceID: uuid("writer"), responsibleMemberID: uuid("member"), updatedAt: 0,
                    deleted: false, digest: "", accessMode: .closed, accessVersion: 0, viewCode: "", liveEnabled: false,
                    liveCode: nil, liveExpiresAt: nil, canWrite: false, writerActive: false, canManageAccess: false,
                    handoff: nil, payload: item, title: nil, status: nil,
                    historySourceID: game.id == game.source ? nil : uuid(game.source)))
            } else { games.append(item) }
        }
        store.games = games
        let service = try TeamServiceClient(baseURL: URL(string: "http://127.0.0.1:1")!)
        store.teamSharing = TeamSharingStore(service: service, storage: Directory(value: directory))
        store.teamSharing.loadCachedDirectory()
        store.sharedMatches = SharedMatchCoordinator(store: store, service: service, storage: Documents(value: documents))
        store.selectedTab = 2
    }
}
#endif
