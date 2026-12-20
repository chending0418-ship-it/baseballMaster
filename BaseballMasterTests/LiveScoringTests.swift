import CoreData
import XCTest
@testable import BaseballMaster

@MainActor
final class LiveScoringTests: XCTestCase {
    private func makeGame(at url: URL? = nil) throws -> GameStore {
        let store = GameStore(persistenceURL: url)
        let lineup = try XCTUnwrap(store.currentTeam).players.prefix(9).enumerated().map {
            LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: FieldPosition.allCases[$0.offset])
        }
        let opponent = try XCTUnwrap(store.opponentTeams.first)
        XCTAssertNotNil(store.startNewGame(opponent: opponent, isHome: false, rules: GameRules(), lineup: lineup))
        return store
    }

    private func readGame(_ url: URL) throws -> StoredGame {
        let reader = try CoreDataRosterStore(storeURL: url)
        defer { try? reader.close() }
        return try XCTUnwrap(reader.loadSnapshot()?.games.first)
    }

    func testEveryPitchUndoRedoAndReplacementIsCommittedBeforeReturn() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let url = root.appendingPathComponent("game.sqlite")
        let store = try makeGame(at: url)
        defer { try? store.persistenceStore.close(); try? FileManager.default.removeItem(at: root) }
        for action: PitchAction in [.ball, .calledStrike, .ball, .foul, .calledStrike, .ball] {
            XCTAssertTrue(store.recordPitch(action))
            XCTAssertEqual(try readGame(url), store.activeStoredGame)
        }
        let recorded = try XCTUnwrap(store.activeStoredGame)
        CoreDataRosterStore.writeFault = { throw CocoaError(.fileWriteOutOfSpace) }
        defer { CoreDataRosterStore.writeFault = nil }
        store.undo()
        XCTAssertNotNil(store.storageErrorMessage)
        XCTAssertEqual(store.activeStoredGame, recorded)
        XCTAssertEqual(try readGame(url), recorded)
        CoreDataRosterStore.writeFault = nil
        store.undo()
        XCTAssertEqual(try readGame(url), store.activeStoredGame)
        XCTAssertNotEqual(store.game, recorded.state)
        store.redo()
        XCTAssertEqual(try readGame(url), store.activeStoredGame)
        XCTAssertTrue(store.game.historyScoreEquivalent(to: recorded.state))
        store.undo()
        XCTAssertTrue(store.recordPitch(.swingingStrike))
        XCTAssertEqual(try readGame(url), store.activeStoredGame)
        XCTAssertNotEqual(store.game.historyJournal?.operations.last?.id, recorded.state.historyJournal?.operations.last?.id)
    }

    func testSameIDCorrectionsEncodingFailureAndFullPayloadFallbackRoundTrip() throws {
        let store = try makeGame()
        for action: PitchAction in [.ball, .calledStrike, .ball, .foul] { XCTAssertTrue(store.recordPitch(action)) }
        var game = try XCTUnwrap(store.activeStoredGame)
        let original = game
        let db = store.persistenceStore
        func check(_ value: StoredGame) throws {
            try db.upsertGame(value)
            let reference = try JSONDecoder().decode(StoredGame.self, from: JSONEncoder().encode(value))
            XCTAssertEqual(try db.loadSnapshot()?.games.first, reference)
        }
        game.state.playLog[0].text = "复核：\"scoringEvents\":[] 🧢"
        game.state.scoringEvents?[0].title = "已更正"
        game.state.historyJournal?.operations[0].title = "同一条记录，内容已更新"
        try check(game)
        var invalid = game
        invalid.state.scoringEvents?[0].title = "未保存"
        invalid.state.playLog[1].timestamp = Date(timeIntervalSinceReferenceDate: .infinity)
        XCTAssertThrowsError(try db.upsertGame(invalid))
        XCTAssertEqual(try db.loadSnapshot()?.games.first, game)
        try check(original)
        game.state.correctionRevisions = [GameCorrectionRevision(date: Date(), reason: "复核",
            previousJournal: try XCTUnwrap(original.state.historyJournal), appliedOperationIDs: [], summary: [])]
        try check(game)
        game.state.historyJournal = nil
        game.state.correctionRevisions = nil
        game.state.scoringEvents = nil
        try check(game)
    }

    func testOnlyCurrentPhysicalAndLogicalDatabaseSkipsUpgradeCopy() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let url = root.appendingPathComponent("schema.sqlite")
        let store = try makeGame(at: url)
        try store.persistenceStore.close()
        defer { CoreDataRosterStore.upgradeFault = nil; try? FileManager.default.removeItem(at: root) }
        CoreDataRosterStore.upgradeFault = { stage in
            if stage == .copied { throw CocoaError(.fileWriteOutOfSpace) }
        }
        XCTAssertEqual(try CoreDataRosterStore.protectAndMigrate(at: url), url)
        let coordinator = NSPersistentStoreCoordinator(managedObjectModel: CoreDataRosterStore.makeManagedObjectModel())
        for version in [CoreDataRosterStore.schemaVersion - 1, CoreDataRosterStore.schemaVersion + 1] {
            let database = try coordinator.addPersistentStore(ofType: NSSQLiteStoreType, configurationName: nil,
                                                              at: url, options: nil)
            let context = NSManagedObjectContext(concurrencyType: .mainQueueConcurrencyType)
            context.persistentStoreCoordinator = coordinator
            let metadata = try XCTUnwrap(context.fetch(NSFetchRequest<NSManagedObject>(entityName: "RosterMetadata")).first)
            metadata.setValue(Int32(version), forKey: "schemaVersion")
            try context.save()
            try coordinator.remove(database)
            let before = try Data(contentsOf: url)
            XCTAssertThrowsError(try CoreDataRosterStore.protectAndMigrate(at: url))
            XCTAssertEqual(try Data(contentsOf: url), before)
        }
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
