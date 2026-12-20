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
    let seasonBook: SeasonBook

    @MainActor init(backup: LocalBackup) throws {
        let (data, book) = try backup.playableContents(forMergePreview: true)
        self.init(name: "iPhone / iPad 格式", createdAt: backup.createdAt, snapshot: data, unavailable: [],
                  teamCount: data.teams.count + data.opponentTeams.count,
                  playerCount: (data.teams + data.opponentTeams).reduce(0) { $0 + $1.players.count },
                  seasonCount: Set(data.seasons.map(\.id) + data.games.map(\.seasonID)).count,
                  ongoingCount: data.games.filter { $0.status == .ongoing }.count, seasonBook: book)
    }

    init(name: String, createdAt: Date?, snapshot: RosterSnapshot, unavailable: [BackupMergeRow],
         teamCount: Int, playerCount: Int, seasonCount: Int, ongoingCount: Int, seasonBook: SeasonBook = SeasonBook()) {
        self.name = name
        self.createdAt = createdAt
        self.snapshot = snapshot
        self.unavailable = unavailable
        self.teamCount = teamCount
        self.playerCount = playerCount
        self.seasonCount = seasonCount
        self.ongoingCount = ongoingCount
        self.seasonBook = seasonBook
    }

    @MainActor static func decode(_ bytes: Data) throws -> Self {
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
        case continuation = "可续记"
        case possibleDuplicate = "疑似同场"
        case duplicate = "重复"
        case conflict = "待核对"
        case unsupported = "暂不兼容"
    }

    let id: String
    let title: String
    let detail: String
    let status: Status
    let reason: String
    var localIDs: [UUID] = []
    var incomingIDs: [UUID] = []
    var canLeaveActive = false
    var gameID: UUID? { UUID(uuidString: id) }
    var selectableID: UUID? { status == .new ? gameID : nil }
}

struct BackupMergePreview: Identifiable {
    let id = UUID()
    let source: BackupMergeSource
    let choices: BackupIdentityChoices
    let identity: BackupIdentityResolver
    let rows: [BackupMergeRow]
    let recordRows: [BackupMergeRow]
    var additions: Set<UUID> { Set(rows.compactMap(\.selectableID)) }
    var continuations: Set<UUID> { Set(rows.filter { $0.status == .continuation }.compactMap(\.gameID)) }
    var distinctCandidates: Set<UUID> { Set(rows.filter { $0.status == .possibleDuplicate }.compactMap(\.gameID)) }
    var recordAdditions: Set<UUID> { Set(recordRows.compactMap(\.selectableID)) }
    let original: RosterSnapshot
    let localBook: SeasonBook
    let relationDuplicates: Set<UUID>
    let relationExcluded: Set<UUID>
    let matchingRosters: [Team]

    struct Restrictions {
        var games = Set<UUID>()
        var teams = Set<UUID>()
        var activeGameID: UUID?
    }

    @MainActor
    init(source: BackupMergeSource, local: RosterSnapshot, restrictions: Restrictions = .init(),
         choices: BackupIdentityChoices = .init(), localBook: SeasonBook = SeasonBook()) throws {
        try LocalBackup.validate(local)
        try LocalBackup.validate(source.snapshot)
        let identity = try BackupIdentityResolver(source: source, local: local, choices: choices)
        let incoming = identity.resolved.snapshot
        try LocalBackup.validate(incoming)
        self.original = local
        self.localBook = localBook
        self.source = source
        self.choices = choices
        self.identity = identity
        let roster = incoming.teams + incoming.opponentTeams
        let saved = local.teams + local.opponentTeams
        let existing = Dictionary(uniqueKeysWithValues: local.games.map { ($0.id, $0) })
        let incomingGameIDs = Set(incoming.games.map(\.id))
        let records = Dictionary(uniqueKeysWithValues: local.playerGameRecords.map { ($0.id, $0) })
        let sourceTeams = Dictionary(uniqueKeysWithValues: roster.map { ($0.id, $0) })
        let localTeams = Dictionary(uniqueKeysWithValues: saved.map { ($0.id, $0) })
        let localSeasons = Dictionary(uniqueKeysWithValues: local.seasons.map { ($0.id, $0) })
        let incomingSeasons = Dictionary(uniqueKeysWithValues: incoming.seasons.map { ($0.id, $0) })
        var blockedGames = restrictions.games
        var blockedTeams = restrictions.teams
        var owners = [UUID: Set<UUID>]()
        var plays = [UUID: Set<UUID>]()
        struct MatchSlot: Hashable {
            let teams: Set<UUID>
            let minute: Double
            init(_ game: StoredGame) {
                teams = [game.state.homeTeam.id, game.state.awayTeam.id]
                minute = (game.displayDate.timeIntervalSince1970 / 60).rounded(.down)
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
        // Deleting a player also archives an older roster under the still-active team's ID.
        // Only a team absent from that device's active list is itself archived.
        blockedTeams.formUnion(Set(local.archivedTeams.map(\.id)).subtracting(local.teams.map(\.id)))
        blockedTeams.formUnion(Set(source.snapshot.archivedTeams.map(\.id)).subtracting(source.snapshot.teams.map(\.id)))
        // Resolving a team alias must never release a protected source match.
        for game in source.snapshot.games where blockedTeams.contains(game.state.homeTeam.id) || blockedTeams.contains(game.state.awayTeam.id) {
            blockedGames.insert(game.id)
        }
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
            if identity.blockedTeams.contains(team.id) { return "请先确认球队和球员的对应关系。" }
            if localTeams[team.id] != nil {
                if local.teams.contains(where: { $0.id == team.id }) != incoming.teams.contains(where: { $0.id == team.id }) {
                    return "本机球队与对手身份不同，保留本机资料。"
                }
            } else if !identity.confirmedTeams.contains(team.id),
                      names[normalized(team.name)]?.contains(where: { $0.id != team.id }) == true {
                return "存在同名不同编号的球队，需先确认球队和球员。"
            }
            if (team.players + snapshot.players).contains(where: { owners[$0.id]?.count != 1 }) {
                return "同一球员编号出现在不同球队，需先核对。"
            }
            return nil
        }
        func isProtected(_ game: StoredGame) -> Bool {
            game.sharedTeamID != nil || game.sharedGameID != nil || game.sharedPlayerLinks != nil ||
            game.historySourceID != nil || game.minimumWriterFormat != nil || game.publicationState != nil ||
            game.pendingPublicationRevisions != nil || game.postgameUploadTeamID != nil ||
            game.schedulePublication != nil || game.scheduleReceivedEpoch != nil ||
            game.lastScheduleProposal != nil || blockedGames.contains(game.id) ||
            blockedTeams.contains(game.state.homeTeam.id) || blockedTeams.contains(game.state.awayTeam.id)
        }
        func seasonConflict(_ id: String) -> Bool {
            guard let a = incomingSeasons[id], let b = localSeasons[id] else { return false }
            return a != b
        }
        func detail(_ game: StoredGame) -> String {
            let state = game.state
            if game.status == .scheduled { return "\(game.dateText) · 未开赛" }
            let half = "\(state.inning)局\(state.isTop ? "上" : "下")"
            let score = "\(state.awayScore)∶\(state.homeScore)"
            let count = state.historyJournal?.operations.count ?? 0
            return "\(game.dateText) · \(half) · \(score) · \(count) 次操作 · \(state.correctionRevisions?.count ?? 0) 次改判"
        }
        func classify(_ game: StoredGame) -> BackupMergeRow {
            let state = game.state
            let localGame = existing[game.id]
            var matches = slots[MatchSlot(game), default: []]
            matches.remove(game.id)
            var overlapping = Set<UUID>()
            for id in operations(game) { overlapping.formUnion(plays[id] ?? []) }
            overlapping.remove(game.id)
            let candidates = matches.union(overlapping).sorted { $0.uuidString < $1.uuidString }
            let localIDs = (localGame == nil ? [] : [game.id]) + candidates.filter { existing[$0] != nil }
            let incomingIDs = candidates.filter { incomingGameIDs.contains($0) }
            func row(_ status: BackupMergeRow.Status, _ reason: String, canLeave: Bool = false) -> BackupMergeRow {
                BackupMergeRow(id: game.id.uuidString, title: "\(state.awayTeam.name) vs \(state.homeTeam.name)",
                               detail: detail(game), status: status, reason: reason, localIDs: localIDs,
                               incomingIDs: incomingIDs, canLeaveActive: canLeave)
            }
            if localGame == game { return row(.duplicate, "本机已有相同记录，跳过。") }
            if isProtected(game) || localGame.map(isProtected) == true {
                return row(.unsupported, "涉及共享、赛程、直播或历史关联，暂不合并。")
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
            if !overlapping.isEmpty { return row(.conflict, "逐球编号与另一场比赛重叠，暂不导入。") }
            if seasonConflict(game.seasonID) { return row(.conflict, "同一赛季编号的名称不同。") }
            if let localGame {
                let summary = "本机 \(detail(localGame))。"
                switch BackupGameVersion.compare(local: localGame, incoming: game) {
                case .identical: return row(.duplicate, "本机已有相同记录，跳过。")
                case .older: return row(.duplicate, summary + "传入的是已知旧版，保留本机进度。")
                case .conflict: return row(.conflict, summary + "双方都有修改或无法确认先后，保留本机进度。")
                case .continuation:
                    if restrictions.activeGameID == game.id {
                        return row(.conflict, summary + "本机正在记分，请先退出本场再确认续记。", canLeave: true)
                    }
                    return row(.continuation, summary + "传入版本在本机进度上续记或改判，确认后接续。")
                }
            }
            if records[game.id] != nil { return row(.conflict, "本机已有同编号个人记录，需先核对。") }
            if !matches.isEmpty { return row(.possibleDuplicate, "与另一场比赛的时间和球队相同。确认为两场才可另行导入。") }
            return row(.new, "随比赛补齐缺少的球队、名单和赛季。")
        }
        rows = incoming.games.map(classify) + source.unavailable
        // An older copy shares an ID but cannot reintroduce a superseded grouping.
        var verifiedDuplicates = Set<UUID>(), excluded = Set<UUID>()
        if source.seasonBook.hasEntries {
            let duplicateIDs = Set(rows.filter { $0.status == .duplicate }.compactMap(\.gameID))
            for game in incoming.games {
                if isProtected(game) || teamConflict(game.state.homeTeam) != nil || teamConflict(game.state.awayTeam) != nil {
                    excluded.insert(game.id)
                } else if duplicateIDs.contains(game.id), let saved = existing[game.id],
                          !isProtected(saved), BackupGameVersion.compare(local: saved, incoming: game) == .identical {
                    verifiedDuplicates.insert(game.id)
                }
            }
        }
        relationDuplicates = verifiedDuplicates
        relationExcluded = excluded
        // A book-only transfer can refer to two rosters already on this device.
        // Resolve only original members, even if the identity resolver added
        // other local players to its working copy of the incoming roster.
        var matched = [Team]()
        if source.seasonBook.hasEntries {
            for (initial, resolved) in zip(source.snapshot.teams + source.snapshot.opponentTeams, roster) {
                guard let saved = localTeams[resolved.id], teamConflict(resolved) == nil,
                      !blockedTeams.contains(initial.id) else { continue }
                let originalIDs = Set(initial.players.map { identity.approvedIDs[$0.id] ?? $0.id })
                var team = saved
                team.players.removeAll { !originalIDs.contains($0.id) }
                matched.append(team)
            }
        }
        matchingRosters = matched

        // Personal entries represented by a stored game must not be counted a second time.
        let gameIDs = Set(existing.keys).union(incomingGameIDs).union(source.unavailable.compactMap(\.gameID))
        let originalOwners = Set(source.snapshot.teams.filter { !blockedTeams.contains($0.id) }.flatMap(\.players).map(\.id))
        let ownedRecords = Set(source.snapshot.playerGameRecords.filter { originalOwners.contains($0.playerID) }.map(\.id))
        let playerTeams = Dictionary(uniqueKeysWithValues: incoming.teams.flatMap { team in
            team.players.map { ($0.id, team) }
        })
        recordRows = incoming.playerGameRecords.map { record in
            let team = playerTeams[record.playerID]
            let player = team?.players.first { $0.id == record.playerID }
            func row(_ status: BackupMergeRow.Status, _ reason: String) -> BackupMergeRow {
                BackupMergeRow(id: record.id.uuidString, title: "\(player?.name ?? "未知球员") vs \(record.opponent)",
                               detail: "\(record.date.formatted(date: .numeric, time: .shortened)) · \(record.result) · \(record.batting.hits) 安打",
                               status: status, reason: reason)
            }
            if gameIDs.contains(record.id) { return row(.duplicate, "已有对应比赛，不重复累计。") }
            if let saved = records[record.id] {
                return saved == record ? row(.duplicate, "本机已有相同个人记录。") : row(.conflict, "同一编号个人记录内容不同，保留本机数据。")
            }
            guard let team, ownedRecords.contains(record.id), !blockedGames.contains(record.id) else {
                return row(.unsupported, "无法确认个人记录归属。")
            }
            if let reason = teamConflict(team) { return row(.conflict, reason) }
            if seasonConflict(record.seasonID) { return row(.conflict, "同一赛季编号的名称不同。") }
            return row(.new, "仅新增这条独立个人记录和所需资料。")
        }
    }
}

extension GameStore {
    var mergeBackupURLs: [URL] {
        guard let directory = backupDirectory else { return [] }
        return ((try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? [])
            .filter { $0.pathExtension == "bmbackup" && $0.lastPathComponent.hasPrefix("premerge-") }
            .sorted { $0.lastPathComponent > $1.lastPathComponent }
    }

    func previewMerge(_ source: BackupMergeSource, choices: BackupIdentityChoices = .init()) throws -> BackupMergePreview {
        guard !requiresDataRecovery, !readOnlyPresentation, storageErrorMessage == nil else {
            throw LocalDataError.invalid("请先确认本机资料正常保存，再合并比赛。")
        }
        // A local identifier must never attach to a pre-existing broadcast or shared game on this device.
        var reserved = BackupMergePreview.Restrictions(activeGameID: activeGameID)
        if let scheduleScoreRoute { reserved.games.insert(scheduleScoreRoute) }
        if let applyingScheduleProposal { reserved.games.insert(applyingScheduleProposal) }
        reserved.games.formUnion(scheduleSyncInFlight.map(\.game))
        reserved.games.formUnion(liveBroadcasts.bindings.map(\.gameID))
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
        return try BackupMergePreview(source: source, local: makeRosterSnapshot(), restrictions: reserved, choices: choices, localBook: loadSeasonBook())
    }

    /// Only an explicit user action may release the current game. Pausing its saved clock
    /// would itself append an operation and cause two devices to diverge before the merge.
    func leaveActiveGameBeforeMerge(_ preview: BackupMergePreview, gameID: UUID) throws {
        let verified = try previewMerge(preview.source, choices: preview.choices)
        guard !isHistoryReplay, activeGameID == gameID, let active = activeStoredGame, active.state == game,
              preview.rows.contains(where: { $0.gameID == gameID && $0.canLeaveActive }),
              verified.rows.contains(where: { $0.gameID == gameID && $0.canLeaveActive }),
              verified.original == preview.original,
              let saved = try persistenceStore.loadSnapshot(), saved.hasSameContents(as: preview.original),
              let incoming = verified.identity.resolved.snapshot.games.first(where: { $0.id == gameID }) else {
            throw LocalDataError.invalid("本场状态已变化，请重新预览。未退出记分。")
        }
        try BackupGameVersion.validateIncoming(active)
        try BackupGameVersion.validateIncoming(incoming)
        withSuspendedCurrentPersistence {
            // This resets private undo/redo stacks, the pending pitcher change and the transient correction ID.
            resetPracticeInning()
            game = GameState(homeTeam: game.homeTeam, awayTeam: game.awayTeam, scheduledInnings: 6)
            historyPendingCommand = nil
            nextEventBeforeSituation = game.situationSnapshot
            gameNavigationID = UUID()
        }
    }

    func mergeBackup(_ preview: BackupMergePreview, selecting selected: Set<UUID>,
                     continuing: Set<UUID> = [], distinct: Set<UUID> = [], records: Set<UUID> = []) throws {
        let verified = try previewMerge(preview.source, choices: preview.choices)
        func accepts(_ candidate: BackupMergePreview) -> Bool {
            selected.isSubset(of: candidate.additions) && continuing.isSubset(of: candidate.continuations) &&
            distinct.isSubset(of: candidate.distinctCandidates) && records.isSubset(of: candidate.recordAdditions)
        }
        let adding = selected.union(distinct)
        let selection = adding.union(continuing)
        let relations = verified.seasonPlan(for: selection)
        guard !adding.isEmpty || !continuing.isEmpty || !records.isEmpty || relations.changed,
              relations == preview.seasonPlan(for: selection),
              verified.original == preview.original, accepts(preview), accepts(verified),
              let directory = backupDirectory, let persisted = try persistenceStore.loadSnapshot(),
              persisted.hasSameContents(as: preview.original) else {
            throw LocalDataError.invalid("本机资料或选择已变化，请重新预览。未导入资料。")
        }
        let source = verified.identity.resolved.snapshot
        let additions = source.games.filter { adding.contains($0.id) }
        let updates = source.games.filter { continuing.contains($0.id) }
        let personal = source.playerGameRecords.filter { records.contains($0.id) }
        guard additions.count == adding.count, updates.count == continuing.count, personal.count == records.count else {
            throw LocalDataError.invalid("传入记录已变化，请重新预览。")
        }
        let chosenGames = additions + updates
        // An operation prefix does not prove that a locally damaged score sheet is safe to replace.
        for game in persisted.games where continuing.contains(game.id) { try BackupGameVersion.validateIncoming(game) }
        for game in chosenGames { try BackupGameVersion.validateIncoming(game) }
        let rosters = chosenGames.flatMap { [$0.state.homeTeam, $0.state.awayTeam] }
        let playersNeeded = Set(rosters.flatMap(\.players).map(\.id)).union(personal.map(\.playerID))
        let gameTeams = Set(rosters.map(\.id))
        let savedTeams = Dictionary(uniqueKeysWithValues: (teams + opponentTeams).map { ($0.id, $0) })
        var historicalPlayers = [UUID: Set<UUID>]()
        for archived in archivedTeams { historicalPlayers[archived.id, default: []].formUnion(archived.players.map(\.id)) }
        var playerAdditions = [UUID: [Player]]()
        func prepare(_ team: Team) -> Team? {
            let required = team.players.filter { playersNeeded.contains($0.id) }
            guard gameTeams.contains(team.id) || !required.isEmpty else { return nil }
            if let existing = savedTeams[team.id] {
                // Preserve current profiles and never reinstate a retired player from a historical appearance.
                let known = Set(existing.players.map(\.id)).union(historicalPlayers[team.id] ?? [])
                let new = required.filter { !known.contains($0.id) }
                if !new.isEmpty { playerAdditions[team.id] = new }
                return nil
            }
            if gameTeams.contains(team.id) { return team }
            var owner = team
            owner.players = required
            return owner
        }
        let newTeams = source.teams.compactMap(prepare)
        let newOpponents = source.opponentTeams.compactMap(prepare)
        let seasonsNeeded = Set(chosenGames.map(\.seasonID)).union(personal.map(\.seasonID))
        let newSeasons = source.seasons.filter { seasonsNeeded.contains($0.id) && !seasons.contains($0) }

        let backup = try LocalBackup(snapshot: persisted, seasonBook: relations.before)
        let stamp = Int(backup.createdAt.timeIntervalSince1970 * 1000)
        let file = directory.appendingPathComponent("premerge-\(stamp)-\(UUID()).bmbackup")
        do {
            try backup.write(to: file)
            let verifiedBackup = try JSONDecoder().decode(LocalBackup.self, from: LocalBackup.readContents(file))
            let (saved, savedBook) = try verifiedBackup.contents()
            guard saved == persisted, try savedBook == relations.before.portable(in: persisted) else {
                throw LocalDataError.invalid("合并前副本校验失败，已停止导入。")
            }
        } catch {
            try? FileManager.default.removeItem(at: file)
            throw error
        }
        let result = try persistenceStore.mergeGames(additions, updates: updates, teams: newTeams, opponents: newOpponents,
                                                     players: playerAdditions, seasons: newSeasons, records: personal,
                                                     into: preview.original, relations: relations)
        // Publish only once the complete transaction succeeds. Leave the active scoring
        // state, clock, undo/redo, tabs and all device bindings untouched.
        if teams != result.teams { teams = result.teams }
        if opponentTeams != result.opponentTeams { opponentTeams = result.opponentTeams }
        if let currentTeam, playerAdditions[currentTeam.id] != nil, let refreshed = teams.first(where: { $0.id == currentTeam.id }) {
            self.currentTeam = refreshed
        } else if currentTeam == nil {
            currentTeam = teams.first
        }
        if !newSeasons.isEmpty { seasons = result.seasons }
        if !personal.isEmpty { playerGameRecords = result.playerGameRecords }
        games = result.games
        if relations.changed { refreshSeasonStatistics() }
    }
}

extension RosterSnapshot {
    /// The store reads games by modification time, but editing and opening a game do not reorder the in-memory list.
    func hasSameContents(as other: Self) -> Bool {
        teams == other.teams && opponentTeams == other.opponentTeams && archivedTeams == other.archivedTeams &&
        currentTeamID == other.currentTeamID && seasons == other.seasons &&
        playerGameRecords.sorted { $0.id.uuidString < $1.id.uuidString } == other.playerGameRecords.sorted { $0.id.uuidString < $1.id.uuidString } &&
        games.sorted { $0.id.uuidString < $1.id.uuidString } == other.games.sorted { $0.id.uuidString < $1.id.uuidString }
    }
}
