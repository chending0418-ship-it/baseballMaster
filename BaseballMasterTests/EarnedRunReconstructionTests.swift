import XCTest
@testable import BaseballMaster

@MainActor
final class EarnedRunReconstructionTests: XCTestCase {
    private func newGame() -> GameStore {
        let store = GameStore(persistenceURL: nil)
        let lineup = store.currentTeam!.players.prefix(9).enumerated().map {
            LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: FieldPosition.allCases[$0.offset])
        }
        XCTAssertNotNil(store.startNewGame(opponent: store.opponentTeams[0], isHome: false, rules: GameRules(), lineup: lineup))
        return store
    }

    private func checkReplay(_ store: GameStore, file: StaticString = #filePath, line: UInt = #line) throws {
        let preview = store.previewCorrection(try store.makeCorrectionDraft())
        XCTAssertNil(preview.conflict, file: file, line: line)
        XCTAssertTrue(preview.game.historyScoreEquivalent(to: store.game), file: file, line: line)
        XCTAssertEqual(preview.game.earnedRunHalf, store.game.earnedRunHalf, file: file, line: line)
        let saved = try JSONDecoder().decode(GameState.self, from: JSONEncoder().encode(store.game))
        XCTAssertEqual(saved.earnedRunHalf, store.game.earnedRunHalf, file: file, line: line)
        XCTAssertEqual(saved.pitching, store.game.pitching, file: file, line: line)
    }

    private func replacePitcher(_ store: GameStore) throws -> UUID {
        let next = try XCTUnwrap(store.availablePitchers.first { $0.id != store.currentPitcher.id })
        store.changePitcher(to: next)
        XCTAssertEqual(store.currentPitcher.id, next.id)
        return next.id
    }

    func testMissedThirdOutStopsEarnedRunsButNotScoringOrActualOuts() throws {
        let store = newGame()
        let pitcher = store.currentPitcher.id
        for _ in 0..<2 { XCTAssertTrue(store.applyPlay(.groundOut)) }
        XCTAssertTrue(store.applyPlay(.error, defensivePlay: .error(at: .shortstop)))
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertEqual(store.game.awayScore, 3)
        XCTAssertEqual(store.game.pitching[pitcher]?.runs, 3)
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 0)
        XCTAssertEqual(store.game.pitching[pitcher]?.outsRecorded, 2)
        try checkReplay(store)
        XCTAssertTrue(store.applyPlay(.groundOut))
        XCTAssertNil(store.game.earnedRunHalf)
        store.endCurrentHalf()
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 1)
        try checkReplay(store)
    }

    func testInheritedRunsKeepPriorPitchersMissedChancesOnly() throws {
        // 9.16(i) examples 1 and 2. The reliever is charged an ER only
        // when the missed opportunity preceded the change of pitcher.
        for errorFirst in [true, false] {
            let store = newGame()
            let starter = store.currentPitcher.id
            for _ in 0..<2 { XCTAssertTrue(store.applyPlay(.groundOut)) }
            store.recordIntentionalWalk()
            if errorFirst { XCTAssertTrue(store.applyPlay(.error, defensivePlay: .error(at: .shortstop))) }
            else { store.recordIntentionalWalk() }
            let reliever = try replacePitcher(store)
            if !errorFirst { XCTAssertTrue(store.applyPlay(.error, defensivePlay: .error(at: .shortstop))) }
            XCTAssertTrue(store.applyPlay(.homeRun))
            XCTAssertEqual(store.game.pitching[starter]?.runs, 2)
            XCTAssertEqual(store.game.pitching[starter]?.earnedRuns, 0)
            XCTAssertEqual(store.game.pitching[reliever]?.runs, errorFirst ? 1 : 2)
            XCTAssertEqual(store.game.pitching[reliever]?.earnedRuns, errorFirst ? 1 : 0)
            try checkReplay(store)
        }
    }

    func testRetiringTheSameRunnerDoesNotConsumeAnotherVirtualOutEvenAfterPinchRunner() throws {
        let store = newGame()
        let pitcher = store.currentPitcher.id
        XCTAssertTrue(store.applyPlay(.groundOut))
        XCTAssertTrue(store.applyPlay(.error, defensivePlay: .error(at: .shortstop)))
        let replacement = try XCTUnwrap(store.battingBenchPlayers.first)
        store.replaceRunner(on: .first, with: replacement)
        XCTAssertTrue(store.recordRunnerEvent(.pickoff, decisions: store.suggestedRunnerEventDecisions(for: .pickoff)))
        XCTAssertEqual(store.game.outs, 2)
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 1)
        try checkReplay(store)
    }

    func testErrorAdvanceMayBeIrrelevantOrRequireReview() throws {
        let store = newGame()
        let pitcher = store.currentPitcher.id
        let error = PlayAction(kind: .fieldingError, legs: [.init(origin: 0, from: 1, to: 3)], errorPosition: 9)
        XCTAssertTrue(store.applyPlay(.single, followUps: [error]))
        XCTAssertTrue(store.applyPlay(.single))
        let run = try XCTUnwrap(store.game.scoringEvents?.indices.last)
        XCTAssertEqual(store.game.pitching[pitcher]?.runs, 1)
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 0)
        XCTAssertEqual(store.game.scoringEvents?[run].needsReview, true)
        XCTAssertTrue(store.game.scoringEvents?[run].reviewNote?.contains("自责分") == true)
        XCTAssertEqual(store.game.playLog.last?.isIncomplete, true)
        try checkReplay(store)
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 3)
        XCTAssertEqual(store.game.scoringEvents?[run].needsReview, false)
        store.undo()
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 0)
        XCTAssertEqual(store.game.scoringEvents?[run].needsReview, true)
        store.redo()
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 3)
        try checkReplay(store)
    }

    func testPassedBallVersusWildPitchAndLaterHomeRunAfterRelief() throws {
        for kind in [RunnerEventKind.passedBall, .wildPitch] {
            let store = newGame()
            let starter = store.currentPitcher.id
            XCTAssertTrue(store.applyPlay(.triple))
            XCTAssertTrue(store.recordRunnerEvent(kind, decisions: store.suggestedRunnerEventDecisions(for: kind)))
            XCTAssertEqual(store.game.pitching[starter]?.earnedRuns, kind == .passedBall ? 0 : 1)
            let reliever = try replacePitcher(store)
            let saved = try JSONEncoder().encode(store.game)
            store.game = try JSONDecoder().decode(GameState.self, from: saved)
            XCTAssertTrue(store.applyPlay(.homeRun))
            XCTAssertEqual(store.game.pitching[starter]?.runs, 1)
            XCTAssertEqual(store.game.pitching[starter]?.earnedRuns, 1)
            XCTAssertEqual(store.game.pitching[reliever]?.earnedRuns, 1)
            try checkReplay(store)
        }
    }

    func testFourthBallRetainsForcedRunAndThirdStrikeDistinguishesWPFromPB() throws {
        for passed in [false, true] {
            let store = newGame()
            let pitcher = store.currentPitcher.id
            for _ in 0..<3 { store.recordIntentionalWalk() }
            for _ in 0..<3 { store.recordPitch(.ball) }
            let fourth = PlayRuling(pitchCase: passed ? "fourthBallPB" : "fourthBallWP", pitchAdvances: [2, 4])
            XCTAssertTrue(store.recordPitch(.ball, playRuling: fourth), store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.pitching[pitcher]?.runs, 2)
            XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, passed ? 1 : 2)
            try checkReplay(store)

            let strike = newGame()
            let p = strike.currentPitcher.id
            for _ in 0..<2 { XCTAssertTrue(strike.applyPlay(.groundOut)) }
            for _ in 0..<2 { strike.recordPitch(.calledStrike) }
            let third = PlayRuling(pitchCase: passed ? "thirdStrikePB" : "thirdStrikeWP")
            XCTAssertTrue(strike.recordDroppedThirdStrike(decisions: strike.droppedThirdStrikeDecisions(), playRuling: third),
                          strike.actionErrorMessage ?? "")
            XCTAssertTrue(strike.applyPlay(.homeRun))
            XCTAssertEqual(strike.game.pitching[p]?.runs, 2)
            XCTAssertEqual(strike.game.pitching[p]?.earnedRuns, passed ? 0 : 2)
            try checkReplay(strike)
        }
    }

    func testInterferenceDoesNotCreateThirdOutAndAutomaticRunnerRemainsUnearned() throws {
        let store = newGame()
        let pitcher = store.currentPitcher.id
        for _ in 0..<2 { XCTAssertTrue(store.applyPlay(.groundOut)) }
        XCTAssertTrue(store.applyPlay(.flyOut, playRuling: PlayRuling(battingCall: "interferenceAward")))
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertEqual(store.game.pitching[pitcher]?.runs, 2)
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 1)
        try checkReplay(store)

        let extra = newGame()
        extra.game.inning = 7
        extra.game.homeRunsByInning.append(0)
        extra.game.awayRunsByInning.append(0)
        extra.confirmExtraInning(useTiebreak: true)
        extra.placeTiebreakRunner(try XCTUnwrap(extra.recommendedTiebreakRunner))
        let old = extra.currentPitcher.id
        let next = try replacePitcher(extra)
        XCTAssertTrue(extra.applyPlay(.homeRun))
        XCTAssertEqual(extra.game.pitching[old]?.runs, 1)
        XCTAssertEqual(extra.game.pitching[old]?.earnedRuns, 0)
        XCTAssertEqual(extra.game.pitching[next]?.earnedRuns, 1)
        try checkReplay(extra)
    }

    func testCorrectionUsesAcceptedHitWhenEveryoneAdvancesDespiteInterference() throws {
        let store = newGame()
        let pitcher = store.currentPitcher.id
        XCTAssertTrue(store.applyPlay(.single))
        XCTAssertTrue(store.applyPlay(.homeRun))
        var draft = try store.makeCorrectionDraft()
        let index = try XCTUnwrap(draft.journal.operations.firstIndex {
            if case .play(.single, _, _, _) = $0.command { true } else { false }
        })
        draft.journal.operations[index].edited = true
        draft.journal.operations[index].playRuling = PlayRuling(battingCall: "interferenceAward", battingError: 2)
        let preview = store.previewCorrection(draft)
        XCTAssertNil(preview.conflict)
        XCTAssertEqual(preview.journal.operations[index].playRuling?.battingCall, "interferencePlay")
        XCTAssertEqual(preview.game.pitching[pitcher]?.earnedRuns, 2)
        XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 2)
        try checkReplay(store)
    }

    func testInterferenceAwardSurvivesIncompleteHalfAndPitchingChangeOnlyInV1() throws {
        for manual in [false, true] {
            let store = newGame()
            let starter = store.currentPitcher.id
            XCTAssertTrue(store.correctGameState(inning: 1, isTop: true, balls: 0, strikes: 0, outs: 1,
                                                 awayScore: 0, homeScore: 0, batterIndex: 0,
                                                 pitcherID: starter, baseRunners: [:]))
            let batter = store.currentBatter.id
            if manual {
                let award = store.suggestedViolationAdjudication(for: .catcherInterference)
                XCTAssertTrue(store.recordViolation(.catcherInterference, adjudication: award))
            } else {
                XCTAssertTrue(store.recordViolation(.catcherInterference))
            }
            XCTAssertEqual(store.game.earnedRunHalf?.complete, false)
            XCTAssertEqual(store.game.unearnedRunnerIDs, [batter])
            XCTAssertEqual(store.game.scoringEvents?.last?.afterSituation?.unearnedRunnerIDs, [batter])
            let reliever = try replacePitcher(store)
            XCTAssertTrue(store.applyPlay(.homeRun))
            XCTAssertEqual(store.game.pitching[starter]?.runs, 1)
            XCTAssertEqual(store.game.pitching[starter]?.earnedRuns, 0)
            XCTAssertEqual(store.game.pitching[reliever]?.earnedRuns, 1)
            try checkReplay(store)

            var legacy = try store.makeCorrectionDraft()
            for i in legacy.journal.operations.indices { legacy.journal.operations[i].earnedRunVersion = nil }
            let prior = store.previewCorrection(legacy)
            XCTAssertNil(prior.conflict)
            XCTAssertEqual(prior.game.pitching[starter]?.earnedRuns, 1)
            XCTAssertEqual(prior.game.pitching[reliever]?.earnedRuns, 1)
            XCTAssertEqual(store.game.pitching[starter]?.earnedRuns, 0)
        }
    }

    func testManualInterferenceWithCreditedHitDoesNotExcludeBatter() throws {
        let store = newGame()
        let pitcher = store.currentPitcher.id
        let batter = store.currentBatter.id
        var accepted = store.suggestedViolationAdjudication(for: .catcherInterference)
        accepted.battingCredit = .single
        accepted.countsAsAtBat = true
        XCTAssertTrue(store.recordViolation(.catcherInterference, adjudication: accepted))
        XCTAssertFalse((store.game.unearnedRunnerIDs ?? []).contains(batter))
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 2)
        try checkReplay(store)
    }

    func testManualAwardChargesInheritedRunToItsOwnerAndPreservesLegacy() throws {
        let store = newGame()
        let starter = store.currentPitcher.id
        for _ in 0..<3 { store.recordIntentionalWalk() }
        let next = try replacePitcher(store)
        var award = store.suggestedViolationAdjudication(for: .catcherInterference)
        award.runsBattedIn = 1
        award.earnedRuns = 1
        XCTAssertTrue(store.recordViolation(.catcherInterference, adjudication: award))
        XCTAssertEqual(store.game.pitching[starter]?.runs, 1)
        XCTAssertEqual(store.game.pitching[starter]?.earnedRuns, 1)
        XCTAssertEqual(store.game.pitching[next]?.runs, 0)
        XCTAssertEqual(store.game.pitching[next]?.earnedRuns, 0)
        try checkReplay(store)
        var legacy = try store.makeCorrectionDraft()
        for i in legacy.journal.operations.indices { legacy.journal.operations[i].earnedRunVersion = nil }
        let old = store.previewCorrection(legacy)
        XCTAssertNil(old.conflict)
        XCTAssertEqual(old.game.pitching[starter]?.earnedRuns, 0)
        XCTAssertEqual(old.game.pitching[next]?.earnedRuns, 1)
        XCTAssertEqual(store.game.pitching[next]?.earnedRuns, 0)
    }

    private func scoreTwoOnManualDouble(_ store: GameStore, earned: Int) {
        var award = store.suggestedViolationAdjudication(for: .catcherInterference)
        award.countsAsAtBat = true
        award.battingCredit = .double
        award.runsBattedIn = 2
        award.earnedRuns = earned
        for index in award.runnerDecisions.indices {
            let batter = award.runnerDecisions[index].origin == .batter
            award.runnerDecisions[index].destination = batter ? .base(.second) : .score
        }
        XCTAssertTrue(store.recordViolation(.catcherInterference, adjudication: award), store.actionErrorMessage ?? "")
    }

    private func exportSplit(_ store: GameStore, name: String) throws {
        let bytes = try JSONEncoder().encode(LocalBackup(snapshot: store.makeRosterSnapshot()))
        let source = try BackupMergeSource.decode(bytes)
        let game = try XCTUnwrap(source.snapshot.games.first)
        try BackupGameVersion.validateIncoming(game)
        XCTAssertEqual(game.state.pitching, store.game.pitching)
        let folder = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Cross38", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try bytes.write(to: folder.appendingPathComponent("ios-split-\(name).bmbackup"), options: .atomic)
    }

    func testManualAwardSplitsOnlyKnownTotalsAndSupportsPerPitcherReview() throws {
        for total in 0...2 {
            let store = newGame()
            let starter = store.currentPitcher.id
            store.recordIntentionalWalk()
            let next = try replacePitcher(store)
            store.recordIntentionalWalk()
            scoreTwoOnManualDouble(store, earned: total)
            XCTAssertEqual(store.game.awayScore, 2)
            for pitcher in [starter, next] {
                XCTAssertEqual(store.game.pitching[pitcher]?.runs, 1)
                XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, total == 2 ? 1 : 0)
            }
            let event = try XCTUnwrap(store.game.scoringEvents?.last)
            XCTAssertEqual(event.needsReview, total == 1)
            try checkReplay(store)
            guard total == 1 else { continue }
            try exportSplit(store, name: "pending")
            XCTAssertTrue(event.reviewNote?.contains("自责分") == true)
            XCTAssertFalse(store.reviewPendingEvent(id: event.id, title: event.title, category: .violation,
                                                    notation: event.notation, primaryPlayerID: event.primaryPlayerID,
                                                    secondaryPlayerID: event.secondaryPlayerID, ballStatus: event.ballStatus,
                                                    resolvedOutcome: event.resolvedOutcome, note: "未分配"))
            XCTAssertTrue(store.actionErrorMessage?.contains("历史纠错") == true)
            XCTAssertTrue(store.recordPitch(.ball))
            var draft = try store.makeCorrectionDraft()
            let i = try XCTUnwrap(draft.journal.operations.firstIndex { $0.eventIDs.contains(event.id) })
            draft.journal.operations[i].edited = true
            draft.journal.operations[i].statisticsRuling = HistoryStatisticsRuling(
                runsBattedIn: 2, earnedRuns: [starter: 1, next: 1], unearnedRunnerIDs: [])
            XCTAssertFalse(store.previewCorrection(draft).canSave)
            draft.journal.operations[i].statisticsRuling?.earnedRuns[next] = 0
            XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.pitching[starter]?.earnedRuns, 1)
            XCTAssertEqual(store.game.pitching[next]?.earnedRuns, 0)
            XCTAssertEqual(store.game.scoringEvents?.first(where: { $0.id == event.id })?.needsReview, false)
            XCTAssertEqual(store.game.balls, 1)
            try checkReplay(store)
            try exportSplit(store, name: "reviewed")
        }
    }

    func testManualAwardExcludesInheritedAutomaticRunnerBeforeSplitting() throws {
        let store = newGame()
        store.game.inning = 7
        store.game.homeRunsByInning.append(0)
        store.game.awayRunsByInning.append(0)
        store.confirmExtraInning(useTiebreak: true)
        store.placeTiebreakRunner(try XCTUnwrap(store.recommendedTiebreakRunner))
        let starter = store.currentPitcher.id
        let next = try replacePitcher(store)
        store.recordIntentionalWalk()
        scoreTwoOnManualDouble(store, earned: 1)
        XCTAssertEqual(store.game.pitching[starter]?.runs, 1)
        XCTAssertEqual(store.game.pitching[starter]?.earnedRuns, 0)
        XCTAssertEqual(store.game.pitching[next]?.earnedRuns, 1)
        XCTAssertEqual(store.game.scoringEvents?.last?.needsReview, false)
        try checkReplay(store)
    }

    func testManualRulingHasPriorityAndLegacyOperationsKeepOldTotals() throws {
        let store = newGame()
        let pitcher = store.currentPitcher.id
        XCTAssertTrue(store.applyPlay(.triple))
        XCTAssertTrue(store.recordRunnerEvent(.passedBall, decisions: store.suggestedRunnerEventDecisions(for: .passedBall)))
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 2)
        var draft = try store.makeCorrectionDraft()
        for i in draft.journal.operations.indices { draft.journal.operations[i].earnedRunVersion = nil }
        let legacy = store.previewCorrection(draft)
        XCTAssertNil(legacy.conflict)
        XCTAssertEqual(legacy.game.pitching[pitcher]?.earnedRuns, 1)
        XCTAssertNil(legacy.game.earnedRunHalf)
        // A manual verdict on the later HR controls that run alone. The
        // previous PB still earns its own delayed credit exactly once.
        draft = try store.makeCorrectionDraft()
        let last = try XCTUnwrap(draft.journal.operations.indices.last)
        draft.journal.operations[last].statisticsRuling = HistoryStatisticsRuling(
            runsBattedIn: 1, earnedRuns: [pitcher: 1], unearnedRunnerIDs: [])
        let reviewedHR = store.previewCorrection(draft)
        XCTAssertNil(reviewedHR.conflict)
        XCTAssertEqual(reviewedHR.game.pitching[pitcher]?.earnedRuns, 2)
        draft = try store.makeCorrectionDraft()
        let i = try XCTUnwrap(draft.journal.operations.firstIndex { if case .runner = $0.command { true } else { false } })
        draft.journal.operations[i].statisticsRuling = HistoryStatisticsRuling(runsBattedIn: 0, earnedRuns: [pitcher: 0], unearnedRunnerIDs: [])
        draft.journal.operations[i].edited = true
        let reviewed = store.previewCorrection(draft)
        XCTAssertNil(reviewed.conflict)
        XCTAssertEqual(reviewed.game.pitching[pitcher]?.earnedRuns, 1)
        XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 1)
        try checkReplay(store)
    }

    func testCorrectingMissedThirdOutRecomputesAllSubsequentRuns() throws {
        let store = newGame()
        let pitcher = store.currentPitcher.id
        for _ in 0..<2 { XCTAssertTrue(store.applyPlay(.groundOut)) }
        XCTAssertTrue(store.applyPlay(.error, defensivePlay: .error(at: .rightField)))
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 0)
        var draft = try store.makeCorrectionDraft()
        let i = try XCTUnwrap(draft.journal.operations.firstIndex { if case .play(.error, _, _, _) = $0.command { true } else { false } })
        guard case .play(_, _, let moves, _) = draft.journal.operations[i].command else { return XCTFail() }
        draft.journal.operations[i].command = .play(.single, nil, moves, nil)
        draft.journal.operations[i].edited = true
        let preview = store.previewCorrection(draft)
        XCTAssertNil(preview.conflict)
        XCTAssertEqual(preview.game.pitching[pitcher]?.earnedRuns, 2)
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 0)
        XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 2)
        try checkReplay(store)
    }
}

extension EarnedRunReconstructionTests {
    func testBasesLoadedForceAtHomeTransfersOldestLiabilityToLeadSurvivorOnlyInV1() throws {
        let store = newGame()
        let starter = store.currentPitcher.id
        store.recordIntentionalWalk()
        let reliever = try replacePitcher(store)
        store.recordIntentionalWalk()
        XCTAssertTrue(store.applyPlay(.single))
        let leadSurvivor = try XCTUnwrap(store.game.baseRunners[.second])
        let newBatter = store.currentBatter.id
        let force = store.suggestedRunnerDecisions(for: .fieldersChoice).map { move in
            var copy = move
            switch move.origin {
            case .batter: copy.destination = .base(.first)
            case .base(.first): copy.destination = .base(.second)
            case .base(.second): copy.destination = .base(.third)
            case .base(.third): copy.destination = .out
            }
            return copy
        }
        XCTAssertTrue(store.applyPlay(.fieldersChoice, decisions: force), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.runnerPitcherIDs?[leadSurvivor.id], starter)
        XCTAssertEqual(store.game.runnerPitcherIDs?[newBatter], reliever)
        XCTAssertTrue(store.applyPlay(.double))
        XCTAssertEqual(store.game.pitching[starter]?.runs, 1)
        XCTAssertEqual(store.game.pitching[starter]?.earnedRuns, 1)
        XCTAssertEqual(store.game.pitching[reliever]?.runs, 1)
        XCTAssertEqual(store.game.pitching[reliever]?.earnedRuns, 1)
        try checkReplay(store)

        var legacy = try store.makeCorrectionDraft()
        for i in legacy.journal.operations.indices { legacy.journal.operations[i].earnedRunVersion = nil }
        let prior = store.previewCorrection(legacy)
        XCTAssertNil(prior.conflict)
        XCTAssertEqual(prior.game.pitching[starter]?.runs, 0)
        XCTAssertEqual(prior.game.pitching[reliever]?.runs, 2)
        XCTAssertEqual(prior.game.runnerPitcherIDs?[newBatter], starter)
        XCTAssertEqual(store.game.pitching[starter]?.runs, 1)
    }

    func testMissedDoublePlayAndSacrificeErrorSupplyOnlyMissingOut() throws {
        for drop in [true, false] {
            let store = newGame()
            let pitcher = store.currentPitcher.id
            XCTAssertTrue(store.applyPlay(.groundOut))
            XCTAssertTrue(store.applyPlay(.single))
            let runner = try XCTUnwrap(store.game.baseRunners[.first])
            let moves = [RunnerDecision(player: runner, origin: .base(.first), destination: .out),
                         RunnerDecision(player: store.currentBatter, origin: .batter, destination: .base(.first))]
            let ruling = PlayRuling(battingCall: drop ? "doublePlayDrop" : "doublePlayWide",
                                    battingRoute: [6, 4, 3], battingError: drop ? 3 : nil)
            XCTAssertTrue(store.applyPlay(.fieldersChoice, decisions: moves, playRuling: ruling), store.actionErrorMessage ?? "")
            XCTAssertTrue(store.applyPlay(.homeRun))
            XCTAssertEqual(store.game.outs, 2)
            XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, drop ? 0 : 2)
            try checkReplay(store)
        }

        let sacrifice = newGame()
        let p = sacrifice.currentPitcher.id
        XCTAssertTrue(sacrifice.applyPlay(.triple))
        let moves = sacrifice.suggestedRunnerDecisions(for: .sacrificeFly, batterDestination: .base(.first))
        let ruling = PlayRuling(battingCall: "sacrificeError", battingRoute: [9], battingError: 9)
        XCTAssertTrue(sacrifice.applyPlay(.sacrificeFly, decisions: moves, playRuling: ruling), sacrifice.actionErrorMessage ?? "")
        XCTAssertEqual(sacrifice.game.pitching[p]?.earnedRuns, 1)
        XCTAssertTrue(sacrifice.applyPlay(.homeRun))
        XCTAssertEqual(sacrifice.game.pitching[p]?.runs, 3)
        XCTAssertEqual(sacrifice.game.pitching[p]?.earnedRuns, 2)
        try checkReplay(sacrifice)
    }
}

extension EarnedRunReconstructionTests {
    func testMissingHandoffProjectionCanBeReplayedButTamperedTotalsOrProjectionAreRejected() throws {
        let store = newGame()
        let pitcher = store.currentPitcher.id
        XCTAssertTrue(store.applyPlay(.triple))
        XCTAssertTrue(store.recordRunnerEvent(.passedBall, decisions: store.suggestedRunnerEventDecisions(for: .passedBall)))
        let source = try XCTUnwrap(store.activeStoredGame)
        XCTAssertEqual(source.state.earnedRunHalf?.earlyRuns.first?.pitcher, pitcher)
        var incoming = source
        incoming.state.earnedRunHalf = nil
        let restored = try BackupGameVersion.restoringHalf(incoming)
        XCTAssertEqual(restored.state.earnedRunHalf, source.state.earnedRunHalf)
        try BackupGameVersion.validateIncoming(restored)
        incoming.state.pitching[pitcher]?.earnedRuns = 1
        XCTAssertThrowsError(try BackupGameVersion.restoringHalf(incoming))
        var invalid = source
        invalid.state.earnedRunHalf?.earlyRuns.removeAll()
        XCTAssertThrowsError(try BackupGameVersion.validateIncoming(invalid))
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 0)
        store.game = restored.state
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertEqual(store.game.pitching[pitcher]?.earnedRuns, 2)
        try checkReplay(store)
    }
}

extension EarnedRunReconstructionTests {
    func testManualRulingCannotChargeAutomaticRunToOriginalPitcherInV1() throws {
        let store = newGame()
        store.game.inning = 7
        store.game.homeRunsByInning.append(0)
        store.game.awayRunsByInning.append(0)
        store.confirmExtraInning(useTiebreak: true)
        store.placeTiebreakRunner(try XCTUnwrap(store.recommendedTiebreakRunner))
        let starter = store.currentPitcher.id
        let reliever = try replacePitcher(store)
        XCTAssertTrue(store.applyPlay(.homeRun))
        var draft = try store.makeCorrectionDraft()
        let i = try XCTUnwrap(draft.journal.operations.indices.last)
        draft.journal.operations[i].statisticsRuling = HistoryStatisticsRuling(
            runsBattedIn: 2, earnedRuns: [starter: 1, reliever: 1], unearnedRunnerIDs: [])
        let invalid = store.previewCorrection(draft)
        XCTAssertFalse(invalid.canSave)
        XCTAssertTrue(invalid.conflict?.contains("自动跑者") == true)
        XCTAssertEqual(store.game.pitching[starter]?.earnedRuns, 0)
        draft.journal.operations[i].statisticsRuling?.earnedRuns[starter] = 0
        let valid = store.previewCorrection(draft)
        XCTAssertNil(valid.conflict)
        XCTAssertEqual(valid.game.pitching[starter]?.earnedRuns, 0)
        XCTAssertEqual(valid.game.pitching[reliever]?.earnedRuns, 1)
        draft.journal.operations[i].earnedRunVersion = nil
        draft.journal.operations[i].statisticsRuling?.earnedRuns[starter] = 1
        let old = store.previewCorrection(draft)
        XCTAssertNil(old.conflict)
        XCTAssertEqual(old.game.pitching[starter]?.earnedRuns, 1)
    }
}

extension EarnedRunReconstructionTests {
    func testInstallingSharedCopyRebuildsOnlyVersionedHalfAndRejectsDamagedReplacement() throws {
        let sender = newGame()
        let pitcher = sender.currentPitcher.id
        XCTAssertTrue(sender.applyPlay(.triple))
        XCTAssertTrue(sender.recordRunnerEvent(.passedBall, decisions: sender.suggestedRunnerEventDecisions(for: .passedBall)))
        var received = try XCTUnwrap(sender.activeStoredGame)
        received.sharedGameID = UUID()
        received.sharedTeamID = UUID()
        received.state.earnedRunHalf = nil
        let receiver = GameStore(persistenceURL: nil)
        try receiver.installSharedCopy(received)
        let installed = try XCTUnwrap(receiver.games.first { $0.id == received.id })
        XCTAssertEqual(installed.state.earnedRunHalf, sender.game.earnedRunHalf)
        XCTAssertEqual(installed.state.earnedRunHalf?.earlyRuns.first?.pitcher, pitcher)
        try receiver.installSharedCopy(received)
        XCTAssertEqual(receiver.games.first { $0.id == received.id }, installed)
        received.state.pitching[pitcher]?.earnedRuns = 1
        XCTAssertThrowsError(try receiver.installSharedCopy(received))
        XCTAssertEqual(receiver.games.first { $0.id == received.id }, installed)
        var legacy = received
        legacy.id = UUID()
        legacy.sharedGameID = UUID()
        legacy.state.historyJournal = nil
        try receiver.installSharedCopy(legacy)
        XCTAssertEqual(receiver.games.first { $0.id == legacy.id }, legacy)
    }
}

extension EarnedRunReconstructionTests {
    func testCancellingHomerBeforeReviewRestoresRunnersAndPitcherLiability() throws {
        let store = newGame()
        let starter = store.currentPitcher.id
        store.recordIntentionalWalk()
        let next = try replacePitcher(store)
        store.recordIntentionalWalk()
        let batter = store.currentBatter.id
        var award = store.suggestedViolationAdjudication(for: .catcherInterference)
        award.previousPlayDisposition = .cancel
        award.countsAsAtBat = true
        award.battingCredit = .double
        award.runsBattedIn = 2
        award.earnedRuns = 1
        for index in award.runnerDecisions.indices {
            let isBatter = award.runnerDecisions[index].origin == .batter
            award.runnerDecisions[index].destination = isBatter ? .base(.second) : .score
        }
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertEqual(store.game.awayScore, 3)
        XCTAssertTrue(store.recordViolation(.catcherInterference, adjudication: award), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.awayScore, 2)
        XCTAssertEqual(store.game.batting[batter]?.runsBattedIn, 2)
        let event = try XCTUnwrap(store.game.scoringEvents?.last)
        XCTAssertTrue(event.needsReview)
        try checkReplay(store)
        try exportSplit(store, name: "cancel-pending")
        XCTAssertTrue(store.recordPitch(.ball))
        var draft = try store.makeCorrectionDraft()
        let i = try XCTUnwrap(draft.journal.operations.firstIndex { $0.eventIDs.contains(event.id) })
        draft.journal.operations[i].edited = true
        draft.journal.operations[i].statisticsRuling = HistoryStatisticsRuling(
            runsBattedIn: 2, earnedRuns: [starter: 1, next: 0], unearnedRunnerIDs: [])
        XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.pitching[starter]?.earnedRuns, 1)
        XCTAssertEqual(store.game.pitching[next]?.earnedRuns, 0)
        XCTAssertEqual(store.game.batting[batter]?.runsBattedIn, 2)
        XCTAssertEqual(store.game.awayScore, 2)
        XCTAssertEqual(store.game.balls, 1)
        try checkReplay(store)
        try exportSplit(store, name: "cancel-reviewed")
    }
}
