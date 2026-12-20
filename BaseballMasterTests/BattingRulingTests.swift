import XCTest
@testable import BaseballMaster

@MainActor
final class BattingRulingTests: XCTestCase {
    private func match(_ setup: [PlayOutcome] = [], innings: Int = 6) -> GameStore {
        let store = GameStore(persistenceURL: nil)
        let lineup = store.currentTeam!.players.prefix(9).enumerated().map {
            LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: FieldPosition.allCases[$0.offset])
        }
        XCTAssertNotNil(store.startNewGame(opponent: store.opponentTeams[0], isHome: false,
                                          rules: GameRules(scheduledInnings: innings), lineup: lineup))
        for outcome in setup { XCTAssertTrue(store.applyPlay(outcome), store.actionErrorMessage ?? "") }
        return store
    }

    private func review(_ store: GameStore, before: GameState) throws {
        let after = store.game
        let restored = try JSONDecoder().decode(GameState.self, from: JSONEncoder().encode(after))
        let operation = try XCTUnwrap(restored.historyJournal?.operations.last)
        let event = try XCTUnwrap(restored.scoringEvents?.last { $0.category == .battedBall })
        XCTAssertEqual(event.playRuling, operation.playRuling)
        XCTAssertEqual(restored.reportFielding, after.reportFielding)
        let preview = store.previewCorrection(try store.makeCorrectionDraft())
        XCTAssertNil(preview.conflict, preview.conflict ?? "")
        XCTAssertTrue(preview.game.historyScoreEquivalent(to: after))
        store.undo()
        XCTAssertTrue(before.historyScoreEquivalent(to: store.game))
        store.redo()
        XCTAssertTrue(after.historyScoreEquivalent(to: store.game))
    }

    private func fielder(_ position: Int, in store: GameStore) throws -> UUID {
        try XCTUnwrap(store.activeFielders.first { $0.primaryPosition.rawValue == position }?.id)
    }

    private func moves(_ store: GameStore, _ outcome: PlayOutcome, _ to: [Int: RunnerDestination]) -> [RunnerDecision] {
        store.suggestedRunnerDecisions(for: outcome).map { runner in
            var copy = runner
            if let destination = to[runner.originNumber] { copy.destination = destination }
            return copy
        }
    }

    func testC08OneErrorTwoAdvancesCanBeRemovedWithoutLosingTheSingle() throws {
        let store = match([.single, .double])
        let batter = store.game.currentBatter.id
        let trailing = try XCTUnwrap(store.game.baseRunners[.second])
        let right = try fielder(9, in: store)
        let extra = PlayAction(kind: .fieldingError,
                               legs: [.init(origin: 2, from: 3, to: 4), .init(origin: 0, from: 1, to: 2)],
                               errorPosition: 9)
        XCTAssertTrue(store.applyPlay(.single, followUps: [extra]), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.awayScore, 2)
        XCTAssertEqual(store.game.batting[batter]?.runsBattedIn, 1)
        XCTAssertEqual(store.game.homeErrors, 1)
        XCTAssertEqual(store.game.reportFielding[right]?.errors, 1)
        let recorded = store.game
        var draft = try store.makeCorrectionDraft()
        let index = try XCTUnwrap(draft.journal.operations.indices.last)
        draft.journal.operations[index].followUps = nil
        draft.journal.operations[index].edited = true
        let preview = store.previewCorrection(draft)
        XCTAssertNil(preview.conflict, preview.conflict ?? "")
        XCTAssertEqual(preview.game.awayScore, 1)
        XCTAssertEqual(preview.game.homeErrors, 0)
        XCTAssertEqual(preview.game.reportFielding[right]?.errors ?? 0, 0)
        XCTAssertEqual(preview.game.baseRunners[.first]?.id, batter)
        XCTAssertEqual(preview.game.baseRunners[.third]?.id, trailing.id)
        XCTAssertTrue(recorded.historyScoreEquivalent(to: store.game))
        XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? "")
        XCTAssertTrue(preview.game.historyScoreEquivalent(to: store.game))
        XCTAssertEqual(store.game.batting[batter]?.hits, 1)
        XCTAssertEqual(store.game.batting[batter]?.runsBattedIn, 1)
        let revision = try XCTUnwrap(store.game.correctionRevisions?.last)
        XCTAssertTrue(store.saveCorrection(try store.draftRevertingCorrection(revision)))
        XCTAssertTrue(recorded.historyScoreEquivalent(to: store.game))
    }

    func testC09IncompleteDoublePlayCreditsOnlyActualOutAndReceiverError() throws {
        for drop in [false, true] {
            let store = match([.double, .single])
            let before = store.game
            let four = try fielder(4, in: store), three = try fielder(3, in: store), six = try fielder(6, in: store)
            let ruling = PlayRuling(battingCall: drop ? "doublePlayDrop" : "doublePlayWide",
                                    battingRoute: [6, 4, 3], battingError: drop ? 3 : nil)
            let decisions = moves(store, .fieldersChoice, [1: .out, 3: .score])
            XCTAssertTrue(store.applyPlay(.fieldersChoice, decisions: decisions, playRuling: ruling), store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.outs, 1)
            XCTAssertEqual(store.game.awayScore, 1)
            XCTAssertEqual(store.game.homeErrors, drop ? 1 : 0)
            XCTAssertEqual(store.game.reportFielding[six]?.assists, 1)
            XCTAssertEqual(store.game.reportFielding[four]?.putouts, 1)
            XCTAssertEqual(store.game.reportFielding[four]?.assists, drop ? 1 : 0)
            XCTAssertEqual(store.game.reportFielding[three]?.errors ?? 0, drop ? 1 : 0)
            XCTAssertEqual(store.game.reportFielding[three]?.putouts ?? 0, 0)
            XCTAssertEqual(store.game.batting[before.currentBatter.id]?.runsBattedIn, drop ? 0 : 1)
            try review(store, before: before)
        }
        let store = match([.double, .single])
        let before = store.game
        let decisions = moves(store, .doublePlay, [3: .score, 1: .out])
        XCTAssertTrue(store.applyPlay(.doublePlay, defensivePlay: DefensivePlay.quickPlays[6], decisions: decisions))
        XCTAssertEqual(store.game.outs, 2)
        XCTAssertEqual(store.game.awayScore, 1)
        XCTAssertEqual(store.game.batting[before.currentBatter.id]?.runsBattedIn, 0)
        XCTAssertEqual(store.game.scoringEvents?.last?.playRuling?.battingCall, "groundDoublePlay")
        try review(store, before: before)
    }

    func testC10FailedSacrificeAndLegalFlyFromSecond() throws {
        for fly in [false, true] {
            let store = match([fly ? .double : .single])
            let before = store.game
            let result: PlayOutcome = fly ? .sacrificeFly : .sacrificeBunt
            let decisions = moves(store, result, fly ? [0: .base(.first), 2: .score] : [0: .base(.first)])
            var observation = BattedBallObservation(type: fly ? .fly : .bunt)
            observation.selectRegion(fly ? .center : .infieldMiddle)
            observation.fielding = BattedBallFielding(status: .recorded, route: fly ? [.centerField] : [.pitcher, .firstBase])
            let ruling = PlayRuling(battingCall: "sacrificeError", battingError: fly ? 8 : 1)
            XCTAssertTrue(store.applyPlay(result, decisions: decisions, observation: observation, playRuling: ruling),
                          store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.outs, 0)
            XCTAssertEqual(store.game.homeErrors, 1)
            XCTAssertEqual(store.game.awayScore, fly ? 1 : 0)
            XCTAssertEqual(store.game.batting[before.currentBatter.id]?.sacrifices, 1)
            XCTAssertEqual(store.game.batting[before.currentBatter.id]?.atBats, 0)
            XCTAssertEqual(store.game.baseRunners[.first]?.id, before.currentBatter.id)
            XCTAssertEqual(store.game.reportFielding.values.map(\.putouts).reduce(0, +), 0)
            try review(store, before: before)
        }
        let store = match([.double])
        XCTAssertFalse(store.applyPlay(.sacrificeFly))
        XCTAssertTrue(store.applyPlay(.sacrificeFly, decisions: moves(store, .sacrificeFly, [2: .score])))
        XCTAssertEqual(store.game.awayScore, 1)
        XCTAssertEqual(store.game.outs, 1)
    }

    func testC11DeadBallReferenceBasesAndErrorCredit() throws {
        for call in ["awardAtPitch", "awardAtThrow", "awardAllAdvanced"] {
            let store = match([.single])
            let before = store.game
            let fielderID = try fielder(6, in: store)
            let reference: [Int]? = call == "awardAtPitch" ? nil : [1, 2, -1, -1]
            let ruling = PlayRuling(battingCall: call, battingRoute: [6], battingError: 6, battingAtThrow: reference)
            XCTAssertTrue(store.applyPlay(.error, playRuling: ruling), store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.scoringEvents?.last?.ballStatus, .dead)
            XCTAssertEqual(store.game.homeErrors, 1)
            XCTAssertEqual(store.game.reportFielding[fielderID]?.errors, 1)
            XCTAssertEqual(store.game.baseRunners[call == "awardAtPitch" ? .second : .third]?.id, before.currentBatter.id)
            XCTAssertEqual(store.game.awayScore, call == "awardAtPitch" ? 0 : 1)
            XCTAssertEqual(store.game.batting[before.currentBatter.id]?.runsBattedIn, 0)
            try review(store, before: before)
        }
    }

    func testC12InterferenceOnlyOneDispositionSurvives() throws {
        for award in [false, true] {
            let store = match([.groundOut, .triple])
            let before = store.game
            let catcher = try fielder(2, in: store), center = try fielder(8, in: store)
            let ruling = PlayRuling(battingCall: award ? "interferenceAward" : "interferencePlay")
            XCTAssertTrue(store.applyPlay(.sacrificeFly, defensivePlay: .caught(by: .centerField), playRuling: ruling),
                          store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.awayScore, award ? 0 : 1)
            XCTAssertEqual(store.game.outs, award ? 1 : 2)
            XCTAssertEqual(store.game.homeErrors, award ? 1 : 0)
            XCTAssertEqual(store.game.reportFielding[catcher]?.errors ?? 0, award ? 1 : 0)
            XCTAssertEqual(store.game.reportFielding[center]?.putouts ?? 0, award ? 0 : 1)
            XCTAssertEqual(store.game.batting[before.currentBatter.id]?.plateAppearances, 1)
            XCTAssertEqual(store.game.batting[before.currentBatter.id]?.sacrifices, award ? 0 : 1)
            XCTAssertEqual(store.game.baseRunners[.first]?.id, award ? before.currentBatter.id : nil)
            XCTAssertEqual(store.game.baseRunners[.third]?.id, award ? before.baseRunners[.third]?.id : nil)
            try review(store, before: before)
        }
        let store = match([.single])
        XCTAssertTrue(store.applyPlay(.single, playRuling: PlayRuling(battingCall: "interferenceAward")))
        XCTAssertEqual(store.game.awayHits, 2)
        XCTAssertEqual(store.game.homeErrors, 0)
        XCTAssertEqual(store.game.scoringEvents?.last?.playRuling?.battingCall, "interferencePlay")
    }

    func testC13AppealAndThirdOutTimingWithoutFourthOut() throws {
        for appeal in [false, true] {
            let store = match([.groundOut, .groundOut, .single, .double])
            let before = store.game
            var decisions = moves(store, .single, [2: .score, 3: .score])
            let tag = PlayAction(kind: .tagOut, legs: [AdvanceLeg(origin: 0, from: 1, to: -1)], route: [9, 4])
            decisions = RunnerDecision.timed(decisions, final: PlayAction.finalDecisions(decisions, followUps: [tag]), first: 1)
            let ruling = appeal ? PlayRuling(thirdOut: "appealMiss", appealOrigin: 3, appealBase: 4)
                                : PlayRuling(thirdOut: "tag")
            XCTAssertTrue(store.applyPlay(.single, decisions: decisions, timingRunCounts: true,
                                          followUps: [tag], playRuling: ruling), store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.awayScore, appeal ? 0 : 1)
            XCTAssertEqual(store.game.pitching[before.currentPitcher.id]?.outsRecorded, 3)
            XCTAssertEqual(store.game.batting[before.currentBatter.id]?.hits, 1)
            XCTAssertFalse(store.game.isTop)
            try review(store, before: before)
        }
        for cause in ["force", "tag", "appealEarly", "appealForce"] {
            let store = match([.groundOut, .double, .single])
            let before = store.game
            let decisions = moves(store, .doublePlay, [1: .out, 3: .score])
            let appeal = cause.hasPrefix("appeal")
            let ruling = PlayRuling(thirdOut: cause, appealOrigin: appeal ? 1 : nil,
                                    appealBase: appeal ? (cause == "appealEarly" ? 1 : 2) : nil)
            XCTAssertTrue(store.applyPlay(.doublePlay, decisions: decisions, timingRunCounts: true, playRuling: ruling),
                          store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.awayScore, cause == "tag" || cause == "appealEarly" ? 1 : 0)
            XCTAssertEqual(store.game.pitching[before.currentPitcher.id]?.outsRecorded, 3)
            try review(store, before: before)
        }
        let store = match([.groundOut, .groundOut, .triple])
        XCTAssertTrue(store.applyPlay(.groundOut, decisions: moves(store, .groundOut, [3: .score]),
                                      playRuling: PlayRuling(thirdOut: "beforeFirst")))
        XCTAssertEqual(store.game.awayScore, 0)
    }

    func testC13DirectBatterThirdOutOverridesTagTimingInBasicAndPro() throws {
        for outcome in [PlayOutcome.groundOut, .flyOut, .lineOut, .foulFlyOut] {
            for pro in [false, true] {
                let store = match([.groundOut, .groundOut, .triple])
                let before = store.game
                let decisions = moves(store, outcome, [3: .score])
                let tag = PlayRuling(thirdOut: "tag")
                let route: [FieldPosition] = outcome == .groundOut ? [.shortstop, .firstBase] : [.centerField]
                let type: BattedBallType = outcome == .groundOut ? .ground : (outcome == .lineOut ? .line : .fly)
                let observation = BattedBallObservation(type: type, precision: .region, region: .center,
                    fielding: BattedBallFielding(status: .recorded, route: route))
                XCTAssertFalse(store.battingNeedsTiming(outcome, decisions: decisions, playRuling: tag, fallback: true))
                XCTAssertTrue(store.applyPlay(outcome, decisions: decisions, timingRunCounts: true,
                                              observation: pro ? observation : nil, playRuling: tag), store.actionErrorMessage ?? "")
                XCTAssertEqual(store.game.awayScore, 0)
                XCTAssertEqual(store.game.batting[before.currentBatter.id]?.runsBattedIn, 0)
                XCTAssertEqual(store.game.pitching[before.currentPitcher.id]?.outsRecorded, 3)
                XCTAssertEqual(store.game.scoringEvents?.last(where: { $0.category == .battedBall })?.effectiveScorerIDs, [])
                try review(store, before: before)
            }
        }
        // An accepted interference award supersedes the observed catch.
        let loaded = match([.groundOut, .groundOut, .single, .single, .single])
        XCTAssertTrue(loaded.applyPlay(.flyOut, playRuling: PlayRuling(battingCall: "interferenceAward")))
        XCTAssertEqual(loaded.game.awayScore, 1)
        XCTAssertEqual(loaded.game.outs, 2)
    }

    func testC13RetiringBatterFirstLeavesLaterRunnerTagAsTimePlay() throws {
        for runFirst in [true, false] {
            let store = match([.groundOut, .double, .single])
            let before = store.game
            let decisions = moves(store, .groundOut, [1: .out, 3: .score])
            let tag = PlayRuling(thirdOut: "tag")
            let observation = BattedBallObservation(type: .ground, precision: .region, region: .infieldMiddle,
                fielding: BattedBallFielding(status: .recorded, route: [.shortstop, .firstBase, .secondBase]))
            XCTAssertTrue(store.battingNeedsTiming(.groundOut, decisions: decisions, playRuling: tag, fallback: false))
            XCTAssertTrue(store.applyPlay(.groundOut, decisions: decisions, timingRunCounts: runFirst,
                                          observation: observation, playRuling: tag), store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.awayScore, runFirst ? 1 : 0)
            XCTAssertEqual(store.game.pitching[before.currentPitcher.id]?.outsRecorded, 3)
            try review(store, before: before)
        }
    }

    func testC13AppealCorrectionChangesOnlyEligibleRuns() throws {
        let store = match([.groundOut, .groundOut, .single, .double])
        let before = store.game
        let decisions = moves(store, .single, [2: .score, 3: .score])
        let tag = PlayAction(kind: .tagOut, legs: [AdvanceLeg(origin: 0, from: 1, to: -1)], route: [9, 4])
        XCTAssertTrue(store.applyPlay(.single, decisions: decisions, timingRunCounts: true, followUps: [tag],
                                      playRuling: PlayRuling(thirdOut: "tag")))
        XCTAssertEqual(store.game.awayScore, 2)
        var draft = try store.makeCorrectionDraft()
        let index = try XCTUnwrap(draft.journal.operations.indices.last)
        draft.journal.operations[index].playRuling = PlayRuling(thirdOut: "appealMiss", appealOrigin: 2, appealBase: 3)
        draft.journal.operations[index].edited = true
        let preview = store.previewCorrection(draft)
        XCTAssertNil(preview.conflict, preview.conflict ?? "")
        XCTAssertEqual(preview.game.awayScore, 1)
        XCTAssertEqual(store.game.awayScore, 2)
        XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.pitching[before.currentPitcher.id]?.outsRecorded, 3)
        XCTAssertEqual(store.game.batting[before.currentBatter.id]?.runsBattedIn, 1)
        let lead = try XCTUnwrap(before.baseRunners[.third])
        XCTAssertEqual(store.game.scoringEvents?.last(where: { $0.category == .battedBall })?.effectiveScorerIDs, [lead.id])
    }

    func testC14WinningRunBeforeTagAtSecondPreservesWalkOffAndCanContinue() throws {
        for finish in [true, false] {
            let store = match(Array(repeating: .groundOut, count: 5) + [.triple], innings: 1)
            let before = store.game
            let tag = PlayAction(kind: .tagOut, legs: [.init(origin: 0, from: 1, to: -1)], route: [9, 4], targetBase: 2)
            XCTAssertTrue(store.applyPlay(.single, timingRunCounts: true, followUps: [tag],
                                          playRuling: PlayRuling(thirdOut: "tag")), store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.homeScore, 1)
            XCTAssertEqual(store.game.batting[before.currentBatter.id]?.runsBattedIn, 1)
            XCTAssertEqual(store.game.pitching[before.currentPitcher.id]?.outsRecorded, 3)
            XCTAssertEqual(store.game.outs, 3)
            XCTAssertEqual(store.game.pendingDecision, .walkOff)
            XCTAssertEqual(store.game.halfEndedAwaitingDecision, true)
            try review(store, before: before)
            let replay = store.previewCorrection(try store.makeCorrectionDraft())
            XCTAssertNil(replay.conflict, replay.conflict ?? "")
            XCTAssertEqual(replay.game.pendingDecision, .walkOff)
            XCTAssertEqual(replay.game.halfEndedAwaitingDecision, true)
            store.resolveGameDecision(finish: finish)
            if finish {
                XCTAssertEqual(store.game.endReason, .walkOff)
                XCTAssertTrue(store.reopenGame())
            }
            XCTAssertFalse(store.game.isFinal)
            XCTAssertTrue(store.game.isTop)
            XCTAssertEqual(store.game.inning, 2)
            XCTAssertEqual(store.game.outs, 0)
            XCTAssertNil(store.game.pendingDecision)
            XCTAssertNotEqual(store.game.halfEndedAwaitingDecision, true)
        }
    }

    func testC14TagAtSecondDoesNotCreateWalkOffForLateRunEarlyInningOrLegacyRecord() throws {
        for innings in [1, 2] {
            let store = match(Array(repeating: .groundOut, count: 5) + [.triple], innings: innings)
            let before = store.game
            let tag = PlayAction(kind: .tagOut, legs: [.init(origin: 0, from: 1, to: -1)], route: [9, 4])
            let runFirst = innings == 2
            XCTAssertTrue(store.applyPlay(.single, timingRunCounts: runFirst, followUps: [tag],
                                          playRuling: PlayRuling(thirdOut: "tag")))
            XCTAssertEqual(store.game.homeScore, runFirst ? 1 : 0)
            XCTAssertEqual(store.game.pendingDecision, runFirst ? nil : .regulationHalf)
            XCTAssertEqual(store.game.inning, runFirst ? 2 : 1)
            XCTAssertEqual(store.game.isTop, runFirst)
            try review(store, before: before)
        }
        let legacy = match(Array(repeating: .groundOut, count: 5) + [.triple], innings: 1)
        let tag = PlayAction(kind: .tagOut, legs: [.init(origin: 0, from: 1, to: -1)], route: [9, 4])
        XCTAssertTrue(legacy.applyPlay(.single, timingRunCounts: true, followUps: [tag]))
        var draft = try legacy.makeCorrectionDraft()
        let index = try XCTUnwrap(draft.journal.operations.indices.last)
        draft.journal.operations[index].earnedRunVersion = nil
        draft.journal.operations[index].playRuling = nil
        let prior = legacy.previewCorrection(draft)
        XCTAssertNil(prior.conflict, prior.conflict ?? "")
        XCTAssertEqual(prior.game.homeScore, 1)
        XCTAssertEqual(prior.game.pendingDecision, .regulationHalf)
        XCTAssertEqual(legacy.game.pendingDecision, .walkOff)
    }

    func testWalkOffBatterCanReachHomeAfterAnotherRunnerIsTaggedOut() throws {
        let store = match([.homeRun, .groundOut, .groundOut, .groundOut, .single, .double], innings: 1)
        let decisions = moves(store, .homeRun, [3: .score, 2: .out, 0: .score])
        XCTAssertEqual(decisions.count, 3)
        XCTAssertEqual(BattingRuling.winningRunNumber(game: store.game), 2)
        func settle(overFence: Bool) throws -> BattingRuling {
            try BattingRuling(game: store.game, outcome: .homeRun, initial: decisions, final: decisions,
                              input: PlayRuling(walkOffBases: overFence ? 4 : 1), defense: nil, observation: nil,
                              fielders: store.activeFielders, hasFollowUps: false, legacyReplay: false,
                              needsTiming: false, timing: nil, remainingRuns: 10)
        }
        let result = try settle(overFence: false)
        XCTAssertEqual(result.credited, .homeRun)
        XCTAssertEqual(result.ruling?.walkOffBases, 1)
        XCTAssertEqual(result.decisions.filter { $0.scoredBeforeThirdOut == true }.map(\.originNumber).sorted(), [0, 3])
        XCTAssertThrowsError(try settle(overFence: true))
        let before = store.game
        XCTAssertTrue(store.applyPlay(.homeRun, decisions: decisions, playRuling: PlayRuling(walkOffBases: 1)),
                      store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.homeScore, 2)
        XCTAssertEqual(store.game.awayScore, 1)
        XCTAssertEqual(store.game.pendingDecision, .walkOff)
        XCTAssertEqual(store.game.batting[before.currentBatter.id]?.homeRuns, 1)
        try review(store, before: before)
    }

    func testC14WinningHitLimitedByWinningRunnerButFenceScoresEveryone() throws {
        for fence in [false, true] {
            let store = match([.groundOut, .groundOut, .groundOut, .single, .double], innings: 1)
            let before = store.game
            XCTAssertFalse(before.isTop)
            XCTAssertTrue(store.applyPlay(fence ? .homeRun : .double), store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.homeScore, fence ? 3 : 1)
            XCTAssertEqual(store.game.batting[before.currentBatter.id]?.runsBattedIn, fence ? 3 : 1)
            XCTAssertEqual(store.game.batting[before.currentBatter.id]?.doubles, 0)
            XCTAssertEqual(store.game.scoringEvents?.last?.resolvedOutcome, fence ? .homeRun : .single)
            XCTAssertEqual(store.game.scoringEvents?.last?.playRuling?.walkOffBases, fence ? 4 : 1)
            XCTAssertEqual(store.game.pendingDecision, .walkOff)
            XCTAssertFalse(store.game.isFinal)
            try review(store, before: before)
        }
    }

    func testC14InsideParkHitUsesWinningDistanceAndActualArrival() throws {
        for actual in [Base.first, .third] {
            let store = match([.groundOut, .groundOut, .groundOut, .double], innings: 1)
            let before = store.game
            let decisions = moves(store, .triple, [0: .base(actual)])
            XCTAssertTrue(store.applyPlay(.triple, decisions: decisions))
            XCTAssertEqual(store.game.homeScore, 1)
            XCTAssertEqual(store.game.scoringEvents?.last?.resolvedOutcome, actual == .first ? .single : .double)
            XCTAssertEqual(store.game.baseRunners[actual]?.id, before.currentBatter.id)
            try review(store, before: before)
        }
        let store = match([.groundOut, .groundOut, .groundOut, .single, .double], innings: 1)
        let before = store.game
        XCTAssertTrue(store.applyPlay(.homeRun, playRuling: PlayRuling(walkOffBases: 1)))
        XCTAssertEqual(store.game.homeScore, 1)
        XCTAssertEqual(store.game.batting[before.currentBatter.id]?.homeRuns, 0)
        XCTAssertEqual(store.game.scoringEvents?.last?.resolvedOutcome, .single)
        try review(store, before: before)
    }

    func testUnversionedJournalsKeepTheirOriginalWalkOffAndDoublePlayCredits() throws {
        let store = match([.groundOut, .groundOut, .groundOut, .single, .double], innings: 1)
        let batter = store.game.currentBatter.id
        XCTAssertTrue(store.applyPlay(.double))
        var draft = try store.makeCorrectionDraft()
        let index = try XCTUnwrap(draft.journal.operations.indices.last)
        draft.journal.operations[index].earnedRunVersion = nil
        draft.journal.operations[index].playRuling = nil
        let legacy = store.previewCorrection(draft)
        XCTAssertNil(legacy.conflict, legacy.conflict ?? "")
        XCTAssertEqual(legacy.game.homeScore, 2)
        XCTAssertEqual(legacy.game.batting[batter]?.doubles, 1)
        XCTAssertEqual(store.game.homeScore, 1)

        let doublePlay = match([.double, .single])
        let hitter = doublePlay.game.currentBatter.id
        let decisions = moves(doublePlay, .doublePlay, [3: .score, 1: .out])
        XCTAssertTrue(doublePlay.applyPlay(.doublePlay, decisions: decisions))
        var earlier = try doublePlay.makeCorrectionDraft()
        let last = try XCTUnwrap(earlier.journal.operations.indices.last)
        earlier.journal.operations[last].earnedRunVersion = nil
        earlier.journal.operations[last].playRuling = nil
        let oldCredit = doublePlay.previewCorrection(earlier)
        XCTAssertNil(oldCredit.conflict, oldCredit.conflict ?? "")
        XCTAssertEqual(oldCredit.game.batting[hitter]?.runsBattedIn, 1)
        XCTAssertEqual(doublePlay.game.batting[hitter]?.runsBattedIn, 0)
    }

    func testInvalidRulingDoesNotPartiallyCommit() {
        let store = match([.single])
        let before = store.game
        for ruling in [PlayRuling(battingCall: "unknown"),
                       PlayRuling(battingCall: "doublePlayDrop", battingRoute: [6, 4, 3], battingError: 3),
                       PlayRuling(battingCall: "awardAtThrow", battingRoute: [6], battingError: 6, battingAtThrow: [1, 2]),
                       PlayRuling(battingCall: "awardAllAdvanced", battingRoute: [6], battingError: 6, battingAtThrow: [0, 2, -1, -1]),
                       PlayRuling(battingCall: "interferenceAward", battingError: 3),
                       PlayRuling(thirdOut: "tag"), PlayRuling(walkOffBases: 2)] {
            XCTAssertFalse(store.applyPlay(.error, playRuling: ruling))
            XCTAssertEqual(store.game, before)
        }
    }
}
