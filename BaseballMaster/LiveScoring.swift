import Foundation
import ScoringKit

/// Convert only the active play. Player identities, the event journal, the
/// undo stack and persistence stay in the original GameStore transaction.
enum ScoreRules {
    private static let engine = LiveScoring.shared

    static func pitch(_ action: PitchAction, game: GameState, rules: GameRules, thrown: Bool) -> LiveCount {
        let kind: LivePitch = switch action {
        case .ball: .ball
        case .calledStrike: .calledstrike
        case .swingingStrike: .swingingstrike
        case .foul: .foul
        }
        let limit = rules.gameMode == .coachPitch ? min(20, max(1, rules.coachPitchLimit ?? 6)) : 0
        let result = engine.pitch(
            action: kind, balls: Int32(clamping: game.balls), strikes: Int32(clamping: game.strikes),
            appearancePitches: Int32(clamping: game.plateAppearancePitchCount ?? 0), thrown: thrown,
            coachLimit: Int32(limit), slowPitch: rules.isSlowPitch,
            oneExtraFoul: rules.twoStrikeFoulPolicy != .outImmediately, extraFoul: game.extraFoulUsed == true
        )
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--verify-live-scoring") {
            NSLog("BM_KMP_LIVE pitch=%@ balls=%d strikes=%d result=%@",
                  result.pitchNotation, result.balls, result.strikes, result.notation)
        }
        #endif
        return result
    }

    static func reachedPitchLimit(_ pitches: Int, limit: Int) -> Bool {
        engine.reachedPitchLimit(pitches: Int32(clamping: pitches), limit: Int32(clamping: limit))
    }

    static func forcedDestination(_ origin: Base, runners: [Base: Player]) -> RunnerDestination {
        let destination = engine.forcedDestination(origin: Int32(origin.rawValue),
            firstOccupied: runners[.first] != nil, secondOccupied: runners[.second] != nil)
        if destination == 4 { return .score }
        return Base(rawValue: Int(destination)).map(RunnerDestination.base) ?? .hold
    }

    private static func moves(_ decisions: [RunnerDecision], timing: Bool) -> [LiveMove] {
        decisions.enumerated().map { index, decision in
            LiveMove(index: Int32(index), origin: Int32(decision.originNumber),
                     destination: Int32(decision.arrivalNumber), onTime: !timing || decision.scoredBeforeThirdOut != false)
        }
    }

    static func resolve(_ decisions: [RunnerDecision], useTiming: Bool, remaining: Int)
        -> (bases: [Base: Player], scorers: [Player], outs: Int) {
        let result = engine.resolve(moves: moves(decisions, timing: useTiming), remainingRuns: Int32(clamping: remaining))
        var bases: [Base: Player] = [:]
        for move in result.occupied {
            if let base = Base(rawValue: Int(move.destination)) { bases[base] = decisions[Int(move.index)].player }
        }
        return (bases, result.scorers.map { decisions[Int($0.index)].player }, Int(result.outs))
    }

    static func adjudicate(_ decisions: [RunnerDecision], timing: Bool, cancel: Bool,
                           appeal: Int?, remaining: Int, winning: Int?, hit: Int?, reached: Int?, fence: Bool)
        -> (validCount: Int, effective: Set<UUID>, walkOffBases: Int?) {
        let result = engine.adjudicate(
            moves: moves(decisions, timing: timing), cancel: cancel, appealOrigin: Int32(clamping: appeal ?? -1),
            remainingRuns: Int32(clamping: remaining), winningRun: Int32(clamping: winning ?? 0),
            hitBases: Int32(hit ?? 0), reached: Int32(reached ?? hit ?? 0), overFence: fence
        )
        return (result.valid.count, Set(result.effective.map { decisions[Int($0.index)].id }),
                result.walkOffBases > 0 ? Int(result.walkOffBases) : nil)
    }

    static func credit(_ outcome: PlayOutcome, interference: Bool, noRBI: Bool) -> LiveCredit {
        let contact: LiveContact = switch outcome {
        case .single: .single
        case .double: .double_
        case .triple: .triple
        case .homeRun: .homerun
        case .sacrificeBunt, .sacrificeFly: .sacrifice
        case .error: .error
        case .pendingOut, .pending: .pending
        case .other: .other
        case .fieldersChoice, .runnerTagOut, .groundOut, .flyOut, .lineOut, .foulFlyOut,
             .infieldFly, .doublePlay, .triplePlay: .ordinary
        }
        return engine.credit(contact: contact, interference: interference, noRBI: noRBI)
    }

    static func outs(_ current: Int, added: Int) -> LiveOuts {
        engine.outs(current: Int32(clamping: current), added: Int32(clamping: added))
    }

    static func nextBatter(_ index: Int, lineupSize: Int) -> Int {
        Int(engine.nextBatter(index: Int32(clamping: index), lineupSize: Int32(clamping: lineupSize)))
    }

    static func needsDecision(_ game: GameState, regulation: Int?) -> Bool {
        engine.needsDecision(inning: Int32(clamping: game.inning), top: game.isTop,
                             regulation: Int32(clamping: regulation ?? 0), home: Int32(clamping: game.homeScore),
                             away: Int32(clamping: game.awayScore))
    }

    static func walkOff(_ game: GameState, regulation: Int?, dismissed: Bool) -> Bool {
        engine.walkOff(inning: Int32(clamping: game.inning), top: game.isTop,
                       regulation: Int32(clamping: regulation ?? 0), home: Int32(clamping: game.homeScore),
                       away: Int32(clamping: game.awayScore), dismissed: dismissed)
    }
}
