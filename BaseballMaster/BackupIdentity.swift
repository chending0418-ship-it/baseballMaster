import Foundation

struct BackupIdentityChoices: Equatable {
    var links: [UUID: UUID] = [:]
    var separate: Set<UUID> = []
}

struct BackupIdentityLink: Codable, Equatable {
    let sourceID: UUID
    let localID: UUID
}

struct BackupIdentityCandidate: Identifiable {
    let id: UUID
    let title: String
    let detail: String
}

struct BackupIdentityIssue: Identifiable {
    let id: UUID
    let teamID: UUID
    let title: String
    let detail: String
    let isTeam: Bool
    let candidates: [BackupIdentityCandidate]
}

/// Name and jersey matches are suggestions only. Persist a mapping with the
/// selected game/record so an abandoned preview never changes future imports.
struct BackupIdentityResolver {
    let resolved: BackupMergeSource
    let approvedIDs: [UUID: UUID]
    private(set) var blockedTeams = Set<UUID>()
    private(set) var confirmedTeams = Set<UUID>()
    private(set) var issues = [BackupIdentityIssue]()

    init(source: BackupMergeSource, local: RosterSnapshot, choices: BackupIdentityChoices) throws {
        let input = source.snapshot
        let incoming = input.teams + input.opponentTeams
        let saved = local.teams + local.opponentTeams
        let sourceIDs = Set(incoming.map(\.id) + incoming.flatMap { $0.players.map(\.id) })
        let localIDs = Set(saved.map(\.id) + saved.flatMap { $0.players.map(\.id) })
        guard sourceIDs.count == incoming.count + incoming.reduce(0, { $0 + $1.players.count }),
              localIDs.count == saved.count + saved.reduce(0, { $0 + $1.players.count }) else {
            throw LocalDataError.invalid("球队与球员编号重叠，无法确认身份。")
        }
        let previous = local.games.flatMap { $0.backupLinks ?? [] } + local.playerGameRecords.flatMap { $0.backupLinks ?? [] }
        let known = Dictionary(grouping: previous, by: \.sourceID).compactMapValues { entries -> UUID? in
            let ids = Set(entries.map(\.localID))
            return ids.count == 1 ? ids.first : nil
        }
        var links = [UUID: UUID]()
        var rosters = [UUID: Team]()
        var used = sourceIDs
        func key(_ s: String) -> String {
            s.trimmingCharacters(in: .whitespacesAndNewlines)
                .folding(options: [.caseInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX"))
        }
        func names(_ player: Player) -> Set<String> {
            Set([player.chineseName, player.englishName].map(key).filter { !$0.isEmpty })
        }
        func teamLabel(_ team: Team) -> String {
            [team.city, "\(team.players.count) 人", String(team.id.uuidString.prefix(8))].filter { !$0.isEmpty }.joined(separator: " · ")
        }
        func decide(_ issue: BackupIdentityIssue) throws -> UUID? {
            let id = issue.id
            if choices.separate.contains(id) { return id }
            guard let target = choices.links[id] else { return nil }
            guard issue.candidates.contains(where: { $0.id == target }), !used.contains(target) else {
                throw LocalDataError.invalid("同一份本机资料只能对应一支球队或一名球员，请重新选择。")
            }
            return target
        }
        let allTeams = saved + incoming + local.archivedTeams + input.archivedTeams
        for team in incoming {
            let own = input.teams.contains { $0.id == team.id }
            let compatible = own ? local.teams : local.opponentTeams
            var target = compatible.first { $0.id == team.id }
            let matches = compatible.filter { key($0.name) == key(team.name) && !sourceIDs.contains($0.id) }
            if target == nil, !localIDs.contains(team.id) {
                if let confirmed = known[team.id], !used.contains(confirmed),
                   let match = compatible.first(where: { $0.id == confirmed }) {
                    target = match
                } else if allTeams.contains(where: { $0.id != team.id && key($0.name) == key(team.name) }) {
                    let issue = BackupIdentityIssue(id: team.id, teamID: team.id, title: team.name,
                        detail: (own ? "本队" : "对手") + " · " + teamLabel(team), isTeam: true,
                        candidates: matches.map { .init(id: $0.id, title: $0.name, detail: teamLabel($0)) })
                    issues.append(issue)
                    if let selected = try decide(issue) {
                        target = compatible.first { $0.id == selected }
                        confirmedTeams.insert(selected)
                    } else { blockedTeams.insert(team.id) }
                }
            }
            guard var roster = target else { rosters[team.id] = team; continue }
            if roster.id != team.id {
                links[team.id] = roster.id
                used.insert(roster.id)
                confirmedTeams.insert(roster.id)
            }
            let originals = roster.players
            for player in team.players where !originals.contains(where: { $0.id == player.id }) {
                let candidates = originals.filter {
                    !sourceIDs.contains($0.id) && (!names(player).isDisjoint(with: names($0)) ||
                        !Set(player.numberTexts).isDisjoint(with: $0.numberTexts))
                }
                var selected = player.id
                if let confirmed = known[player.id], !used.contains(confirmed),
                   originals.contains(where: { $0.id == confirmed }) {
                    selected = confirmed
                } else if !candidates.isEmpty {
                    let issue = BackupIdentityIssue(id: player.id, teamID: team.id, title: player.name,
                        detail: "\(team.name) · \(player.numbersText)", isTeam: false,
                        candidates: candidates.map { .init(id: $0.id, title: $0.name,
                            detail: "\($0.numbersText) · \($0.id.uuidString.prefix(8))") })
                    issues.append(issue)
                    if let choice = try decide(issue) { selected = choice }
                    else { blockedTeams.insert(roster.id) }
                }
                if selected == player.id { roster.players.append(player) }
                else { links[player.id] = selected; used.insert(selected) }
            }
            rosters[team.id] = roster
        }
        let priorGames = Dictionary(uniqueKeysWithValues: local.games.map { ($0.id, $0.backupLinks) })
        let priorRecords = Dictionary(uniqueKeysWithValues: local.playerGameRecords.map { ($0.id, $0.backupLinks) })
        func savedLinks(_ ids: Set<UUID>, _ existing: [BackupIdentityLink]?) -> [BackupIdentityLink]? {
            var result = existing ?? []
            for id in ids.sorted(by: { $0.uuidString < $1.uuidString }) {
                guard let target = links[id], !result.contains(where: { $0.sourceID == id }) else { continue }
                result.append(.init(sourceID: id, localID: target))
            }
            return result.isEmpty ? nil : result
        }
        let games = try input.games.map { game in
            let sides = [game.state.homeTeam, game.state.awayTeam]
            let ids = Set(sides.map(\.id) + sides.flatMap { $0.players.map(\.id) })
            var result = game
            result.backupLinks = nil
            let changes = links.filter { ids.contains($0.key) }
            if !changes.isEmpty {
                guard ids.isDisjoint(with: changes.values) else {
                    throw LocalDataError.invalid("比赛内有重复的球员身份。")
                }
                result = try Self.remap(result, changes)
            }
            result.backupLinks = savedLinks(ids, priorGames[game.id] ?? nil)
            return result
        }
        let records = input.playerGameRecords.map { item in
            var result = PlayerGameRecord(id: item.id, playerID: links[item.playerID] ?? item.playerID,
                seasonID: item.seasonID, date: item.date, opponent: item.opponent, result: item.result, batting: item.batting)
            let team = input.teams.first { $0.players.contains { $0.id == item.playerID } }
            result.backupLinks = savedLinks(Set([item.playerID, team?.id].compactMap { $0 }), priorRecords[item.id] ?? nil)
            return result
        }
        let snapshot = RosterSnapshot(teams: input.teams.map { rosters[$0.id] ?? $0 },
            opponentTeams: input.opponentTeams.map { rosters[$0.id] ?? $0 },
            currentTeamID: input.currentTeamID.map { links[$0] ?? $0 }, seasons: input.seasons,
            playerGameRecords: records, games: games, archivedTeams: input.archivedTeams)
        approvedIDs = links
        resolved = BackupMergeSource(name: source.name, createdAt: source.createdAt, snapshot: snapshot,
            unavailable: source.unavailable, teamCount: source.teamCount, playerCount: source.playerCount,
            seasonCount: source.seasonCount, ongoingCount: source.ongoingCount,
            seasonBook: try source.seasonBook.remapped(links))
    }

    /// UUID keyed dictionaries encode as alternating arrays. Restrict changes
    /// to roster references, including the separately encoded replay checkpoints.
    private static func remap(_ game: StoredGame, _ ids: [UUID: UUID]) throws -> StoredGame {
        let collections: Set<String> = ["batting", "pitching", "fielding", "pitchingOutsBeforeRepair",
            "positions", "homeOrder", "awayOrder", "homeFielders", "awayFielders", "runners", "earnedRuns", "inningsByPitcher"]
        let commands: Set<String> = ["pitcher", "batter", "pinchRunner", "fielder", "position", "placeTB", "doubleSwitch"]
        // Only these values inside the 9.16 projection are roster identities.
        // In particular, an early run's event index is not a player reference.
        let halfReferences: Set<String> = ["missedOuts", "retired", "cleanBases", "excluded"]
        let protected: Set<String> = ["eventIDs", "logIDs", "appliedOperationIDs", "nextAppearanceID", "logEntryID",
            "plateAppearanceID", "currentPlateAppearanceID", "previousSegmentID", "homeInterruptedAppearanceID", "awayInterruptedAppearanceID"]
        func rewrite(_ value: Any, field: String = "", identity: Bool = false) throws -> Any {
            if let object = value as? [String: Any] {
                var result = object
                // A RunnerDecision carries both its Player and a matching
                // Identifiable.id. Keep them aligned without touching play IDs.
                let participant = object["players"] != nil || object["chineseName"] != nil ||
                    (object["player"] != nil && object["origin"] != nil)
                for (key, element) in object {
                    if key == "checkpoint", let encoded = element as? String, let bytes = Data(base64Encoded: encoded) {
                        let state = try JSONSerialization.jsonObject(with: bytes)
                        let data = try JSONSerialization.data(withJSONObject: rewrite(state), options: [.sortedKeys])
                        result[key] = data.base64EncodedString()
                        continue
                    }
                    let reference = (key == "id" && participant) ||
                        (field == "earnedRunHalf" && halfReferences.contains(key)) ||
                        (field == "earlyRuns" && key == "pitcher") ||
                        ((key.hasSuffix("ID") || key.hasSuffix("IDs")) && !protected.contains(key)) ||
                        collections.contains(key) || (commands.contains(field) && key.hasPrefix("_"))
                    result[key] = try rewrite(element, field: key, identity: reference)
                }
                return result
            }
            if let array = value as? [Any] {
                return try array.map { try rewrite($0, field: field, identity: identity) }
            }
            if identity, let string = value as? String, let id = UUID(uuidString: string), let target = ids[id] {
                return target.uuidString
            }
            return value
        }
        let object = try JSONSerialization.jsonObject(with: JSONEncoder().encode(game))
        let bytes = try JSONSerialization.data(withJSONObject: rewrite(object), options: [.sortedKeys])
        return try JSONDecoder().decode(StoredGame.self, from: bytes)
    }
}
