import XCTest
@testable import BaseballMaster

@MainActor
final class AndroidBackupReturnTests: XCTestCase {
    private func fixture(_ name: String, suffix: String = "bmbackup") throws -> Data {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: name, withExtension: suffix))
        return try Data(contentsOf: url)
    }

    private func database() -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        addTeardownBlock { try? FileManager.default.removeItem(at: url) }
        return url.appendingPathComponent("games.sqlite")
    }

    func testPersonalOnlyWholeDeviceReturnPersistsSeasonAndRecordOnce() throws {
        let bytes = try fixture("personal-only", suffix: "bmandroid")
        let returned = try BackupMergeSource.decode(bytes)
        XCTAssertEqual(returned.seasonCount, 1)
        XCTAssertTrue(returned.snapshot.games.isEmpty)
        XCTAssertEqual(returned.snapshot.seasons, [Season(id: "2025", name: "2025 年")])
        let record = try XCTUnwrap(returned.snapshot.playerGameRecords.first)
        XCTAssertEqual(record.seasonID, "2025")
        XCTAssertEqual(record.playerID.uuidString, "A2000000-0000-0000-0000-000000000001")
        let db = database()
        let receiver = GameStore(persistenceURL: db)
        let own = try XCTUnwrap(receiver.currentTeam)
        let preview = try receiver.previewMerge(returned)
        XCTAssertEqual(preview.recordAdditions, [record.id])
        try receiver.mergeBackup(preview, selecting: [], records: [record.id])
        try receiver.persistenceStore.close()
        let reopened = GameStore(persistenceURL: db)
        defer { try? reopened.persistenceStore.close() }
        XCTAssertEqual(reopened.currentTeam, own)
        XCTAssertTrue(reopened.games.isEmpty)
        XCTAssertEqual(reopened.playerGameRecords, [record])
        XCTAssertTrue(reopened.seasons.contains { $0.id == "2025" })
        XCTAssertEqual(try reopened.previewMerge(returned).recordRows.first?.status, .duplicate)
        let roundTrip = try LocalBackup(snapshot: reopened.makeRosterSnapshot()).snapshot()
        XCTAssertEqual(roundTrip.playerGameRecords, [record])
    }
}

extension AndroidBackupReturnTests {
    private struct DeviceFile: Codable {
        let format: String
        let version: Int
        var payload: Data
        var checksum: String
    }

    /// Android may hold several originating Apple backups. A record must not
    /// disappear or accrue twice when two of those backups include it.
    private func withOtherSource(_ transform: (inout [String: Any]) throws -> Void) throws -> Data {
        var envelope = try JSONDecoder().decode(DeviceFile.self, from: fixture("personal-only", suffix: "bmandroid"))
        var device = try XCTUnwrap(JSONSerialization.jsonObject(with: envelope.payload) as? [String: Any])
        var list = try XCTUnwrap(device["appleBackups"] as? [[String: Any]])
        var entry = try XCTUnwrap(list.first)
        let data = try XCTUnwrap(Data(base64Encoded: try XCTUnwrap(entry["current"] as? String)))
        let backup = try JSONDecoder().decode(LocalBackup.self, from: data)
        var snapshot = try XCTUnwrap(JSONSerialization.jsonObject(with: backup.payload) as? [String: Any])
        try transform(&snapshot)
        let second = try JSONDecoder().decode(RosterSnapshot.self, from: JSONSerialization.data(withJSONObject: snapshot))
        let bytes = try JSONEncoder().encode(LocalBackup(snapshot: second, date: backup.createdAt.addingTimeInterval(5)))
        entry["id"] = LocalBackup.digest(bytes)
        entry["original"] = bytes.base64EncodedString()
        entry["current"] = bytes.base64EncodedString()
        list.append(entry)
        device["appleBackups"] = list
        envelope.payload = try JSONSerialization.data(withJSONObject: device)
        envelope.checksum = LocalBackup.digest(envelope.payload)
        return try JSONEncoder().encode(envelope)
    }

    func testPersonalEntryRequiresUniqueContentsKnownSeasonAndKnownOwner() throws {
        let repeated = try withOtherSource { _ in }
        XCTAssertEqual(try BackupMergeSource.decode(repeated).snapshot.playerGameRecords.count, 1)
        let wrongSeason = try withOtherSource { $0["seasons"] = [] }
        XCTAssertThrowsError(try BackupMergeSource.decode(wrongSeason))
        for key in ["playerID", "opponent"] {
            let invalid = try withOtherSource { snapshot in
                var records = try XCTUnwrap(snapshot["playerGameRecords"] as? [[String: Any]])
                records[0][key] = UUID().uuidString
                snapshot["playerGameRecords"] = records
            }
            XCTAssertThrowsError(try BackupMergeSource.decode(invalid))
        }
    }
}

// Optional end-to-end fixtures are produced by the Android signed build and
// Room tests. Copy the indicated subfolders to this simulator only.
extension AndroidBackupReturnTests {
    private var root: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Cross37")
    }

    private func external(_ path: String) throws -> BackupMergeSource {
        try BackupMergeSource.decode(Data(contentsOf: root.appendingPathComponent(path)))
    }

    private func requireExternal() throws {
        try XCTSkipUnless(FileManager.default.fileExists(atPath: root.appendingPathComponent("returns/ios-resumed/current.bmbackup").path),
                          "需要 Android Build 37 联调包的 returns、native 及 merge-fixtures 目录。")
    }

    func testDeviceAndAppleReturnsAcrossRestart() throws {
        try requireExternal()
        for name in ["native", "returns/ios-resumed", "returns/ios-e9", "returns/ios-e9-corrected",
                     "returns/ios-seasons", "returns/ipad-seasons", "returns/apple-return"] {
            let base = name.split(separator: "/").last.map(String.init) ?? name
            let original = ["native": "ios-resumed", "ios-e9-corrected": "ios-e9"][base] ?? base
            let source = try BackupMergeSource.decode(fixture(original, suffix: original == "apple-return" ? "bmandroid" : "bmbackup"))
            let earlier = try XCTUnwrap(source.snapshot.games.first { $0.status == .ongoing })
            let apple = try external(name + "/current.bmbackup")
            let device = try external(name + "/whole.bmandroid")
            let expected = try XCTUnwrap(apple.snapshot.games.first { $0.id == earlier.id })
            XCTAssertEqual(device.snapshot.games.first { $0.id == earlier.id }, expected)
            if name.hasSuffix("seasons") {
                XCTAssertNotEqual(earlier.state.activeHomePitcherID, expected.state.activeHomePitcherID)
                XCTAssertNotEqual(earlier.state.awayDesignatedHitterID, expected.state.awayDesignatedHitterID)
                XCTAssertEqual(expected.state.homeBattingOrderIDs.count, 9)
                XCTAssertEqual(expected.state.awayBattingOrderIDs.count, 9)
            }
            if original == "ios-resumed" {
                let state = expected.state
                XCTAssertEqual(state.awayHits, 2)
                XCTAssertEqual(state.awayScore, 1)
                XCTAssertEqual(state.homeErrors, 2)
                XCTAssertEqual(state.strikes, 1)
                XCTAssertEqual(state.awayBatterIndex, 2)
                let runner = try XCTUnwrap(state.baseRunners[.third])
                XCTAssertEqual(state.runnerPitcherIDs?[runner.id], state.activeHomePitcherID)
                let catcher = try XCTUnwrap(state.homeTeam.players.first { $0.primaryPosition == .catcher })
                XCTAssertEqual(state.reportFielding[catcher.id]?.passedBalls, 1)
                XCTAssertEqual(state.reportFielding[catcher.id]?.errors, 1)
                XCTAssertEqual(state.historyJournal?.operations.flatMap { $0.followUps ?? [] }.compactMap(\.errorPosition), [2, 8])
                XCTAssertEqual(state.correctionRevisions?.first?.previousJournal.operations.last?.followUps?.first?.errorPosition, 9)
            }
            if name.hasSuffix("corrected") {
                XCTAssertEqual(expected.state.correctionRevisions?.count, 1)
                XCTAssertEqual(expected.state.historyJournal?.operations.first?.followUps?.first?.errorPosition, 8)
            }
            for (kind, packet) in [("current", apple), ("whole", device)] {
                let db = database()
                let receiver = GameStore(persistenceURL: db)
                try receiver.restoreBackup(LocalBackup(snapshot: source.snapshot))
                let active = try receiver.previewMerge(packet)
                XCTAssertTrue(active.rows.contains { $0.gameID == earlier.id && $0.canLeaveActive }, name)
                try receiver.leaveActiveGameBeforeMerge(active, gameID: earlier.id)
                let preview = try receiver.previewMerge(packet)
                XCTAssertEqual(preview.continuations, [earlier.id], name)
                XCTAssertTrue(packet.unavailable.isEmpty, name)
                try receiver.mergeBackup(preview, selecting: [], continuing: preview.continuations)
                let rollback = try LocalBackup.read(XCTUnwrap(receiver.mergeBackupURLs.first)).snapshot()
                XCTAssertTrue(rollback.hasSameContents(as: source.snapshot), name)
                try receiver.persistenceStore.close()
                let reopened = GameStore(persistenceURL: db)
                defer { try? reopened.persistenceStore.close() }
                XCTAssertEqual(reopened.games.count, source.snapshot.games.count, name)
                XCTAssertEqual(reopened.games.first { $0.id == earlier.id }, expected, name)
                for finished in source.snapshot.games where finished.status == .completed {
                    XCTAssertTrue(reopened.games.contains(finished), name)
                }
                let repeated = try reopened.previewMerge(packet)
                XCTAssertEqual(repeated.rows.first { $0.gameID == earlier.id }?.status, .duplicate, name)
                reopened.openGame(id: earlier.id)
                reopened.recordPitch(.ball)
                XCTAssertEqual(reopened.game.balls, expected.state.balls + 1, name)
                XCTAssertEqual(reopened.game.strikes, expected.state.strikes, name)
                XCTAssertEqual(reopened.game.baseRunners, expected.state.baseRunners)
                XCTAssertEqual(reopened.game.runnerPitcherIDs, expected.state.runnerPitcherIDs)
                let bytes = try Data(contentsOf: reopened.exportBackup())
                let last = try XCTUnwrap(BackupMergeSource.decode(bytes).snapshot.games.first { $0.id == earlier.id })
                XCTAssertEqual(BackupGameVersion.compare(local: expected, incoming: last), .continuation)
                try BackupGameVersion.validateIncoming(last)
                let output = XCTAttachment(data: bytes, uniformTypeIdentifier: "public.json")
                output.name = "after-\(base)-\(kind).bmbackup"
                output.lifetime = .keepAlways
                add(output)
                print("Cross37 \(name) \(kind) \(earlier.id) \(expected.state.balls)B \(expected.state.strikes)S -> \(last.state.balls)B \(last.state.strikes)S")
            }
        }
    }
}

extension AndroidBackupReturnTests {
    private func seeded(_ snapshot: RosterSnapshot, at db: URL) throws -> GameStore {
        let seed = try CoreDataRosterStore(storeURL: db, protectsUpgrade: false)
        try seed.replaceAll(with: snapshot)
        try seed.close()
        return GameStore(persistenceURL: db)
    }

    func testTwentyPlusEightUsesBothNativeFormatsAndMatchesAndroidResult() throws {
        try requireExternal()
        for (folder, ext) in [("merge-fixtures", "bmbackup"), ("merge-fixtures/native", "bmandroid")] {
            let before = try external("\(folder)/before-20.\(ext)").snapshot
            let packet = try external("\(folder)/incoming-8.\(ext)")
            let androidFile = try external("\(folder)/merged-25.bmandroid")
            let android = androidFile.snapshot
            let db = database()
            let receiver = try seeded(before, at: db)
            let preview = try receiver.previewMerge(packet)
            XCTAssertEqual(preview.additions.count, 5)
            XCTAssertEqual(preview.rows.filter { $0.status == .duplicate }.count, 2)
            XCTAssertEqual(preview.rows.filter { $0.status == .conflict }.count, 1)
            try receiver.mergeBackup(preview, selecting: preview.additions)
            try receiver.persistenceStore.close()
            let reopened = GameStore(persistenceURL: db)
            defer { try? reopened.persistenceStore.close() }
            XCTAssertEqual(reopened.games.count, 25)
            XCTAssertTrue(before.games.allSatisfy(reopened.games.contains))
            XCTAssertEqual(Set(reopened.games.map(\.id)), Set(android.games.map(\.id)))
            for game in reopened.games {
                let match = try XCTUnwrap(android.games.first { $0.id == game.id })
                XCTAssertTrue(game.state.historyScoreEquivalent(to: match.state))
                XCTAssertEqual(game.state.historyJournal?.operations.map(\.id), match.state.historyJournal?.operations.map(\.id))
            }
            let copy = db.deletingLastPathComponent().appendingPathComponent("different-name." + ext)
            try FileManager.default.copyItem(at: root.appendingPathComponent("\(folder)/incoming-8.\(ext)"), to: copy)
            let renamed = try BackupMergeSource.decode(LocalBackup.readContents(copy))
            let repeated = try reopened.previewMerge(renamed)
            XCTAssertTrue(repeated.additions.isEmpty)
            XCTAssertEqual(repeated.rows.filter { $0.status == .duplicate }.count, 7)
            XCTAssertEqual(repeated.rows.filter { $0.status == .conflict }.count, 1)
            let back = try reopened.previewMerge(androidFile)
            XCTAssertEqual(back.rows.filter { $0.status == .duplicate }.count, 25)
            XCTAssertTrue(back.additions.isEmpty)
            XCTAssertTrue(back.continuations.isEmpty)
        }
    }

    func testSignedNineGameFileKeepsTwoSameNameRostersAndPersonalLine() throws {
        try requireExternal()
        let packet = try external("native/nine-games.bmandroid")
        let db = database()
        let empty = RosterSnapshot(teams: [], currentTeamID: nil, seasons: [], playerGameRecords: [])
        let receiver = try seeded(empty, at: db)
        let first = try receiver.previewMerge(packet)
        XCTAssertTrue(first.identity.issues.contains { $0.isTeam })
        let choices = BackupIdentityChoices(separate: Set(first.identity.issues.map(\.id)))
        let preview = try receiver.previewMerge(packet, choices: choices)
        XCTAssertEqual(preview.additions.count, 9)
        XCTAssertEqual(preview.recordAdditions.count, 1)
        try receiver.mergeBackup(preview, selecting: preview.additions, records: preview.recordAdditions)
        try receiver.persistenceStore.close()
        let reopened = GameStore(persistenceURL: db)
        defer { try? reopened.persistenceStore.close() }
        XCTAssertEqual(reopened.games.count, 9)
        XCTAssertEqual(reopened.teams.filter { $0.name == "白帆" }.count, 2)
        XCTAssertEqual(reopened.opponentTeams.filter { $0.name == "赤潮" }.count, 2)
        XCTAssertEqual(reopened.playerGameRecords.count, 1)
        XCTAssertEqual(reopened.games.filter { $0.status == .scheduled }.count, 1)
        let replay = try reopened.previewMerge(packet)
        XCTAssertTrue(replay.rows.allSatisfy { $0.status == .duplicate })
        XCTAssertEqual(replay.recordRows.first?.status, .duplicate)
        let personal = try external("merge-fixtures/personal/current.bmbackup")
        XCTAssertEqual(try reopened.previewMerge(personal).recordRows.first?.status, .duplicate)
    }

    func testLiveSwingReturnAndDivergentStrikeAreDifferentVersions() throws {
        try XCTSkipUnless(FileManager.default.fileExists(atPath: root.appendingPathComponent("live-swing.bmandroid").path),
                          "签名包从甲队改判后续记挥空，再用备份本机导出。")
        let original = try BackupMergeSource.decode(fixture("ios-resumed"))
        let incoming = try external("live-swing.bmandroid")
        let id = try XCTUnwrap(original.snapshot.games.first?.id)
        let db = database()
        let receiver = try seeded(original.snapshot, at: db)
        let active = try receiver.previewMerge(incoming)
        XCTAssertEqual(active.additions.count, 3)
        try receiver.leaveActiveGameBeforeMerge(active, gameID: id)
        let preview = try receiver.previewMerge(incoming)
        XCTAssertEqual(preview.continuations, [id])
        try receiver.mergeBackup(preview, selecting: [], continuing: [id])
        try receiver.persistenceStore.close()
        let reopened = GameStore(persistenceURL: db)
        defer { try? reopened.persistenceStore.close() }
        XCTAssertEqual(reopened.games.count, 1)
        reopened.openGame(id: id)
        XCTAssertEqual(reopened.game.historyJournal?.operations.last?.command, .pitch(.swingingStrike))
        XCTAssertEqual(reopened.game.strikes, 1)
        XCTAssertEqual(reopened.game.awayScore, 1)
        XCTAssertEqual(reopened.game.homeErrors, 2)
        XCTAssertEqual(reopened.game.correctionRevisions?.count, 1)
        XCTAssertNotNil(reopened.game.baseRunners[.third])
        // Both files show the same count and score. One was a swing, the other a called strike.
        let other = try external("native/whole.bmandroid")
        let fork = try reopened.previewMerge(other)
        XCTAssertEqual(fork.rows.first { $0.gameID == id }?.status, .conflict)
        XCTAssertTrue(fork.continuations.isEmpty)
        reopened.recordPitch(.ball)
        XCTAssertEqual(reopened.game.balls, 1)
        let export = try Data(contentsOf: reopened.exportBackup())
        let packet = try BackupMergeSource.decode(export)
        let updated = try XCTUnwrap(packet.snapshot.games.first)
        try BackupGameVersion.validateIncoming(updated)
        XCTAssertEqual(updated.state.historyJournal?.operations.count, 5)
        let file = XCTAttachment(data: export, uniformTypeIdentifier: "public.json")
        file.name = "swing-plus-ball.bmbackup"
        file.lifetime = .keepAlways
        add(file)
    }
}
