import Foundation

// Same payload key in .bmbackup and .bmandroid. Keep it inside the existing checksum.
// IDs in game files have platform-specific casing, whereas the statistics engine uses
// lower case UUIDs. Non-UUID cup keys (including legacy ones) are opaque.
struct SeasonTransfer: Codable {
    let version: Int
    let cups: [SeasonCup]
    let teamLinks: [String: String]
    let playerLinks: [SeasonPlayerLink]

    init(_ book: SeasonBook) {
        version = 1
        cups = book.cups
        teamLinks = book.teamLinks
        playerLinks = book.playerLinks
    }

    private struct RawKey: CodingKey {
        let stringValue: String
        var intValue: Int? { nil }
        init?(intValue: Int) { return nil }
        init(stringValue: String) { self.stringValue = stringValue }
    }

    // Only the relation subdocument is closed. Legacy snapshots may contain
    // unrelated fields and keep their existing compatibility policy.
    private static func checkKeys(_ decoder: Decoder, _ keys: Set<String>) throws {
        let found = try decoder.container(keyedBy: RawKey.self).allKeys
        guard Set(found.map(\.stringValue)) == keys else {
            throw LocalDataError.invalid("备份中的赛会或身份字段不完整或不受支持。")
        }
    }

    init(from decoder: Decoder) throws {
        try Self.checkKeys(decoder, ["version", "cups", "teamLinks", "playerLinks"])
        let data = try decoder.container(keyedBy: CodingKeys.self)
        version = try data.decode(Int.self, forKey: .version)
        teamLinks = try data.decode([String: String].self, forKey: .teamLinks)
        var groups = try data.nestedUnkeyedContainer(forKey: .cups)
        var edges = try data.nestedUnkeyedContainer(forKey: .playerLinks)
        guard version == 1, (groups.count ?? 0) <= 10_000, (edges.count ?? 0) <= 100_000 else {
            throw LocalDataError.invalid("赛会版本不受支持或条目过多。")
        }
        var decoded = [SeasonCup]()
        while !groups.isAtEnd {
            let row = try groups.superDecoder()
            try Self.checkKeys(row, ["id", "name", "members"])
            decoded.append(try SeasonCup(from: row))
        }
        cups = decoded
        var players = [SeasonPlayerLink]()
        while !edges.isAtEnd {
            let row = try edges.superDecoder()
            try Self.checkKeys(row, ["team", "from", "to"])
            players.append(try SeasonPlayerLink(from: row))
        }
        playerLinks = players
        guard !cups.isEmpty || !teamLinks.isEmpty || !playerLinks.isEmpty else {
            throw LocalDataError.invalid("备份中的赛会与身份关联为空。")
        }
    }

    func validated(exportingLocal: Bool = false) throws -> SeasonBook {
        let invalid = LocalDataError.invalid("赛会或身份关联无效，请核对备份版本和来源。")
        guard version == 1, cups.count <= 10_000, teamLinks.count <= 10_000,
              playerLinks.count <= 100_000 else { throw invalid }
        func valid(_ value: String) -> Bool {
            !value.isEmpty && value.utf16.count <= 128 &&
            value.trimmingCharacters(in: .whitespacesAndNewlines) == value &&
            !value.unicodeScalars.contains { $0.properties.generalCategory == .control }
        }
        func identifier(_ value: String) throws -> String {
            guard valid(value), !value.lowercased().hasPrefix("shared:") else { throw invalid }
            return value.seasonBackupKey
        }
        var result = SeasonBook()
        var ids = Set<String>(), members = Set<String>()
        for cup in cups {
            let id = try identifier(cup.id)
            guard ids.insert(id).inserted, valid(cup.name) else { throw invalid }
            let sources = try cup.members.map(identifier)
            guard sources.allSatisfy({ members.insert($0).inserted }), members.count <= 10_000 else { throw invalid }
            result.cups.append(SeasonCup(id: id, name: cup.name, members: sources))
        }
        for (source, target) in teamLinks {
            let from = try identifier(source), to = try identifier(target)
            guard result.teamLinks.updateValue(to, forKey: from) == nil else { throw invalid }
        }
        // The original Apple editor can form A → B → C after a second
        // confirmation. Match the statistics engine's final owner when writing
        // the one-hop wire format. Incoming packets must already be one-hop.
        func destinations(_ links: [String: String]) throws -> [String: String] {
            if links.values.allSatisfy({ links[$0] == nil }) { return links }
            guard exportingLocal else { throw invalid }
            var final = [String: String]()
            for start in links.keys where final[start] == nil {
                var path = Set<String>()
                var cursor = start
                while let next = links[cursor], final[cursor] == nil {
                    guard path.insert(cursor).inserted else { throw invalid }
                    cursor = next
                }
                let target = final[cursor] ?? cursor
                for id in path { final[id] = target }
            }
            return final
        }
        result.teamLinks = try destinations(result.teamLinks)
        var paths = [String: [String: String]]()
        for link in playerLinks {
            let team = try identifier(link.team), from = try identifier(link.from), to = try identifier(link.to)
            let owner = result.teamLinks[team] ?? team
            guard paths[owner, default: [:]].updateValue(to, forKey: from) == nil else { throw invalid }
            result.playerLinks.append(SeasonPlayerLink(team: owner, from: from, to: to))
        }
        let final = try paths.mapValues(destinations)
        if exportingLocal {
            result.playerLinks = result.playerLinks.map { link in
                SeasonPlayerLink(team: link.team, from: link.from, to: final[link.team]?[link.from] ?? link.to)
            }
        }
        return result
    }
}

private extension String {
    var seasonBackupKey: String { UUID(uuidString: self)?.uuidString.lowercased() ?? self }
}

extension SeasonBook {
    var hasEntries: Bool { !cups.isEmpty || !teamLinks.isEmpty || !playerLinks.isEmpty }

    // Reuse explicit roster mappings made by BackupIdentityResolver. Cup and
    // game keys are in a different namespace and must never be rewritten.
    func remapped(_ ids: [UUID: UUID]) throws -> Self {
        guard !ids.isEmpty, hasEntries else { return self }
        func mapped(_ id: String) -> String {
            UUID(uuidString: id).flatMap { ids[$0] }?.uuidString.lowercased() ?? id
        }
        var moved = SeasonBook(cups: cups)
        for (source, target) in teamLinks {
            let from = mapped(source), to = mapped(target)
            if from != to {
                guard moved.teamLinks.updateValue(to, forKey: from) == nil else { throw Problem.invalidSelection }
            }
        }
        for edge in playerLinks where mapped(edge.from) != mapped(edge.to) {
            moved.playerLinks.append(SeasonPlayerLink(team: mapped(edge.team), from: mapped(edge.from), to: mapped(edge.to)))
        }
        return try SeasonTransfer(moved).validated()
    }

    // A shared document, detached history or a missing game cannot grant access
    // on the receiver. Retain only identities actually owned by the saved rosters.
    func portable(in snapshot: RosterSnapshot) throws -> Self {
        guard hasEntries else { return self }
        let normalized = try SeasonTransfer(self).validated(exportingLocal: true)
        let games = snapshot.games.filter { $0.portableForStatistics }
        let saved = Set(games.map { $0.id.uuidString.lowercased() })
        var kept = SeasonBook()
        for cup in normalized.cups {
            let members = cup.members.filter(saved.contains)
            if !members.isEmpty || cup.members.isEmpty {
                kept.cups.append(SeasonCup(id: cup.id, name: cup.name, members: members))
            }
        }
        guard !normalized.playerLinks.isEmpty || !normalized.teamLinks.isEmpty else { return kept }
        let clubs = snapshot.teams + snapshot.opponentTeams + snapshot.archivedTeams
        let inventory = SeasonIdentities(teams: clubs, games: games, checkAppearances: true)
        kept.teamLinks = normalized.teamLinks.filter { inventory.knowsTeam($0.key) && inventory.knowsTeam($0.value) }
        kept.playerLinks = normalized.playerLinks.filter { inventory.owns($0, in: kept) }
        guard inventory.accepts(kept) else { throw Problem.invalidSelection }
        return kept
    }
}

extension StoredGame {
    var portableForStatistics: Bool {
        sharedTeamID == nil && sharedGameID == nil && sharedPlayerLinks == nil && historySourceID == nil &&
        minimumWriterFormat == nil && publicationState == nil && pendingPublicationRevisions == nil &&
        postgameUploadTeamID == nil && schedulePublication == nil && scheduleReceivedEpoch == nil && lastScheduleProposal == nil
    }
}

private struct SeasonIdentities {
    private var teams = Set<String>()
    private var owners = [String: Set<String>]()
    private var appearances: [SeasonGame] = []

    init(teams: [Team] = [], games: [StoredGame], checkAppearances: Bool) {
        for team in teams + games.flatMap({ [$0.state.homeTeam, $0.state.awayTeam] }) {
            let id = team.id.uuidString.lowercased()
            self.teams.insert(id)
            for player in team.players { owners[player.id.uuidString.lowercased(), default: []].insert(id) }
        }
        if checkAppearances { appearances = games.map { $0.seasonGame(nil) } }
    }
    func knowsTeam(_ id: String) -> Bool { teams.contains(id) }
    func owns(_ link: SeasonPlayerLink, in book: SeasonBook) -> Bool {
        func member(_ id: String) -> Bool {
            guard let clubs = owners[id], !clubs.isEmpty else { return false }
            return clubs.allSatisfy { (book.teamLinks[$0] ?? $0) == link.team }
        }
        return knowsTeam(link.team) && member(link.from) && member(link.to)
    }
    func accepts(_ book: SeasonBook) -> Bool {
        func team(_ id: String) -> String { book.teamLinks[id] ?? id }
        var edges = [String: [String: String]]()
        for link in book.playerLinks {
            guard edges[team(link.team), default: [:]].updateValue(link.to, forKey: link.from) == nil else { return false }
        }
        for game in appearances {
            guard team(game.home) != team(game.away) else { return false }
            var players = [String: Set<String>]()
            for row in game.players ?? [] {
                let owner = team(row.team)
                let id = edges[owner]?[row.id] ?? row.id
                guard players[owner, default: []].insert(id).inserted else { return false }
            }
        }
        return true
    }
}

struct SeasonMergePlan: Equatable {
    let before: SeasonBook
    var after: SeasonBook
    var addedGames = 0
    var addedLinks = 0
    var conflicts = 0
    var changed: Bool { before != after }
    var summary: String {
        var parts = [String]()
        if addedGames > 0 { parts.append("赛会归组 \(addedGames) 场") }
        if addedLinks > 0 { parts.append("身份关联 \(addedLinks) 条") }
        if conflicts > 0 { parts.append("\(conflicts) 处归属或身份冲突保留本机") }
        return parts.isEmpty ? "" : " " + parts.joined(separator: "，") + "。"
    }
}

// Calculated from the current selection, repeated at confirmation. An unchecked
// or blocked row may not introduce a club, player or membership on its own.
extension BackupMergePreview {
    func seasonPlan(for selected: Set<UUID>) -> SeasonMergePlan {
        var plan = SeasonMergePlan(before: localBook, after: localBook)
        let source = identity.resolved
        let incoming = source.seasonBook
        guard incoming.hasEntries else { return plan }
        let available = selected.union(relationDuplicates).subtracting(relationExcluded)
        let games = source.snapshot.games.filter { available.contains($0.id) }
        let allowed = Set(games.map { $0.id.uuidString.lowercased() })
        var occupied = Set(localBook.cups.flatMap(\.members))
        for cup in incoming.cups {
            let chosen = cup.members.filter(allowed.contains)
            guard !chosen.isEmpty else { continue }
            let index = plan.after.cups.firstIndex { $0.id.seasonBackupKey == cup.id }
            if (index == nil && plan.after.cups.contains(where: { $0.name == cup.name })) ||
                index.map({ plan.after.cups[$0].name != cup.name }) == true {
                plan.conflicts += 1
                continue
            }
            let prior = Set(index.map { plan.after.cups[$0].members } ?? [])
            let added = chosen.filter { !prior.contains($0) && !occupied.contains($0) }
            plan.conflicts += chosen.count - added.count - chosen.filter(prior.contains).count
            guard !added.isEmpty else { continue }
            occupied.formUnion(added)
            if let index { plan.after.cups[index].members += added }
            else { plan.after.cups.append(SeasonCup(id: cup.id, name: cup.name, members: added)) }
            plan.addedGames += added.count
        }
        guard !incoming.teamLinks.isEmpty || !incoming.playerLinks.isEmpty else { return plan }
        let eligible = SeasonIdentities(teams: matchingRosters, games: games, checkAppearances: false)
        let originalTeams = plan.after.teamLinks
        let originalPeople = plan.after.playerLinks
        for (from, to) in incoming.teamLinks.sorted(by: { $0.key < $1.key }) {
            guard eligible.knowsTeam(from), eligible.knowsTeam(to), plan.after.teamLinks[from] != to else { continue }
            guard plan.after.teamLinks[from] == nil, plan.after.teamLinks[to] == nil,
                  !plan.after.teamLinks.values.contains(from),
                  !originalPeople.contains(where: { $0.team == from }) else { plan.conflicts += 1; continue }
            plan.after.teamLinks[from] = to
        }
        var players = Dictionary(grouping: originalPeople, by: \.team)
        for link in incoming.playerLinks {
            let existing = players[link.team] ?? []
            if existing.contains(link) { continue }
            guard eligible.owns(link, in: plan.after), plan.after.teamLinks[link.team] == nil,
                  !existing.contains(where: { $0.from == link.from || $0.from == link.to || $0.to == link.from }) else {
                if eligible.knowsTeam(link.team) { plan.conflicts += 1 }
                continue
            }
            plan.after.playerLinks.append(link)
            players[link.team, default: []].append(link)
        }
        plan.addedLinks = plan.after.teamLinks.count - originalTeams.count + plan.after.playerLinks.count - originalPeople.count
        guard plan.addedLinks > 0 else { return plan }
        let scope = SeasonIdentities(games: original.games.filter { !available.contains($0.id) } + games, checkAppearances: true)
        if !scope.accepts(plan.after) {
            plan.conflicts += plan.addedLinks
            plan.addedLinks = 0
            plan.after.teamLinks = originalTeams
            plan.after.playerLinks = originalPeople
        }
        return plan
    }
}
