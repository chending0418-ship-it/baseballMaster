import XCTest
@testable import BaseballMaster

@MainActor
final class LiveScoringTests: XCTestCase {
    private func makeGame() throws -> GameStore {
        let store = GameStore(persistenceURL: nil)
        let lineup = try XCTUnwrap(store.currentTeam).players.prefix(9).enumerated().map {
            LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: FieldPosition.allCases[$0.offset])
        }
        let opponent = try XCTUnwrap(store.opponentTeams.first)
        XCTAssertNotNil(store.startNewGame(opponent: opponent, isHome: false, rules: GameRules(), lineup: lineup))
        return store
    }

    func testRegularDeskUsesKotlinForAllCounts() throws {
        let store = try makeGame()
        var game = store.game
        for balls in 0...3 {
            for strikes in 0...2 {
                game.balls = balls
                game.strikes = strikes
                for action in PitchAction.allCases {
                    let result = ScoreRules.pitch(action, game: game, rules: GameRules(), thrown: true)
                    XCTAssertEqual(NSStringFromClass(type(of: result)), "ScoringKitLiveCount")
                    let expected: String = switch action {
                    case .ball: balls == 3 ? "BB" : "B"
                    case .calledStrike: strikes == 2 ? "ꓘ" : "C"
                    case .swingingStrike: strikes == 2 ? "K" : "S"
                    case .foul: "F"
                    }
                    XCTAssertEqual(result.notation, expected)
                }
            }
        }
    }

    func testOneWritePerPitchAndUndoReplacesTheWalk() throws {
        let store = try makeGame()
        let pitcher = store.game.currentPitcher.id
        for _ in 0..<3 { store.recordIntentionalWalk() }
        for action: PitchAction in [.ball, .calledStrike, .ball, .ball] { XCTAssertTrue(store.recordPitch(action)) }
        let before = store.game
        let count = try XCTUnwrap(before.historyJournal?.operations.count)
        let pitches = try XCTUnwrap(before.pitching[pitcher]?.pitches)
        XCTAssertTrue(store.recordPitch(.ball))
        XCTAssertEqual(store.game.awayScore, 1)
        XCTAssertEqual(store.game.historyJournal?.operations.count, count + 1)
        XCTAssertEqual(store.game.pitching[pitcher]?.pitches, pitches + 1)
        store.undo()
        XCTAssertTrue(store.game.historyScoreEquivalent(to: before))
        store.redo()
        XCTAssertEqual(store.game.awayScore, 1)
        store.undo()
        XCTAssertTrue(store.recordPitch(.ball, playRuling: PitchRulingCase.fourthBallWP.ruling(advances: [2, 4])))
        XCTAssertEqual(store.game.awayScore, 2)
        XCTAssertEqual(store.game.baseRunners.count, 2)
        XCTAssertEqual(store.game.historyJournal?.operations.count, count + 1)
        XCTAssertEqual(store.game.pitching[pitcher]?.pitches, pitches + 1)
        XCTAssertEqual(store.game.pitching[pitcher]?.wildPitches, 1)
        let replay = store.previewCorrection(try store.makeCorrectionDraft())
        XCTAssertNil(replay.conflict)
        XCTAssertTrue(replay.game.historyScoreEquivalent(to: store.game))
    }

    func testFoulHoldsTwoStrikesAndThirdOutSwitchesOnce() throws {
        let store = try makeGame()
        let pitcher = store.game.currentPitcher.id
        for _ in 0..<3 {
            for action: PitchAction in [.calledStrike, .swingingStrike, .foul] { XCTAssertTrue(store.recordPitch(action)) }
            XCTAssertEqual(store.game.strikes, 2)
            XCTAssertTrue(store.recordPitch(.calledStrike))
        }
        XCTAssertEqual(store.game.pitching[pitcher]?.pitches, 12)
        XCTAssertEqual(store.game.pitching[pitcher]?.outsRecorded, 3)
        XCTAssertEqual(store.game.inning, 1)
        XCTAssertFalse(store.game.isTop)
        XCTAssertEqual(store.game.outs, 0)
        XCTAssertEqual(store.game.strikes, 0)
        store.undo()
        XCTAssertTrue(store.game.isTop)
        XCTAssertEqual(store.game.outs, 2)
        XCTAssertEqual(store.game.strikes, 2)
    }
}
