import XCTest
@testable import BaseballMaster

@MainActor
final class BackupVersionTests: XCTestCase {
    private func team(_ name: String) -> Team {
        var players = (0..<12).map { Player(name: "\(name)\($0)", number: $0, primaryPosition: .pitcher) }
        players[0].jerseyNumbers = ["00"]
        return Team(name: name, shortName: name, city: "测试", players: players)
    }

    private func teamStore() -> GameStore {
        let store = GameStore(persistenceURL: nil)
        store.teams = [team("白帆")]
        store.currentTeam = store.teams[0]
        store.opponentTeams = [team("赤潮")]
        store.seasons = ["2025", "2026"].map { Season(id: $0, name: "\($0) 年") }
        return store
    }

    private func start(_ store: GameStore, dh: Bool, played: Date? = nil) throws {
        func slots(_ team: Team) -> [LineupAssignment] {
            var lineup = team.players.prefix(9).enumerated().map {
                LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: FieldPosition.allCases[$0.offset])
            }
            if dh { lineup[0].designatedHitterID = team.players[9].id }
            return lineup
        }
        let opp = store.opponentTeams[0]
        XCTAssertNotNil(store.startNewGame(opponent: opp, isHome: false, rules: GameRules(usesDesignatedHitter: dh),
            lineup: slots(store.teams[0]), opponentLineup: slots(opp), playedAt: played), store.actionErrorMessage ?? "")
    }

    private func export(_ store: GameStore, name: String) throws {
        let snapshot = store.makeRosterSnapshot()
        let backup = try LocalBackup(snapshot: snapshot)
        let data = try JSONEncoder().encode(backup)
        let attachment = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
        let decoded = try BackupMergeSource.decode(data)
        XCTAssertEqual(decoded.snapshot, snapshot)
        for game in decoded.snapshot.games { try BackupGameVersion.validateIncoming(game) }
    }

    func testNativePitchContinuationRejectsForkAndTamperedTotals() throws {
        let sender = teamStore()
        try start(sender, dh: false)
        sender.recordPitch(.ball)
        let first = try XCTUnwrap(sender.activeStoredGame)
        try export(sender, name: "ios-pitch.bmbackup")
        sender.recordPitch(.calledStrike)
        let next = try XCTUnwrap(sender.activeStoredGame)
        XCTAssertEqual(BackupGameVersion.compare(local: first, incoming: next), .continuation)
        XCTAssertEqual(BackupGameVersion.compare(local: next, incoming: first), .older)
        var reexport = next
        reexport.updatedAt = next.updatedAt.addingTimeInterval(600)
        XCTAssertEqual(BackupGameVersion.compare(local: next, incoming: reexport), .identical)
        reexport.state.balls += 1
        XCTAssertEqual(BackupGameVersion.compare(local: next, incoming: reexport), .conflict)
        var fork = next
        fork.state.historyJournal?.operations[0].command = .pitch(.calledStrike)
        XCTAssertEqual(BackupGameVersion.compare(local: first, incoming: fork), .conflict)
        var wrong = next
        wrong.state.awayRunsByInning[0] += 1
        XCTAssertThrowsError(try BackupGameVersion.validateIncoming(wrong))
        try BackupGameVersion.validateIncoming(next)
    }

    func testNativeMultiSeasonExportHasFinalAndLiveDHGame() throws {
        let store = teamStore()
        try start(store, dh: false, played: Date(timeIntervalSince1970: 1_750_000_000))
        XCTAssertTrue(store.applyPlay(.single))
        store.finishGame()
        try start(store, dh: true, played: Date(timeIntervalSince1970: 1_780_000_000))
        store.recordPitch(.ball)
        XCTAssertEqual(Set(store.games.map(\.seasonID)), ["2025", "2026"])
        XCTAssertTrue(store.games.contains { $0.status == .completed })
        XCTAssertNotNil(store.game.awayDesignatedHitterID)
        try export(store, name: "ios-seasons.bmbackup")
    }

    func testAndroidResumeCorrectOnIOSAndExport() throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "native-games", withExtension: "bmandroid"))
        let source = try BackupMergeSource.decode(Data(contentsOf: url))
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let db = directory.appendingPathComponent("test.sqlite")
        let receiver = GameStore(persistenceURL: db)
        let initial = try XCTUnwrap(source.snapshot.games.first { $0.opponent.name == "甲队捕逸" })
        try receiver.mergeBackup(receiver.previewMerge(source), selecting: [initial.id])
        try receiver.persistenceStore.close()
        let store = GameStore(persistenceURL: db)
        defer { try? store.persistenceStore.close() }
        store.openGame(id: initial.id)
        XCTAssertEqual(store.game.awayScore, 1)
        let action = PlayAction(kind: .fieldingError, legs: [.init(origin: 0, from: 1, to: 3)], errorPosition: 9)
        XCTAssertTrue(store.applyPlay(.single, followUps: [action]), store.actionErrorMessage ?? "")
        var draft = try store.makeCorrectionDraft()
        let index = try XCTUnwrap(draft.journal.operations.lastIndex { $0.followUps == [action] })
        draft.journal.operations[index].followUps?[0].errorPosition = 8
        draft.journal.operations[index].edited = true
        draft.reason = "核对落点后，责任由右外野更正为中外野"
        XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? "")
        let corrected = try XCTUnwrap(store.activeStoredGame)
        XCTAssertEqual(BackupGameVersion.compare(local: initial, incoming: corrected), .continuation)
        XCTAssertEqual(corrected.state.baseRunners.count, 1)
        XCTAssertEqual(corrected.state.homeErrors, 2)
        XCTAssertEqual(corrected.state.correctionRevisions?.count, 1)
        try export(store, name: "ios-resumed.bmbackup")
    }
}

extension BackupVersionTests {
    private func returnedFile() throws -> Data {
        try Data(contentsOf: XCTUnwrap(Bundle(for: Self.self).url(forResource: "apple-return", withExtension: "bmandroid")))
    }

    func testAndroidNestedReturnUsesCurrentPreservesOriginalAndContinuesAfterRestart() throws {
        let data = try returnedFile()
        let envelope = try JSONDecoder().decode(LocalBackupEnvelope.self, from: data)
        let device = try JSONDecoder().decode(AndroidBackupReader.Device.self, from: envelope.payload)
        let bytes = try XCTUnwrap(device.appleBackups?.first)
        let original = try BackupMergeSource.decode(bytes.original)
        let latest = try BackupMergeSource.decode(bytes.current)
        let returned = try AndroidBackupReader.decode(data)
        XCTAssertTrue(returned.unavailable.isEmpty)
        XCTAssertEqual(returned.snapshot.games, latest.snapshot.games)
        let id = try XCTUnwrap(original.snapshot.games.first?.id)
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let db = dir.appendingPathComponent("test.sqlite")
        let store = GameStore(persistenceURL: db)
        try store.mergeBackup(store.previewMerge(original), selecting: [id])
        let preview = try store.previewMerge(returned)
        XCTAssertTrue(preview.additions.isEmpty)
        XCTAssertEqual(preview.continuations, [id])
        try store.mergeBackup(preview, selecting: [], continuing: [id])
        try store.persistenceStore.close()
        let reopened = GameStore(persistenceURL: db)
        defer { try? reopened.persistenceStore.close() }
        XCTAssertEqual(reopened.games.count, 1)
        XCTAssertEqual(try reopened.previewMerge(original).rows.first?.status, .duplicate)
        XCTAssertEqual(try reopened.previewMerge(returned).rows.first?.status, .duplicate)
        reopened.openGame(id: id)
        XCTAssertEqual(reopened.game.balls, 1)
        XCTAssertEqual(reopened.game.strikes, 1)
        reopened.recordPitch(.ball)
        XCTAssertEqual(reopened.game.balls, 2)
        XCTAssertEqual(reopened.game.historyJournal?.operations.count, 3)
    }

    private struct LocalBackupEnvelope: Decodable { let payload: Data }
    func testAndroidNestedBackupRejectsChangedProjectionEvenWithFreshOuterDigest() throws {
        let data = try returnedFile()
        var envelope = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        let original = try JSONDecoder().decode(LocalBackupEnvelope.self, from: data)
        var device = try XCTUnwrap(JSONSerialization.jsonObject(with: original.payload) as? [String: Any])
        var games = try XCTUnwrap(device["games"] as? [[String: Any]])
        let payload = try XCTUnwrap(games[0]["payload"] as? String)
        var game = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(payload.utf8)) as? [String: Any])
        game["strikes"] = 2
        games[0]["payload"] = String(decoding: try JSONSerialization.data(withJSONObject: game), as: UTF8.self)
        device["games"] = games
        let changed = try JSONSerialization.data(withJSONObject: device)
        envelope["payload"] = changed.base64EncodedString()
        envelope["checksum"] = LocalBackup.digest(changed)
        let modified = try JSONSerialization.data(withJSONObject: envelope)
        XCTAssertThrowsError(try BackupMergeSource.decode(modified))
    }
}

extension BackupVersionTests {
    private func sample(_ name: String, suffix: String = "bmbackup") throws -> BackupMergeSource {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: name, withExtension: suffix))
        return try BackupMergeSource.decode(Data(contentsOf: url))
    }

    func testBothIOSExportsAndAllNativeGamesSurviveNonemptyMerge() throws {
        for name in ["ios-seasons", "ipad-seasons", "native-games"] {
            let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            defer { try? FileManager.default.removeItem(at: directory) }
            let db = directory.appendingPathComponent("test.sqlite")
            let receiver = GameStore(persistenceURL: db)
            let original = try XCTUnwrap(receiver.currentTeam)
            receiver.scheduleGame(ourTeam: original, opponent: receiver.opponentTeams[0], isHome: false, scheduledAt: Date())
            let ownGame = try XCTUnwrap(receiver.games.first)
            let file = try sample(name, suffix: name == "native-games" ? "bmandroid" : "bmbackup")
            let preview = try receiver.previewMerge(file)
            XCTAssertEqual(preview.additions.count, name == "native-games" ? 4 : 2)
            try receiver.mergeBackup(preview, selecting: preview.additions)
            try receiver.persistenceStore.close()
            let reopened = GameStore(persistenceURL: db)
            defer { try? reopened.persistenceStore.close() }
            XCTAssertEqual(reopened.currentTeam, original)
            XCTAssertTrue(reopened.games.contains(ownGame))
            XCTAssertEqual(reopened.games.count, preview.additions.count + 1)
            XCTAssertEqual(Set(reopened.games.map(\.seasonID)).count, 2)
            let again = try reopened.previewMerge(sample(name, suffix: name == "native-games" ? "bmandroid" : "bmbackup"))
            XCTAssertTrue(again.rows.allSatisfy { $0.status == .duplicate }, again.rows.map(\.reason).joined())
        }
    }

    func testRoundTripFixtureLinksNativeGameToIPadCorrectionAndRejectsSplitHistory() throws {
        let native = try sample("native-games", suffix: "bmandroid")
        let returned = try sample("ios-resumed")
        let next = try XCTUnwrap(returned.snapshot.games.first)
        let previous = try XCTUnwrap(native.snapshot.games.first { $0.id == next.id })
        XCTAssertEqual(BackupGameVersion.compare(local: previous, incoming: next), .continuation)
        try BackupGameVersion.validateIncoming(next)
        var divergent = next
        divergent.state.correctionRevisions?[0].previousJournal.operations[0].command = .pitch(.ball)
        XCTAssertEqual(BackupGameVersion.compare(local: previous, incoming: divergent), .conflict)
        let first = try XCTUnwrap(sample("ios-e9").snapshot.games.first)
        try BackupGameVersion.validateIncoming(first)
        var changed = first
        let index = try XCTUnwrap(changed.state.scoringEvents?.firstIndex { $0.followUps?.first?.errorPosition == 9 })
        changed.state.scoringEvents?[index].followUps?[0].errorPosition = 8
        XCTAssertThrowsError(try BackupGameVersion.validateIncoming(changed))
    }
}
