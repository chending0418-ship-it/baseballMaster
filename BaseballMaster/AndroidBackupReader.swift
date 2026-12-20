import Foundation

/// AndroidDeviceBackup v1...4 has no archive timestamp. Local games are rebuilt from
/// their command journal. An unsupported match stays isolated from importable matches.
enum AndroidBackupReader {
    static let format = "BaseballMaster Android Device Backup"
    private struct Envelope: Decodable {
        let format: String
        let version: Int
        let payload: Data
        let checksum: String
    }
    struct Device: Decodable {
        struct Roster: Decodable { let id, name, payload: String; let isOpponent: Bool }
        struct Match: Decodable { let id, payload: String; let revision, updatedAt, payloadVersion: Int }
        struct Reference: Decodable { let gameID: String }
        struct Operation: Decodable { let id, gameID: String }
        let currentTeamID: String?
        let seasonBook: SeasonTransfer?
        let teams: [Roster]
        let games: [Match]
        let drafts: [Reference]
        let operations: [Operation]
        struct Link: Decodable { let gameID, backupID: String }
        struct Source: Decodable {
            let id, name: String
            let gameCount: Int
            let original, current: Data
        }
        let appleSources: [Link]?
        let appleBackups: [Source]?
    }
    struct Roster: Decodable {
        struct Member: Decodable {
            let id: String
            let name, englishName, number: String
            let chineseName: String?
            let position: Int
            let archived: Bool
            let jerseyNumbers: [String]

            func player() -> Player? {
                guard let playerID = UUID(uuidString: self.id), !archived,
                      !name.isEmpty || !englishName.isEmpty,
                      (0...10).contains(position), Player.validNumberTexts(jerseyNumbers),
                      number == jerseyNumbers.first else { return nil }
                var player = Player(id: playerID, chineseName: chineseName ?? name,
                                    englishName: englishName, numbers: jerseyNumbers.compactMap(Int.init),
                                    primaryPosition: FieldPosition(rawValue: position) ?? .pitcher)
                player.jerseyNumbers = jerseyNumbers
                return player
            }
        }
        let id, name, shortName, city, source: String
        let isOpponent, archived: Bool
        let players: [Member]

        func team() -> Team? {
            guard let id = UUID(uuidString: id), source == "local", !archived,
                  !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
            var roster = [Player]()
            for member in players {
                guard let player = member.player() else { return nil }
                roster.append(player)
            }
            guard Set(roster.map(\.id)).count == roster.count else { return nil }
            return Team(id: id, name: name, shortName: shortName, city: city, players: roster)
        }
    }

    struct Match: Decodable {
        struct PostgameChoice: Decodable { let teamID, teamName: String? }
        let postgameSharingChoice: PostgameChoice?
        let id: String
        let home, away: Roster
        let playedAt, scheduledAt, startedAt: Int?
        let createdAt: Int
        let playedTimeZoneID: String
        let isScheduled, isFinal: Bool
        let ourTeamID, scheduleVenue: String?
        let revision: Int
        let rules: Rules

        var date: Date { Date(timeIntervalSince1970: Double(playedAt ?? startedAt ?? scheduledAt ?? createdAt) / 1000) }
        var year: String? {
            guard let zone = TimeZone(identifier: playedTimeZoneID) else { return nil }
            return MatchYear.id(for: date, timeZone: zone)
        }
    }
    struct Rules: Decodable {
        let mode: GameMode
        let innings, initialBalls, initialStrikes, coachPitchLimit: Int
        let timed, designatedHitter, twoWayPlayer, oneExtraFoul: Bool
        let timeLimitMinutes, halfRunLimit, inningsLimit, pitchLimit, pitcherInningsLimit: Int?
        let timeWarningMinutes, pitchWarningRemaining: Int?
        let recordingMethod: RecordingMethod

        func convert() -> GameRules? {
            guard (1...99).contains(innings), (1...20).contains(coachPitchLimit),
                  (0...3).contains(initialBalls), (0...2).contains(initialStrikes),
                  [timeLimitMinutes, halfRunLimit, inningsLimit, pitchLimit, pitcherInningsLimit,
                   timeWarningMinutes, pitchWarningRemaining].compactMap({ $0 }).allSatisfy({ (0...1_000_000).contains($0) }),
                  halfRunLimit.map({ (1...99).contains($0) }) ?? true else { return nil }
            var rules = GameRules(scheduledInnings: innings, fieldersCount: mode == .slowPitch ? 10 : 9,
                                  timeLimitMinutes: timeLimitMinutes, timeWarningMinutes: timeWarningMinutes,
                                  pitchLimit: pitchLimit, pitchWarningRemaining: pitchWarningRemaining,
                                  pitcherInningsLimit: pitcherInningsLimit, usesDesignatedHitter: designatedHitter,
                                  allowsTwoWayPlayer: twoWayPlayer)
            rules.mode = mode
            rules.initialBalls = initialBalls
            rules.initialStrikes = initialStrikes
            rules.coachPitchLimit = coachPitchLimit
            rules.halfInningRunLimit = halfRunLimit
            rules.inningsLimit = inningsLimit
            rules.competitionFormat = timed ? .timed : .innings
            rules.twoStrikeFoulPolicy = oneExtraFoul ? .oneExtraFoul : .outImmediately
            rules.recordingMethod = recordingMethod
            return rules.startingValidationMessage == nil ? rules : nil
        }
    }

    @MainActor
    static func decode(_ bytes: Data) throws -> BackupMergeSource {
        let decoder = JSONDecoder()
        let envelope = try decoder.decode(Envelope.self, from: bytes)
        guard envelope.format == format, (1...4).contains(envelope.version),
              LocalBackup.digest(envelope.payload) == envelope.checksum else {
            throw LocalDataError.invalid("Android 备份校验失败或版本不受支持。")
        }
        let device = try decoder.decode(Device.self, from: envelope.payload)
        guard (device.seasonBook != nil) == (envelope.version == 4) else {
            throw LocalDataError.invalid("Android 备份版本与赛会资料不匹配。")
        }
        guard Set(device.teams.map { $0.id.lowercased() }).count == device.teams.count,
              Set(device.operations.map { $0.id.lowercased() }).count == device.operations.count,
              Set(device.drafts.map { $0.gameID.lowercased() }).count == device.drafts.count,
              Set(device.games.map { $0.id.lowercased() }).count == device.games.count else {
            throw LocalDataError.invalid("Android 备份中存在重复编号。")
        }
        var teams = [Team](), opponents = [Team](), games = [StoredGame](), unavailable = [BackupMergeRow]()
        var players = 0, ongoing = 0
        var years = Set<String>()
        for entry in device.teams {
            let side = try decoder.decode(Roster.self, from: Data(entry.payload.utf8))
            guard side.id == entry.id, side.name == entry.name, side.isOpponent == entry.isOpponent else {
                throw LocalDataError.invalid("Android 球队资料不一致。")
            }
            players += side.players.count
            if let team = side.team() {
                if side.isOpponent { opponents.append(team) } else { teams.append(team) }
            }
        }
        let includedPlayers = (teams + opponents).flatMap { $0.players.map(\.id) }
        guard Set(includedPlayers).count == includedPlayers.count else { throw LocalDataError.invalid("Android 备份存在跨队重复的球员编号。") }
        let apple = Set((device.appleSources ?? []).map { $0.gameID.lowercased() })
        let drafts = Set(device.drafts.map { $0.gameID.lowercased() })
        let linked = Set(device.operations.map { $0.gameID.lowercased() }).union(drafts).union(apple)
        guard linked.isSubset(of: Set(device.games.map { $0.id.lowercased() })) else {
            throw LocalDataError.invalid("Android 备份含有找不到所属比赛的记录。")
        }
        for row in device.games {
            let payload = Data(row.payload.utf8)
            guard let game = try? decoder.decode(Match.self, from: payload) else {
                unavailable.append(BackupMergeRow(id: row.id, title: "无法读取的比赛", detail: "Android",
                    status: .unsupported, reason: "比赛资料、规则或球队信息缺失，或不适用于当前版本。"))
                continue
            }
            guard game.id == row.id, game.revision == row.revision else {
                throw LocalDataError.invalid("Android 比赛编号或进度不一致。")
            }
            if !game.isFinal && !game.isScheduled { ongoing += 1 }
            if let year = game.year { years.insert(year) }
            let key = row.id.lowercased()
            let reason: String
            if apple.contains(key) {
                reason = "这场比赛关联 Apple 原始备份，需要核对原始记录。"
            } else if drafts.contains(key) {
                reason = "请先在 Android 完成或放弃未提交的纠错，再重新备份。"
            } else if game.isScheduled && linked.contains(key) {
                reason = "此赛程已有操作记录，请先在 Android 核对开赛状态。"
            } else if game.isScheduled && row.payloadVersion == 5 {
                if let schedule = try schedule(row, game, payload, teams: teams, opponents: opponents) {
                    games.append(schedule)
                    continue
                }
                reason = "此赛程含有无法核验的设置或关联记录。"
            } else {
                do {
                    games.append(try AndroidGameReplay.restore(row, game, payload))
                    continue
                } catch let error as HistoryCorrectionError {
                    reason = error.localizedDescription
                } catch {
                    reason = "Android 比赛记录不完整或包含当前版本无法读取的内容。"
                }
            }
            unavailable.append(BackupMergeRow(id: row.id, title: "\(game.away.name) vs \(game.home.name)",
                detail: game.isScheduled ? "未开赛" : (game.isFinal ? "已结束" : "进行中"),
                status: .unsupported, reason: reason))
        }
        let active = device.currentTeamID.flatMap(UUID.init(uuidString:))
        let current = teams.first(where: { $0.id == active })?.id ?? teams.first?.id
        let snapshot = RosterSnapshot(teams: teams, opponentTeams: opponents, currentTeamID: current,
                                      seasons: years.sorted().map { Season(id: $0, name: "\($0) 年") },
                                      playerGameRecords: [], games: games)
        let base = BackupMergeSource(name: "Android", createdAt: nil, snapshot: snapshot, unavailable: unavailable,
                                 teamCount: device.teams.count, playerCount: players, seasonCount: years.count,
                                 ongoingCount: ongoing)
        let resolved = try AndroidSourceReturn.recover(device, base: base)
        guard let transfer = device.seasonBook else { return resolved }
        let book = try transfer.validated()
        let ids = Set(device.games.map { $0.id.lowercased() })
        guard book.hasEntries, book.cups.flatMap(\.members).allSatisfy({ ids.contains($0.lowercased()) }) else {
            throw LocalDataError.invalid("Android 赛会中有未包含在备份中的比赛。")
        }
        // Only the top-level device book describes the user's current choices.
        // Nested Apple originals are preserved for replay lineage, never re-imported.
        return BackupMergeSource(name: resolved.name, createdAt: resolved.createdAt, snapshot: resolved.snapshot,
            unavailable: resolved.unavailable, teamCount: resolved.teamCount, playerCount: resolved.playerCount,
            seasonCount: resolved.seasonCount, ongoingCount: resolved.ongoingCount,
            seasonBook: try book.portable(in: resolved.snapshot))
    }

    private static func schedule(_ row: Device.Match, _ game: Match, _ payload: Data,
                                 teams: [Team], opponents: [Team]) throws -> StoredGame? {
        guard row.payloadVersion == 5, row.revision == 0, game.isScheduled, !game.isFinal,
              let id = UUID(uuidString: game.id), game.startedAt == nil, game.playedAt == nil,
              game.createdAt > 0, row.updatedAt > 0, (game.scheduledAt ?? 0) > 0,
              let year = game.year, let rules = game.rules.convert(),
              let home = game.home.team(), let away = game.away.team(), home.id != away.id,
              let ourID = game.ourTeamID.flatMap(UUID.init(uuidString:)),
              ourID == home.id || ourID == away.id, teams.contains(ourID == home.id ? home : away),
              opponents.contains(ourID == home.id ? away : home),
              let fields = try JSONSerialization.jsonObject(with: payload) as? [String: Any],
              fields["scheduledSetupPending"] as? Bool == true,
              game.postgameSharingChoice?.teamID == nil, game.postgameSharingChoice?.teamName == nil,
              fields["inning"] as? Int == 1, fields["isTop"] as? Bool == true,
              fields["balls"] as? Int == rules.startingBalls, fields["strikes"] as? Int == rules.startingStrikes,
              fields["homeRunsByInning"] as? [Int] == [0], fields["awayRunsByInning"] as? [Int] == [0],
              (fields["bases"] as? [NSNull])?.count == 3,
              ["practice", "clockHasStarted", "openingPitchRecorded", "incompletePrefix", "statisticsIncomplete"].allSatisfy({ fields[$0] as? Bool == false }),
              ["homeOrder", "awayOrder", "homePositions", "awayPositions", "homePitcherID", "awayPitcherID",
               "homeDesignatedHitterID", "awayDesignatedHitterID", "checkpoint", "appleSourceID", "sharedRosterOrigin",
               "historySourceID", "pendingDecision", "clockRunningSince", "publishedScheduleTeamID"].allSatisfy({ fields[$0] == nil || fields[$0] is NSNull }),
              ["entries", "journal", "correctionRevisions", "historyRevisions", "dateRevisions"].allSatisfy({ (fields[$0] as? [Any])?.isEmpty == true }),
              ["batting", "fielding", "pitching"].allSatisfy({ (fields[$0] as? [String: Any])?.isEmpty == true }),
              ["outs", "homeBatterIndex", "awayBatterIndex", "clockElapsedMs", "totalPitches", "cursor", "homeRuns", "awayRuns", "homeHits", "awayHits", "homeErrors", "awayErrors"].allSatisfy({ fields[$0] as? Int == 0 })
        else { return nil }
        let state = GameState(homeTeam: home, awayTeam: away, scheduledInnings: rules.scheduledInnings,
                              homeBattingOrderIDs: [], awayBattingOrderIDs: [], rules: rules)
        var stored = StoredGame(id: id, createdAt: Date(timeIntervalSince1970: Double(game.createdAt) / 1000),
                                updatedAt: Date(timeIntervalSince1970: Double(row.updatedAt) / 1000),
                                scheduledAt: game.date, startedAt: nil, playedTimeZoneID: game.playedTimeZoneID,
                                seasonID: year, ourTeamID: ourID, opponentTeamID: ourID == home.id ? away.id : home.id,
                                isHome: ourID == home.id, rules: rules, lineup: [], status: .scheduled, state: state)
        if game.postgameSharingChoice != nil { stored.postgameTargetConfigured = true }
        stored.scheduleVenue = game.scheduleVenue
        return stored
    }
}
