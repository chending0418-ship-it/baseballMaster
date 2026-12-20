import Foundation

struct SharedCup: Codable, Equatable, Identifiable {
    let id: UUID
    let name: String
    let gameIDs: [UUID]
    let revision: Int

    func seasonID(teamID: UUID) -> String {
        "team:\(teamID.uuidString.lowercased()):\(id.uuidString.lowercased())"
    }
}

struct SharedCupPage: Codable, Equatable {
    let teamID: UUID
    let cups: [SharedCup]
    let addableGameIDs: [UUID]

    func validate(for team: UUID) throws {
        var occupied = Set<UUID>()
        var identifiers = Set<UUID>()
        guard teamID == team, cups.allSatisfy({ cup in
            cup.revision > 0 && identifiers.insert(cup.id).inserted
                && SharedCupChange.validName(cup.name)
                && cup.gameIDs.allSatisfy { occupied.insert($0).inserted }
        }), addableGameIDs.allSatisfy({ occupied.insert($0).inserted }) else {
            throw TeamServiceError.message("球队赛会资料不完整，请刷新后重试。")
        }
    }
}

struct SharedCupChange: Codable, Equatable {
    let operationID: UUID
    let id: UUID
    let name: String
    let gameIDs: [UUID]
    let expectedRevision: Int
    let deleted: Bool

    static func validName(_ name: String) -> Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && name.utf16.count <= 80
            && !name.unicodeScalars.contains { $0.value < 32 || $0.value == 127 }
    }
}

protocol SharedCupService {
    func cups(teamID: UUID) async throws -> SharedCupPage
    func updateCup(teamID: UUID, change: SharedCupChange) async throws -> SharedCupPage
}

extension TeamServiceClient: SharedCupService {
    func cups(teamID: UUID) async throws -> SharedCupPage {
        try await request("GET", path: "teams/\(teamID.uuidString.lowercased())/cups", body: Optional<String>.none)
    }

    func updateCup(teamID: UUID, change: SharedCupChange) async throws -> SharedCupPage {
        try await request("POST", path: "teams/\(teamID.uuidString.lowercased())/cups", body: change)
    }
}

/// Only confirmed documents participate. A local draft or the personal original
/// can share a source with a document but can never confer editing permission.
struct SharedCupGame: Equatable, Identifiable {
    let id: UUID
    let responsible: UUID
    let title: String
    let date: Date
    let timeZone: TimeZone
    let result: String
    let observation: Bool

    var dateLabel: String {
        var format = Date.FormatStyle(date: .numeric, time: .shortened)
        format.timeZone = timeZone
        return date.formatted(format)
    }

    init?(_ match: SharedMatch) {
        guard let game = match.officialGame, game.status != .scheduled else { return nil }
        id = match.id
        responsible = match.responsibleMemberID
        title = match.matchTitle
        date = game.effectivePlayedAt
        timeZone = game.playedTimeZone
        observation = game.isObservation
        result = game.status == .completed ? "\(game.state.awayScore) – \(game.state.homeScore)" : "进行中"
    }
}

struct SharedCupScope {
    let team: SharedTeamSummary
    let page: SharedCupPage
    let games: [SharedCupGame]

    var available: Set<UUID> {
        guard team.role != .member else { return [] }
        let permitted = Set(page.addableGameIDs)
        return Set(games.compactMap { game in
            permitted.contains(game.id) && (team.role == .admin || game.responsible == team.memberID) ? game.id : nil
        })
    }

    func change(operationID: UUID, id: UUID, name: String, selected: Set<UUID>, revision: Int,
                deleted: Bool = false) throws -> SharedCupChange {
        let original = page.cups.first { $0.id == id }
        guard (original?.revision ?? 0) == revision, page.teamID == team.id else { throw SharedCupDirectory.stale }
        let prior = Set(original?.gameIDs ?? [])
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard SharedCupChange.validName(trimmed) else {
            throw TeamServiceError.message("请填写 1 至 80 个字的赛会名称，不含换行。")
        }
        guard team.role == .admin || (team.role == .scorer && !deleted && original?.name == trimmed
                                      && selected.isStrictSuperset(of: prior)) else {
            throw TeamServiceError.message("当前角色不能进行这项修改。")
        }
        // An incomplete local download never implicitly removes an existing member.
        guard (!deleted && selected.subtracting(prior).isSubset(of: available)
                && prior.subtracting(selected).isSubset(of: Set(games.map(\.id))))
            || (deleted && original?.name == trimmed && selected.isEmpty) else {
            throw TeamServiceError.message("所选比赛已变动，请刷新后再选择。")
        }
        return SharedCupChange(operationID: operationID, id: id, name: trimmed,
            gameIDs: selected.sorted { $0.uuidString < $1.uuidString }, expectedRevision: revision, deleted: deleted)
    }
}

/// Deliberately memory-only. Revocation and rejoining as the same member also
/// invalidate the request ticket, so a delayed response cannot restore old data.
@MainActor final class SharedCupDirectory {
    nonisolated static var stale: TeamServiceError { .message("赛会或球队权限已变动，请刷新后重新选择。") }
    private(set) var pages = [UUID: SharedCupPage]()
    private(set) var failures = [UUID: String]()
    private var requests = [UUID: UUID]()
    private(set) var writing = Set<UUID>()
    private(set) var generation = 0

    func updateAccess(from previous: TeamDirectoryState, to next: TeamDirectoryState) {
        if previous.requiresRecoveryReview != next.requiresRecoveryReview || previous.recoveryEpoch != next.recoveryEpoch {
            invalidate()
        } else if previous.teams != next.teams {
            for team in previous.teams where !next.teams.contains(team) {
                invalidate(team.id)
            }
        }
    }

    func invalidate(_ teamID: UUID? = nil) {
        generation &+= 1
        if let teamID {
            pages[teamID] = nil
            failures[teamID] = nil
            requests[teamID] = nil
            writing.remove(teamID)
        } else {
            pages.removeAll()
            failures.removeAll()
            requests.removeAll()
            writing.removeAll()
        }
    }

    func loading(_ id: UUID) -> Bool { requests[id] != nil }

    func begin(_ id: UUID, write: Bool) -> UUID? {
        guard !writing.contains(id), write || !loading(id) else { return nil }
        let ticket = UUID()
        requests[id] = ticket
        if write { writing.insert(id) }
        failures[id] = nil
        return ticket
    }

    func finish(_ id: UUID, ticket: UUID, page: SharedCupPage?, error: Error? = nil) -> Bool {
        guard requests[id] == ticket else { return false }
        requests[id] = nil
        writing.remove(id)
        pages[id] = page
        failures[id] = error.map { ($0 as? TeamServiceError)?.localizedDescription ?? "球队赛会暂不可用，请刷新后重试。" }
        return true
    }
}

struct SharedCupsRefreshKey: Equatable {
    struct Document: Equatable {
        let id: UUID
        let responsible: UUID
    }
    let teams: [SharedTeamSummary]
    let documents: [Document]
    let foreground: Int
    let generation: Int
}

extension GameStore {
    var sharedCupTeams: [SharedTeamSummary] {
        let sharing = teamSharing
        guard !sharing.credentialExpired, !sharing.state.requiresRecoveryReview, !sharing.teams.isEmpty else { return [] }
        let local = sharedMatches.state
        guard !local.requiresRecoveryReview else { return [] }
        if let current = sharing.state.recoveryEpoch, let other = local.recoveryEpoch, current != other { return [] }
        return sharing.teams.filter { team in
            guard let epoch = local.teamAccessEpochs?[team.id.uuidString] else { return true }
            return epoch == (team.accessEpoch ?? 1)
        }
    }

    var sharedCupsRefreshKey: SharedCupsRefreshKey {
        let teams = sharedCupTeams
        let ids = Set(teams.map(\.id))
        let documents: [SharedCupsRefreshKey.Document] = ids.isEmpty ? [] : sharedMatches.state.matches.compactMap {
            !$0.deleted && ids.contains($0.teamID) ? .init(id: $0.id, responsible: $0.responsibleMemberID) : nil
        }
        return SharedCupsRefreshKey(teams: teams, documents: documents, foreground: teamSharing.foregroundGeneration,
                                    generation: teamSharing.sharedCups.generation)
    }

    var sharedSeasonCups: [SeasonCup] {
        let pages = teamSharing.sharedCups.pages
        guard !pages.isEmpty else { return [] }
        let teams = sharedCupTeams.filter { pages[$0.id]?.cups.isEmpty == false }
        guard !teams.isEmpty else { return [] }
        var sources = [UUID: [UUID: String]]()
        for match in sharedMatches.state.matches where !match.deleted {
            guard pages[match.teamID] != nil, let game = match.payload, game.status != .scheduled else { continue }
            sources[match.teamID, default: [:]][match.id] = (match.historySourceID ?? match.wireLocalID ?? game.id).uuidString.lowercased()
        }
        return teams.flatMap { team -> [SeasonCup] in
            guard let page = pages[team.id] else { return [] }
            return page.cups.map { cup in
                var seen = Set<String>()
                let members = cup.gameIDs.compactMap { sources[team.id]?[$0] }.filter { seen.insert($0).inserted }
                return SeasonCup(id: cup.seasonID(teamID: team.id), name: "球队 · " + cup.name, members: members)
            }
        }
    }

    func sharedCupScope(_ team: SharedTeamSummary) -> SharedCupScope? {
        guard sharedCupTeams.contains(team), let page = teamSharing.sharedCups.pages[team.id] else { return nil }
        let games = sharedMatches.state.matches.filter { $0.teamID == team.id }.compactMap(SharedCupGame.init)
            .sorted { $0.date > $1.date }
        return SharedCupScope(team: team, page: page, games: games)
    }

    func refreshSharedCups(teamID: UUID? = nil) async {
        guard !sharedCupTeams.isEmpty else { return }
        if teamID == nil { await teamSharing.connectOnce() }
        let teams = sharedCupTeams.filter { teamID == nil || $0.id == teamID }
        guard !teams.isEmpty else { return }
        // The statistics and tournaments tabs share a single in-flight request per team.
        // Finishing it must not depend on which tab remains visible.
        let tasks = teams.map { team in
            Task { @MainActor in
                _ = try? await self.requestCups(team: team, change: nil)
            }
        }
        for task in tasks { await task.value }
    }

    func saveSharedCup(team: SharedTeamSummary, change: SharedCupChange, confirmedForTeam: Bool) async throws {
        guard confirmedForTeam, teamSharing.canMutate, let scope = sharedCupScope(team) else {
            throw SharedCupDirectory.stale
        }
        let validated = try scope.change(operationID: change.operationID, id: change.id, name: change.name,
                                         selected: Set(change.gameIDs), revision: change.expectedRevision, deleted: change.deleted)
        try await requestCups(team: team, change: validated)
    }

    private func requestCups(team: SharedTeamSummary, change: SharedCupChange?) async throws {
        let id = team.id
        let directory = teamSharing.sharedCups
        guard sharedCupTeams.contains(team), let ticket = directory.begin(id, write: change != nil) else {
            throw SharedCupDirectory.stale
        }
        objectWillChange.send()
        defer { objectWillChange.send() }
        do {
            guard let service = teamSharing.service as? SharedCupService else {
                throw TeamServiceError.message("此球队服务暂不支持共享赛会，本机赛会仍可使用。")
            }
            let page: SharedCupPage
            if let change {
                page = try await service.updateCup(teamID: id, change: change)
            } else {
                page = try await service.cups(teamID: id)
            }
            try page.validate(for: id)
            guard teamSharing.sharedCups === directory, sharedCupTeams.contains(team),
                  directory.finish(id, ticket: ticket, page: page) else {
                throw SharedCupDirectory.stale
            }
            let existing = Set(sharedMatches.state.matches.filter { $0.teamID == id && !$0.deleted && $0.payload != nil }.map(\.id))
            let requested = page.cups.flatMap(\.gameIDs) + page.addableGameIDs
            if !requested.allSatisfy(existing.contains), !sharedMatches.busy {
                await sharedMatches.synchronize(teamID: id)
            }
        } catch {
            // An obsolete 401 must not sign out a newly re-authorized member.
            let retain = change != nil && (error as? TeamServiceError)?.isRetryable == true
            guard teamSharing.sharedCups === directory, sharedCupTeams.contains(team),
                  directory.finish(id, ticket: ticket, page: retain ? directory.pages[id] : nil, error: error)
            else { throw SharedCupDirectory.stale }
            teamSharing.handleCupAuthenticationFailure(error)
            throw error
        }
    }
}
