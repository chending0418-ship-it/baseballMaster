import XCTest
@testable import BaseballMaster

@MainActor
final class PitchRulingTests: XCTestCase {
    private func newGame() -> GameStore {
        let store = GameStore(persistenceURL: nil)
        let lineup = store.currentTeam!.players.prefix(9).enumerated().map {
            LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: FieldPosition.allCases[$0.offset])
        }
        XCTAssertNotNil(store.startNewGame(opponent: store.opponentTeams[0], isHome: false, rules: GameRules(), lineup: lineup))
        return store
    }

    private func fielder(_ store: GameStore, _ position: Int) throws -> UUID {
        try XCTUnwrap(store.activeFielders.first { $0.primaryPosition.rawValue == position }?.id)
    }

    private func verify(_ store: GameStore, _ ruling: PlayRuling) throws {
        let original = store.game
        let event = try XCTUnwrap(original.scoringEvents?.last(where: { $0.playRuling != nil }))
        XCTAssertEqual(event.playRuling, ruling)
        XCTAssertFalse(event.needsReview)
        let copy = try JSONDecoder().decode(GameState.self, from: JSONEncoder().encode(original))
        XCTAssertEqual(copy.historyJournal?.operations.last?.playRuling, ruling)
        XCTAssertEqual(copy.reportFielding, original.reportFielding)
        let replay = store.previewCorrection(try store.makeCorrectionDraft())
        XCTAssertNil(replay.conflict, replay.conflict ?? "")
        XCTAssertTrue(replay.game.historyScoreEquivalent(to: original))
        XCTAssertEqual(replay.game.reportFielding, original.reportFielding)
        let live = LiveSnapshot(try XCTUnwrap(store.activeStoredGame), includeBoxScore: true)
        let details = live.entries.flatMap(\.details).filter { $0.id == event.id.uuidString }
        XCTAssertEqual(details.map(\.text), [event.title + (event.reviewedAt == nil ? "" : "（已复核修订）")])
    }

    func testC01WildPitchThrowingErrorAndLooseBallOutAreDifferent() throws {
        let store = newGame()
        XCTAssertTrue(store.applyPlay(.double))
        let catcher = try fielder(store, 2), third = try fielder(store, 5), pitcher = store.currentPitcher.id
        let pitches = store.game.pitching[pitcher]?.pitches ?? 0
        let action = PlayAction(kind: .throwingError, legs: [.init(origin: 2, from: 3, to: 4)],
                                route: [2], targetBase: 3, errorPosition: 2)
        XCTAssertTrue(store.recordRunnerEvent(.wildPitch, decisions: store.suggestedRunnerEventDecisions(for: .wildPitch),
                                              followUps: [action], runnerPitch: .ball))
        XCTAssertEqual(store.game.pitching[pitcher]?.wildPitches, 1)
        XCTAssertEqual(store.game.homeErrors, 1)
        XCTAssertEqual(store.game.fielding[catcher]?.errors, 1)
        XCTAssertEqual(store.game.awayScore, 1)
        store.undo()
        let out = store.suggestedRunnerEventDecisions(for: .tagOut)
        let ruling = PitchRulingCase.looseBallOut.ruling(route: [2, 5], origin: 2)
        XCTAssertFalse(store.recordRunnerEvent(.wildPitch, decisions: out))
        XCTAssertTrue(store.recordRunnerEvent(.tagOut, decisions: out, runnerPitch: .ball, playRuling: ruling))
        XCTAssertEqual(store.game.pitching[pitcher]?.pitches, pitches + 1)
        XCTAssertEqual(store.game.pitching[pitcher]?.wildPitches, 0)
        XCTAssertEqual(store.game.reportFielding[catcher]?.passedBalls ?? 0, 0)
        XCTAssertEqual(store.game.fielding[catcher]?.assists, 1)
        XCTAssertEqual(store.game.fielding[third]?.putouts, 1)
        XCTAssertEqual(store.game.batting[out[0].id]?.caughtStealing, 0)
        XCTAssertEqual(store.game.outs, 1)
        try verify(store, ruling)
        store.undo()
        store.recordPitch(.ball)
        let events = store.game.scoringEvents?.count
        XCTAssertTrue(store.recordRunnerEvent(.tagOut, decisions: out, runnerPitch: .ball, amendLastPitch: true, playRuling: ruling),
                      store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.pitching[pitcher]?.pitches, pitches + 1)
        XCTAssertEqual(store.game.scoringEvents?.count, events)
        try verify(store, ruling)
    }

    func testC02ForcedRBIAndExtraRunCountOnceAndCanBeReclassified() throws {
        let store = newGame()
        for _ in 0..<3 { store.recordIntentionalWalk() }
        for _ in 0..<3 { store.recordPitch(.ball) }
        let batter = store.currentBatter.id, pitcher = store.currentPitcher.id, catcher = try fielder(store, 2)
        let before = store.game
        let wp = PitchRulingCase.fourthBallWP.ruling(advances: [2, 4])
        XCTAssertTrue(store.recordPitch(.ball, playRuling: wp))
        XCTAssertEqual(store.game.playLog.count, before.playLog.count + 1)
        XCTAssertEqual(store.game.awayScore, 2)
        XCTAssertEqual(store.game.batting[batter]?.walks, 1)
        XCTAssertEqual(store.game.batting[batter]?.runsBattedIn, 1)
        XCTAssertEqual(store.game.pitching[pitcher]?.wildPitches, 1)
        XCTAssertEqual(store.game.pitching[pitcher]?.pitches, 4)
        XCTAssertEqual(store.game.balls, 0)
        XCTAssertNil(store.game.baseRunners[.third])
        try verify(store, wp)
        store.undo()
        XCTAssertTrue(store.game.historyScoreEquivalent(to: before))
        store.redo()
        var draft = try store.makeCorrectionDraft()
        let last = try XCTUnwrap(draft.journal.operations.indices.last)
        let pb = PitchRulingCase.fourthBallPB.ruling(advances: [2, 4])
        draft.journal.operations[last].playRuling = pb
        draft.journal.operations[last].edited = true
        XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.pitching[pitcher]?.wildPitches, 0)
        XCTAssertEqual(store.game.reportFielding[catcher]?.passedBalls, 1)
        XCTAssertEqual(store.game.batting[batter]?.runsBattedIn, 1)
        XCTAssertEqual(store.game.awayScore, 2)
        try verify(store, pb)
    }

    func testC02OnlyForcedAdvancesAreAnOrdinaryWalkAndInvalidPathsAreAtomic() throws {
        let store = newGame()
        for _ in 0..<3 { store.recordIntentionalWalk() }
        for _ in 0..<3 { store.recordPitch(.ball) }
        let before = store.game
        for path in [[2], [2, 3], [1, 3], [2, 4, 2, 4], [4, 4], [1, 4]] {
            XCTAssertFalse(store.recordPitch(.ball, playRuling: PitchRulingCase.fourthBallWP.ruling(advances: path)))
            XCTAssertTrue(store.game == before)
        }
        XCTAssertFalse(store.recordPitch(.calledStrike, playRuling: PitchRulingCase.fourthBallPB.ruling(advances: [2, 4])))
        XCTAssertFalse(store.recordPitch(.ball, playRuling: PlayRuling(pitchCase: "unknown")))
        XCTAssertTrue(store.game == before)
        XCTAssertTrue(store.recordPitch(.ball, playRuling: PitchRulingCase.fourthBallWP.ruling()))
        XCTAssertEqual(store.game.awayScore, 1)
        XCTAssertEqual(store.game.batting[before.currentBatter.id]?.runsBattedIn, 1)
        XCTAssertEqual(store.game.pitching[before.currentPitcher.id]?.wildPitches, 0)
        XCTAssertNil(store.game.historyJournal?.operations.last?.playRuling)
    }

    func testC02RemovingLastExtraAdvanceInCorrectionRestoresOnlyForcedWalk() throws {
        for choice in [PitchRulingCase.fourthBallWP, .fourthBallPB] {
            let store = newGame()
            for _ in 0..<3 { store.recordIntentionalWalk() }
            for _ in 0..<3 { store.recordPitch(.ball) }
            let batter = store.currentBatter.id, pitcher = store.currentPitcher.id, catcher = try fielder(store, 2)
            let extra = choice.ruling(advances: [2, 4])
            XCTAssertEqual(extra.editorSubmission(for: .pitch(.ball)), extra)
            XCTAssertTrue(store.recordPitch(.ball, playRuling: extra))
            var draft = try store.makeCorrectionDraft()
            let index = try XCTUnwrap(draft.journal.operations.indices.last)
            let command = draft.journal.operations[index].command
            let selection = choice.ruling().editorSubmission(for: command)
            XCTAssertNil(selection)
            draft.journal.operations[index].playRuling = selection
            draft.journal.operations[index].edited = true
            XCTAssertNil(store.previewCorrection(draft).conflict)
            XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.awayScore, 1)
            XCTAssertNotNil(store.game.baseRunners[.third])
            XCTAssertEqual(store.game.batting[batter]?.runsBattedIn, 1)
            XCTAssertEqual(store.game.pitching[pitcher]?.pitches, 4)
            XCTAssertEqual(store.game.pitching[pitcher]?.wildPitches, 0)
            XCTAssertEqual(store.game.reportFielding[catcher]?.passedBalls ?? 0, 0)
            XCTAssertNil(store.game.historyJournal?.operations.last?.playRuling)
            let replay = store.previewCorrection(try store.makeCorrectionDraft())
            XCTAssertNil(replay.conflict)
            XCTAssertTrue(replay.game.historyScoreEquivalent(to: store.game))
        }
        let invalid = PlayRuling(pitchCase: "fourthBallWP", pitchRoute: [2])
        XCTAssertEqual(invalid.editorSubmission(for: .pitch(.ball)), invalid)
    }

    func testC03SafeStrikeoutByCause() throws {
        for ruling in [PitchRulingCase.thirdStrikeWP.ruling(), PitchRulingCase.thirdStrikePB.ruling(),
                       PitchRulingCase.thirdStrikeThrowError.ruling(route: [2], error: 2),
                       PitchRulingCase.thirdStrikeCatchError.ruling(route: [2, 3], error: 3)] {
            let store = newGame()
            store.recordPitch(.calledStrike)
            store.recordPitch(.swingingStrike)
            let batter = store.currentBatter.id, pitcher = store.currentPitcher.id
            let catcher = try fielder(store, 2), first = try fielder(store, 3)
            XCTAssertTrue(store.recordDroppedThirdStrike(decisions: store.droppedThirdStrikeDecisions(), playRuling: ruling))
            XCTAssertEqual(store.game.batting[batter]?.strikeouts, 1)
            XCTAssertEqual(store.game.pitching[pitcher]?.strikeouts, 1)
            XCTAssertEqual(store.game.pitching[pitcher]?.pitches, 3)
            XCTAssertEqual(store.game.baseRunners[.first]?.id, batter)
            XCTAssertEqual(store.game.outs, 0)
            XCTAssertEqual(store.game.pitching[pitcher]?.wildPitches, ruling.pitchDecision == .thirdStrikeWP ? 1 : 0)
            XCTAssertEqual(store.game.reportFielding[catcher]?.passedBalls ?? 0, ruling.pitchDecision == .thirdStrikePB ? 1 : 0)
            XCTAssertEqual(store.game.homeErrors, ruling.pitchErrorPosition == nil ? 0 : 1)
            XCTAssertEqual(store.game.fielding[catcher]?.errors ?? 0, ruling.pitchErrorPosition == 2 ? 1 : 0)
            XCTAssertEqual(store.game.fielding[catcher]?.assists ?? 0, ruling.pitchErrorPosition == 3 ? 1 : 0)
            XCTAssertEqual(store.game.fielding[first]?.errors ?? 0, ruling.pitchErrorPosition == 3 ? 1 : 0)
            try verify(store, ruling)
        }
    }

    func testC03ThrowToFirstOtherRunnerAdvancesAndNoThirdOutRun() throws {
        for twoOuts in [false, true] {
            let store = newGame()
            if twoOuts { for _ in 0..<2 { XCTAssertTrue(store.applyPlay(.groundOut)) } }
            XCTAssertTrue(store.applyPlay(.triple))
            store.recordPitch(.calledStrike)
            store.recordPitch(.calledStrike)
            let catcher = try fielder(store, 2), first = try fielder(store, 3)
            var moves = store.droppedThirdStrikeDecisions()
            moves[0].destination = .score
            moves[1].destination = .out
            let ruling = PitchRulingCase.thirdStrikeOut.ruling(route: [2, 3])
            XCTAssertTrue(store.recordDroppedThirdStrike(decisions: moves, playRuling: ruling))
            XCTAssertEqual(store.game.awayScore, twoOuts ? 0 : 1)
            XCTAssertEqual(store.game.fielding[catcher]?.assists, 1)
            XCTAssertEqual(store.game.fielding[first]?.putouts, 1)
            XCTAssertEqual(store.game.batting[moves[1].id]?.runsBattedIn, 0)
            XCTAssertTrue(store.game.playLog.contains { $0.text.contains("野手选择") })
            try verify(store, ruling)
        }
    }

    func testC03OccupiedFirstAutomaticOutOrEligibleWithTwoOuts() throws {
        for twoOuts in [false, true] {
            let store = newGame()
            if twoOuts { for _ in 0..<2 { XCTAssertTrue(store.applyPlay(.groundOut)) } }
            XCTAssertTrue(store.applyPlay(.single))
            store.recordPitch(.calledStrike)
            store.recordPitch(.calledStrike)
            let catcher = try fielder(store, 2)
            let batter = store.currentBatter.id
            let pb = PitchRulingCase.thirdStrikePB.ruling()
            var moves = store.droppedThirdStrikeDecisions()
            if !twoOuts {
                let automatic = PitchRulingCase.thirdStrikeAutomatic.ruling()
                XCTAssertTrue(store.recordDroppedThirdStrike(decisions: moves, playRuling: automatic))
                XCTAssertEqual(store.game.outs, 1)
                try verify(store, automatic)
                store.undo()
                XCTAssertFalse(store.recordDroppedThirdStrike(decisions: moves, playRuling: pb))
            }
            moves[0].destination = .base(.second)
            XCTAssertTrue(store.recordDroppedThirdStrike(decisions: moves, playRuling: pb))
            XCTAssertEqual(store.game.baseRunners[.first]?.id, twoOuts ? batter : nil)
            XCTAssertEqual(store.game.baseRunners[.second]?.id, moves[0].id)
            XCTAssertEqual(store.game.outs, twoOuts ? 2 : 1)
            XCTAssertEqual(store.game.reportFielding[catcher]?.passedBalls, 1)
            XCTAssertEqual(store.game.fielding[catcher]?.putouts ?? 0, twoOuts ? 0 : 1)
            try verify(store, pb)
        }
    }

    func testC04StealAndExtraBaseOrDroppedThrow() throws {
        let store = newGame()
        XCTAssertTrue(store.applyPlay(.single))
        let catcher = try fielder(store, 2), second = try fielder(store, 4)
        var moves = store.suggestedRunnerEventDecisions(for: .stolenBase)
        let runner = moves[0].id
        let error = PlayAction(kind: .throwingError, legs: [.init(origin: 1, from: 2, to: 3)],
                               route: [2], targetBase: 2, errorPosition: 2)
        XCTAssertTrue(store.recordRunnerEvent(.stolenBase, decisions: moves, followUps: [error]))
        XCTAssertEqual(store.game.batting[runner]?.stolenBases, 1)
        XCTAssertEqual(store.game.baseRunners[.third]?.id, runner)
        XCTAssertEqual(store.game.fielding[catcher]?.errors, 1)
        store.undo()
        XCTAssertTrue(store.recordRunnerEvent(.stolenBase, decisions: moves, runnerPitch: .ball))
        XCTAssertEqual(store.game.homeErrors, 0)
        XCTAssertEqual(store.game.reportFielding[catcher]?.passedBalls ?? 0, 0)
        XCTAssertEqual(store.game.pitching[store.currentPitcher.id]?.wildPitches, 0)
        store.undo()
        moves[0].defense = .caughtStealing(catcherID: catcher, receiverID: second, target: .second)
        XCTAssertTrue(store.recordRunnerEvent(.caughtStealing, decisions: moves))
        XCTAssertEqual(store.game.outs, 0)
        XCTAssertEqual(store.game.batting[runner]?.caughtStealing, 1)
        XCTAssertEqual(store.game.fielding[catcher]?.assists, 1)
        XCTAssertEqual(store.game.fielding[second]?.errors, 1)
    }

    func testC04CaughtStealingOnReceiverErrorDoesNotAnnounceAnOut() throws {
        let store = newGame()
        XCTAssertTrue(store.applyPlay(.single))
        let catcher = try fielder(store, 2), second = try fielder(store, 4)
        var moves = store.suggestedRunnerEventDecisions(for: .stolenBase)
        moves[0].defense = .caughtStealing(catcherID: catcher, receiverID: second, target: .second)
        XCTAssertTrue(store.recordRunnerEvent(.caughtStealing, decisions: moves))
        let event = try XCTUnwrap(store.game.scoringEvents?.last)
        XCTAssertEqual(event.category, .runner)
        XCTAssertEqual(event.notation, "CS")
        XCTAssertTrue(event.title.contains("因接球失误安全进垒"))
        XCTAssertFalse(event.title.contains("出局"))
        XCTAssertEqual(store.game.playLog.last?.text, event.title)
        let live = LiveSnapshot(try XCTUnwrap(store.activeStoredGame), includeBoxScore: true)
        XCTAssertEqual(live.entries.flatMap(\.details).filter { $0.id == event.id.uuidString }.map(\.text), [event.title])
        let replay = store.previewCorrection(try store.makeCorrectionDraft())
        XCTAssertNil(replay.conflict)
        XCTAssertEqual(replay.game.scoringEvents?.last?.category, .runner)
        XCTAssertEqual(replay.game.scoringEvents?.last?.title, event.title)
        store.undo()
        moves[0].destination = .out
        XCTAssertTrue(store.recordRunnerEvent(.caughtStealing, decisions: moves))
        XCTAssertEqual(store.game.scoringEvents?.last?.category, .out)
        XCTAssertTrue(store.game.scoringEvents?.last?.title.contains("盗垒出局") == true)
    }

    func testAmendingSuccessfulStealOrDoubleStealDoesNotDuplicatePitch() throws {
        for twin in [false, true] {
            let store = newGame()
            XCTAssertTrue(store.applyPlay(.single))
            if twin { XCTAssertTrue(store.applyPlay(.single)) }
            store.recordPitch(.calledStrike)
            let before = store.game
            let catcher = try fielder(store, 2), third = try fielder(store, 5)
            let kind: RunnerEventKind = twin ? .doubleSteal : .stolenBase
            var moves = store.suggestedRunnerEventDecisions(for: kind)
            if twin {
                moves[1].destination = .out
                moves[1].defense = .caughtStealing(catcherID: catcher, receiverID: third, target: .third)
            }
            XCTAssertTrue(store.recordRunnerEvent(kind, decisions: moves, runnerPitch: .calledStrike, amendLastPitch: true),
                          store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.playLog.count, before.playLog.count)
            XCTAssertEqual(store.game.strikes, 1)
            XCTAssertEqual(store.game.pitching[before.currentPitcher.id]?.pitches, before.pitching[before.currentPitcher.id]?.pitches)
            XCTAssertEqual(store.game.batting[moves[0].id]?.stolenBases, twin ? 0 : 1)
            XCTAssertEqual(store.game.reportFielding[catcher]?.catcherCaughtStealing ?? 0, twin ? 1 : 0)
            XCTAssertEqual(store.game.outs, twin ? 1 : 0)
            XCTAssertNil(store.lastAttachablePitch)
            let preview = store.previewCorrection(try store.makeCorrectionDraft())
            XCTAssertNil(preview.conflict)
            XCTAssertTrue(preview.game.historyScoreEquivalent(to: store.game))
            XCTAssertEqual(preview.game.reportFielding, store.game.reportFielding)
        }
    }

    func testC05DoubleStealReceiverAndDefensiveIndifference() throws {
        let store = newGame()
        XCTAssertTrue(store.applyPlay(.single))
        let indifference = PitchRulingCase.defensiveIndifference.ruling()
        let advances = store.suggestedRunnerEventDecisions(for: .relayAdvance)
        XCTAssertTrue(store.recordRunnerEvent(.relayAdvance, decisions: advances, playRuling: indifference))
        XCTAssertEqual(store.game.batting[advances[0].id]?.stolenBases, 0)
        XCTAssertEqual(store.game.scoringEvents?.last?.notation, "FC")
        try verify(store, indifference)
        store.undo()
        XCTAssertTrue(store.applyPlay(.single))
        var moves = store.suggestedRunnerEventDecisions(for: .doubleSteal)
        let catcher = try fielder(store, 2), third = try fielder(store, 5)
        moves[1].destination = .out
        moves[1].defense = .caughtStealing(catcherID: catcher, receiverID: third, target: .third)
        XCTAssertTrue(store.recordRunnerEvent(.doubleSteal, decisions: moves))
        XCTAssertEqual(store.game.batting[moves[0].id]?.stolenBases, 0)
        XCTAssertEqual(store.game.batting[moves[1].id]?.caughtStealing, 1)
        XCTAssertEqual(store.game.baseRunners[.second]?.id, moves[0].id)
        XCTAssertEqual(store.game.fielding[catcher]?.assists, 1)
        XCTAssertEqual(store.game.reportFielding[catcher]?.catcherCaughtStealing, 1)
        XCTAssertEqual(store.game.fielding[third]?.putouts, 1)
    }

    func testC06RundownRoutesAndOutDirection() throws {
        for choice in [PitchRulingCase.rundownBack, .rundownForward, .rundownEscape, .rundownError] {
            let store = newGame()
            XCTAssertTrue(store.applyPlay(.single))
            let pitcher = store.currentPitcher.id, first = try fielder(store, 3), short = try fielder(store, 6)
            let pitches = store.game.pitching[pitcher]?.pitches
            let kind = try XCTUnwrap(choice.runnerKind)
            let moves = store.suggestedRunnerEventDecisions(for: kind)
            let ruling = choice.ruling(route: [1, 3, 6, 3, 6, 3], origin: 1, error: choice.isError ? 3 : nil)
            XCTAssertTrue(store.recordRunnerEvent(kind, decisions: moves, playRuling: ruling), store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.pitching[pitcher]?.pitches, pitches)
            XCTAssertEqual(store.game.batting[moves[0].id]?.caughtStealing, choice == .rundownForward ? 1 : 0)
            XCTAssertEqual(store.game.batting[moves[0].id]?.stolenBases, choice == .rundownEscape ? 1 : 0)
            XCTAssertEqual(store.game.fielding[short]?.assists ?? 0, choice.creditsPutout ? 1 : 0)
            XCTAssertEqual(store.game.fielding[first]?.assists ?? 0, choice.creditsPutout ? 1 : 0)
            XCTAssertEqual(store.game.fielding[first]?.putouts ?? 0, choice.creditsPutout ? 1 : 0)
            XCTAssertEqual(store.game.outs, choice.creditsPutout ? 1 : 0)
            XCTAssertEqual(store.game.homeErrors, choice.isError ? 1 : 0)
            XCTAssertEqual(store.game.fielding[first]?.errors ?? 0, choice.isError ? 1 : 0)
            try verify(store, ruling)
        }
    }

    func testC06InvalidRundownsRejectWithoutMutation() throws {
        let store = newGame()
        XCTAssertTrue(store.applyPlay(.single))
        let moves = store.suggestedRunnerEventDecisions(for: .pickoff)
        let original = store.game
        for ruling in [PitchRulingCase.rundownBack.ruling(route: [1, 3], origin: 2),
                       PitchRulingCase.rundownBack.ruling(route: [1, 10], origin: 1),
                       PitchRulingCase.rundownBack.ruling(route: [1, 1], origin: 1),
                       PitchRulingCase.rundownBack.ruling(route: [2, 4], origin: 1),
                       PitchRulingCase.rundownForward.ruling(route: [1, 3], origin: 1)] {
            XCTAssertFalse(store.recordRunnerEvent(.pickoff, decisions: moves, playRuling: ruling))
            XCTAssertTrue(store.game == original)
        }
        let ruling = PitchRulingCase.rundownBack.ruling(route: [1, 3], origin: 1)
        XCTAssertFalse(store.recordRunnerEvent(.pickoff, decisions: moves, runnerPitch: .ball, playRuling: ruling))
        XCTAssertTrue(store.game == original)
    }

    func testC06bCatcherPickoffDroppedByShortstopHasNoStealOrPassedBall() throws {
        let store = newGame()
        XCTAssertTrue(store.applyPlay(.double))
        let pitcher = store.currentPitcher.id, catcher = try fielder(store, 2), short = try fielder(store, 6)
        let runner = try XCTUnwrap(store.game.baseRunners[.second])
        let pitches = store.game.pitching[pitcher]?.pitches ?? 0
        let action = PlayAction(kind: .receivingError, legs: [.init(origin: 2, from: 2, to: 4)],
                                route: [2, 6], targetBase: 2, errorPosition: 6, pickoff: true)
        let moves = [RunnerDecision(player: runner, origin: .base(.second), destination: .hold)]
        XCTAssertTrue(store.recordRunnerEvent(.defensiveErrorAdvance, decisions: moves, followUps: [action], runnerPitch: .ball))
        for _ in 0..<2 {
            XCTAssertEqual(store.game.pitching[pitcher]?.pitches, pitches + 1)
            XCTAssertEqual(store.game.pitching[pitcher]?.wildPitches, 0)
            XCTAssertEqual(store.game.homeErrors, 1)
            XCTAssertEqual(store.game.fielding[short]?.errors, 1)
            XCTAssertEqual(store.game.reportFielding[catcher]?.passedBalls ?? 0, 0)
            XCTAssertEqual(store.game.fielding[catcher]?.errors ?? 0, 0)
            XCTAssertEqual(store.game.batting[runner.id]?.stolenBases, 0)
            XCTAssertEqual(store.game.batting[runner.id]?.caughtStealing, 0)
            XCTAssertEqual(store.game.batting[runner.id]?.runs, 1)
            XCTAssertEqual(store.game.awayScore, 1)
            XCTAssertEqual(store.game.scoringEvents?.last?.followUps, [action])
            store.undo()
            store.redo()
        }
    }
}
