import XCTest
@testable import BaseballMaster

@MainActor
final class SeasonBackupTests: XCTestCase {
    private var files: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("SeasonHandoff", isDirectory: true)
    }

    private func path() -> URL {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("Handoff-\(UUID())")
        addTeardownBlock { try? FileManager.default.removeItem(at: dir) }
        return dir.appendingPathComponent("BaseballMaster.sqlite")
    }

    func testRestartWithoutSeasonBookLeavesOfficialRecordAndNoSidecar() throws {
        let url = path()
        let original = GameStore(persistenceURL: url)
        let team = try XCTUnwrap(original.currentTeam)
        original.startNewGame(opponent: original.opponentTeams[0], isHome: false, innings: 6,
                              lineup: Array(team.players.prefix(9)))
        original.recordPitch(.ball)
        original.finishGame()
        let completed = try XCTUnwrap(original.activeStoredGame)
        XCTAssertNil(try original.persistenceStore.storedSeasonBook())
        try original.persistenceStore.close()

        let reopened = GameStore(persistenceURL: url)
        defer { try? reopened.persistenceStore.close() }
        var query = SeasonQuery(team: team.id.uuidString.lowercased())
        query.chooseYear(completed.yearID)
        let book = try reopened.loadSeasonBook()
        XCTAssertEqual(book, SeasonBook())
        let scope = try SeasonScope(snapshot: SeasonSnapshot(reopened), book: book, query: query)
        XCTAssertEqual(scope.summary.games.map(\.id), [completed.id])
        XCTAssertTrue(scope.catalog.cups.isEmpty)
        XCTAssertNil(try reopened.persistenceStore.storedSeasonBook())
        let practice = GameStore(persistenceURL: nil)
        defer { try? practice.persistenceStore.close() }
        practice.resetPracticeInning()
        practice.recordPitch(.ball)
        practice.finishGame()
        XCTAssertNil(practice.activeStoredGame)
        XCTAssertTrue(practice.officialStatisticsGames.isEmpty)
        XCTAssertEqual(reopened.games, [completed])
    }

    private func sample() throws -> LocalBackup {
        let store = GameStore(persistenceURL: nil)
        defer { try? store.persistenceStore.close() }
        store.teams[0].name = "东岸青棒"
        store.opponentTeams[0].name = "西岸青棒"
        store.opponentTeams[1].name = "西岸少年棒球"
        store.currentTeam = store.teams[0]
        for i in 0...1 {
            store.startNewGame(opponent: store.opponentTeams[i], isHome: false, innings: 6,
                               lineup: Array(store.teams[0].players.prefix(9)))
            store.recordPitch(.ball)
            if i == 0 { store.finishGame() }
        }
        let old = store.opponentTeams[1], current = store.opponentTeams[0]
        let owner = current.id.uuidString.lowercased()
        let book = SeasonBook(cups: [.init(id: UUID().uuidString, name: "冬季杯", members: store.games.map { $0.id.uuidString })],
            teamLinks: [old.id.uuidString: owner],
            playerLinks: [.init(team: owner, from: old.players[0].id.uuidString, to: current.players[0].id.uuidString)])
        XCTAssertEqual(store.games.count, 2)
        return try LocalBackup(snapshot: store.makeRosterSnapshot(), seasonBook: book)
    }

    private func check(_ book: SeasonBook, games: [StoredGame], file: StaticString = #filePath, line: UInt = #line) throws {
        XCTAssertEqual(book.cups.count, 1, file: file, line: line)
        XCTAssertEqual(Set(book.cups.first?.members ?? []), Set(games.map { $0.id.uuidString.lowercased() }), file: file, line: line)
        XCTAssertEqual(book.teamLinks.count, 1, file: file, line: line)
        XCTAssertEqual(book.playerLinks.count, 1, file: file, line: line)
        let edge = try XCTUnwrap(book.playerLinks.first)
        let participants = games.flatMap { [$0.state.homeTeam, $0.state.awayTeam] }
        func owner(_ player: String) -> String? {
            participants.first(where: { $0.players.contains { $0.id.uuidString.lowercased() == player } })?.id.uuidString.lowercased()
        }
        XCTAssertEqual(owner(edge.to), edge.team)
        XCTAssertEqual(book.teamLinks[try XCTUnwrap(owner(edge.from))], edge.team)
    }

    func testFullRestoreRestartAutomaticAndAppleExport() throws {
        let backup = try sample(), url = path()
        let receiver = GameStore(persistenceURL: url)
        try receiver.restoreBackup(backup)
        XCTAssertFalse(receiver.requiresDataRecovery)
        let expected = try backup.seasonBook()
        try check(receiver.loadSeasonBook(), games: receiver.games)
        let automatic = try LocalBackup.read(XCTUnwrap(receiver.automaticBackupURLs.first))
        XCTAssertEqual(try automatic.seasonBook(), expected)
        try receiver.persistenceStore.replaceAll(with: receiver.makeRosterSnapshot())
        try receiver.persistenceStore.close()
        let reopened = GameStore(persistenceURL: url)
        defer { try? reopened.persistenceStore.close() }
        XCTAssertEqual(try reopened.loadSeasonBook(), expected)
        let actual = try Data(contentsOf: reopened.exportBackup())
        let source = try BackupMergeSource.decode(actual)
        try check(source.seasonBook, games: source.snapshot.games)
        try FileManager.default.createDirectory(at: files, withIntermediateDirectories: true)
        try actual.write(to: files.appendingPathComponent("apple.bmbackup"), options: .atomic)
        print("SEASON_APPLE \(LocalBackup.digest(actual))")
        let legacy = try LocalBackup(snapshot: reopened.makeRosterSnapshot())
        let payload = try XCTUnwrap(JSONSerialization.jsonObject(with: legacy.payload) as? [String: Any])
        XCTAssertNil(payload["seasonBook"])
        try reopened.restoreBackup(legacy)
        XCTAssertEqual(try reopened.loadSeasonBook(), SeasonBook())
    }

    func testSelectiveMergeRepeatAndOnlyBook() throws {
        let source = try BackupMergeSource(backup: sample())
        let receiver = GameStore(persistenceURL: path())
        defer { try? receiver.persistenceStore.close() }
        let before = try receiver.previewMerge(source)
        XCTAssertEqual(before.additions.count, 2)
        let first = try XCTUnwrap(before.additions.first)
        let subset = before.seasonPlan(for: [first])
        XCTAssertEqual(subset.addedGames, 1)
        XCTAssertEqual(subset.addedLinks, 0)
        XCTAssertEqual(try receiver.loadSeasonBook(), SeasonBook())
        try receiver.mergeBackup(before, selecting: [first])
        XCTAssertEqual(try receiver.loadSeasonBook(), subset.after)
        let rest = try receiver.previewMerge(source)
        XCTAssertEqual(rest.additions.count, 1)
        try receiver.mergeBackup(rest, selecting: rest.additions)
        try check(receiver.loadSeasonBook(), games: receiver.games)
        XCTAssertEqual(try LocalBackup.read(XCTUnwrap(receiver.mergeBackupURLs.first)).seasonBook(), subset.after)
        let again = try receiver.previewMerge(source)
        XCTAssertFalse(again.seasonPlan(for: []).changed)
        XCTAssertThrowsError(try receiver.mergeBackup(again, selecting: []))
        let old = try receiver.loadSeasonBook()
        try receiver.persistenceStore.saveSeasonBook(SeasonBook(), replacing: old)
        let only = try receiver.previewMerge(source)
        let original = receiver.makeRosterSnapshot()
        XCTAssertTrue(only.additions.isEmpty)
        XCTAssertEqual(only.seasonPlan(for: []).addedLinks, 2)
        try receiver.mergeBackup(only, selecting: [])
        XCTAssertEqual(receiver.makeRosterSnapshot(), original)
        try check(receiver.loadSeasonBook(), games: receiver.games)
    }

    func testStaleSelectionWriteFailureAndLocalConflictKeepOriginal() throws {
        let source = try BackupMergeSource(backup: sample())
        let db = path()
        let receiver = GameStore(persistenceURL: db)
        let before = receiver.makeRosterSnapshot()
        let preview = try receiver.previewMerge(source)
        // Replay validation also creates in-memory stores. Inject failure only
        // after the verified rollback file exists, at the receiving transaction.
        var attempted = false
        CoreDataRosterStore.writeFault = {
            guard !receiver.mergeBackupURLs.isEmpty else { return }
            attempted = true
            throw SeasonBook.Problem.stale
        }
        defer { CoreDataRosterStore.writeFault = nil }
        XCTAssertThrowsError(try receiver.mergeBackup(preview, selecting: preview.additions))
        CoreDataRosterStore.writeFault = nil
        XCTAssertEqual(try receiver.loadSeasonBook(), SeasonBook())
        XCTAssertEqual(try receiver.persistenceStore.loadSnapshot(), before)
        XCTAssertTrue(attempted)
        XCTAssertFalse(receiver.mergeBackupURLs.isEmpty, "Fault must reach the post-backup database write")
        let existing = SeasonBook(cups: [.init(id: source.seasonBook.cups[0].id, name: "本机命名", members: [])])
        try receiver.persistenceStore.saveSeasonBook(existing, replacing: nil)
        XCTAssertThrowsError(try receiver.mergeBackup(preview, selecting: preview.additions))
        let resolved = try receiver.previewMerge(source)
        let plan = resolved.seasonPlan(for: resolved.additions)
        XCTAssertEqual(plan.conflicts, 1)
        XCTAssertEqual(plan.addedGames, 0)
        try receiver.mergeBackup(resolved, selecting: resolved.additions)
        try receiver.persistenceStore.close()
        let reopened = GameStore(persistenceURL: db)
        defer { try? reopened.persistenceStore.close() }
        XCTAssertEqual(try reopened.loadSeasonBook().cups, existing.cups)
        XCTAssertEqual(reopened.games.count, 2)
        XCTAssertEqual(try LocalBackup.read(XCTUnwrap(reopened.mergeBackupURLs.first)).seasonBook(), existing)
    }

    func testMalformedOwnershipAndCoappearancesAreRejected() throws {
        let backup = try sample()
        let real = try backup.snapshot()
        var damaged = try backup.seasonBook()
        damaged.cups.append(.init(id: "other", name: "同场两组", members: damaged.cups[0].members))
        XCTAssertThrowsError(try LocalBackup(snapshot: real, seasonBook: damaged))
        let a = real.teams[0].id.uuidString, b = real.opponentTeams[0].id.uuidString
        XCTAssertThrowsError(try SeasonTransfer(SeasonBook(teamLinks: [a: b, b: a])).validated())
        XCTAssertThrowsError(try LocalBackup(snapshot: real, seasonBook: SeasonBook(teamLinks: [a: b])))
        let row = SeasonPlayerLink(team: a, from: real.teams[0].players[0].id.uuidString, to: real.teams[0].players[1].id.uuidString)
        XCTAssertThrowsError(try LocalBackup(snapshot: real, seasonBook: SeasonBook(playerLinks: [row])))
        var packet = try XCTUnwrap(JSONSerialization.jsonObject(with: backup.payload) as? [String: Any])
        var book = try XCTUnwrap(packet["seasonBook"] as? [String: Any])
        book["version"] = 2
        packet["seasonBook"] = book
        var outer = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(backup)) as? [String: Any])
        let changed = try JSONSerialization.data(withJSONObject: packet)
        outer["payload"] = changed.base64EncodedString()
        XCTAssertThrowsError(try BackupMergeSource.decode(JSONSerialization.data(withJSONObject: outer)))
        outer["checksum"] = LocalBackup.digest(changed)
        XCTAssertThrowsError(try BackupMergeSource.decode(JSONSerialization.data(withJSONObject: outer)))
    }

    func testLocalChainExportsResolvedOwnersWithoutWeakeningIncomingValidation() throws {
        let store = GameStore(persistenceURL: nil)
        defer { try? store.persistenceStore.close() }
        let clubs = [store.teams[0], store.opponentTeams[0], store.opponentTeams[1]]
        let teams = clubs.map { $0.id.uuidString.lowercased() }
        let players = clubs.map { $0.players[0].id.uuidString.lowercased() }
        let original = SeasonBook(teamLinks: [teams[0]: teams[1], teams[1]: teams[2]], playerLinks: [
            .init(team: teams[1], from: players[0], to: players[1]),
            .init(team: teams[2], from: players[1], to: players[2])
        ])
        XCTAssertThrowsError(try SeasonTransfer(original).validated())
        let packet = try LocalBackup(snapshot: store.makeRosterSnapshot(), seasonBook: original)
        let read = try packet.seasonBook()
        XCTAssertEqual(read.teamLinks, [teams[0]: teams[2], teams[1]: teams[2]])
        XCTAssertEqual(read.playerLinks, players.prefix(2).map { .init(team: teams[2], from: $0, to: players[2]) })
        var cyclic = original
        cyclic.teamLinks[teams[2]] = teams[0]
        XCTAssertThrowsError(try LocalBackup(snapshot: store.makeRosterSnapshot(), seasonBook: cyclic))
        cyclic = original
        cyclic.playerLinks.append(.init(team: teams[2], from: players[2], to: players[0]))
        XCTAssertThrowsError(try LocalBackup(snapshot: store.makeRosterSnapshot(), seasonBook: cyclic))
    }

    func testRosterOnlyRemapsConfirmedPlayerAndProtectsCurrentIdentity() throws {
        let receiver = GameStore(persistenceURL: path())
        defer { try? receiver.persistenceStore.close() }
        let team = try XCTUnwrap(receiver.currentTeam)
        let target = team.players[0], latest = team.players[1]
        var other = team
        let proposed = Player(name: target.name, number: 88, primaryPosition: target.primaryPosition)
        other.players[0] = proposed
        func key(_ id: UUID) -> String { id.uuidString.lowercased() }
        let edge = SeasonPlayerLink(team: key(team.id), from: key(proposed.id), to: key(latest.id))
        let data = RosterSnapshot(teams: [other], currentTeamID: other.id, seasons: [], playerGameRecords: [])
        let source = try BackupMergeSource(backup: LocalBackup(snapshot: data, seasonBook: .init(playerLinks: [edge])))
        let deferred = try receiver.previewMerge(source)
        XCTAssertTrue(deferred.identity.issues.contains { $0.id == proposed.id })
        XCTAssertFalse(deferred.seasonPlan(for: []).changed)
        XCTAssertThrowsError(try receiver.mergeBackup(deferred, selecting: []))
        let choices = BackupIdentityChoices(links: [proposed.id: target.id])
        let confirmed = try receiver.previewMerge(source, choices: choices)
        let selected = confirmed.seasonPlan(for: [])
        XCTAssertEqual(selected.addedLinks, 1)
        try receiver.mergeBackup(confirmed, selecting: [])
        let expected = SeasonPlayerLink(team: key(team.id), from: key(target.id), to: key(latest.id))
        XCTAssertEqual(try receiver.loadSeasonBook().playerLinks, [expected])
        XCTAssertEqual(receiver.currentTeam, team)
        XCTAssertTrue(receiver.games.isEmpty)
        let otherEdge = SeasonPlayerLink(team: key(team.id), from: key(target.id), to: key(team.players[2].id))
        let changed = try LocalBackup(snapshot: receiver.makeRosterSnapshot(), seasonBook: .init(playerLinks: [otherEdge]))
        let blocked = try receiver.previewMerge(BackupMergeSource(backup: changed)).seasonPlan(for: [])
        XCTAssertEqual(blocked.conflicts, 1)
        XCTAssertFalse(blocked.changed)
        XCTAssertEqual(try receiver.loadSeasonBook().playerLinks, [expected])
    }

    func testBlockedGamesNeverSupplyMembershipAndAliasesAreCaseInsensitive() throws {
        let backup = try sample()
        let source = try BackupMergeSource(backup: backup)
        let games = Set(source.snapshot.games.map(\.id))
        let blocked = try BackupMergePreview(source: source, local: source.snapshot, restrictions: .init(games: games))
        XCTAssertEqual(blocked.seasonPlan(for: []).addedGames, 0)
        var corrupted = source.seasonBook
        corrupted.cups[0].members.append(corrupted.cups[0].members[0].uppercased())
        XCTAssertThrowsError(try SeasonTransfer(corrupted).validated())
        var shared = source.snapshot.games[0]
        shared.sharedTeamID = UUID()
        let inventory = RosterSnapshot(teams: source.snapshot.teams, opponentTeams: source.snapshot.opponentTeams,
            currentTeamID: source.snapshot.currentTeamID, seasons: source.snapshot.seasons, playerGameRecords: [],
            games: [shared, source.snapshot.games[1]])
        let exported = try source.seasonBook.portable(in: inventory)
        XCTAssertEqual(exported.cups.first?.members, [source.snapshot.games[1].id.uuidString.lowercased()])
        let conflicting = SeasonBook(cups: [.init(id: "other", name: "本机联赛", members: source.seasonBook.cups[0].members)])
        let preview = try BackupMergePreview(source: source, local: source.snapshot, localBook: conflicting)
        XCTAssertEqual(preview.seasonPlan(for: []).conflicts, 2)
        XCTAssertEqual(preview.seasonPlan(for: []).after.cups, conflicting.cups)
    }

    func testSeparateWriterAfterPreviewRejectsWholeTransaction() throws {
        let db = path()
        let receiver = GameStore(persistenceURL: db)
        let source = try BackupMergeSource(backup: sample())
        let pending = try receiver.previewMerge(source)
        let alternate = try CoreDataRosterStore(storeURL: db, protectsUpgrade: false)
        let edited = SeasonBook(cups: [.init(id: "original", name: "另一窗口", members: [])])
        try alternate.saveSeasonBook(edited, replacing: nil)
        try alternate.close()
        XCTAssertThrowsError(try receiver.mergeBackup(pending, selecting: pending.additions))
        XCTAssertTrue(receiver.games.isEmpty)
        try receiver.persistenceStore.close()
        let reopened = GameStore(persistenceURL: db)
        defer { try? reopened.persistenceStore.close() }
        XCTAssertEqual(try reopened.loadSeasonBook(), edited)
        XCTAssertTrue(reopened.games.isEmpty)
    }


    // The exchange driver injects actual files into a clean simulator. The default
    // unit suite also exercises its receiving path using a locally encoded packet.
    func testReceiveReopenAndReturn() throws {
        let marker = files.appendingPathComponent("incoming")
        var names = FileManager.default.fileExists(atPath: marker.path)
            ? ["apple-original.bmbackup", "apple-return.bmbackup", "apple-device.bmandroid", "native-device.bmandroid"]
            : ["local"]
        if FileManager.default.fileExists(atPath: marker.appendingPathComponent("device.bmandroid").path) {
            names += ["device.bmandroid", "device-return.bmbackup"]
        }
        let continued = "apple-return-continued.bmbackup"
        let returned = "native-return-received.bmandroid"
        if FileManager.default.fileExists(atPath: marker.appendingPathComponent(continued).path) {
            names += [continued, returned]
        }
        for name in names {
            let bytes = name == "local" ? try JSONEncoder().encode(sample()) : try Data(contentsOf: marker.appendingPathComponent(name))
            let source = try BackupMergeSource.decode(bytes)
            XCTAssertTrue(source.unavailable.isEmpty, "\(name) \(source.unavailable.map(\.reason))")
            if name != "local" {
                let title = ["native-device.bmandroid", returned].contains(name) ? "跨年杯" :
                    ["apple-return.bmbackup", "apple-device.bmandroid", continued].contains(name) ? "安卓联调杯" : "冬季杯"
                XCTAssertEqual(source.seasonBook.cups.first?.name, title)
            }
            try check(source.seasonBook, games: source.snapshot.games)
            let target = path()
            let store = GameStore(persistenceURL: target)
            let preview = try store.previewMerge(source)
            XCTAssertEqual(preview.additions.count, 2, "\(name) \(preview.rows.map(\.reason))")
            try store.mergeBackup(preview, selecting: preview.additions)
            try store.persistenceStore.close()
            let reopened = GameStore(persistenceURL: target)
            defer { try? reopened.persistenceStore.close() }
            let book = try reopened.loadSeasonBook()
            XCTAssertEqual(book, source.seasonBook)
            try check(book, games: reopened.games)
            XCTAssertFalse(try reopened.previewMerge(source).seasonPlan(for: []).changed)
            let data = try Data(contentsOf: reopened.exportBackup())
            let exported = try BackupMergeSource.decode(data)
            try check(exported.seasonBook, games: exported.snapshot.games)
            if name == "native-device.bmandroid" {
                try data.write(to: files.appendingPathComponent("native-return.bmbackup"), options: .atomic)
            }
            if name == "apple-device.bmandroid" { try checkTamperedFinish(bytes) }
            if name == continued {
                XCTAssertEqual(reopened.games.map(\.state.balls).max(), 2)
                let prior = try BackupMergeSource.decode(Data(contentsOf: marker.appendingPathComponent("apple-original.bmbackup")))
                let home = GameStore(persistenceURL: path())
                defer { try? home.persistenceStore.close() }
                let start = try home.previewMerge(prior)
                try home.mergeBackup(start, selecting: start.additions)
                let next = try home.previewMerge(source)
                let id = try XCTUnwrap(reopened.games.first(where: { $0.state.balls == 2 })?.id)
                XCTAssertEqual(next.continuations, [id])
                try home.mergeBackup(next, selecting: [], continuing: [id])
                XCTAssertEqual(home.games.count, 2)
                XCTAssertEqual(home.games.first(where: { $0.id == id })?.state.balls, 2)
                XCTAssertEqual(try home.loadSeasonBook(), prior.seasonBook)
            }
            print("SEASON_READ \(name) \(LocalBackup.digest(bytes)) \(book.cups[0].name)")
        }
    }

    private func checkTamperedFinish(_ bytes: Data) throws {
        var envelope = try XCTUnwrap(JSONSerialization.jsonObject(with: bytes) as? [String: Any])
        let payload = try XCTUnwrap(Data(base64Encoded: XCTUnwrap(envelope["payload"] as? String)))
        var device = try XCTUnwrap(JSONSerialization.jsonObject(with: payload) as? [String: Any])
        var games = try XCTUnwrap(device["games"] as? [[String: Any]])
        var checked = false
        for index in games.indices {
            let json = try XCTUnwrap(games[index]["payload"] as? String)
            var match = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
            var rows = try XCTUnwrap(match["journal"] as? [[String: Any]])
            guard let last = rows.indices.last, var command = rows[last]["command"] as? [String: Any],
                  command["kind"] as? String == "finish" else { continue }
            command["at"] = try XCTUnwrap(command["at"] as? Int) + 2_000
            rows[last]["command"] = command
            match["journal"] = rows
            games[index]["payload"] = String(decoding: try JSONSerialization.data(withJSONObject: match), as: UTF8.self)
            checked = true
        }
        XCTAssertTrue(checked)
        device["games"] = games
        let altered = try JSONSerialization.data(withJSONObject: device)
        envelope["payload"] = altered.base64EncodedString()
        envelope["checksum"] = LocalBackup.digest(altered)
        XCTAssertThrowsError(try BackupMergeSource.decode(JSONSerialization.data(withJSONObject: envelope)))
    }
}
