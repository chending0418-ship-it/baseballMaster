import Foundation

/// The part of a 9.16 reconstruction still relevant to the next pitch. This is
/// part of the undoable game, never a cache shared by live scoring and preview.
/// Replaying the versioned commands rebuilds it, including after migration.
struct EarnedRunHalf: Equatable, Codable {
    let inning: Int
    let isTop: Bool
    var complete: Bool

    /// A missed out affects pitchers already responsible for runners, but not
    /// a reliever who enters later (9.16(i)). Keep the affected pitchers until
    /// the same runner is retired for real, so that out isn't counted twice.
    var missedOuts: [UUID: Int] = [:]
    var retired: [UUID: Set<UUID>] = [:]

    /// Only deviations from the real bases. Zero means the runner would never
    /// have reached base. A TB runner still occupies a base for force plays.
    var cleanBases: [UUID: Int] = [:]
    var excluded: Set<UUID> = []

    /// Runs already on the scoreboard, but not yet home without the misplay.
    /// Keep their owner, not a player key that might bat again this inning.
    struct EarlyRun: Equatable, Codable {
        let pitcher: UUID
        var base: Int
        let eventIndex: Int
        var uncertain = false
    }
    var earlyRuns: [EarlyRun] = []

    init(_ state: GameState) {
        inning = state.inning
        isTop = state.isTop
        let scores = isTop ? state.awayRunsByInning : state.homeRunsByInning
        let automatic = Set(state.automaticRunnerIDs ?? [])
        // Do not retrospectively reinterpret the first part of an old game.
        complete = state.outs == 0 && scores.indices.contains(inning - 1) && scores[inning - 1] == 0
            && state.baseRunners.values.allSatisfy { automatic.contains($0.id) }
    }

    mutating func replaceRunner(_ old: UUID, with new: UUID) {
        if let base = cleanBases.removeValue(forKey: old) { cleanBases[new] = base }
        if let owners = retired.removeValue(forKey: old) { retired[new] = owners }
        if excluded.remove(old) != nil { excluded.insert(new) }
    }
}

extension ViolationAdjudication {
    func awardsFirstForInterference(_ violation: ViolationKind) -> Bool {
        violation == .catcherInterference && plateAppearanceDisposition == .batterFirst && !battingCredit.isHit
    }
}

/// A manual ruling supplies a total. Never infer which pitcher earned a
/// partial total when runners charged to multiple pitchers scored together.
struct AdjudicationEarnedRuns {
    static let reviewNote = "本次判罚涉及多位投手。比分与失分已记录，自责分尚未分配。请在历史纠错中修改此条，逐投手复核。"
    let eligible: [UUID: Int]
    let total: Int
    let runsBattedIn: Int
    var needsReview: Bool { eligible.count > 1 && total > 0 && total < eligible.values.reduce(0, +) }

    init(_ ruling: ViolationAdjudication, before: GameState, scorers: [UUID]) {
        let automatic = Set(before.automaticRunnerIDs ?? [])
        let pitcher = before.currentPitcher.id
        let batter = before.currentBatter.id
        let owners = scorers.filter { !automatic.contains($0) }.map {
            $0 == batter ? pitcher : (before.runnerPitcherIDs?[$0] ?? pitcher)
        }
        eligible = Dictionary(grouping: owners, by: { $0 }).mapValues(\.count)
        total = min(ruling.earnedRuns, owners.count)
        runsBattedIn = min(ruling.runsBattedIn, scorers.count)
    }
}

/// Read the scorer's structured rulings, not the localized play description.
/// Origin numbers remain stable across throws, substitutions and replay aliases.
private struct EarnedRunPlay {
    var outcome: PlayOutcome?
    var decisions: [RunnerDecision] = []
    var missed: Set<UUID> = []
    var excludesBatter = false
    var manual = false
    var incomplete = false
    var forced = false
    var noAdvance = false
    var errorOrigins: Set<Int> = []
    var initial: [Int: Int] = [:]

    init(_ op: HistoryOperation, before: GameState, after: GameState, event: ScoringEventRecord?) {
        let batter = before.currentBatter.id
        // When everyone advances, the accepted play supersedes an interference
        // award even before the correction journal has been normalized.
        let ruling = event?.playRuling ?? op.playRuling
        let pitch = ruling?.pitchCase
        let call = ruling?.battingCall
        let old = before.batting[batter, default: BattingLine()]
        let new = after.batting[batter, default: BattingLine()]
        forced = new.walks > old.walks || new.hitByPitch > old.hitByPitch
        outcome = event?.resolvedOutcome

        switch op.command {
        case .play(let result, _, let moves, _):
            decisions = moves
            outcome = outcome ?? result
        case .illegalPitch(_, _, _, _, let moves, _, _):
            decisions = moves ?? []
        case .runner(let reason, let moves, _, let responsibility):
            decisions = moves
            noAdvance = reason == .passedBall || reason == .defensiveErrorAdvance
            incomplete = reason == .uncertainLooseBall || (reason == .defensiveErrorAdvance &&
                responsibility == nil && (op.followUps ?? []).isEmpty && pitch == nil)
            if reason == .caughtStealing {
                for move in moves where move.advances && move.defense != nil {
                    if case .base(let base) = move.origin, let runner = before.baseRunners[base] {
                        missed.insert(runner.id)
                    }
                }
            }
        case .droppedThirdStrike(let moves):
            decisions = moves
            incomplete = pitch == nil
            noAdvance = pitch == "thirdStrikePB"
        case .violation(let violation, let moves):
            decisions = moves
            excludesBatter = violation == .catcherInterference
        case .adjudication(let violation, let ruling):
            decisions = ruling.runnerDecisions
            manual = true
            excludesBatter = ruling.awardsFirstForInterference(violation)
            incomplete = ruling.previousPlayDisposition == .cancel || !ruling.isFinalRuling
        case .situation, .unavailable:
            incomplete = true
        default: break
        }
        if call == "interferenceAward" {
            excludesBatter = true
            outcome = nil
        }
        if let outcome, [.pending, .pendingOut, .other].contains(outcome) { incomplete = true }
        let safe = after.baseRunners.values.contains { $0.id == batter } || new.runs > old.runs
        if safe && !excludesBatter && (outcome == .error || call == "sacrificeError" || call == "doublePlayDrop"
            || pitch == "thirdStrikePB" || pitch == "thirdStrikeThrowError" || pitch == "thirdStrikeCatchError") {
            missed.insert(batter)
        }
        for move in decisions { initial[move.originNumber] = move.arrivalNumber }
        for action in op.followUps ?? [] where action.kind.isError {
            for leg in action.legs { errorOrigins.insert(leg.origin) }
        }
        for detail in op.battedBall?.runnerDetails ?? [] where detail.cause == .error {
            if detail.playerID == batter { errorOrigins.insert(0) }
            if let origin = before.baseRunners.first(where: { $0.value.id == detail.playerID })?.key {
                errorOrigins.insert(origin.rawValue)
            }
        }
        if call?.hasPrefix("award") == true { errorOrigins.formUnion(0...3) }
        if pitch == "fourthBallWP" { forced = false }
        if outcome == .error || excludesBatter { noAdvance = true }
    }

    /// Cap a movement at the last point supported by a non-error play.
    /// A passed fourth ball still forces runners, even though extra bases vanish.
    func cleanArrival(origin: Int, prior: Int, actual: Int, trailing: Int) -> Int {
        guard prior != 0 || origin == 0 else { return 0 }
        if outcome == .homeRun || (outcome == .triple && origin > 0 && actual == 4) { return 4 }
        let minimum = trailing == 0 ? 0 : min(4, trailing + 1)
        if forced { return max(prior, origin == 0 ? 1 : minimum) }
        var destination = actual
        if noAdvance { destination = origin }
        if errorOrigins.contains(origin) {
            if origin == 0 {
                destination = [PlayOutcome.single: 1, .double: 2, .triple: 3][outcome ?? .other] ?? origin
            } else {
                // With a segmented action, the initial decision is the point
                // before the error. A single unsegmented error has no such leg.
                destination = min(destination, initial[origin] ?? origin)
                if destination == actual { destination = origin }
            }
        }
        let reached = prior + max(0, destination - origin)
        return min(actual, max(minimum, reached))
    }
}

@MainActor
extension GameStore {
    /// 9.16(g): with bases loaded and a force at home, the next runner in
    /// line, not necessarily the batter, inherits the departed pitcher's run.
    /// Snapshot all charges first so a second transfer cannot read the first.
    func transferPitchingResponsibility(onChoice decisions: [RunnerDecision]) {
        guard decisions.contains(where: { $0.origin == .batter && $0.destination != .out }),
              decisions.contains(where: { $0.destination == .out }) else { return }
        let ordered = decisions.sorted { $0.originNumber > $1.originNumber }
        var owners = game.runnerPitcherIDs ?? [:]
        var unearned = Set(game.unearnedRunnerIDs ?? [])
        let liabilities = ordered.map { (owners[$0.id] ?? game.currentPitcher.id, unearned.contains($0.id)) }
        for (runner, liability) in zip(ordered.filter({ $0.destination != .out }), liabilities) {
            owners[runner.id] = liability.0
            if liability.1 { unearned.insert(runner.id) }
        }
        game.runnerPitcherIDs = owners
        game.unearnedRunnerIDs = unearned.sorted { $0.uuidString < $1.uuidString }
    }

    /// Both capture and isolated replay call this *after* the ordinary scorer
    /// and manual statistics rulings. Only ER may change, never R, RBI or outs.
    func reconcileEarnedRuns(_ op: HistoryOperation, before: GameState) {
        guard op.earnedRunVersion == 1, !isCoachPitch, !isSlowPitch else {
            if game.earnedRunHalf != nil { game.earnedRunHalf = nil }
            return
        }
        var half = before.earnedRunHalf ?? EarnedRunHalf(before)
        if half.inning != before.inning || half.isTop != before.isTop { half = EarnedRunHalf(before) }
        let continuing = before.inning == game.inning && before.isTop == game.isTop && game.halfEndedAwaitingDecision != true
        defer { game.earnedRunHalf = continuing ? half : nil }

        switch op.command {
        case .pinchRunner, .lineup:
            for base in Base.allCases {
                if let old = before.baseRunners[base], let new = game.baseRunners[base], old.id != new.id {
                    half.replaceRunner(old.id, with: new.id)
                }
            }
            return
        case .pitch, .play, .runner, .illegalPitch, .intentionalWalk, .hitByPitch, .foulBunt,
             .droppedThirdStrike, .violation, .adjudication, .situation, .unavailable: break
        default: return
        }

        let events = game.scoringEvents ?? []
        let offset = (before.scoringEvents ?? []).count
        let index = events.indices.dropFirst(offset).last { events[$0].plateAppearanceBatterID != nil }
        let play = EarnedRunPlay(op, before: before, after: game, event: index.map { events[$0] })
        let runCount = game.awayScore + game.homeScore - before.awayScore - before.homeScore
        half.complete = half.complete && !play.incomplete
        guard half.complete else {
            if runCount > 0, op.statisticsRuling == nil, !play.manual, let index { markEarnedRunReview(index) }
            return
        }

        let batter = before.currentBatter.id
        let pitcher = before.currentPitcher.id
        let actualOuts = (game.pitching[pitcher]?.outsRecorded ?? 0) - (before.pitching[pitcher]?.outsRecorded ?? 0)
        let original = before.baseRunners
        let survivors = continuing ? game.baseRunners : [:]
        let active = Set(survivors.values.map(\.id))
        let runnerIDs = [batter] + Base.allCases.compactMap { original[$0]?.id }
        let scored = Set(runnerIDs.filter { (game.batting[$0]?.runs ?? 0) > (before.batting[$0]?.runs ?? 0) })
        guard scored.count == runCount else {
            half.complete = false
            if let index { markEarnedRunReview(index) }
            return
        }
        func owner(_ id: UUID) -> UUID {
            if id == batter { return game.runnerPitcherIDs?[id] ?? pitcher }
            return before.runnerPitcherIDs?[id] ?? pitcher
        }
        let charged = Dictionary(grouping: scored, by: owner).mapValues(\.count)
        guard charged.allSatisfy({ id, count in
            (game.pitching[id]?.runs ?? 0) - (before.pitching[id]?.runs ?? 0) == count
        }) else {
            half.complete = false
            if let index { markEarnedRunReview(index) }
            return
        }

        // Each new missed chance applies to every pitcher still responsible
        // for a runner. Do not carry a starter's unused chances to a reliever.
        let owners = Set(runnerIDs.map(owner)).union(half.earlyRuns.map(\.pitcher)).union([pitcher])
        let priorMisses = half.missedOuts
        let outOrigins = PlayAction.finalDecisions(play.decisions, followUps: op.followUps ?? [])
            .filter { $0.destination == .out }.map(\.originNumber)
        for origin in outOrigins {
            guard let base = Base(rawValue: origin), let id = original[base]?.id else { continue }
            if let affected = half.retired.removeValue(forKey: id) {
                if play.outcome == .fieldersChoice && active.contains(batter) {
                    // The actual force replaces the missing runner. Without
                    // him the batter would have been retired instead.
                    half.retired[batter] = affected
                    half.cleanBases[batter] = 0
                } else {
                    for id in affected { half.missedOuts[id, default: 0] -= 1 }
                }
            }
            if play.outcome == .fieldersChoice && (half.excluded.contains(id) || before.automaticRunnerIDs?.contains(id) == true) {
                half.excluded.insert(batter)
            }
        }
        for id in play.missed where half.retired[id] == nil {
            half.retired[id] = owners
            half.cleanBases[id] = 0
            for owner in owners { half.missedOuts[owner, default: 0] += 1 }
        }
        half.excluded.formUnion(before.automaticRunnerIDs ?? [])
        half.excluded.formUnion(op.statisticsRuling?.unearnedRunnerIDs ?? [])
        if play.excludesBatter { half.excluded.insert(batter) }

        func beforeThirdOut(_ id: UUID) -> Bool {
            guard before.outs + (priorMisses[id] ?? 0) < 3 else { return false }
            if before.outs + actualOuts + (half.missedOuts[id] ?? 0) < 3 { return true }
            // Effective scorers already account for a real timing/appeal play.
            return before.outs + actualOuts == 3 && half.missedOuts[id, default: 0] == 0
        }

        var earned: [UUID: Int] = [:]
        var recovered: [UUID: Int] = [:]
        var reconciled = Set<Int>()
        var pending: [EarnedRunHalf.EarlyRun] = []
        var trailing = 0
        let oldReviews = Set(half.earlyRuns.filter(\.uncertain).map(\.eventIndex))
        for origin in 0...3 {
            guard let id = origin == 0 ? batter : Base(rawValue: origin).flatMap({ original[$0]?.id }),
                  let actual = scored.contains(id) ? 4 : survivors.first(where: { $0.value.id == id })?.key.rawValue else { continue }
            let clean: Int
            if half.cleanBases[id] == 0 { clean = 0 }
            else {
                clean = play.cleanArrival(origin: origin, prior: half.cleanBases[id] ?? origin, actual: actual, trailing: trailing)
            }
            if clean > 0 { trailing = clean }
            if actual < 4 {
                half.cleanBases[id] = clean == actual ? nil : clean
                continue
            }
            let idOwner = owner(id)
            guard !play.manual, op.statisticsRuling?.earnedRuns[idOwner] == nil, beforeThirdOut(idOwner),
                  !half.excluded.contains(id), clean > 0 else { continue }
            if clean == 4 {
                earned[idOwner, default: 0] += 1
            } else if let index {
                let ambiguous = play.outcome != nil && !play.errorOrigins.contains(origin)
                pending.append(.init(pitcher: idOwner, base: clean, eventIndex: index, uncertain: ambiguous))
            }
        }

        // Early scorers precede everyone still on base. Only forced advances
        // or a hit that clears their base can make the delayed ER certain.
        for var run in half.earlyRuns where beforeThirdOut(run.pitcher) {
            if play.outcome == .homeRun || play.outcome == .triple || trailing >= 3 {
                recovered[run.pitcher, default: 0] += 1
                reconciled.insert(run.eventIndex)
                trailing = 4
            } else {
                if trailing > 0 { run.base = max(run.base, trailing + 1) }
                if play.outcome?.isHit == true || play.outcome == .sacrificeFly || play.outcome == .sacrificeBunt {
                    run.uncertain = true
                }
                trailing = run.base
                pending.append(run)
            }
        }
        half.earlyRuns = pending
        half.cleanBases = half.cleanBases.filter { active.contains($0.key) }
        half.excluded.formIntersection(active)
        half.retired = half.retired.filter { active.contains($0.key) }

        for id in Set(charged.keys).union(recovered.keys) {
            guard var line = game.pitching[id] else { continue }
            if !play.manual && op.statisticsRuling?.earnedRuns[id] == nil {
                line.earnedRuns = (before.pitching[id]?.earnedRuns ?? 0) + (earned[id] ?? 0)
            }
            line.earnedRuns = min(line.runs, line.earnedRuns + (recovered[id] ?? 0))
            game.pitching[id] = line
        }
        let reviews = Set(pending.filter(\.uncertain).map(\.eventIndex))
        for index in reviews.subtracting(oldReviews) { markEarnedRunReview(index) }
        for index in reconciled.intersection(oldReviews) where !pending.contains(where: { $0.eventIndex == index }) {
            // A later conclusive play can clear only a flag added here, never
            // a scorer's independent request to review the original event.
            markEarnedRunReview(index, resolved: true)
        }
    }

    private func markEarnedRunReview(_ index: Int, resolved: Bool = false) {
        let message = "自责分待复核，请核对本半局去掉失误和捕逸后的得分。"
        guard game.scoringEvents?.indices.contains(index) == true,
              var event = game.scoringEvents?[index] else { return }
        if resolved {
            guard event.reviewNote == message else { return }
            event.reviewNote = nil
            event.needsReview = false
        } else {
            guard event.reviewNote == nil && event.reviewedAt == nil else { return }
            event.reviewNote = event.needsReview ? "原记录待确认。" + message : message
            event.needsReview = true
        }
        game.scoringEvents?[index] = event
        if let id = event.logEntryID, let log = game.playLog.firstIndex(where: { $0.id == id }) {
            game.playLog[log].isIncomplete = event.needsReview
        }
    }
}
