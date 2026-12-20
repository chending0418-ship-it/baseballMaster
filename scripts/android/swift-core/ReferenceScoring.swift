import Foundation

// Independent desktop oracle for the portable Swift/Core wire checks only.
// These are the former Swift scorebook decisions (d05ccb4). This file is not
// in an application target. The iOS target always links the Kotlin framework.
enum ScoreRules {
    enum Finish { case ongoing, walk, calledout, swingingout, foulout, pitchlimit }
    struct Count {
        var balls, strikes, appearancePitches, pitchDelta, strikeDelta: Int
        var pitchNotation: String
        var finish: Finish = .ongoing
        var extraFoul: Bool
    }

    static func pitch(_ action: PitchAction, game: GameState, rules: GameRules, thrown: Bool) -> Count {
        let delta = thrown ? 1 : 0
        var value = Count(balls: game.balls, strikes: game.strikes,
                          appearancePitches: (game.plateAppearancePitchCount ?? 0) + delta,
                          pitchDelta: delta, strikeDelta: action == .ball ? 0 : delta,
                          pitchNotation: "B", extraFoul: game.extraFoulUsed == true)
        switch action {
        case .ball:
            value.balls = rules.gameMode == .coachPitch ? 0 : game.balls + 1
            if value.balls >= 4 { value.finish = .walk }
        case .calledStrike, .swingingStrike:
            value.pitchNotation = action == .calledStrike ? "C" : "S"
            value.strikes += 1
            if value.strikes >= 3 { value.finish = action == .calledStrike ? .calledout : .swingingout }
        case .foul:
            value.pitchNotation = "F"
            if value.strikes < 2 { value.strikes += 1 }
            else if rules.isSlowPitch {
                if rules.twoStrikeFoulPolicy == .outImmediately || value.extraFoul { value.finish = .foulout }
                else { value.extraFoul = true }
            }
        }
        if value.finish == .ongoing && rules.gameMode == .coachPitch &&
            value.appearancePitches >= min(20, max(1, rules.coachPitchLimit ?? 6)) { value.finish = .pitchlimit }
        return value
    }

    static func reachedPitchLimit(_ pitches: Int, limit: Int) -> Bool { pitches >= limit }

    static func forcedDestination(_ origin: Base, runners: [Base: Player]) -> RunnerDestination {
        switch origin {
        case .first: return .base(.second)
        case .second: return runners[.first] == nil ? .hold : .base(.third)
        case .third: return runners[.second] != nil && runners[.first] != nil ? .score : .hold
        }
    }

    static func resolve(_ decisions: [RunnerDecision], useTiming: Bool, remaining: Int)
        -> (bases: [Base: Player], scorers: [Player], outs: Int) {
        var bases: [Base: Player] = [:]
        var scorers: [Player] = []
        var outs = 0
        for decision in decisions {
            switch decision.destination {
            case .hold: if case .base(let base) = decision.origin { bases[base] = decision.player }
            case .base(let base): bases[base] = decision.player
            case .score: if !useTiming || decision.scoredBeforeThirdOut != false { scorers.append(decision.player) }
            case .out: outs += 1
            }
        }
        return (bases, Array(scorers.prefix(remaining)), outs)
    }

    static func adjudicate(_ decisions: [RunnerDecision], timing: Bool, cancel: Bool,
                           appeal: Int?, remaining: Int, winning: Int?, hit: Int?, reached: Int?, fence: Bool)
        -> (validCount: Int, effective: Set<UUID>, walkOffBases: Int?) {
        var valid = decisions.filter {
            !cancel && $0.destination == .score && (!timing || $0.scoredBeforeThirdOut != false)
                && $0.originNumber > (appeal ?? -1)
        }
        var credit: Int?
        if let hit, let winning, winning <= valid.count, winning <= remaining {
            valid.sort { $0.originNumber > $1.originNumber }
            if fence { credit = 4 }
            else {
                credit = min(hit, 4 - valid[winning - 1].originNumber, max(1, reached ?? hit))
                valid = Array(valid.prefix(winning))
            }
        }
        return (valid.count, Set(valid.prefix(remaining).map(\.id)), credit)
    }

    static func credit(_ outcome: PlayOutcome, interference: Bool, noRBI: Bool)
        -> (atBat: Bool, sacrifice: Bool, bases: Int, allowRBI: Bool, earned: Bool) {
        let sacrifice = !interference && [.sacrificeBunt, .sacrificeFly].contains(outcome)
        let bases = [PlayOutcome.single: 1, .double: 2, .triple: 3, .homeRun: 4][outcome] ?? 0
        let earned = !interference && ![.error, .pendingOut, .pending].contains(outcome)
        return (!interference && !sacrifice && outcome != .other, sacrifice, interference ? 0 : bases,
                interference || (!noRBI && earned && outcome != .other), earned)
    }

    static func outs(_ current: Int, added: Int) -> (recorded: Int, total: Int, endsHalf: Bool) {
        let recorded = min(max(0, added), max(0, 3 - current))
        return (recorded, current + recorded, current + recorded >= 3)
    }

    static func nextBatter(_ index: Int, lineupSize: Int) -> Int { (index + 1) % max(1, lineupSize) }

    static func needsDecision(_ game: GameState, regulation: Int?) -> Bool {
        regulation.map { game.inning >= $0 && (!game.isTop || game.homeScore > game.awayScore) } ?? false
    }

    static func walkOff(_ game: GameState, regulation: Int?, dismissed: Bool) -> Bool {
        guard let regulation else { return false }
        return !dismissed && !game.isTop && game.inning >= regulation && game.homeScore > game.awayScore
    }
}
