import Foundation

/// A preview is bound to decoded, immutable source data and the receiving device at preview time.
struct BackupMergeSource {
    let name: String
    let createdAt: Date?
    let snapshot: RosterSnapshot
    let unavailable: [BackupMergeRow]
    let teamCount: Int
    let playerCount: Int
    let seasonCount: Int
    let ongoingCount: Int

    init(backup: LocalBackup) throws {
        let data = try backup.snapshot()
        self.init(name: "iPhone / iPad 格式", createdAt: backup.createdAt, snapshot: data, unavailable: [],
                  teamCount: data.teams.count + data.opponentTeams.count,
                  playerCount: (data.teams + data.opponentTeams).reduce(0) { $0 + $1.players.count },
                  seasonCount: Set(data.seasons.map(\.id) + data.games.map(\.seasonID)).count,
                  ongoingCount: data.games.filter { $0.status == .ongoing }.count)
    }

    init(name: String, createdAt: Date?, snapshot: RosterSnapshot, unavailable: [BackupMergeRow],
         teamCount: Int, playerCount: Int, seasonCount: Int, ongoingCount: Int) {
        self.name = name
        self.createdAt = createdAt
        self.snapshot = snapshot
        self.unavailable = unavailable
        self.teamCount = teamCount
        self.playerCount = playerCount
        self.seasonCount = seasonCount
        self.ongoingCount = ongoingCount
    }

    static func decode(_ bytes: Data) throws -> Self {
        guard bytes.count <= 100_000_000 else { throw LocalDataError.invalid("备份超过 100 MB，请使用较小的备份文件。") }
        struct Header: Decodable { let format: String }
        let decoder = JSONDecoder()
        do {
            switch try decoder.decode(Header.self, from: bytes).format {
            case AndroidBackupReader.format: return try AndroidBackupReader.decode(bytes)
            case "BaseballMaster Backup": return try Self(backup: decoder.decode(LocalBackup.self, from: bytes))
            default: throw LocalDataError.invalid("请选择 .bmbackup 或 .bmandroid 备份。原始数据库和球队档案不能合并。")
            }
        } catch is DecodingError {
            throw LocalDataError.invalid("备份不完整或格式不兼容，未修改本机资料。")
        }
    }
}

struct BackupMergeRow: Identifiable {
    enum Status: String {
        case new = "新增"
        case duplicate = "重复"
        case conflict = "待核对"
        case unsupported = "暂不兼容"
    }

    let id: String
    let title: String
    let detail: String
    let status: Status
    let reason: String
    var selectableID: UUID? { status == .new ? UUID(uuidString: id) : nil }
}

struct BackupMergePreview: Identifiable {
    let id = UUID()
    let source: BackupMergeSource
    let rows: [BackupMergeRow]
    var additions: Set<UUID> { Set(rows.compactMap(\.selectableID)) }
    fileprivate let original: RosterSnapshot

    struct Restrictions {
        var games = Set<UUID>()
        var teams = Set<UUID>()
    }

    init(source: BackupMergeSource, local: RosterSnapshot, restrictions: Restrictions = .init()) throws {
        let incoming = source.snapshot
        try LocalBackup.validate(local)
        try LocalBackup.validate(incoming)
        self.original = local
        self.source = source
        let roster = incoming.teams + incoming.opponentTeams
        let saved = local.teams + local.opponentTeams
        let existing = Dictionary(uniqueKeysWithValues: local.games.map { ($0.id, $0) })
        let sourceTeams = Dictionary(uniqueKeysWithValues: roster.map { ($0.id, $0) })
        let localTeams = Dictionary(uniqueKeysWithValues: saved.map { ($0.id, $0) })
        var blockedGames = restrictions.games
        var blockedTeams = restrictions.teams
        var owners = [UUID: Set<UUID>]()
        var plays = [UUID: Set<UUID>]()
        struct MatchSlot: Hashable {
            let teams: Set<UUID>
            let date: Date
            init(_ game: StoredGame) {
                teams = [game.state.homeTeam.id, game.state.awayTeam.id]
                date = game.displayDate
            }
        }
        var slots = [MatchSlot: Set<UUID>]()
        func register(_ team: Team) {
            for player in team.players { owners[player.id, default: []].insert(team.id) }
        }
        func operations(_ game: StoredGame) -> [UUID] {
            let journals = [game.state.historyJournal].compactMap { $0 } + (game.state.correctionRevisions ?? []).map(\.previousJournal)
            return journals.flatMap { $0.operations.map(\.id) }
        }
        let archived = local.archivedTeams + incoming.archivedTeams
        blockedTeams.formUnion(archived.map(\.id))
        (saved + roster + archived).forEach(register)
        for game in local.games + incoming.games {
            register(game.state.homeTeam)
            register(game.state.awayTeam)
            if let id = game.historySourceID { blockedGames.insert(id) }
            if let id = game.sharedGameID { blockedGames.insert(id) }
            slots[MatchSlot(game), default: []].insert(game.id)
            for id in operations(game) { plays[id, default: []].insert(game.id) }
        }
        func normalized(_ name: String) -> String { name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
        let names = Dictionary(grouping: saved + archived + roster, by: { normalized($0.name) })
        func teamConflict(_ snapshot: Team) -> String? {
            guard let team = sourceTeams[snapshot.id] else { return "缺少本地球队资料，可能是共享或已归档球队。" }
            if blockedTeams.contains(team.id) { return "本机已有共享关联或归档身份，需核对权限。" }
            if let current = localTeams[team.id] {
                if current != team || local.teams.contains(where: { $0.id == team.id }) != incoming.teams.contains(where: { $0.id == team.id }) {
                    return "本机同编号球队的名单或身份不同，保留现有名单。"
                }
            } else if names[normalized(team.name)]?.contains(where: { $0.id != team.id }) == true {
                return "存在同名不同编号的球队，需先确认球队和球员。"
            }
            if (team.players + snapshot.players).contains(where: { owners[$0.id]?.count != 1 }) {
                return "同一球员编号出现在不同球队，需先核对。"
            }
            return nil
        }
        func classify(_ game: StoredGame) -> BackupMergeRow {
            let state = game.state
            let score = game.status == .scheduled ? "未开赛" : "\(state.inning)局\(state.isTop ? "上" : "下") · \(state.awayScore)∶\(state.homeScore)"
            func row(_ status: BackupMergeRow.Status, _ reason: String) -> BackupMergeRow {
                BackupMergeRow(id: game.id.uuidString, title: "\(state.awayTeam.name) vs \(state.homeTeam.name)",
                               detail: "\(game.dateText) · \(score)", status: status, reason: reason)
            }
            if let saved = existing[game.id] {
                if saved == game { return row(.duplicate, "本机已有相同记录，跳过。") }
                return row(.conflict, "同一比赛内容不同，本机 \(saved.state.awayScore)∶\(saved.state.homeScore)。保留本机进度。")
            }
            guard game.sharedTeamID == nil, game.sharedGameID == nil, game.sharedPlayerLinks == nil,
                  game.historySourceID == nil, game.minimumWriterFormat == nil, game.publicationState == nil,
                  game.pendingPublicationRevisions == nil, game.postgameUploadTeamID == nil,
                  game.schedulePublication == nil, game.scheduleReceivedEpoch == nil,
                  game.lastScheduleProposal == nil, !blockedGames.contains(game.id) else {
                return row(.unsupported, "涉及共享、直播或历史关联，暂不合并。")
            }
            guard game.isObservation ? (game.ourTeamID == nil && game.opponentTeamID == nil) :
                    (game.ourTeamID == game.ourTeam.id && game.opponentTeamID == game.opponent.id &&
                     incoming.teams.contains { $0.id == game.ourTeam.id }),
                  game.status == .completed ? state.isFinal : !state.isFinal else {
                return row(.unsupported, "比赛身份或状态不一致。")
            }
            let journals = [state.historyJournal].compactMap { $0 } + (state.correctionRevisions ?? []).map(\.previousJournal)
            if journals.contains(where: { journal in
                journal.legacyPrefix || journal.operations.contains { operation in
                    if case .unavailable = operation.command { return true }
                    return false
                }
            }) || (state.historyJournal == nil && !(state.scoringEvents ?? []).isEmpty) {
                return row(.unsupported, "逐球历史仅有快照或缺少完整操作，不能可靠回放，保留原文件。")
            }
            if let reason = teamConflict(state.homeTeam) ?? teamConflict(state.awayTeam) { return row(.conflict, reason) }
            if slots[MatchSlot(game)]?.count != 1 || operations(game).contains(where: { plays[$0]?.count != 1 }) {
                return row(.conflict, "与另一场比赛的时间和球队相同，或存在相同逐球编号。")
            }
            if let season = incoming.seasons.first(where: { $0.id == game.seasonID }),
               local.seasons.contains(where: { $0.id == game.seasonID && $0 != season }) {
                return row(.conflict, "同一赛季编号的名称不同。")
            }
            return row(.new, "新增本场和缺少的球队、名单、赛季。")
        }
        rows = incoming.games.map(classify) + source.unavailable
    }
}

extension GameStore {
    var mergeBackupURLs: [URL] {
        guard let directory = backupDirectory else { return [] }
        return ((try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? [])
            .filter { $0.pathExtension == "bmbackup" && $0.lastPathComponent.hasPrefix("premerge-") }
            .sorted { $0.lastPathComponent > $1.lastPathComponent }
    }

    func previewMerge(_ source: BackupMergeSource) throws -> BackupMergePreview {
        guard !requiresDataRecovery, !readOnlyPresentation, storageErrorMessage == nil else {
            throw LocalDataError.invalid("请先确认本机资料正常保存，再合并比赛。")
        }
        // A local identifier must never attach to a pre-existing broadcast or shared game on this device.
        var reserved = BackupMergePreview.Restrictions()
        // Read only persisted device data. Constructing a coordinator here could migrate an old
        // database or provision a key before the user had even seen the preview.
        let config = TeamSharingStore.connectionConfiguration()
        let readOnly = TeamDeviceKeychain.ReadOnlyStorage(vault: config.vault)
        let directory = try TeamDirectoryFile(url: config.url, vault: readOnly).load()
        let sharedURL = config.url.deletingLastPathComponent().appendingPathComponent(config.url.lastPathComponent + ".matches")
        let shared = try SharedMatchFile(url: sharedURL, vault: readOnly).load()
        guard !directory.requiresRecoveryReview, !shared.requiresRecoveryReview else {
            throw LocalDataError.invalid("请先核对本机共享资料，再合并比赛。")
        }
        reserved.games.formUnion(try LiveKeychain().read().map(\.gameID))
        reserved.games.formUnion(teamSchedules.map(\.id))
        reserved.games.formUnion(schedulePermissions.keys.map(\.game))
        reserved.games.formUnion((directory.scheduleWriters ?? []).map(\.game))
        reserved.games.formUnion((directory.scheduleDrafts ?? []).map(\.game))
        for match in shared.matches {
            reserved.games.formUnion([match.id, match.payload?.id, match.wireLocalID, match.historySourceID].compactMap { $0 })
        }
        for operation in shared.pending + (shared.heldOperations ?? []) {
            reserved.games.insert(operation.localID)
            if let id = operation.gameID { reserved.games.insert(id) }
        }
        reserved.games.formUnion(shared.conflicts.map(\.localID))
        reserved.games.formUnion((shared.originalLocalGames ?? []).map(\.id))
        reserved.games.formUnion((shared.historyImport?.rows ?? []).map(\.id))
        for (key, id) in shared.publishedSources ?? [:] {
            reserved.games.insert(id)
            if let value = key.split(separator: ":").last, let localID = UUID(uuidString: String(value)) {
                reserved.games.insert(localID)
            }
        }
        reserved.teams.formUnion(directory.teams.map(\.id))
        reserved.teams.formUnion((directory.profiles ?? []).map(\.id))
        for binding in directory.bindings {
            reserved.teams.formUnion([binding.cloudTeamID, binding.localTeamID])
        }
        return try BackupMergePreview(source: source, local: makeRosterSnapshot(), restrictions: reserved)
    }

    func mergeBackup(_ preview: BackupMergePreview, selecting selected: Set<UUID>) throws {
        let verified = try previewMerge(preview.source)
        guard !selected.isEmpty, verified.original == preview.original,
              selected.isSubset(of: preview.additions), selected.isSubset(of: verified.additions),
              let directory = backupDirectory, let persisted = try persistenceStore.loadSnapshot(),
              persisted.hasSameContents(as: preview.original) else {
            throw LocalDataError.invalid("本机资料或选择已变化，请重新预览。未导入比赛。")
        }
        let source = preview.source.snapshot
        let additions = source.games.filter { selected.contains($0.id) }
        let teamsNeeded = Set(additions.flatMap { [$0.state.homeTeam.id, $0.state.awayTeam.id] })
        let newTeams = source.teams.filter { teamsNeeded.contains($0.id) && !teams.contains($0) }
        let newOpponents = source.opponentTeams.filter { teamsNeeded.contains($0.id) && !opponentTeams.contains($0) }
        let seasonsNeeded = Set(additions.map(\.seasonID))
        let newSeasons = source.seasons.filter { seasonsNeeded.contains($0.id) && !seasons.contains($0) }

        let backup = try LocalBackup(snapshot: persisted)
        let stamp = Int(backup.createdAt.timeIntervalSince1970 * 1000)
        let file = directory.appendingPathComponent("premerge-\(stamp)-\(UUID()).bmbackup")
        do {
            try backup.write(to: file)
            guard try LocalBackup.read(file).snapshot() == persisted else {
                throw LocalDataError.invalid("合并前副本校验失败，已停止导入。")
            }
        } catch {
            try? FileManager.default.removeItem(at: file)
            throw error
        }
        try persistenceStore.appendGames(additions, teams: newTeams, opponents: newOpponents, seasons: newSeasons, to: persisted)
        // Keep the active scoring session, clock, undo/redo, tabs and all device bindings untouched.
        teams += newTeams
        opponentTeams += newOpponents
        seasons += newSeasons
        games += additions
        if currentTeam == nil { currentTeam = teams.first }
    }
}

private extension RosterSnapshot {
    /// The store reads games by modification time, but editing and opening a game do not reorder the in-memory list.
    func hasSameContents(as other: Self) -> Bool {
        teams == other.teams && opponentTeams == other.opponentTeams && archivedTeams == other.archivedTeams &&
        currentTeamID == other.currentTeamID && seasons == other.seasons &&
        playerGameRecords.sorted { $0.id.uuidString < $1.id.uuidString } == other.playerGameRecords.sorted { $0.id.uuidString < $1.id.uuidString } &&
        games.sorted { $0.id.uuidString < $1.id.uuidString } == other.games.sorted { $0.id.uuidString < $1.id.uuidString }
    }
}
