import Foundation
import ScoringKit

// A statistics query never changes the active scoring team or the stored game.
struct SeasonQuery: Codable, Equatable {
    var team: String?
    var cup: String?
    var from: String?
    var to: String?
    var mode: String?
    var selected: [String]?
    var summaryOnly: Bool?
    var detailPlayer: String?

    var year: String? {
        guard let from, let to, from.hasSuffix("-01-01"), to.hasSuffix("-12-31"),
              from.prefix(4) == to.prefix(4) else { return nil }
        return String(from.prefix(4))
    }

    mutating func chooseYear(_ year: String?) {
        choosePeriod(year.map { $0 + "-01-01" }, year.map { $0 + "-12-31" })
    }

    // A statistics selection belongs to a single set of filters. Bulk grouping
    // from All Games has no team and intentionally keeps its cross-date picks.
    mutating func choosePeriod(_ start: String?, _ end: String?) {
        if team != nil && (from != start || to != end) { selected = nil }
        from = start
        to = end
    }

    mutating func chooseMode(_ value: String?) {
        if team != nil && mode != value { selected = nil }
        mode = value
    }

    mutating func chooseCup(_ id: String?) {
        cup = id
        from = nil
        to = nil
        mode = nil
        selected = nil
    }

    mutating func chooseTeam(_ id: String) {
        guard team != id else { return }
        team = id
        selected = nil
    }

    var period: String {
        guard let from, let to else { return "全部时间" }
        if from == to { return from }
        if from.hasSuffix("-01-01"), to.hasSuffix("-12-31"), from.prefix(4) == to.prefix(4) {
            return "\(from.prefix(4)) 年"
        }
        return "\(from) 至 \(to)"
    }
}

struct SeasonClub: Codable, Equatable, Identifiable {
    let id, name: String
}

struct SeasonCup: Codable, Equatable, Identifiable {
    let id: String
    var name: String
    var members: [String]
}

struct SeasonPlayerLink: Codable, Equatable {
    let team, from, to: String
}

struct SeasonPoint: Codable, Equatable {
    var source: String?
    let x, y: Double
    let label: String
}

struct SeasonAppearance: Codable {
    let team, id, name, number: String
    let batting: BattingLine?
    let pitching: PitchingLine?
    let fielding: FieldingLine?
    let points: [SeasonPoint]?
}

struct SeasonGame: Codable {
    let id, source: String
    let revision: Int
    let access: String
    let date, zone: String?
    let actualMs, plannedMs: Int64?
    let mode, status: String
    let observation: Bool
    let away, home: String
    let awayRuns, homeRuns: Int?
    var pending: Int?
    var incomplete: Bool?
    let coverage: [String]?
    let players: [SeasonAppearance]?
}

struct SeasonRequest: Codable {
    var version = 1 { didSet { index = nil } }
    var teams: [SeasonClub] { didSet { index = nil } }
    var cups: [SeasonCup] { didSet { index = nil } }
    var sharedCups: [SeasonCup]? { didSet { index = nil } }
    var games: [SeasonGame] { didSet { index = nil } }
    var teamLinks: [String: String]? { didSet { index = nil } }
    var playerLinks: [SeasonPlayerLink]? { didSet { index = nil } }
    var isolateSourceConflicts: Bool? { didSet { index = nil } }
    var query: SeasonQuery

    // Only changes to the filter are safe to reuse. The projected records and
    // permissions belong to one visible snapshot, never to a global singleton.
    private(set) var index: PreparedSeason?
    enum CodingKeys: String, CodingKey {
        case version, teams, cups, sharedCups, games, teamLinks, playerLinks, isolateSourceConflicts, query
    }

    func prepared() throws -> Self {
        var copy = self
        let json = try JSONEncoder().encode(self)
        copy.index = SeasonEngine().prepare(input: String(decoding: json, as: UTF8.self))
        return copy
    }

    func evaluate(_ selection: SeasonQuery? = nil) throws -> SeasonResult {
        if let index {
            let json = try JSONEncoder().encode(selection ?? query)
            return try SeasonResult.decode(index.evaluate(query: String(decoding: json, as: UTF8.self)))
        }
        var request = self
        if let selection { request.query = selection }
        return try SeasonResult.evaluate(JSONEncoder().encode(request))
    }
}

struct SeasonMatch: Decodable, Equatable, Identifiable {
    let id, source, away, home, status, mode: String
    let observation: Bool
    let date: String?
    let awayRuns, homeRuns: Int?

    var score: String {
        guard status == "final", let awayRuns, let homeRuns else {
            return ["scheduled": "未开赛", "inProgress": "进行中", "practice": "练习"][status] ?? "待核对"
        }
        return "\(awayRuns) : \(homeRuns)"
    }
}

// KMP supplies the totals, ratios and per-game lines. Absence and zero are distinct.
struct SeasonFigures: Decodable, Equatable {
    let id, name, number, source: String?
    let games: Int?
    let ids: [String]?
    let batting, pitching, fielding: [String: Int]
    let coverage: [String: Int]?
    let average, onBasePercentage, slugging, ops, innings, fieldingPercentage: String?
    let points: [SeasonPoint]?
    let lines: [SeasonFigures]?

    func values(_ category: String) -> [String: Int] {
        switch category {
        case "pitching": return pitching
        case "fielding": return fielding
        default: return batting
        }
    }

    func value(_ category: String, _ key: String) -> String {
        switch key {
        case "average": return average ?? "—"
        case "onBasePercentage": return onBasePercentage ?? "—"
        case "slugging": return slugging ?? "—"
        case "ops": return ops ?? "—"
        case "innings": return innings ?? "—"
        case "fieldingPercentage": return fieldingPercentage ?? "—"
        default: return values(category)[key].map(String.init) ?? "—"
        }
    }
}

struct SeasonResult: Decodable, Equatable {
    struct Exclusion: Decodable, Equatable { let source, reason: String }
    let teams: [SeasonClub]
    let cups: [SeasonCup]
    let matches: [SeasonMatch]
    let selectedIds, ids: [String]
    let excluded: [Exclusion]
    var exclusionSummary: String {
        let reasons = Dictionary(grouping: excluded, by: \.reason)
        return [("scheduled", "未开赛"), ("inProgress", "进行中"), ("missingScore", "缺少比分"), ("practice", "练习")]
            .compactMap { key, title in reasons[key].map { "\($0.count) 场\(title)" } }
            .joined(separator: "，")
    }
    let conflictingSources: Int?
    let wins, losses, ties, runs, allowed, pending, incomplete: Int
    let totals: SeasonFigures
    let players: [SeasonFigures]

    private struct Response: Decodable {
        let ok: Bool
        let result: SeasonResult?
        let error: String?
    }
    struct Invalid: Error { let reason: String }

    static func evaluate(_ data: Data) throws -> Self {
        try decode(SeasonEngine().evaluate(input: String(decoding: data, as: UTF8.self)))
    }

    static func decode(_ response: String) throws -> Self {
        let decoded = try JSONDecoder().decode(Response.self, from: Data(response.utf8))
        guard decoded.ok, let result = decoded.result else {
            throw Invalid(reason: decoded.error ?? "INVALID_RESPONSE")
        }
        return result
    }

    func name(_ id: String?) -> String {
        teams.first { $0.id == id }?.name ?? "未选择球队"
    }

    func cup(_ id: String?) -> String? {
        cups.first { $0.id == id }?.name
    }

    var counted: [SeasonMatch] {
        let sources = Set(ids)
        return matches.filter { sources.contains($0.source) }
    }

    var record: String {
        "\(wins) 胜 \(losses) 负" + (ties > 0 ? " \(ties) 平" : "")
    }

    func title(_ query: SeasonQuery) -> String {
        var parts = [name(query.team)]
        if let cup = cup(query.cup) { parts.append(cup) }
        if query.from != nil || query.cup == nil { parts.append(query.period) }
        if let mode = query.mode { parts.append(mode == "baseball" ? "普通比赛" : GameMode(rawValue: mode)?.title ?? mode) }
        if query.selected != nil { parts.append("自选") }
        parts.append("\(ids.count) 场")
        return parts.joined(separator: " · ")
    }
}

// The file stores private grouping preferences. It never contains a readable copy of a game or roster.
struct SeasonBook: Codable, Equatable {
    var cups = [SeasonCup]()
    var teamLinks = [String: String]()
    var playerLinks = [SeasonPlayerLink]()

    enum Problem: Error { case invalidName, invalidSelection, confirmTransfer, stale }

    func conflicts(_ cup: SeasonCup) -> [SeasonCup] {
        let selected = Set(cup.members)
        return cups.compactMap { other in
            guard other.id != cup.id else { return nil }
            var changed = other
            changed.members = other.members.filter(selected.contains)
            return changed.members.isEmpty ? nil : changed
        }
    }

    mutating func save(_ cup: SeasonCup, visible: Set<String>, transfer: Bool) throws {
        var edited = cup
        edited.name = edited.name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !edited.name.isEmpty else { throw Problem.invalidName }
        let old = cups.first { $0.id == cup.id }
        // Editing a visible subset must not silently unlink temporarily inaccessible games.
        let hidden = Set(old?.members ?? []).subtracting(visible)
        guard Set(cup.members).subtracting(visible).isSubset(of: hidden) else { throw Problem.invalidSelection }
        edited.members = Set(cup.members).union(hidden).sorted()
        let moved = Set(edited.members)
        guard transfer || conflicts(edited).isEmpty else { throw Problem.confirmTransfer }
        for index in cups.indices where cups[index].id != edited.id {
            cups[index].members.removeAll(where: moved.contains)
        }
        if let index = cups.firstIndex(where: { $0.id == edited.id }) { cups[index] = edited }
        else { cups.append(edited) }
    }

    func persist(to url: URL) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(self).write(to: url, options: [.atomic, .completeFileProtectionUnlessOpen])
    }

    // Both entry points write on the main actor. No window can interleave an
    // edit between checking the original book and replacing it on disk.
    @MainActor
    func persist(to url: URL, replacing expected: Self, snapshot: SeasonSnapshot, in store: GameStore) throws {
        guard SeasonSnapshot(store) == snapshot, try Self.load(from: url) == expected else {
            throw Problem.stale
        }
        try persist(to: url)
    }

    static func load(from url: URL) throws -> Self {
        guard FileManager.default.fileExists(atPath: url.path) else { return Self() }
        return try JSONDecoder().decode(Self.self, from: Data(contentsOf: url))
    }
}
