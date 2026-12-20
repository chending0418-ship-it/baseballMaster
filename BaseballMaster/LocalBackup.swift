import Foundation
import CryptoKit

enum LocalDataError: LocalizedError {
    case invalid(String)
    var errorDescription: String? {
        switch self { case .invalid(let reason): return reason }
    }
}

struct LocalBackup: Codable {
    let format: String
    let version: Int
    let createdAt: Date
    let payload: Data
    let checksum: String

    private struct Payload: Codable {
        let snapshot: RosterSnapshot
        let book: SeasonBook
        enum CodingKeys: String, CodingKey { case seasonBook }

        init(snapshot: RosterSnapshot, book: SeasonBook) {
            self.snapshot = snapshot
            self.book = book
        }

        func encode(to encoder: Encoder) throws {
            try snapshot.encode(to: encoder)
            if book.hasEntries {
                var container = encoder.container(keyedBy: CodingKeys.self)
                try container.encode(SeasonTransfer(book), forKey: .seasonBook)
            }
        }

        init(from decoder: Decoder) throws {
            snapshot = try RosterSnapshot(from: decoder)
            let container = try decoder.container(keyedBy: CodingKeys.self)
            book = container.contains(.seasonBook)
                ? try container.decode(SeasonTransfer.self, forKey: .seasonBook).validated() : SeasonBook()
        }
    }

    init(snapshot: RosterSnapshot, date: Date = Date(), seasonBook: SeasonBook = SeasonBook()) throws {
        try Self.validate(snapshot)
        format = "BaseballMaster Backup"
        version = 7
        createdAt = date
        payload = try JSONEncoder().encode(Payload(snapshot: snapshot, book: seasonBook.portable(in: snapshot)))
        checksum = Self.digest(payload)
    }

    func snapshot() throws -> RosterSnapshot { try contents().snapshot }

    func seasonBook() throws -> SeasonBook { try contents().book }

    func contents() throws -> (snapshot: RosterSnapshot, book: SeasonBook) {
        guard format == "BaseballMaster Backup", (1...7).contains(version) else {
            throw LocalDataError.invalid("备份格式或版本不受支持，请使用兼容的 App 版本。")
        }
        guard checksum == Self.digest(payload) else {
            throw LocalDataError.invalid("备份校验失败，文件可能已损坏。原有数据未修改。")
        }
        let decoded = try JSONDecoder().decode(Payload.self, from: payload)
        try Self.validate(decoded.snapshot)
        if decoded.book.hasEntries {
            guard version == 7, try decoded.book.portable(in: decoded.snapshot) == decoded.book else {
                throw LocalDataError.invalid("备份内的赛会或球员关联没有对应的本地资料。")
            }
        }
        return (decoded.snapshot, decoded.book)
    }

    @MainActor
    func playableSnapshot(forMergePreview: Bool = false) throws -> RosterSnapshot {
        try playableContents(forMergePreview: forMergePreview).snapshot
    }

    @MainActor
    func playableContents(forMergePreview: Bool = false) throws -> (snapshot: RosterSnapshot, book: SeasonBook) {
        let (s, book) = try contents()
        let playable = RosterSnapshot(teams: s.teams, opponentTeams: s.opponentTeams, currentTeamID: s.currentTeamID,
                              seasons: s.seasons, playerGameRecords: s.playerGameRecords,
                              games: try s.games.map { game in
                                  // Merge previews classify unsupported games independently. An
                                  // invalid replay must not hide the other games in the file.
                                  // Every selected game is checked again before any write.
                                  if forMergePreview {
                                      guard game.state.earnedRunHalf == nil else { return game }
                                      return (try? BackupGameVersion.restoringHalf(game)) ?? game
                                  }
                                  // Pre-2.3 restores must reach the existing outs repair before
                                  // comparing the recorded pitching line with a modern replay.
                                  if game.state.pitchingOutsAccountingVersion == nil && game.state.rulesSnapshot == nil {
                                      var legacy = game
                                      legacy.state.earnedRunHalf = nil
                                      return legacy
                                  }
                                  return try BackupGameVersion.restoringHalf(game)
                              }, archivedTeams: s.archivedTeams)
        return (playable, book)
    }

    static func readContents(_ url: URL) throws -> Data {
        let granted = url.startAccessingSecurityScopedResource()
        defer { if granted { url.stopAccessingSecurityScopedResource() } }
        let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
        guard size <= 100_000_000 else { throw LocalDataError.invalid("备份超过 100 MB，请使用较小的备份文件。") }
        let data = try Data(contentsOf: url, options: .mappedIfSafe)
        guard data.count <= 100_000_000 else { throw LocalDataError.invalid("备份超过 100 MB，请使用较小的备份文件。") }
        return data
    }

    static func read(_ url: URL) throws -> LocalBackup {
        let backup = try JSONDecoder().decode(Self.self, from: readContents(url))
        _ = try backup.snapshot()
        return backup
    }

    func write(to url: URL) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(self).write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    static func digest(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    static func validate(_ snapshot: RosterSnapshot) throws {
        func require(_ condition: Bool, _ reason: String) throws {
            if !condition { throw LocalDataError.invalid("本地数据不完整：" + reason) }
        }
        func unique<T: Hashable>(_ values: [T]) -> Bool { Set(values).count == values.count }
        try require(snapshot.teams.isEmpty ? snapshot.currentTeamID == nil : snapshot.teams.contains { $0.id == snapshot.currentTeamID }, "当前球队无效")
        let teams = snapshot.teams + snapshot.opponentTeams
        try require(unique(teams.map(\.id)), "球队编号重复")
        try require(unique(teams.flatMap(\.players).map(\.id)), "球员编号重复")
        try require(unique(snapshot.seasons.map(\.id)), "赛季编号重复")
        try require(snapshot.seasons.allSatisfy { !$0.id.isEmpty && !$0.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }, "赛季资料缺失")
        try require(unique(snapshot.games.map(\.id)), "比赛编号重复")
        try require(unique(snapshot.playerGameRecords.map(\.id)), "个人记录编号重复")
        for team in teams {
            try require(!team.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, "球队名称为空")
            for player in team.players {
                try require(player.numbers.allSatisfy { (0...99).contains($0) }, "球员背号无效")
                if let labels = player.jerseyNumbers {
                    try require(Player.validNumberTexts(labels) && labels.compactMap(Int.init) == player.numbers, "球员背号原文无效")
                }
            }
        }
        for record in snapshot.playerGameRecords {
            try validateCounts(record.batting)
        }
        for stored in snapshot.games {
            if let date = stored.playedAt { try require(date.timeIntervalSince1970.isFinite, "比赛时间无效") }
            if let zone = stored.playedTimeZoneID { try require(TimeZone(identifier: zone) != nil, "比赛时区无效") }
            for revision in stored.dateRevisions ?? [] {
                try require(revision.changedAt.timeIntervalSince1970.isFinite && revision.previousDate.timeIntervalSince1970.isFinite
                    && revision.playedAt.timeIntervalSince1970.isFinite && TimeZone(identifier: revision.timeZoneID) != nil, "比赛时间更正记录无效")
            }
            let game = stored.state
            for journal in (game.correctionRevisions ?? []).map(\.previousJournal) + [game.historyJournal].compactMap({ $0 }) {
                for op in journal.operations {
                    try require(op.earnedRunVersion == nil || op.earnedRunVersion == 1, "自责分规则版本无法识别")
                    try require(op.playRuling?.supports(op.command) != false, "补充判定与操作不符")
                }
            }
            for event in game.scoringEvents ?? [] {
                if let observation = event.battedBall {
                    try require(event.category == .battedBall && observation.isValid && !(stored.rules.isSlowPitch && observation.type == .bunt), "击球观察无效")
                    if let fielding = observation.fielding {
                        try require(observation.hasLocation && fielding.status != nil && (fielding.status != .noFielding || event.resolvedOutcome == .homeRun), "击球守备观察无效")
                        try require(event.resolvedOutcome != .error || fielding.status == .pending || fielding.errorPosition != nil, "失误责任缺失")
                    }
                }
            }
            try require((0...3).contains(stored.rules.startingBalls) && (0...2).contains(stored.rules.startingStrikes), "初始球数无效")
            if stored.rules.isSlowPitch {
                try require(stored.rules.fieldersCount == 10, "慢垒守备人数无效")
                if stored.status != .scheduled { try require(stored.rules.startingValidationMessage == nil, "慢垒规则尚未补齐") }
            }
            if let cap = stored.rules.halfInningRunLimit { try require((1...99).contains(cap), "半局得分上限无效") }
            if let limit = stored.rules.coachPitchLimit { try require((1...20).contains(limit), "教练投手球数上限无效") }
            for journal in ([game.historyJournal].compactMap { $0 } + (game.correctionRevisions ?? []).map(\.previousJournal)) {
                try require(journal.version == 1, "纠错记录版本不受支持")
                try require(unique(journal.operations.map(\.id)), "纠错操作编号重复")
                for operation in journal.operations {
                    if let observation = operation.battedBall { try require(observation.isValid && !(stored.rules.isSlowPitch && observation.type == .bunt), "历史击球观察无效") }
                }
                let checkpoint = try JSONDecoder().decode(GameState.self, from: journal.checkpoint)
                try require(checkpoint.historyJournal == nil && checkpoint.correctionRevisions == nil, "检查点包含递归历史")
                let sameRoles = checkpoint.homeTeam.id == game.homeTeam.id && checkpoint.awayTeam.id == game.awayTeam.id
                let swappedRoles = checkpoint.homeTeam.id == game.awayTeam.id && checkpoint.awayTeam.id == game.homeTeam.id
                let hasOpeningSwap = ([game.historyJournal].compactMap { $0 } + (game.correctionRevisions ?? []).map(\.previousJournal))
                    .contains { $0.operations.contains { if case .swapOpeningSides = $0.command { return true }; return false } }
                try require(sameRoles || (swappedRoles && hasOpeningSwap), "检查点比赛双方不符")
                try require((1...10_000).contains(checkpoint.inning) && (0...4).contains(checkpoint.balls) && (0...3).contains(checkpoint.strikes) && (0...3).contains(checkpoint.outs), "检查点局面无效")
                for (team, order) in [(checkpoint.homeTeam, checkpoint.homeBattingOrderIDs), (checkpoint.awayTeam, checkpoint.awayBattingOrderIDs)] {
                    try require(!order.isEmpty && unique(order) && Set(order).isSubset(of: Set(team.players.map(\.id))), "检查点阵容无效")
                }
                try require(checkpoint.homeRunsByInning.count >= checkpoint.inning && checkpoint.awayRunsByInning.count >= checkpoint.inning, "检查点逐局比分缺失")
            }
            if let appearances = game.plateAppearances {
                try require(unique(appearances.map(\.id)), "打席标识重复")
                let ids = Set(appearances.map(\.id))
                if let current = game.currentPlateAppearanceID { try require(ids.contains(current), "当前打席标识不存在") }
                try require((game.scoringEvents ?? []).allSatisfy { $0.plateAppearanceID == nil || ids.contains($0.plateAppearanceID!) }, "事件关联打席不存在")
            }

            try require(game.homeTeam.id != game.awayTeam.id, "比赛双方相同")
            try require((1...10_000).contains(game.inning) && (1...10_000).contains(game.scheduledInnings), "局数无效")
            try require((0...4).contains(game.balls) && (0...3).contains(game.strikes) && (0...3).contains(game.outs), "球数或出局数无效")
            try require((0...1_000_000).contains(game.homeBatterIndex) && (0...1_000_000).contains(game.awayBatterIndex), "打序无效")
            try require((1...10_000).contains(stored.rules.scheduledInnings) && (1...99).contains(stored.rules.fieldersCount), "比赛规则无效")
            for limit in [stored.rules.timeLimitMinutes, stored.rules.timeWarningMinutes, stored.rules.pitchLimit, stored.rules.pitchWarningRemaining, stored.rules.pitcherInningsLimit].compactMap({ $0 }) {
                try require((0...1_000_000).contains(limit), "比赛限制无效")
            }
            if let elapsed = game.clockElapsedSeconds {
                try require(elapsed.isFinite && (0...315_360_000).contains(elapsed), "计时无效")
            }
            try require(game.homeRunsByInning.count >= game.inning && game.awayRunsByInning.count >= game.inning, "逐局比分缺失")
            try require((game.homeRunsByInning + game.awayRunsByInning).allSatisfy { (0...1_000_000).contains($0) }, "比分无效")
            try require(unique(game.homeTeam.players.map(\.id) + game.awayTeam.players.map(\.id)), "比赛球员编号重复")
            for (team, order) in [(game.homeTeam, game.homeBattingOrderIDs), (game.awayTeam, game.awayBattingOrderIDs)] {
                try require(unique(order) && Set(order).isSubset(of: Set(team.players.map(\.id))), "打序球员无效")
                if stored.status != .scheduled { try require(!team.players.isEmpty && !order.isEmpty, "已开始比赛缺少名单") }
                if stored.rules.isSlowPitch && stored.status != .scheduled {
                    let defense = team.id == game.homeTeam.id ? game.homeFieldingPlayerIDs : game.awayFieldingPlayerIDs
                    try require(defense?.count == 10 && unique(defense ?? []) && Set(defense ?? []).isSubset(of: Set(team.players.map(\.id))), "慢垒 10 人守备不完整")
                    let positions = (defense ?? []).compactMap { id in team.players.first { $0.id == id }?.primaryPosition }
                    try require(Set(positions) == Set(FieldPosition.allCases), "慢垒守位不完整或重复")
                }
            }
            try require(Set(game.baseRunners.values.map(\.id)).count == game.baseRunners.count, "跑者重复")
            try require(game.baseRunners.values.allSatisfy { runner in game.battingTeam.players.contains { $0.id == runner.id } }, "垒上球员不存在")
            for value in game.batting.values { try validateCounts(value) }
            for value in game.pitching.values { try validateCounts(value) }
            for value in game.fielding.values { try validateCounts(value) }
            try require(unique((game.scoringEvents ?? []).map(\.id)), "事件编号重复")
        }
    }

    private static func validateCounts<T>(_ line: T) throws {
        for child in Mirror(reflecting: line).children {
            if let value = child.value as? Int, !(0...1_000_000).contains(value) {
                throw LocalDataError.invalid("统计值超出支持范围，原有数据未修改。")
            }
        }
    }
}

/// A portable, independently verifiable archive. Restoring it never installs device or sharing authority.
struct TeamArchiveManifest: Codable {
    struct Entry: Codable { let id: UUID; let serverRevision: Int; let deleted: Bool; let purged: Bool }
    let format: String; let version: Int; let profile: SharedTeamProfile
    let games: [Entry]; let recoveryEpoch: UUID; let snapshot: String
}
struct TeamArchiveRecord: Codable, Identifiable {
    let id: UUID; let serverRevision: Int; let deleted: Bool; let purged: Bool
    let payload: StoredGame?; let projection: MatchJSON?; let playerLinks: [MatchPlayerLink]; let historySourceID: UUID?
}
struct VerifiedTeamArchive {
    let manifest: TeamArchiveManifest; let records: [TeamArchiveRecord]
}
enum PortableTeamArchive {
    private struct Line: Codable { let kind: String; let payload: Data; let checksum: String }
    private static func digest(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }
    static func line<T: Encodable>(_ kind: String, _ value: T) throws -> Data {
        let payload = try JSONEncoder().encode(value)
        var data = try JSONEncoder().encode(Line(kind: kind, payload: payload, checksum: digest(payload)))
        data.append(10); return data
    }
    static func validate(_ url: URL) throws -> VerifiedTeamArchive {
        let granted = url.startAccessingSecurityScopedResource(); defer { if granted { url.stopAccessingSecurityScopedResource() } }
        let file = try FileHandle(forReadingFrom: url); defer { try? file.close() }
        var buffer = Data(), hash = SHA256(), manifest: TeamArchiveManifest?, records: [TeamArchiveRecord] = [], ended = false
        func invalid() -> LocalDataError { .invalid("球队档案校验失败或版本不兼容，原有资料未修改。") }
        while let chunk = try file.read(upToCount: 65536), !chunk.isEmpty {
            buffer.append(chunk)
            while let end = buffer.firstIndex(of: 10) {
                let bytes = Data(buffer.prefix(through: end)); buffer.removeSubrange(...end)
                guard !ended, bytes.count <= 32 * 1024 * 1024 else { throw invalid() }
                let row = try JSONDecoder().decode(Line.self, from: bytes)
                guard row.checksum == digest(row.payload) else { throw invalid() }
                if row.kind == "manifest" {
                    guard manifest == nil, records.isEmpty else { throw invalid() }
                    let value = try JSONDecoder().decode(TeamArchiveManifest.self, from: row.payload)
                    guard value.format == "BaseballMaster Team Archive", (1...2).contains(value.version),
                          value.games.count <= 5000, Set(value.games.map(\.id)).count == value.games.count,
                          Set(value.profile.players.map(\.id)).count == value.profile.players.count,
                          Set(value.profile.players.map(\.sourceID)).count == value.profile.players.count else { throw invalid() }
                    manifest = value
                } else if row.kind == "game" {
                    guard let manifest, records.count < manifest.games.count else { throw invalid() }
                    let value = try JSONDecoder().decode(TeamArchiveRecord.self, from: row.payload), expected = manifest.games[records.count]
                    guard value.id == expected.id, value.serverRevision == expected.serverRevision,
                          value.deleted == expected.deleted, value.purged == expected.purged,
                          value.purged ? value.payload == nil && value.projection == nil : value.payload != nil && value.projection != nil else { throw invalid() }
                    if let game = value.payload {
                        try LocalBackup.validate(RosterSnapshot(teams: [], currentTeamID: nil, seasons: [], playerGameRecords: [], games: [game]))
                        let sources = Set(game.ourTeam.players.map(\.id)), targets = Set(manifest.profile.players.map(\.sourceID))
                        guard Set(value.playerLinks.map(\.sourceID)).count == value.playerLinks.count,
                              value.playerLinks.allSatisfy({ sources.contains($0.sourceID) && targets.contains($0.targetID) }) else { throw invalid() }
                    }
                    records.append(value)
                } else if row.kind == "seal" {
                    guard let manifest, records.count == manifest.games.count,
                          try JSONDecoder().decode(String.self, from: row.payload) == hash.finalize().map({ String(format: "%02x", $0) }).joined() else { throw invalid() }
                    ended = true; continue
                } else { throw invalid() }
                hash.update(data: bytes)
            }
            guard buffer.count <= 32 * 1024 * 1024 else { throw invalid() }
        }
        guard ended, buffer.isEmpty, let manifest else { throw invalid() }
        return VerifiedTeamArchive(manifest: manifest, records: records)
    }
    static func library() throws -> URL {
        let root = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("TeamArchives", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]); return root
    }
    static func restore(_ source: URL) throws -> URL {
        _ = try validate(source)
        let granted = source.startAccessingSecurityScopedResource(); defer { if granted { source.stopAccessingSecurityScopedResource() } }
        let target = try library().appendingPathComponent(UUID().uuidString + ".bmteam")
        try FileManager.default.copyItem(at: source, to: target)
        do { _ = try validate(target); try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: target.path); return target }
        catch { try? FileManager.default.removeItem(at: target); throw error }
    }
}

extension TeamServiceClient {
    func exportTeamArchive(teamID: UUID) async throws -> URL {
        let path = "teams/\(teamID.uuidString.lowercased())/archive"
        let manifest: TeamArchiveManifest = try await request("GET", path: path, body: Optional<String>.none)
        let target = try ReportExportFile.url(name: "BaseballMaster-球队完整档案", extension: "bmteam")
        FileManager.default.createFile(atPath: target.path, contents: nil, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        let file = try FileHandle(forWritingTo: target); var complete = false
        defer { try? file.close(); if !complete { try? FileManager.default.removeItem(at: target) } }
        var hash = SHA256()
        let header = try PortableTeamArchive.line("manifest", manifest); try file.write(contentsOf: header); hash.update(data: header)
        for entry in manifest.games {
            try Task.checkCancellation()
            let record: TeamArchiveRecord = try await request("GET", path: path + "/\(entry.id.uuidString.lowercased())?snapshot=\(manifest.snapshot)", body: Optional<String>.none)
            let data = try PortableTeamArchive.line("game", record); try file.write(contentsOf: data); hash.update(data: data)
        }
        struct Finish: Encodable { let operationID: UUID; let snapshot: String }
        struct Receipt: Decodable { let verified: Bool }
        let receipt: Receipt = try await request("POST", path: path + "/finish", body: Finish(operationID: UUID(), snapshot: manifest.snapshot))
        guard receipt.verified else { throw LocalDataError.invalid("完整档案尚未确认，请重试。") }
        try file.write(contentsOf: PortableTeamArchive.line("seal", hash.finalize().map { String(format: "%02x", $0) }.joined()))
        try file.synchronize(); _ = try PortableTeamArchive.validate(target); complete = true; return target
    }
}
