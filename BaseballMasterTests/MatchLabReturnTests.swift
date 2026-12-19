import XCTest
@testable import BaseballMaster

@MainActor final class MatchLabReturnTests: XCTestCase {
    func testSwingReturnsBothFormatsWithoutLosingFirstCorrection() throws {
        let root = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Cross38")
        let priorURL = root.appendingPathComponent("swing-plus-ball.bmbackup")
        let bytes = try Data(contentsOf: priorURL)
        let source = try BackupMergeSource.decode(bytes)
        let earlier = try XCTUnwrap(source.snapshot.games.first)
        XCTAssertEqual(earlier.state.historyJournal?.operations.count, 5)
        XCTAssertEqual(earlier.state.correctionRevisions?.count, 1)
        for file in ["swing-replied.bmbackup", "swing-replied.bmandroid"] {
            let updated = try BackupMergeSource.decode(Data(contentsOf: root.appendingPathComponent(file)))
            XCTAssertTrue(updated.unavailable.isEmpty)
            let received = try XCTUnwrap(updated.snapshot.games.first { $0.id == earlier.id })
            XCTAssertEqual(BackupGameVersion.compare(local: earlier, incoming: received), .continuation)
            let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            defer { try? FileManager.default.removeItem(at: folder) }
            let db = folder.appendingPathComponent("replied.sqlite")
            let store = GameStore(persistenceURL: db)
            try store.mergeBackup(store.previewMerge(source), selecting: [earlier.id])
            let preview = try store.previewMerge(updated)
            XCTAssertEqual(preview.continuations, [earlier.id])
            try store.mergeBackup(preview, selecting: [], continuing: [earlier.id])
            try store.persistenceStore.close()
            let reopened = GameStore(persistenceURL: db)
            defer { try? reopened.persistenceStore.close() }
            let repeatPreview = try reopened.previewMerge(updated)
            XCTAssertTrue(repeatPreview.continuations.isEmpty)
            XCTAssertEqual(repeatPreview.rows.first(where: { $0.gameID == earlier.id })?.status, .duplicate)
            reopened.openGame(id: earlier.id)
            XCTAssertEqual(reopened.games.count, 1)
            XCTAssertEqual(reopened.game.historyJournal?.operations.count, 6)
            XCTAssertEqual(reopened.game.correctionRevisions?.count, 1)
            let operations = try XCTUnwrap(reopened.game.historyJournal?.operations)
            XCTAssertEqual(Array(operations.suffix(3)).map(\.command), [.pitch(.swingingStrike), .pitch(.ball), .pitch(.ball)])
            XCTAssertEqual(reopened.game.inning, 1)
            XCTAssertTrue(reopened.game.isTop)
            XCTAssertEqual(reopened.game.balls, 2)
            XCTAssertEqual(reopened.game.strikes, 1)
            XCTAssertNotNil(reopened.game.baseRunners[.third])
            XCTAssertEqual(reopened.game.awayScore, 1)
            XCTAssertEqual(reopened.game.homeScore, 0)
            XCTAssertTrue(reopened.recordPitch(.calledStrike))
            XCTAssertEqual(reopened.game.strikes, 2)
            try BackupGameVersion.validateIncoming(XCTUnwrap(reopened.activeStoredGame))
            XCTAssertEqual(try Data(contentsOf: priorURL), bytes)
            print("BM_SWING \(file) received=6 continued=7 corrections=1")
        }
    }
}
