// Inserted only into the disposable XCTest targets by kmp-live-timing.py.
import XCTest
@testable import BaseballMaster

final class LiveScoreTiming: XCTestCase {
    @MainActor func testSavedMatch() throws {
        var samples: [String: [UInt64]] = [:]
        func measureAction<T>(_ key: String, keep: Bool, _ body: () throws -> T) rethrows -> T {
            let start = DispatchTime.now().uptimeNanoseconds
            let value = try body()
            let duration = DispatchTime.now().uptimeNanoseconds - start
            if keep { samples[key, default: []].append(duration) }
            return value
        }
        let actions: [PitchAction] = [.ball, .calledStrike, .ball, .foul, .calledStrike]
        func play(_ keep: Bool) throws {
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            // Core Data can close connections asynchronously. The runner deletes this
            // dedicated simulator only after the test process has exited.
            let url = dir.appendingPathComponent("LiveTiming.sqlite")
            let store = GameStore(persistenceURL: url)
            let lineup = try XCTUnwrap(store.currentTeam).players.prefix(9).enumerated().map {
                LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: $0.element.primaryPosition)
            }
            store.startNewGame(opponent: try XCTUnwrap(store.opponentTeams.first), isHome: false,
                               rules: GameRules(), lineup: lineup)
            let id = try XCTUnwrap(store.activeStoredGame?.id)
            for i in 0..<60 {
                let action = actions[i % actions.count]
                let ok = measureAction("pitch", keep: keep) { store.recordPitch(action) }
                XCTAssertTrue(ok)
                XCTAssertNil(store.storageErrorMessage)
                XCTAssertEqual(store.game.historyJournal?.operations.count, i + 1)
            }
            XCTAssertEqual(store.game.inning, 3)
            XCTAssertTrue(store.game.isTop)
            XCTAssertEqual(store.game.pitching.values.reduce(0) { $0 + $1.pitches }, 60)
            let recorded = store.game
            let operations = try XCTUnwrap(recorded.historyJournal).operations.map(\.id)
            for _ in 0..<(keep ? 24 : 4) {
                try autoreleasepool {
                    measureAction("undo", keep: keep) { store.undo() }
                    XCTAssertEqual(store.game.historyJournal?.operations.count, 59)
                    measureAction("redo", keep: keep) { store.redo() }
                    XCTAssertEqual(store.game.historyJournal?.operations.map(\.id), operations)
                    XCTAssertNil(store.storageErrorMessage)
                    let reopened = measureAction("load", keep: keep) { GameStore(persistenceURL: url) }
                    XCTAssertNil(reopened.storageErrorMessage)
                    XCTAssertEqual(reopened.activeStoredGame?.id, id)
                    XCTAssertEqual(reopened.game.historyJournal?.operations.map(\.id), operations)
                    XCTAssertTrue(reopened.game.historyScoreEquivalent(to: recorded))
                    let draft = try reopened.makeCorrectionDraft()
                    let result = measureAction("replay", keep: keep) {
                        reopened.previewCorrection(draft, captureStates: false)
                    }
                    XCTAssertTrue(result.canSave, result.conflict ?? "")
                    XCTAssertTrue(result.game.historyScoreEquivalent(to: recorded))
                }
            }
        }
        try autoreleasepool { try play(false) }
        try autoreleasepool { try play(true) }
        let data = try JSONEncoder().encode(samples)
        let documents = try FileManager.default.url(for: .documentDirectory, in: .userDomainMask,
                                                  appropriateFor: nil, create: true)
        try data.write(to: documents.appendingPathComponent("BMScoreTiming.json"), options: .atomic)
    }
}
