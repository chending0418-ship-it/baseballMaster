import Foundation

/// Keep the play as observed in HistoryCommand.play. Only the adjudicated
/// result below changes runners and credits. In particular a dead-ball award
/// starts at the reference bases, never at the end of the recorded action.
enum BattingCall: String, CaseIterable, Identifiable {
    case groundDoublePlay, doublePlayWide, doublePlayDrop, sacrificeError
    case awardAtPitch, awardAtThrow, awardAllAdvanced
    case interferencePlay, interferenceAward

    var id: String { rawValue }
    var title: String {
        switch self {
        case .groundDoublePlay: "滚地封杀双杀"
        case .doublePlayWide: "封杀后转传偏出，未多进垒"
        case .doublePlayDrop: "封杀后漏接，本可完成双杀"
        case .sacrificeError: "牺牲成立，打者因失误安全"
        case .awardAtPitch: "内野第一传出界，按投球时判垒"
        case .awardAtThrow: "后续传球出界，按出手时判垒"
        case .awardAllAdvanced: "内野第一传出界，全员已推进"
        case .interferencePlay: "捕手干扰，保留击球结果"
        case .interferenceAward: "接受捕手干扰判罚"
        }
    }
    var throwAward: Bool { [.awardAtPitch, .awardAtThrow, .awardAllAdvanced].contains(self) }
    var incompleteDoublePlay: Bool { self == .doublePlayDrop || self == .doublePlayWide }
    var replacesDefense: Bool { throwAward || incompleteDoublePlay || self == .sacrificeError || self == .interferenceAward }

    func available(for outcome: PlayOutcome, game: GameState) -> Bool {
        guard (game.rulesSnapshot?.gameMode ?? .standard) == .standard else { return false }
        switch self {
        case .groundDoublePlay: return outcome == .doublePlay
        case .doublePlayDrop, .doublePlayWide:
            return outcome == .fieldersChoice && game.outs < 2 && game.baseRunners[.first] != nil
        case .sacrificeError: return outcome == .sacrificeBunt || outcome == .sacrificeFly
        case .awardAtPitch, .awardAtThrow, .awardAllAdvanced:
            return [.single, .double, .triple, .error].contains(outcome)
        case .interferencePlay, .interferenceAward:
            return ![.pendingOut, .pending, .other].contains(outcome)
        }
    }
}

enum BattingThirdOut: String, CaseIterable, Identifiable {
    case force, beforeFirst, tag, appealForce, appealMiss, appealEarly
    var id: String { rawValue }
    var title: String {
        switch self {
        case .force: "封杀"
        case .beforeFirst: "击跑员未到一垒即出局"
        case .tag: "触杀（含封杀已解除）"
        case .appealForce: "申诉成立，属于封杀"
        case .appealMiss: "申诉成立，漏踩垒"
        case .appealEarly: "申诉成立，提前离垒"
        }
    }
    var appeal: Bool { [.appealForce, .appealMiss, .appealEarly].contains(self) }
    var cancelsAll: Bool { [.force, .beforeFirst, .appealForce].contains(self) }
}

extension PlayRuling {
    var battingDecision: BattingCall? { battingCall.flatMap(BattingCall.init(rawValue:)) }
    var thirdDecision: BattingThirdOut? { thirdOut.flatMap(BattingThirdOut.init(rawValue:)) }

    func awarded(_ decisions: [RunnerDecision]) -> [RunnerDecision] {
        guard let call = battingDecision else { return decisions }
        if call == .interferenceAward, decisions.allSatisfy({ $0.arrivalNumber > $0.originNumber }) { return decisions }
        return decisions.map { decision in
            var move = decision
            let origin = move.originNumber
            if call == .interferenceAward {
                let forced = (0..<origin).allSatisfy { base in decisions.contains { $0.originNumber == base } }
                move.destination = forced ? (Base(rawValue: origin + 1).map(RunnerDestination.base) ?? .score) : .hold
            } else if call.throwAward {
                let atThrow = battingAtThrow.flatMap { $0.indices.contains(origin) ? $0[origin] : nil }
                let start = call == .awardAtPitch ? origin : (atThrow ?? origin)
                if (0...4).contains(start) {
                    move.destination = Base(rawValue: start + 2).map(RunnerDestination.base) ?? .score
                }
            }
            return move
        }
    }

    func battingDefense(replacing play: DefensivePlay?) -> DefensivePlay? {
        guard let call = battingDecision, call.replacesDefense else { return play }
        let route = (battingRoute ?? []).compactMap(FieldPosition.init(rawValue:))
        let error = battingError.flatMap(FieldPosition.init(rawValue:))
        let assists = call == .doublePlayDrop ? Array(route.prefix(2)) : call == .doublePlayWide ? Array(route.prefix(1)) : []
        let putout = call.incompleteDoublePlay ? route.dropFirst().first : nil
        let notation = call == .interferenceAward ? "CI" : call.incompleteDoublePlay ? "FC" : error.map { "E\($0.rawValue)" } ?? ""
        return DefensivePlay(id: call.rawValue, title: call.title, notation: notation,
                             assistPositions: assists, putoutPosition: putout,
                             errorPosition: error, routePositions: route)
    }

    var battingExplanation: String {
        var parts = [String]()
        if let call = battingDecision {
            var text = call.title
            if let route = battingRoute, !route.isEmpty {
                text += " " + route.map(String.init).joined(separator: "→")
            }
            if let battingError { text += "（E\(battingError)）" }
            if call.throwAward { text += "，死球，判给两垒" }
            parts.append(text)
        }
        if let third = thirdDecision {
            var text = "有效第三出局为" + third.title
            if let origin = appealOrigin, let target = appealBase {
                text += "（" + (Base(rawValue: origin).map { $0.title + "跑者" } ?? "击跑员")
                    + "，" + (Base(rawValue: target)?.title ?? "本垒") + "）"
            }
            parts.append(text)
        }
        if let bases = walkOffBases {
            parts.append(bases == 4 ? "再见本垒打，合法得分均计" : "再见安打，计至致胜分")
        }
        return parts.joined(separator: "；")
    }
}

struct BattingRuling {
    struct Invalid: Error { let message: String }
    var ruling: PlayRuling?
    var decisions: [RunnerDecision]
    var credited: PlayOutcome
    var interference: Bool { ruling?.battingDecision == .interferenceAward }
    var dead: Bool { interference || ruling?.battingDecision?.throwAward == true }
    var noRBI: Bool {
        let call = ruling?.battingDecision
        return call == .doublePlayDrop || call == .groundDoublePlay
    }
    var unearnedBatter: Bool {
        interference || credited == .error || ruling?.battingDecision == .sacrificeError
            || ruling?.battingDecision == .doublePlayDrop
    }

    static func winningRunNumber(game: GameState) -> Int? {
        let rules = game.rulesSnapshot ?? GameRules(scheduledInnings: game.scheduledInnings)
        guard rules.gameMode == .standard, !game.isTop,
              let regulation = rules.regulationInnings, game.inning >= regulation,
              game.dismissedWalkOffHalf != "\(game.inning)-bottom",
              game.homeScore <= game.awayScore else { return nil }
        return game.awayScore - game.homeScore + 1
    }

    /// With two already out, a catch or retirement of the batter before
    /// first cannot be made a time play by selecting "tag". This excludes
    /// a batter who reached on a hit and was then tagged trying for another base.
    static func batterRetirementEndsHalf(game: GameState, outcome: PlayOutcome, decisions: [RunnerDecision]) -> Bool {
        game.outs == 2 && [.groundOut, .flyOut, .lineOut, .foulFlyOut].contains(outcome)
            && decisions.contains { $0.origin == .batter && $0.destination == .out }
    }

    static func needsTiming(_ playRuling: PlayRuling?, game: GameState, outcome: PlayOutcome,
                            decisions: [RunnerDecision], fallback: Bool) -> Bool {
        guard playRuling?.battingDecision != .interferenceAward,
              !batterRetirementEndsHalf(game: game, outcome: outcome, decisions: decisions) else { return false }
        guard let third = playRuling?.thirdDecision else { return fallback }
        guard !third.cancelsAll, !((playRuling?.appealOrigin == 0) && (playRuling?.appealBase == 1)),
              game.outs + decisions.filter({ $0.destination == .out }).count == 3 else { return false }
        return decisions.contains { $0.destination == .score && $0.originNumber > (playRuling?.appealOrigin ?? -1) }
    }

    init(game: GameState, outcome: PlayOutcome, initial: [RunnerDecision], final: [RunnerDecision],
         input: PlayRuling?, defense: DefensivePlay?, observation: BattedBallObservation?,
         fielders: [Player], hasFollowUps: Bool, legacyReplay: Bool, needsTiming: Bool,
         timing: Bool?, remainingRuns: Int) throws {
        var facts = input ?? PlayRuling()
        let playerPositions = Set(fielders.map { $0.primaryPosition.rawValue })
        func require(_ ok: Bool, _ message: String) throws {
            if !ok { throw Invalid(message: message) }
        }
        let hitValue = [PlayOutcome.single: 1, .double: 2, .triple: 3, .homeRun: 4][outcome]
        if let input {
            try require(input.supports(.play(outcome, defense, initial, timing))
                        && (game.rulesSnapshot?.gameMode ?? .standard) == .standard,
                        "该判定与本球记录或比赛规则不符。")
            if let bases = input.walkOffBases {
                try require((1...4).contains(bases) && bases <= (hitValue ?? 0),
                            "再见安打的垒数与击球结果不符。")
            }
        }
        if !legacyReplay, facts.battingCall == nil, outcome == .doublePlay, final.contains(where: { $0.destination == .score }),
           facts.thirdDecision == nil || facts.thirdDecision == .force,
           (game.rulesSnapshot?.gameMode ?? .standard) == .standard,
           [.ground, .hardGround, .unknown].contains(observation?.type ?? .unknown) {
            facts.battingCall = BattingCall.groundDoublePlay.rawValue
        }
        if facts.battingDecision == .interferenceAward {
            try require(facts.battingError == nil || facts.battingError == 2, "请核对干扰责任人。")
        }
        if facts.battingDecision == .interferenceAward, final.allSatisfy({ $0.arrivalNumber > $0.originNumber }) {
            facts.battingCall = BattingCall.interferencePlay.rawValue
            facts.battingError = nil
        }
        let call = facts.battingDecision
        let third = facts.thirdDecision
        try require(facts.battingCall == nil || call?.available(for: outcome, game: game) == true, "请核对本球结果和适用的判罚。")
        try require(facts.thirdOut == nil || third != nil, "请重新选择第三出局原因。")
        let route = facts.battingRoute ?? []
        let error = facts.battingError
        try require(route.count <= 50 && Set(route).isSubset(of: playerPositions)
                    && (error.map(playerPositions.contains) ?? true), "请核对当前守备员。")
        if call?.replacesDefense == true {
            try require(!hasFollowUps, "请先移除与裁决重复的后续处理。")
            try require(observation?.runnerDetails?.contains(where: { $0.cause == .error || $0.fielding?.errorPosition != nil }) != true,
                        "请在本球裁决中记录失误，不要再按跑者重复记失误。")
        } else {
            try require(route.isEmpty && error == nil, "本球没有对应的传接或失误判定。")
        }
        if call != .awardAtThrow && call != .awardAllAdvanced {
            try require(facts.battingAtThrow == nil, "请清除不适用的出手时垒位。")
        }
        let outs = final.filter { $0.destination == .out }
        let batter = final.first { $0.origin == .batter }
        switch call {
        case .doublePlayDrop, .doublePlayWide:
            try require(route.count == 3 && route[0] != route[1] && route[1] != route[2]
                        && error == (call == .doublePlayDrop ? route.last : nil), "请核对发起人、封杀接球人和一垒接应人。")
            try require(outs.count == 1 && outs.first?.originNumber == 1 && batter?.arrivalNumber == 1
                        && final.allSatisfy { $0.arrivalNumber <= $0.originNumber + 1 },
                        "只记原一垒跑者被封杀，打者到一垒。其他进垒请另核对。")
        case .groundDoublePlay:
            try require(outs.count == 2, "请核对双杀的两名出局者。")
        case .sacrificeError:
            try require(error != nil && batter?.arrivalNumber == 1 && final.contains(where: \.advances),
                        "请确认牺牲成立、打者因失误安全到一垒，并指定责任人。")
        case .interferenceAward:
            try require(route.isEmpty && playerPositions.contains(2) && (error == nil || error == 2),
                        "请核对场上捕手。")
            facts.battingError = 2
        case .awardAtPitch, .awardAtThrow, .awardAllAdvanced:
            try require(error != nil && route.last == error && outs.isEmpty, "请确认出界传球人及未出局跑者。")
            if call != .awardAtThrow {
                try require((1...6).contains(error ?? 0), "第一传须为内野手传球。")
            }
            if call != .awardAtPitch {
                let bases = facts.battingAtThrow ?? []
                try require(bases.count == 4, "请核对每位跑者在传球出手时所在的垒位。")
                var previous = -1
                for origin in 0...3 {
                    let base = bases[origin]
                    guard final.contains(where: { $0.originNumber == origin }) else {
                        try require(base == -1, "出手垒位与本球跑者不一致。")
                        continue
                    }
                    try require((origin...4).contains(base) && (base > previous || base == 4),
                                "出手时垒位不符，跑者不能重垒或超越。")
                    try require(call != .awardAllAdvanced || base > origin, "须包括击跑员在内的所有人都已推进。")
                    previous = base
                }
            }
        default: break
        }
        if !legacyReplay || input != nil, call != .interferenceAward {
            if outcome == .sacrificeFly || outcome == .sacrificeBunt {
                try require(batter?.destination == .out || call == .sacrificeError, "打者安全时请确认牺牲成立并记录失误。")
                if outcome == .sacrificeFly {
                    try require(final.contains { $0.originNumber >= 2 && $0.destination == .score },
                                "牺牲高飞须有二垒或三垒跑者合法得分。")
                }
            }
        }
        let adjudicated = facts.awarded(final)
        if call?.throwAward == true {
            try require(zip(final, adjudicated).allSatisfy { $0.arrivalNumber <= $1.arrivalNumber },
                        "判垒结果不能退回原击球已到达的垒位之前。")
        }
        let reachesThirdOut = game.outs + outs.count == 3 && call != .interferenceAward
        if let third {
            try require(reachesThirdOut, "该球没有第三出局。")
            if third == .beforeFirst {
                try require(batter?.destination == .out && !hasFollowUps && !outcome.isHit, "击跑员已经安全上垒，请核对第三出局。")
            }
            if third == .force {
                let forced = outs.contains { runner in
                    runner.originNumber > 0 && (0..<runner.originNumber).allSatisfy { n in final.contains { $0.originNumber == n } }
                }
                try require(forced && !hasFollowUps, "请核对被封杀的跑者。")
            }
            if third.appeal {
                guard let origin = facts.appealOrigin, let base = facts.appealBase,
                      let runner = final.first(where: { $0.originNumber == origin }) else {
                    throw Invalid(message: "请确认申诉的跑者和垒位。")
                }
                let start = third == .appealEarly ? origin : origin + 1
                try require((1...4).contains(base) && base >= start && (runner.destination == .out || base <= runner.arrivalNumber),
                            "申诉垒位与该跑者实际经过不符。")
                if third == .appealEarly { try require(base == origin && origin > 0, "提前离垒须选择原垒。") }
                if third == .appealForce {
                    try require(base == origin + 1 && (0..<origin).allSatisfy { n in final.contains { $0.originNumber == n } },
                                "申诉的垒位不是强迫进垒目标。")
                }
            }
        }
        if third?.appeal != true {
            try require(facts.appealBase == nil && facts.appealOrigin == nil, "请先清除无效的申诉资料。")
        }
        var cancel = third?.cancelsAll ?? (reachesThirdOut && (
            (game.outs == 2 && batter?.destination == .out && !hasFollowUps)
                || (observation?.fielding == nil && [.groundOut, .fieldersChoice, .doublePlay, .triplePlay, .pendingOut].contains(outcome))))
        if Self.batterRetirementEndsHalf(game: game, outcome: outcome, decisions: adjudicated) { cancel = true }
        if facts.appealOrigin == 0 && facts.appealBase == 1 { cancel = true }
        if call != .interferenceAward && timing == false && (needsTiming || (third == nil && (outcome == .runnerTagOut || observation?.fielding != nil))) {
            cancel = true
        }
        // An advantageous appeal replaces the effective third out. It does
        // not add an out to the pitcher or create a fourth out on the board.
        var valid = adjudicated.filter {
            !cancel && $0.destination == .score && (!needsTiming || $0.scoredBeforeThirdOut != false)
                && $0.originNumber > (facts.appealOrigin ?? -1)
        }
        if outcome == .sacrificeFly, call != .interferenceAward, !legacyReplay || input != nil {
            try require(!valid.isEmpty, "牺牲高飞需要实际有效的得分。")
        }
        var result = outcome
        if let value = hitValue, call != .interferenceAward, !legacyReplay || input != nil,
           let winning = Self.winningRunNumber(game: game), winning <= valid.count, winning <= remainingRuns {
            // Review and traditional mode display runners in opposite order.
            valid.sort { $0.originNumber > $1.originNumber }
            let actual = initial.first { $0.origin == .batter }?.arrivalNumber ?? value
            let fence = outcome == .homeRun && (facts.walkOffBases ?? 4) == 4
            if fence {
                try require(valid.count == final.count, "越墙本垒打请核对所有跑者合法踏垒。")
                facts.walkOffBases = 4
            } else {
                let distance = 4 - valid[winning - 1].originNumber
                let bases = min(value, distance, max(1, actual))
                facts.walkOffBases = bases
                result = [PlayOutcome.single, .double, .triple, .homeRun][bases - 1]
                valid = Array(valid.prefix(winning))
            }
        } else {
            try require(facts.walkOffBases == nil, "本球不符合再见安打条件，请核对比赛局面。")
        }
        let effective = Set(valid.prefix(remainingRuns).map(\.id))
        decisions = adjudicated.map { move in
            var copy = move
            if move.destination == .score { copy.scoredBeforeThirdOut = effective.contains(move.id) }
            return copy
        }
        credited = result
        ruling = facts == PlayRuling() ? nil : facts
    }
}

@MainActor
extension GameStore {
    func battingNeedsTiming(_ outcome: PlayOutcome, decisions: [RunnerDecision], playRuling: PlayRuling?, fallback: Bool) -> Bool {
        BattingRuling.needsTiming(playRuling, game: game, outcome: outcome, decisions: decisions, fallback: fallback)
    }
}
