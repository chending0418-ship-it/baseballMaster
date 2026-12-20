import Foundation
import CryptoKit

/// Only native local Android journals cross this boundary. The projection is used for
/// verification, never as a replacement for executing a command on the iOS engine.
enum AndroidGameReplay {
    typealias Match = AndroidBackupReader.Match
    typealias Member = AndroidBackupReader.Roster.Member
    typealias Failure = HistoryCorrectionError

    private static func date(_ ms: Int) -> Date { Date(timeIntervalSince1970: Double(ms) / 1000) }

    private static func required<T>(_ value: T?) throws -> T {
        guard let value else { throw Failure.invalid("Android 记录缺少必要的球员、守位或判定信息。") }
        return value
    }

    private static func named<T: CaseIterable>(_ type: T.Type, _ name: String?) throws -> T {
        try required(type.allCases.first { String(describing: $0) == name })
    }

    /// Kotlin maps are JSON objects. Reject differently cased keys that collide as UUIDs.
    private static func keyed<T>(_ map: [String: T]) throws -> [UUID: T] {
        var result = [UUID: T]()
        for (key, value) in map {
            let id = try required(UUID(uuidString: key))
            guard result.updateValue(value, forKey: id) == nil else { throw Failure.invalid("比赛中存在重复的球员编号。") }
        }
        return result
    }

    private struct Projection: Decodable {
        let homeOrder, awayOrder: [UUID]?
        let homePositions, awayPositions: [Int: UUID]?
        let homeDesignatedHitterID, awayDesignatedHitterID, homePitcherID, awayPitcherID: UUID?
        let checkpoint: String?
        let journal: [Record]
        let cursor: Int
        let historyRevisions: [Revision]
        let correctionRevisions, dateRevisions: [String]
        let entries: [Entry]
        let inning, outs, strikes, balls, homeBatterIndex, awayBatterIndex, appearancePitches, totalPitches: Int
        let isTop, extraFoulUsed, halfEndedAwaitingDecision, openingPitchRecorded, practice: Bool
        let incompletePrefix, statisticsIncomplete: Bool
        let pitcherInningHistoryIncomplete, scheduledSetupPending: Bool?
        let bases: [UUID?]
        let homeRuns, awayRuns, homeHits, awayHits, homeErrors, awayErrors: Int
        let homeRunsByInning, awayRunsByInning: [Int]
        let batting: [String: BattingLine]
        let pitching: [String: PitchingLine]
        let fielding: [String: FieldingLine]
        let runnerPitcherIDs: [String: UUID]
        let walkResponsiblePitcherID, strikeoutResponsibleBatterID: UUID?
        let unearnedRunnerIDs, automaticRunnerIDs, exitedPlayers: Set<UUID>
        let endReason, dismissedRunLimitHalf, dismissedWalkOffHalf: String?
        let pendingDecision: GameDecision?
        let extraInningConfirmed: Bool
        let tiebreakStartInning: Int?
        let tiebreakRunnerBases: [Base]
        let endedAt, clockRunningSince: Int?
        let clockElapsedMs: Int
        let clockDisplayMode: GameClockDisplayMode

        struct Entry: Decodable {
            let id: UUID
            let kind: String
            let at: Int
            let action, outcome: String?
            let before, after: Situation?
            let followUps: [PlayAction]?
            let playRuling: PlayRuling?
            let earnedRunVersion: Int?
            struct Move: Decodable {
                let playerID: UUID
                let runnerDefense: Decision.Defense?
            }
            let decisions: [Move]

            func matches(_ record: Record) -> Bool {
                let input = record.command
                // The command retains the original hit. The entry shows the result
                // after an interference award or the winning run limits its value.
                var credited = input.outcome
                if input.playRuling?.battingCall == "interferenceAward" { credited = nil }
                else if let bases = input.playRuling?.walkOffBases {
                    guard (1...4).contains(bases) else { return false }
                    credited = ["single", "double", "triple", "homeRun"][bases - 1]
                }
                guard id == record.id, kind == input.kind, at == input.at, action == input.pitch,
                      earnedRunVersion == input.earnedRunVersion, (input.kind != "play" || outcome == credited),
                      playRuling == input.playRuling, (followUps ?? []) == (input.followUps ?? []) else { return false }
                // Android entries contain the final destination after all throws. Credit
                // for a passed ball or caught stealing remains on the initial decision.
                if kind == "runner" {
                    let credits = (input.decisions ?? []).filter { $0.runnerDefense != nil }
                    return decisions.filter { $0.runnerDefense != nil }.count == credits.count && credits.allSatisfy { credit in
                        decisions.contains { $0.playerID == credit.playerID && $0.runnerDefense == credit.runnerDefense }
                    }
                }
                return true
            }
        }
    }

    private struct Revision: Decodable {
        let id: UUID
        let at: Int
        let reason, previousCheckpoint: String
        let previousRecords: [Record]
        let appliedOperationIDs: [UUID]
        let summary: [String]
    }

    private struct Situation: Decodable {
        let inning, balls, strikes, outs, awayScore, homeScore, batterIndex: Int
        let isTop: Bool
        let pitcherID: UUID?
        let bases: [UUID?]

        func matches(_ game: GameState) -> Bool {
            inning == game.inning && isTop == game.isTop && outs == game.outs &&
            balls == game.balls && strikes == game.strikes && awayScore == game.awayScore && homeScore == game.homeScore &&
            batterIndex == (isTop ? game.awayBatterIndex : game.homeBatterIndex) &&
            (pitcherID == nil || pitcherID == game.currentPitcher.id) && bases == gameBases(game)
        }
    }

    private static func gameBases(_ game: GameState) -> [UUID?] {
        Base.allCases.map { game.baseRunners[$0]?.id }
    }

    private struct Record: Decodable {
        struct Credit: Decodable { let playerID: UUID; let count: Int; let note: String }
        struct Ruling: Decodable { let runsBattedIn: Int; let earnedRuns: [String: Int]; let unearnedRunnerIDs: [UUID] }
        let id, batterID: UUID
        let command: Command
        let bases: [UUID?]
        let edited, inserted: Bool
        let additionalErrors: [Credit]
        let statisticsRuling: Ruling?
    }

    private struct Fielding: Decodable {
        let route, assists, putouts: [FieldPosition]
        let errorPosition: FieldPosition?
        let status: BattedBallFielding.Status

        func play() throws -> DefensivePlay? {
            guard route.count <= 50, assists.count <= 50, putouts.count <= 50,
                  status != .recorded || !route.isEmpty else { throw Failure.invalid("无法核对守备路线。") }
            if status != .recorded && route.isEmpty && errorPosition == nil { return nil }
            let notation = errorPosition.map { "E\($0.rawValue)" } ?? route.map { String($0.rawValue) }.joined(separator: "-")
            return DefensivePlay(id: notation, title: "守备路线 \(notation)", notation: notation, assistPositions: assists,
                                 putoutPosition: putouts.last, errorPosition: errorPosition, routePositions: route, putoutPositions: putouts)
        }
    }

    private struct Decision: Decodable {
        struct Defense: Decodable, Equatable {
            let type: String
            let catcherID, receiverID: UUID?
            let target: StealTarget?

            func convert() throws -> RunnerDefenseCredit {
                switch type.split(separator: ".").last {
                case "NoCatcherAssist": return .noCatcherAssist
                case "PassedBall": return .passedBall(catcherID: try required(catcherID))
                case "CaughtStealing": return .caughtStealing(catcherID: try required(catcherID),
                    receiverID: try required(receiverID), target: try required(target))
                default: throw Failure.invalid("无法识别捕手责任。")
                }
            }
        }
        let playerID: UUID
        let origin, destination: Int
        let runnerDefense: Defense?
        let caughtDuringDoubleSteal, scoredBeforeThirdOut: Bool?
        let cause: BattedBallRunnerCause
        let fielding: BattedBallFielding?
        let route: [FieldPosition]
        let errorPosition: FieldPosition?

        func convert(_ game: GameState) throws -> RunnerDecision {
            let from: RunnerOrigin, player: Player, to: RunnerDestination
            if origin == 0 {
                from = .batter
                player = game.currentBatter
            } else {
                let base = try required(Base(rawValue: origin))
                from = .base(base)
                player = try required(game.baseRunners[base])
            }
            guard player.id == playerID else { throw Failure.invalid("原记录的跑者与当时垒况不一致。") }
            switch destination {
            case -1: to = .out
            case 0: to = .hold
            case 4: to = .score
            default: to = .base(try required(Base(rawValue: destination)))
            }
            var result = RunnerDecision(player: player, origin: from, destination: to, defense: try runnerDefense?.convert())
            result.caughtDuringDoubleSteal = caughtDuringDoubleSteal
            result.scoredBeforeThirdOut = scoredBeforeThirdOut
            return result
        }
    }

    private struct Command: Decodable {
        struct Responsibility: Decodable { let fielderID: UUID? }
        struct ScheduleLink: Decodable {}
        let scheduleSnapshot: ScheduleLink?
        let kind, text: String
        let at: Int
        let flag, wasThrown, penaltyApplied: Bool
        let pitch, outcome, runnerKind: String?
        let decisions: [Decision]?
        let observation: BattedBallObservation?
        let fielding: Fielding?
        let timingRunCounts, includesPitch: Bool?
        struct Adjudication: Decodable {
            let previousPlay, plateAppearance, battingCredit, ballStatus: String
            let countsAsAtBat, isFinal: Bool
            let runsBattedIn, earnedRuns: Int
            let errorPlayerID: UUID?
        }
        let adjudication: Adjudication?
        let runnerErrorResponsibility: Responsibility?
        let followUps: [PlayAction]?
        let playRuling: PlayRuling?
        let earnedRunVersion: Int?
        let playerID, replacementID, secondPlayerID, secondReplacementID, designatedHitterID: UUID?
        let position, secondPosition: Int?
        let runnerBases: [Base]
        let homeSide: Bool?
        let order: [UUID]?
        let positions: [Int: UUID]?
        let playerUpdates, benchAdditions: [Member]?
        let lineupReplacements: [String: UUID]?
        let situation: Situation?

        func ball() throws -> BattedBallObservation? {
            var result = observation
            // A Pro observation is either a complete set of runner decisions or
            // absent. Keep ordinary hit advances alongside any special decision.
            let details = (decisions ?? []).map { move -> BattedBallRunnerDetail in
                var defense = move.fielding
                if defense == nil && (!move.route.isEmpty || move.errorPosition != nil) {
                    defense = BattedBallFielding(status: move.route.isEmpty ? .pending : .recorded, route: move.route, errorPosition: move.errorPosition)
                }
                return BattedBallRunnerDetail(playerID: move.playerID, cause: move.cause, fielding: defense)
            }
            if details.contains(where: { $0.cause != .hit || $0.fielding != nil }) {
                if result == nil { result = BattedBallObservation() }
                result?.runnerDetails = details
            }
            guard result?.isValid != false else { throw Failure.invalid("Android 击球观察或跑者守备记录无效。") }
            return result
        }

        var cancelsPrevious: Bool { kind == "adjudication" && adjudication?.previousPlay == "cancel" }

        @MainActor
        func convert(_ worker: GameStore) throws -> HistoryCommand {
            guard scheduleSnapshot == nil else { throw Failure.invalid("比赛含共享赛程资料，请先重新验证权限。") }
            let game = cancelsPrevious ? try required(worker.historyPreviousActionState) : worker.game
            let moves = try decisions?.map { try $0.convert(game) }
            if let moves, Set(moves.map(\.id)).count != moves.count { throw Failure.invalid("同一动作中存在重复跑者。") }
            let action = try pitch.map { try named(PitchAction.self, $0) }
            let result = try outcome.map { try named(PlayOutcome.self, $0) }
            switch kind {
            case "pitch": return .pitch(try required(action))
            case "play":
                let play = try required(result)
                return .play(play, try fielding?.play(), moves ?? worker.suggestedRunnerDecisions(for: play), timingRunCounts)
            case "runner":
                let event = try named(RunnerEventKind.self, runnerKind)
                let responsibility = runnerErrorResponsibility.map { $0.fielderID.map(RunnerErrorResponsibility.fielder) ?? .pending }
                return .runner(event, moves ?? worker.suggestedRunnerEventDecisions(for: event), timingRunCounts, responsibility: responsibility)
            case "illegal": return .illegalPitch(action, wasThrown, result, try fielding?.play(), moves, timingRunCounts, penaltyApplied)
            case "hitByPitch": return .hitByPitch
            case "intentionalWalk": return .intentionalWalk
            case "foulBunt": return .foulBunt
            case "droppedThirdStrike": return .droppedThirdStrike(try required(moves))
            case "pitcher": return .pitcher(try required(playerID))
            case "batter": return .batter(try required(playerID))
            case "pinchRunner": return .pinchRunner(try required(position.flatMap(Base.init(rawValue:))), try required(playerID))
            case "fielder": return .fielder(try required(playerID), try required(replacementID))
            case "position": return .position(try required(playerID), try required(position.flatMap(FieldPosition.init(rawValue:))))
            case "doubleSwitch":
                return .doubleSwitch(try required(playerID), try required(replacementID), try required(position.flatMap(FieldPosition.init(rawValue:))),
                                     try required(secondPlayerID), try required(secondReplacementID), try required(secondPosition.flatMap(FieldPosition.init(rawValue:))))
            case "lineup": return .lineup(try lineup(worker))
            case "swap": return .swapOpeningSides
            case "endHalf": return .endHalf
            case "decision": return .decision(flag)
            case "extraInning": return .extraInning(flag, runnerBases)
            case "enableTB": return .enableTB(runnerBases)
            case "placeTB": return .placeTB(try required(playerID), try position.map { try required(Base(rawValue: $0)) })
            case "skipTB": return .skipTB
            case "finish": return .finish(try named(GameEndReason.self, text.isEmpty ? "scorerDecision" : text), date(at))
            case "reopen": return .reopen(flag)
            case "clock":
                guard ["start", "resume", "pause", "display"].contains(text) else { throw Failure.invalid("未知的计时操作。") }
                return .clock(text == "resume" ? "start" : text, date(at))
            case "suspend": return .finish(.suspended, date(at))
            case "note": return .note(text)
            case "adjudication":
                let ruling = try required(adjudication)
                guard (0...4).contains(ruling.runsBattedIn), (0...4).contains(ruling.earnedRuns) else {
                    throw Failure.invalid("判罚的打点或自责分超出范围。")
                }
                let value = ViolationAdjudication(ballStatus: try named(BallStatus.self, ruling.ballStatus),
                    previousPlayDisposition: try named(PreviousPlayDisposition.self, ruling.previousPlay),
                    plateAppearanceDisposition: try named(PlateAppearanceDisposition.self, ruling.plateAppearance),
                    runnerDecisions: try required(moves), countsAsAtBat: ruling.countsAsAtBat, isFinalRuling: ruling.isFinal,
                    battingCredit: try named(AdjudicationBattingCredit.self, ruling.battingCredit),
                    runsBattedIn: ruling.runsBattedIn, earnedRuns: ruling.earnedRuns, fieldingErrorPlayerID: ruling.errorPlayerID)
                return .adjudication(try named(ViolationKind.self, runnerKind), value)
            case "violation":
                let kind = try named(ViolationKind.self, runnerKind)
                return .violation(kind, moves ?? worker.suggestedViolationDecisions(for: kind))
            case "situation":
                let input = try required(situation)
                guard (1...99).contains(input.inning), (0...3).contains(input.balls), (0...2).contains(input.strikes),
                      (0...2).contains(input.outs), (0...999).contains(input.awayScore), (0...999).contains(input.homeScore),
                      (input.isTop ? game.awayBattingOrderIDs : game.homeBattingOrderIDs).indices.contains(input.batterIndex),
                      input.bases.count == 3 else { throw Failure.invalid("局面更正超出可用范围。") }
                var state = HistorySituation(game)
                state.inning = input.inning
                state.isTop = input.isTop
                state.balls = input.balls
                state.strikes = input.strikes
                state.outs = input.outs
                state.awayScore = input.awayScore
                state.homeScore = input.homeScore
                state.batterIndex = input.batterIndex
                state.pitcherID = input.pitcherID
                state.runners = [:]
                for (base, id) in zip(Base.allCases, input.bases) {
                    if let id { state.runners[base] = try required((input.isTop ? game.awayTeam : game.homeTeam).players.first { $0.id == id }) }
                }
                return .situation(state)
            default: throw Failure.invalid("此操作尚不支持在 iOS 上完整重放。")
            }
        }

        @MainActor
        func lineup(_ worker: GameStore) throws -> HistoryLineup {
            let isHome = try required(homeSide)
            let game = worker.game
            let order = try required(order)
            let positions = try required(positions)
            var line = HistoryLineup(worker.lineupDraft(forHomeTeam: isHome))
            var known = Set((game.homeTeam.players + game.awayTeam.players).map(\.id))
            for addition in benchAdditions ?? [] {
                let player = try required(addition.player())
                guard known.insert(player.id).inserted else { throw Failure.invalid("替补球员编号重复。") }
                line.players.append(player)
            }
            for update in playerUpdates ?? [] {
                var player = try required(update.player())
                let index = try required(line.players.firstIndex { $0.id == player.id })
                player.primaryPosition = line.players[index].primaryPosition
                line.players[index] = player
            }
            let replacements = try keyed(lineupReplacements ?? [:])
            for (outgoing, incoming) in replacements {
                guard let index = line.battingIDs.firstIndex(of: outgoing), order.indices.contains(index),
                      order[index] == incoming, !order.contains(outgoing), !line.battingIDs.contains(incoming) else {
                    throw Failure.invalid("无法核对换人前后的棒次。")
                }
            }
            line.fieldingIDs = try arrange(&line.players, order, positions, designatedHitterID, try required(game.rulesSnapshot))
            let index = isHome ? game.homeBatterIndex : game.awayBatterIndex
            guard line.battingIDs.indices.contains(index) else { throw Failure.invalid("当前打者不在棒次中。") }
            let current = line.battingIDs[index]
            line.anchorID = worker.isPregame ? order.first : (playerID ?? replacements[current] ?? current)
            guard let anchor = line.anchorID, order.contains(anchor) else { throw Failure.invalid("换人后的打者不在棒次中。") }
            line.battingIDs = order
            line.pitcherID = positions[1]
            line.dhID = designatedHitterID
            if isHome != game.isTop {
                line.runners = try line.runners.mapValues { old in
                    guard let incoming = replacements[old.id] else { return old }
                    return try required(line.players.first { $0.id == incoming })
                }
                line.automaticIDs = line.automaticIDs?.map { replacements[$0] ?? $0 }
            }
            line.changes = replacements.keys.sorted(by: { $0.uuidString < $1.uuidString }).compactMap { outgoing in
                guard let previous = line.players.first(where: { $0.id == outgoing }),
                      let incoming = line.players.first(where: { $0.id == replacements[outgoing] }) else { return nil }
                return "\(incoming.compactName) 替换 \(previous.compactName)"
            }
            if line.changes.isEmpty { line.changes = ["调整阵容"] }
            return line
        }
    }

    /// A fielding assignment (1...9, or 10 in slow pitch) is independent of the
    /// batting order. In particular, the pitcher must not replace the actual DH at bat.
    private static func arrange(_ players: inout [Player], _ order: [UUID], _ positions: [Int: UUID],
                                _ dh: UUID?, _ rules: GameRules) throws -> [UUID] {
        let fielders = positions.keys.sorted().compactMap { positions[$0] }
        let roster = Set(players.map(\.id))
        guard !order.isEmpty, Set(order).count == order.count, Set(order).isSubset(of: roster),
              Set(positions.keys) == Set(1...rules.fieldersCount), Set(fielders).count == rules.fieldersCount,
              Set(fielders).isSubset(of: roster), roster.count == players.count else { throw Failure.invalid("棒次、守备阵容或球员编号不完整。") }
        let batting = Set(order)
        let defense = Set(fielders)
        if rules.isSlowPitch {
            guard dh == nil, defense.isSubset(of: batting) else { throw Failure.invalid("慢垒十名守备员须全部在打序中。") }
        } else if let dh {
            let twoWay = rules.twoWayPlayerEnabled && positions[1] == dh && batting == defense
            let separate = !defense.contains(dh) && batting == Set(fielders.dropFirst()).union([dh])
            guard rules.designatedHitterEnabled, twoWay || separate else { throw Failure.invalid("指定打击与当时的守备阵容不符。") }
        } else if batting != defense {
            throw Failure.invalid("九名守备员与棒次不一致。")
        }
        for (number, id) in positions {
            let index = try required(players.firstIndex { $0.id == id })
            players[index].primaryPosition = try required(FieldPosition(rawValue: number))
        }
        return fielders
    }

    private static func opening(_ data: Data, for id: UUID, rules: GameRules) throws -> GameState {
        let start = try JSONDecoder().decode(Match.self, from: data)
        let initial = try JSONDecoder().decode(Projection.self, from: data)
        guard UUID(uuidString: start.id) == id, !start.isFinal, !initial.incompletePrefix, !initial.practice,
              initial.checkpoint == nil, initial.journal.isEmpty, initial.cursor == 0, initial.entries.isEmpty,
              initial.historyRevisions.isEmpty, initial.correctionRevisions.isEmpty, initial.totalPitches == 0,
              var home = start.home.team(), var away = start.away.team(), home.id != away.id,
              Set(home.players.map(\.id)).isDisjoint(with: Set(away.players.map(\.id))) else {
            throw Failure.invalid("缺少完整的赛前检查点或球员身份。")
        }
        var initialRules = try required(start.rules.convert())
        initialRules.recordingMethod = rules.recordingMethod
        guard initialRules == rules else { throw Failure.invalid("赛前规则与当前规则不一致。") }
        let homeOrder = initial.homeOrder ?? home.players.map(\.id)
        let awayOrder = initial.awayOrder ?? away.players.map(\.id)
        let homePositions = initial.homePositions ?? defaults(home, rules)
        let awayPositions = initial.awayPositions ?? defaults(away, rules)
        let homeFielders = try arrange(&home.players, homeOrder, homePositions, initial.homeDesignatedHitterID, rules)
        let awayFielders = try arrange(&away.players, awayOrder, awayPositions, initial.awayDesignatedHitterID, rules)
        var state = GameState(homeTeam: home, awayTeam: away, scheduledInnings: rules.scheduledInnings,
                              homeBattingOrderIDs: homeOrder, awayBattingOrderIDs: awayOrder, rules: rules)
        state.homeFieldingPlayerIDs = homeFielders
        state.awayFieldingPlayerIDs = awayFielders
        state.activeHomePitcherID = homePositions[1]
        state.activeAwayPitcherID = awayPositions[1]
        state.homeDesignatedHitterID = initial.homeDesignatedHitterID
        state.awayDesignatedHitterID = initial.awayDesignatedHitterID
        state.recordsLineupSnapshots = true
        let first = identity(id, "openingAppearance")
        state.currentPlateAppearanceID = first
        state.plateAppearancePitchCount = 0
        state.plateAppearances = [PlateAppearanceIdentity(id: first, inning: 1, isTop: true, batterIDs: [state.currentBatter.id],
                                                        completed: false, interrupted: false, previousSegmentID: nil)]
        try verify(state, initial, start)
        return state
    }

    private static func defaults(_ team: Team, _ rules: GameRules) -> [Int: UUID] {
        Dictionary(uniqueKeysWithValues: team.players.prefix(rules.fieldersCount).enumerated().map { ($0.offset + 1, $0.element.id) })
    }

    @MainActor
    static func restore(_ row: AndroidBackupReader.Device.Match, _ match: Match, _ payload: Data) throws -> StoredGame {
        guard (1...4).contains(row.payloadVersion), row.revision >= 0, row.revision < Int.max - 1,
              row.updatedAt > 0, match.createdAt > 0, let id = UUID(uuidString: row.id),
              let year = match.year, let rules = match.rules.convert(), let ourID = match.ourTeamID.flatMap(UUID.init(uuidString:)),
              let homeID = UUID(uuidString: match.home.id), let awayID = UUID(uuidString: match.away.id),
              homeID != awayID, ourID == homeID || ourID == awayID else {
            throw Failure.invalid("Android 比赛版本、时间、规则或球队编号无法核验。")
        }
        guard match.postgameSharingChoice?.teamID == nil, match.postgameSharingChoice?.teamName == nil,
              let fields = try JSONSerialization.jsonObject(with: payload) as? [String: Any],
              ["sharedRosterOrigin", "historySourceID", "appleSourceID", "publishedScheduleTeamID"].allSatisfy({
                  fields[$0] == nil || fields[$0] is NSNull
              }) else { throw Failure.invalid("此比赛有关联的共享身份或外部来源，不能转成本机比赛。") }
        let source = try JSONDecoder().decode(Projection.self, from: payload)
        guard !source.practice, !source.incompletePrefix, !source.statisticsIncomplete,
              source.pitcherInningHistoryIncomplete != true, source.scheduledSetupPending != true,
              source.cursor == source.journal.count, source.correctionRevisions.count == source.historyRevisions.count,
              source.clockElapsedMs >= 0, source.dateRevisions.isEmpty,
              Set(source.historyRevisions.map(\.id)).count == source.historyRevisions.count else {
            throw Failure.invalid("比赛含练习记录、未重做的操作、时间更正或缺失的历史，无法完整恢复。")
        }
        let initial = try opening(source.checkpoint.map { Data($0.utf8) } ?? payload, for: id, rules: rules)
        let otherID = ourID == homeID ? awayID : homeID
        var stored = StoredGame(id: id, createdAt: date(match.createdAt), updatedAt: date(row.updatedAt),
            scheduledAt: match.scheduledAt.map(date), startedAt: match.startedAt.map(date), playedAt: match.playedAt.map(date),
            playedTimeZoneID: match.playedTimeZoneID, seasonID: year, ourTeamID: ourID, opponentTeamID: otherID,
            isHome: ourID == homeID, rules: rules, lineup: initial.startingAssignments(for: ourID, rules: rules),
            secondaryLineup: initial.startingAssignments(for: otherID, rules: rules), status: .ongoing, state: initial)
        stored.scheduleVenue = match.scheduleVenue
        if match.postgameSharingChoice != nil { stored.postgameTargetConfigured = true }
        if match.isScheduled {
            // MatchFactory.create(scheduledAt:) is a fully configured v4 game. No
            // clock, score, prior command or inferred player assignment may leak in.
            guard row.payloadVersion == 4, row.revision == 0, !match.isFinal,
                  match.startedAt == nil, match.playedAt == nil, (match.scheduledAt ?? 0) > 0,
                  source.checkpoint == nil, !source.openingPitchRecorded,
                  source.clockElapsedMs == 0, source.clockRunningSince == nil,
                  fields["clockHasStarted"] as? Bool == false, fields["correctionBoundary"] as? Int == 0,
                  (fields["pitcherInnings"] as? [String: Any])?.isEmpty == true,
                  (fields["tiebreakPlacementKeys"] as? [Any])?.isEmpty == true,
                  source.batting.isEmpty, source.pitching.isEmpty, source.fielding.isEmpty,
                  source.runnerPitcherIDs.isEmpty, source.unearnedRunnerIDs.isEmpty,
                  source.homeOrder != nil, source.awayOrder != nil, source.homePositions != nil, source.awayPositions != nil,
                  source.homePitcherID != nil, source.awayPitcherID != nil,
                  !rules.separateDesignatedHitter || (source.homeDesignatedHitterID != nil && source.awayDesignatedHitterID != nil),
                  source.homeRunsByInning.count == rules.scheduledInnings,
                  source.awayRunsByInning.count == rules.scheduledInnings else {
                throw Failure.invalid("此赛程缺少完整先发阵容，或已含开赛、计时或比赛记录。")
            }
            stored.status = .scheduled
            stored.state.currentPlateAppearanceID = nil
            stored.state.plateAppearances = nil
            stored.state.plateAppearancePitchCount = nil
            stored.state.clockDisplayMode = source.clockDisplayMode
            return stored
        }
        var revisions: [GameCorrectionRevision] = []
        var editedAt = [UUID: Date]()
        for (index, revision) in source.historyRevisions.enumerated() {
            let next = index + 1 < source.historyRevisions.count ? source.historyRevisions[index + 1].previousRecords : source.journal
            let appliedIDs = next.prefix(revision.appliedOperationIDs.count).map(\.id)
            guard Set(appliedIDs) == Set(revision.appliedOperationIDs) else { throw Failure.invalid("改判后的操作编号与后续历史不一致。") }
            let previous = try opening(Data(revision.previousCheckpoint.utf8), for: id, rules: rules)
            let prior = try replay(stored, initial: previous, records: revision.previousRecords, entries: nil, editedAt: editedAt)
            let journal = try required(prior.historyJournal)
            guard !revision.reason.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, revision.at > 0,
                  Set(revision.appliedOperationIDs).count == revision.appliedOperationIDs.count else {
                throw Failure.invalid("更正记录缺少原因、时间或有效的操作编号。")
            }
            revisions.append(GameCorrectionRevision(id: revision.id, date: date(revision.at), reason: revision.reason,
                previousJournal: journal, appliedOperationIDs: appliedIDs, summary: revision.summary))
            for applied in revision.appliedOperationIDs { editedAt[applied] = date(revision.at) }
        }
        var state = try replay(stored, initial: initial, records: source.journal, entries: source.entries, editedAt: editedAt)
        try verify(state, source, match)
        state.correctionRevisions = revisions.isEmpty ? nil : revisions
        state.clockElapsedSeconds = Double(source.clockElapsedMs) / 1000
        state.clockRunningSince = source.clockRunningSince.map(date)
        state.clockDisplayMode = source.clockDisplayMode
        state.endedAt = source.endedAt.map(date)
        stored.state = state
        stored.revision = row.revision
        stored.status = state.isFinal ? .completed : .ongoing
        stored.openingPitchRecorded = source.openingPitchRecorded
        return stored
    }

    /// Android stores a UUID for each command, but not for each iOS plate appearance
    /// and additional error credit. Derive those once so re-import stays idempotent.
    private static func identity(_ id: UUID, _ role: String) -> UUID {
        let digest = Array(SHA256.hash(data: Data((id.uuidString + role).utf8)).prefix(16))
        return UUID(uuid: (digest[0],digest[1],digest[2],digest[3],digest[4],digest[5],digest[6],digest[7],
                           digest[8],digest[9],digest[10],digest[11],digest[12],digest[13],digest[14],digest[15]))
    }

    /// A cancellation starts from the prefix before its predecessor. Both commands
    /// remain in the journal, but only the surviving entries appear on the scorecard.
    /// Walking backwards also handles a second cancellation restoring the first play.
    private static func checkedEntries(_ records: [Record], _ entries: [Projection.Entry]?) throws -> [UUID: Projection.Entry] {
        guard Set(records.map(\.id)).count == records.count, records.first?.command.cancelsPrevious != true else {
            throw Failure.invalid("操作编号重复或没有可取消的上一条结果。")
        }
        guard let entries else { return [:] }
        var result = [UUID: Projection.Entry]()
        var index = records.count - 1
        for entry in entries.reversed() {
            guard index >= 0, entry.matches(records[index]) else {
                throw Failure.invalid("Android 事件与对应操作不一致。")
            }
            result[entry.id] = entry
            index -= records[index].command.cancelsPrevious ? 2 : 1
        }
        guard index == -1 else { throw Failure.invalid("Android 操作缺少对应事件。") }
        return result
    }

    @MainActor
    private static func replay(_ stored: StoredGame, initial: GameState, records: [Record],
                               entries: [Projection.Entry]?, editedAt: [UUID: Date]) throws -> GameState {
        let byID = try checkedEntries(records, entries)
        let worker = GameStore(persistenceURL: nil).historyWorker(stored, state: initial)
        var journal = HistoryJournal(checkpoint: try initial.historyData(), operations: [])
        var aliases = [UUID: UUID]()
        for (index, record) in records.enumerated() {
            let before = worker.game
            let input = record.command
            let entry = byID[record.id]
            // Android records the command context before cancellation and the
            // actual scorer's entry after restoring the previous runners.
            let effective = input.cancelsPrevious ? try required(worker.historyPreviousActionState) : before
            guard input.at > 0, record.batterID == before.currentBatter.id, record.bases == gameBases(before),
                  entry?.before?.matches(effective) != false else {
                throw Failure.invalid("第 \(index + 1) 条操作与原记录的局面或编号不一致。")
            }
            var op = HistoryOperation(command: try input.convert(worker), before: before, timestamp: date(input.at), inserted: record.inserted)
            op.id = record.id
            op.edited = record.edited
            if op.inserted || op.edited { op.correctedAt = editedAt[op.id] ?? op.timestamp }
            op.battedBall = try input.ball()
            op.followUps = input.followUps
            op.playRuling = input.playRuling
            op.earnedRunVersion = input.earnedRunVersion
            if input.kind == "runner", let pitch = input.pitch, input.includesPitch == true || input.followUps?.isEmpty == false {
                op.runnerPitch = try named(PitchAction.self, pitch)
            }
            for (offset, credit) in record.additionalErrors.enumerated() {
                guard (1...99).contains(credit.count) else { throw Failure.invalid("补记失误次数无效。") }
                op.errors.append(HistoryErrorCredit(id: identity(op.id, "credit\(offset)"), playerID: credit.playerID,
                                                    count: credit.count, note: credit.note))
            }
            if let ruling = record.statisticsRuling {
                guard (0...4).contains(ruling.runsBattedIn), ruling.earnedRuns.values.allSatisfy({ (0...4).contains($0) }) else {
                    throw Failure.invalid("打点或自责分的改判超出范围。")
                }
                op.statisticsRuling = HistoryStatisticsRuling(runsBattedIn: ruling.runsBattedIn, earnedRuns: try keyed(ruling.earnedRuns),
                                                             unearnedRunnerIDs: ruling.unearnedRunnerIDs)
            }
            worker.historyReplayDate = op.timestamp
            worker.actionErrorMessage = nil
            try worker.executeHistoryCommand(op.command, context: op.context, aliases: &aliases, observation: op.battedBall,
                                             followUps: op.followUps ?? [], runnerPitch: op.runnerPitch, playRuling: op.playRuling, earnedRunVersion: op.earnedRunVersion)
            if let message = worker.actionErrorMessage { throw Failure.invalid(message) }
            let eventOffset = zip(before.scoringEvents ?? [], worker.game.scoringEvents ?? []).prefix { $0.id == $1.id }.count
            let logOffset = zip(before.playLog, worker.game.playLog).prefix { $0.id == $1.id }.count
            try worker.applyHistoryErrors(op.errors, context: op.context, aliases: aliases, fieldingState: before)
            try worker.applyHistoryStatistics(op, before: before)
            worker.preserveHistoryIdentities(op, eventOffset: eventOffset, logOffset: logOffset, previousAppearance: before.currentPlateAppearanceID)
            let events = (worker.game.scoringEvents ?? []).dropFirst(eventOffset)
            op.title = events.last?.title ?? op.title
            op.eventIDs = events.map(\.id)
            op.logIDs = worker.game.playLog.dropFirst(logOffset).map(\.id)
            op.nextAppearanceID = worker.game.currentPlateAppearanceID
            if op.battedBall != nil { op.battedBall = try required(events.first { $0.category == .battedBall }?.battedBall) }
            guard entry?.after?.matches(worker.game) != false else { throw Failure.invalid("第 \(index + 1) 条操作重放后与 Android 局面不符。") }
            journal.operations.append(op)
        }
        var game = worker.game
        game.historyJournal = journal
        return game
    }

    private static func sameTime(_ value: Date?, _ milliseconds: Int?) -> Bool {
        guard let value, let milliseconds else { return value == nil && milliseconds == nil }
        return abs(value.timeIntervalSince(date(milliseconds))) < 0.001001
    }

    /// Android's projection of an Apple game stores millisecond dates, explicit rule
    /// defaults, and generated jersey labels. The linked Apple journal is authoritative,
    /// but only when it and the Android projection still describe the same game.
    static func verifySource(_ stored: StoredGame, _ match: Match, _ payload: Data) throws {
        let source = try JSONDecoder().decode(Projection.self, from: payload)
        let mismatch = Failure.invalid("Android 比赛与随附的 Apple 来源记录不符。")
        var rules = stored.rules
        rules.mode = rules.gameMode
        rules.initialBalls = rules.startingBalls
        rules.initialStrikes = rules.startingStrikes
        rules.coachPitchLimit = rules.coachPitchLimit ?? 6
        rules.twoStrikeFoulPolicy = rules.twoStrikeFoulPolicy ?? .oneExtraFoul
        rules.competitionFormat = rules.isTimeGame ? .timed : .innings
        rules.recordingMethod = rules.effectiveRecordingMethod
        rules.usesDesignatedHitter = rules.usesDesignatedHitter ?? false
        rules.allowsTwoWayPlayer = rules.allowsTwoWayPlayer ?? false
        rules.rulesVersion = nil
        guard UUID(uuidString: match.id) == stored.id, match.ourTeamID.flatMap(UUID.init(uuidString:)) == stored.ourTeamID,
              sameTime(stored.createdAt, match.createdAt), sameTime(stored.startedAt, match.startedAt),
              sameTime(stored.scheduledAt, match.scheduledAt), sameTime(stored.playedAt, match.playedAt),
              match.isScheduled == (stored.status == .scheduled), match.isFinal == (stored.status == .completed),
              match.rules.convert() == rules, !source.practice, !source.incompletePrefix,
              source.cursor == source.journal.count,
              source.historyRevisions.count == (stored.state.correctionRevisions?.count ?? 0) else { throw mismatch }

        _ = try checkedEntries(source.journal, source.entries)
        func compare(_ records: [Record], _ journal: HistoryJournal?) throws {
            let operations = journal?.operations ?? []
            guard journal?.legacyPrefix != true, operations.count == records.count else { throw mismatch }
            for (record, op) in zip(records, operations) {
                let context = op.context
                let order = context.isTop ? context.awayOrder : context.homeOrder
                // The Apple finish command records the effective game end, which
                // can precede the time the operator entered it. Android stores
                // that effective time (AppleReplayPrototype), not the journal stamp.
                let commandDate: Date
                if case .finish(let reason, let effective) = op.command {
                    guard record.command.kind == (reason == .suspended ? "suspend" : "finish"),
                          record.command.text == String(describing: reason) else { throw mismatch }
                    commandDate = effective
                } else {
                    commandDate = op.timestamp
                }
                guard record.id == op.id, record.edited == op.edited, record.inserted == op.inserted,
                      sameTime(commandDate, record.command.at),
                      order.indices.contains(context.batterIndex), order[context.batterIndex] == record.batterID,
                      record.bases == Base.allCases.map({ context.runners[$0] }),
                      record.command.playRuling == op.playRuling, record.command.earnedRunVersion == op.earnedRunVersion,
                      (record.command.followUps ?? []) == (op.followUps ?? []) else { throw mismatch }
                if record.command.cancelsPrevious {
                    guard case .adjudication(_, let award) = op.command, award.previousPlayDisposition == .cancel else { throw mismatch }
                }
                switch op.command {
                case .adjudication(_, let award):
                    guard record.command.kind == "adjudication",
                          record.command.adjudication?.previousPlay == String(describing: award.previousPlayDisposition) else { throw mismatch }
                case .pitch(let pitch):
                    guard record.command.kind == "pitch", record.command.pitch == String(describing: pitch) else { throw mismatch }
                case .play(let outcome, _, _, _):
                    guard record.command.kind == "play", record.command.outcome == String(describing: outcome) else { throw mismatch }
                case .runner(let kind, _, _, _):
                    guard record.command.kind == "runner", record.command.runnerKind == String(describing: kind),
                          record.command.pitch == op.runnerPitch.map({ String(describing: $0) }) else { throw mismatch }
                default: break
                }
            }
        }
        try compare(source.journal, stored.state.historyJournal)
        for (revision, original) in zip(source.historyRevisions, stored.state.correctionRevisions ?? []) {
            guard revision.id == original.id, revision.reason == original.reason, sameTime(original.date, revision.at),
                  Set(revision.appliedOperationIDs) == Set(original.appliedOperationIDs) else { throw mismatch }
            try compare(revision.previousRecords, original.previousJournal)
        }
        var state = stored.state
        state.rulesSnapshot = stored.rules
        try verify(state, source, match)
    }

    private static func verify(_ state: GameState, _ source: Projection, _ match: Match) throws {
        guard state.inning == source.inning, state.isTop == source.isTop, state.strikes == source.strikes,
              state.balls == source.balls, state.outs == source.outs, (state.extraFoulUsed ?? false) == source.extraFoulUsed,
              state.homeBatterIndex == source.homeBatterIndex, state.awayBatterIndex == source.awayBatterIndex,
              gameBases(state) == source.bases, (state.plateAppearancePitchCount ?? 0) == source.appearancePitches,
              state.awayScore == source.awayRuns, state.homeScore == source.homeRuns,
              state.awayHits == source.awayHits, state.homeHits == source.homeHits,
              state.awayErrors == source.awayErrors, state.homeErrors == source.homeErrors,
              trimmed(state.awayRunsByInning) == trimmed(source.awayRunsByInning),
              trimmed(state.homeRunsByInning) == trimmed(source.homeRunsByInning) else {
            throw Failure.invalid("重放后的局面、逐局比分或球数与 Android 不同。")
        }
        guard state.isFinal == match.isFinal, (source.endedAt != nil) == match.isFinal,
              source.clockRunningSince == nil || !match.isFinal,
              sameTime(state.endedAt, source.endedAt), state.endReason.map({ String(describing: $0) }) == source.endReason,
              state.pendingDecision == source.pendingDecision, (state.halfEndedAwaitingDecision ?? false) == source.halfEndedAwaitingDecision,
              (state.extraInningConfirmed ?? false) == source.extraInningConfirmed, state.tiebreakStartInning == source.tiebreakStartInning,
              (state.tiebreakRunnerBases ?? [.second]) == source.tiebreakRunnerBases,
              state.dismissedRunLimitHalf == source.dismissedRunLimitHalf, state.dismissedWalkOffHalf == source.dismissedWalkOffHalf else {
            throw Failure.invalid("重放后的终场状态、延长赛或待确认决定与 Android 不同。")
        }
        let rules = try required(state.rulesSnapshot)
        for home in [true, false] {
            let team = home ? state.homeTeam : state.awayTeam
            let order = home ? state.homeBattingOrderIDs : state.awayBattingOrderIDs
            let fielders = Set((home ? state.homeFieldingPlayerIDs : state.awayFieldingPlayerIDs) ?? order)
            let pitcher = home ? state.activeHomePitcherID : state.activeAwayPitcherID
            let dh = home ? state.homeDesignatedHitterID : state.awayDesignatedHitterID
            let roster = try required((home ? match.home : match.away).team())
            let positions = (home ? source.homePositions : source.awayPositions) ?? defaults(roster, rules)
            guard team.id == roster.id, team.name == roster.name, team.players.count == roster.players.count,
                  team.players.allSatisfy({ player in
                      guard var expected = roster.players.first(where: { $0.id == player.id }) else { return false }
                      expected.primaryPosition = player.primaryPosition
                      if player.jerseyNumbers == nil && expected.numberTexts == player.numberTexts { expected.jerseyNumbers = nil }
                      return player == expected
                  }), order == ((home ? source.homeOrder : source.awayOrder) ?? roster.players.map(\.id)),
                  dh == (home ? source.homeDesignatedHitterID : source.awayDesignatedHitterID),
                  pitcher == ((home ? source.homePitcherID : source.awayPitcherID) ?? positions[1]),
                  Set(positions.values) == fielders, positions.count == fielders.count,
                  positions.allSatisfy({ position, id in team.players.first(where: { $0.id == id })?.primaryPosition.rawValue == position }) else {
                throw Failure.invalid("重放后的球员、棒次、投手或守位与 Android 不同。")
            }
        }
        let owners = try keyed(source.runnerPitcherIDs)
        let runners = Set(source.bases.compactMap { $0 })
        guard runners.allSatisfy({ state.runnerPitcherIDs?[$0] == owners[$0] }),
              Set(state.unearnedRunnerIDs ?? []).intersection(runners) == source.unearnedRunnerIDs.intersection(runners),
              Set(state.automaticRunnerIDs ?? []) == source.automaticRunnerIDs,
              Set((state.homeExitedPlayerIDs ?? []) + (state.awayExitedPlayerIDs ?? [])) == source.exitedPlayers,
              state.walkResponsiblePitcherID == source.walkResponsiblePitcherID,
              state.strikeoutResponsibleBatterID == source.strikeoutResponsibleBatterID else {
            throw Failure.invalid("跑者、投手责任或退场记录与 Android 不同。")
        }
        let batting = try keyed(source.batting), pitching = try keyed(source.pitching), fielding = try keyed(source.fielding)
        guard state.batting.filter({ $0.value != BattingLine() }) == batting.filter({ $0.value != BattingLine() }),
              state.pitching.filter({ $0.value != PitchingLine() }) == pitching.filter({ $0.value != PitchingLine() }),
              state.fielding.filter({ $0.value != FieldingLine() }) == fielding.filter({ $0.value != FieldingLine() }),
              rules.gameMode == .coachPitch || state.pitching.values.reduce(0, { $0 + $1.pitches }) == source.totalPitches else {
            throw Failure.invalid("重放后的打击、投球或守备统计与 Android 不同。")
        }
    }

    private static func trimmed(_ scores: [Int]) -> [Int] {
        Array(scores.prefix((scores.lastIndex(where: { $0 != 0 }) ?? -1) + 1))
    }
}
