import XCTest
@testable import BaseballMaster

@MainActor
final class PlayRulingMigrationTests: XCTestCase {
    private func start(_ store: GameStore, _ name: String, _ setup: [PlayOutcome], innings: Int = 6) throws {
        func team(_ label: String) -> Team {
            Team(name: label, shortName: label, city: "联调", players: (0..<12).map {
                Player(name: "\(label)\($0)", number: $0 + 1, primaryPosition: FieldPosition.allCases[$0 % 9])
            })
        }
        func order(_ team: Team) -> [LineupAssignment] {
            team.players.prefix(9).enumerated().map {
                LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: FieldPosition.allCases[$0.offset])
            }
        }
        if store.teams.first?.name != "同球联队" {
            store.teams = [team("同球联队")]
            store.currentTeam = store.teams[0]
            store.opponentTeams = []
            store.seasons = [Season(id: "2026", name: "2026 年")]
        }
        let opponent = team(name)
        store.opponentTeams.append(opponent)
        let own = try XCTUnwrap(store.currentTeam)
        XCTAssertNotNil(store.startNewGame(opponent: opponent, isHome: false, rules: GameRules(scheduledInnings: innings),
                                           lineup: order(own), opponentLineup: order(opponent),
                                           playedAt: Date(timeIntervalSince1970: 1_780_000_000)), name)
        for result in setup { XCTAssertTrue(store.applyPlay(result), store.actionErrorMessage ?? name) }
    }

    private func checked(_ store: GameStore, _ success: Bool, file: StaticString = #filePath, line: UInt = #line) throws {
        let label = store.game.homeTeam.name
        XCTAssertTrue(success, store.actionErrorMessage ?? label, file: file, line: line)
        let state = store.game
        let operation = try XCTUnwrap(state.historyJournal?.operations.last)
        XCTAssertEqual(operation.earnedRunVersion, 1, label)
        let recorded = try XCTUnwrap(state.scoringEvents?.first { e in
            operation.eventIDs.contains(e.id) && (e.playRuling != nil || e.followUps != nil)
        }, label, file: file, line: line)
        XCTAssertEqual(recorded.playRuling, operation.playRuling, label)
        let saved = try XCTUnwrap(store.activeStoredGame)
        let live = LiveSnapshot(saved, includeBoxScore: true)
        XCTAssertEqual(live.entries.flatMap(\.details).filter { $0.id == recorded.id.uuidString }.map(\.text), [recorded.title], label)
        store.undo()
        XCTAssertNotEqual(operation.id, store.game.historyJournal?.operations.last?.id, label)
        store.redo()
        XCTAssertTrue(state.historyScoreEquivalent(to: store.game), label)
        XCTAssertEqual(state.earnedRunHalf, store.game.earnedRunHalf, label)
        XCTAssertNoThrow(try BackupGameVersion.validateIncoming(saved), label, file: file, line: line)
        var uncached = saved
        uncached.state.earnedRunHalf = nil
        XCTAssertEqual(try BackupGameVersion.restoringHalf(uncached).state.earnedRunHalf, state.earnedRunHalf, label, file: file, line: line)
    }

    private func moves(_ store: GameStore, _ outcome: PlayOutcome, _ destinations: [Int: RunnerDestination]) -> [RunnerDecision] {
        store.suggestedRunnerDecisions(for: outcome).map { move in
            var result = move
            result.destination = destinations[move.originNumber] ?? move.destination
            return result
        }
    }

    func testExportRulingsForAndroidAndReopenOnApple() throws {
        let s = GameStore(persistenceURL: nil)
        try start(s, "C01", [.double])
        try checked(s, s.recordRunnerEvent(.tagOut, decisions: s.suggestedRunnerEventDecisions(for: .tagOut),
                                            runnerPitch: .ball, playRuling: .init(pitchCase: "looseBallOut", pitchRoute: [2,5], pitchOrigin: 2)))
        try start(s, "C02", [])
        for _ in 0..<3 { s.recordIntentionalWalk() }
        for _ in 0..<3 { s.recordPitch(.ball) }
        try checked(s, s.recordPitch(.ball, playRuling: .init(pitchCase: "fourthBallWP", pitchAdvances: [2,4])))
        for suffix in ["WP", "PB"] {
            try start(s, "C03" + suffix, [.groundOut, .groundOut])
            s.recordPitch(.calledStrike)
            s.recordPitch(.swingingStrike)
            try checked(s, s.recordDroppedThirdStrike(decisions: s.droppedThirdStrikeDecisions(),
                                                       playRuling: .init(pitchCase: "thirdStrike" + suffix)))
            XCTAssertTrue(s.applyPlay(.homeRun))
            XCTAssertEqual(s.game.pitching[s.currentPitcher.id]?.earnedRuns, suffix == "PB" ? 0 : 2)
        }
        try start(s, "C04", [.single])
        let overthrow = PlayAction(kind: .throwingError, legs: [.init(origin: 1, from: 2, to: 3)], route: [2], targetBase: 2, errorPosition: 2)
        try checked(s, s.recordRunnerEvent(.stolenBase, decisions: s.suggestedRunnerEventDecisions(for: .stolenBase), followUps: [overthrow]))
        try start(s, "C05", [.single])
        try checked(s, s.recordRunnerEvent(.relayAdvance, decisions: s.suggestedRunnerEventDecisions(for: .relayAdvance),
                                            playRuling: .init(pitchCase: "defensiveIndifference")))
        try start(s, "C06", [.single])
        try checked(s, s.recordRunnerEvent(.pickoff, decisions: s.suggestedRunnerEventDecisions(for: .pickoff),
                                            playRuling: .init(pitchCase: "rundownBack", pitchRoute: [1,3,6,3], pitchOrigin: 1)))
        try start(s, "C06b", [.double])
        let runner = try XCTUnwrap(s.game.baseRunners[.second])
        let returned = RunnerDecision(player: runner, origin: .base(.second), destination: .hold)
        let pickoff = PlayAction(kind: .throwingError, legs: [.init(origin: 2, from: 2, to: 4)], route: [2], targetBase: 2, errorPosition: 2, pickoff: true)
        try checked(s, s.recordRunnerEvent(.defensiveErrorAdvance, decisions: [returned], followUps: [pickoff], runnerPitch: .ball))
        try start(s, "C07", [.single])
        let tag = PlayAction(kind: .tagOut, legs: [.init(origin: 0, from: 1, to: -1)], route: [9,4], targetBase: 2)
        try checked(s, s.applyPlay(.single, decisions: moves(s, .single, [1: .base(.third)]), followUps: [tag]))
        try start(s, "C08", [.single, .double])
        let error = PlayAction(kind: .fieldingError, legs: [.init(origin: 2, from: 3, to: 4), .init(origin: 0, from: 1, to: 2)], errorPosition: 9)
        try checked(s, s.applyPlay(.single, decisions: moves(s, .single, [2: .base(.third), 3: .score]), followUps: [error]))
        XCTAssertEqual(s.game.awayScore, 2)
        var draft = try s.makeCorrectionDraft()
        let last = try XCTUnwrap(draft.journal.operations.indices.last)
        draft.journal.operations[last].followUps = nil
        draft.journal.operations[last].edited = true
        draft.reason = "C08 复核后取消失误及额外推进"
        XCTAssertTrue(s.saveCorrection(draft), s.actionErrorMessage ?? "")
        XCTAssertEqual(s.game.awayScore, 1)
        XCTAssertEqual(s.game.homeErrors, 0)
        XCTAssertNotNil(s.game.baseRunners[.third])
        XCTAssertNotNil(s.game.baseRunners[.first])
        try start(s, "C09", [.double, .single])
        try checked(s, s.applyPlay(.fieldersChoice, decisions: moves(s, .fieldersChoice, [1: .out, 3: .score]),
                                    playRuling: .init(battingCall: "doublePlayDrop", battingRoute: [6,4,3], battingError: 3)))
        try start(s, "C10", [.single])
        try checked(s, s.applyPlay(.sacrificeBunt, decisions: moves(s, .sacrificeBunt, [0: .base(.first)]),
                                    playRuling: .init(battingCall: "sacrificeError", battingError: 1)))
        try start(s, "C11", [.single])
        try checked(s, s.applyPlay(.error, playRuling: .init(battingCall: "awardAtThrow", battingRoute: [6],
                                                              battingError: 6, battingAtThrow: [1,2,-1,-1])))
        try start(s, "C12", [.groundOut, .triple])
        try checked(s, s.applyPlay(.sacrificeFly, defensivePlay: .caught(by: .centerField),
                                    playRuling: .init(battingCall: "interferenceAward")))
        try start(s, "C13", [.groundOut, .groundOut, .single, .double])
        let runs = moves(s, .single, [2: .score, 3: .score])
        let partial = RunnerDecision.timed(runs, final: PlayAction.finalDecisions(runs, followUps: [tag]), first: 1)
        try checked(s, s.applyPlay(.single, decisions: partial, timingRunCounts: true, followUps: [tag], playRuling: .init(thirdOut: "tag")))
        XCTAssertEqual(s.game.awayScore, 1)
        var timing = try s.makeCorrectionDraft()
        let index = try XCTUnwrap(timing.journal.operations.indices.last)
        timing.journal.operations[index].command = .play(.single, nil, runs, true)
        timing.journal.operations[index].edited = true
        timing.reason = "C13 复核两人均已在触杀前到达本垒"
        XCTAssertTrue(s.saveCorrection(timing), s.actionErrorMessage ?? "")
        XCTAssertEqual(s.game.awayScore, 2)
        for fence in [false, true] {
            try start(s, fence ? "C14HR" : "C14", [.groundOut, .groundOut, .groundOut, .single, .double], innings: 1)
            try checked(s, s.applyPlay(fence ? .homeRun : .double))
            XCTAssertEqual(s.game.homeScore, fence ? 3 : 1)
        }
        let snapshot = s.makeRosterSnapshot()
        XCTAssertEqual(snapshot.games.count, 17)
        let bytes = try JSONEncoder().encode(LocalBackup(snapshot: snapshot))
        let source = try BackupMergeSource.decode(bytes)
        XCTAssertEqual(source.snapshot, snapshot)
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let db = directory.appendingPathComponent("test.sqlite")
        let receiving = GameStore(persistenceURL: db)
        try receiving.mergeBackup(receiving.previewMerge(source), selecting: Set(snapshot.games.map(\.id)))
        try receiving.persistenceStore.close()
        let reopened = GameStore(persistenceURL: db)
        defer { try? reopened.persistenceStore.close() }
        for game in snapshot.games {
            let copy = try XCTUnwrap(reopened.games.first { $0.id == game.id })
            XCTAssertEqual(BackupGameVersion.compare(local: game, incoming: copy), .identical, game.opponent.name)
        }
        let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Cross38", isDirectory: true)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        try bytes.write(to: url.appendingPathComponent("ios-rulings.bmbackup"), options: .atomic)
    }

    func testRejectDifferentEventAndUnknownRuleBeforeMerging() throws {
        let s = GameStore(persistenceURL: nil)
        try start(s, "补充判定校验", [.single])
        let ruling = PlayRuling(pitchCase: "rundownBack", pitchRoute: [1,3,6,3], pitchOrigin: 1)
        XCTAssertTrue(s.recordRunnerEvent(.pickoff, decisions: s.suggestedRunnerEventDecisions(for: .pickoff), playRuling: ruling))
        var stored = try XCTUnwrap(s.activeStoredGame)
        let index = try XCTUnwrap(stored.state.scoringEvents?.lastIndex { $0.playRuling != nil })
        stored.state.scoringEvents?[index].playRuling?.pitchOrigin = 3
        XCTAssertThrowsError(try BackupGameVersion.validateIncoming(stored))
        var draft = try s.makeCorrectionDraft()
        let last = try XCTUnwrap(draft.journal.operations.indices.last)
        draft.journal.operations[last].playRuling?.pitchCase = "futureRuling"
        XCTAssertNotNil(s.previewCorrection(draft).conflict)
        draft.journal.operations[last].playRuling = ruling
        draft.journal.operations[last].earnedRunVersion = 9
        XCTAssertNotNil(s.previewCorrection(draft).conflict)
    }
}

// An Android Room export, produced by Build38ExchangeTest. The copy in
// Documents/Cross38 is an external integration input, never shipped to users.
extension PlayRulingMigrationTests {
    private var exchange: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Cross38")
    }

    private func external(_ name: String) throws -> BackupMergeSource {
        try BackupMergeSource.decode(Data(contentsOf: exchange.appendingPathComponent(name)))
    }

    func testReadAndroidRulingsAndReturnToAndroid() throws {
        struct Example: Decodable {
            let id: UUID
            let batting, pitching, fielding: [String: [String: Int]]
        }
        let catalog = exchange.appendingPathComponent("exchange/cases.json")
        try XCTSkipUnless(FileManager.default.fileExists(atPath: catalog.path), "需要 Android Room 组合判定联调文件")
        let cases = try JSONDecoder().decode([String: Example].self, from: Data(contentsOf: catalog))
        let source = try external("exchange/android-build38.bmandroid")
        let names = Dictionary(uniqueKeysWithValues: cases.map { ($0.value.id, $0.key) })
        for row in source.unavailable {
            let name = UUID(uuidString: row.id).flatMap { names[$0] } ?? row.id
            XCTFail("\(name) · \(row.reason)")
        }
        XCTAssertEqual(cases.count, 20)
        XCTAssertEqual(source.snapshot.games.count, cases.count)
        func compare<T: Encodable>(_ lines: [UUID:T], _ expected: [String:[String:Int]], _ name: String) throws {
            for (key, stats) in expected {
                let id = try XCTUnwrap(UUID(uuidString: key))
                let line = try XCTUnwrap(lines[id], "\(name) \(key)")
                let local = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(line)) as? [String:Any])
                for (field, value) in stats {
                    XCTAssertEqual(local[field] as? Int ?? 0, value, "\(name) \(key) \(field)")
                }
            }
        }
        for game in source.snapshot.games {
            let label = try XCTUnwrap(names[game.id])
            let example = try XCTUnwrap(cases[label])
            XCTAssertNoThrow(try BackupGameVersion.validateIncoming(game), label)
            try compare(game.state.batting, example.batting, label)
            try compare(game.state.pitching, example.pitching, label)
            try compare(game.state.reportFielding, example.fielding, label)
        }
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let db = folder.appendingPathComponent("cross.sqlite")
        let receiving = GameStore(persistenceURL: db)
        try receiving.mergeBackup(receiving.previewMerge(source), selecting: Set(source.snapshot.games.map(\.id)))
        try receiving.persistenceStore.close()
        let receiver = GameStore(persistenceURL: db)
        defer { try? receiver.persistenceStore.close() }
        XCTAssertTrue(try receiver.previewMerge(source).rows.allSatisfy { $0.status == .duplicate })
        let gameID = try XCTUnwrap(cases["C02"]?.id)
        receiver.openGame(id: gameID)
        let prior = try XCTUnwrap(source.snapshot.games.first { $0.id == gameID })
        XCTAssertTrue(receiver.recordPitch(.calledStrike), receiver.actionErrorMessage ?? "")
        let game = try XCTUnwrap(receiver.activeStoredGame)
        XCTAssertEqual(BackupGameVersion.compare(local: prior, incoming: game), .continuation)
        try BackupGameVersion.validateIncoming(game)
        let result = try JSONEncoder().encode(LocalBackup(snapshot: receiver.makeRosterSnapshot()))
        try result.write(to: exchange.appendingPathComponent("apple-after-android.bmbackup"), options: .atomic)
    }
}

extension PlayRulingMigrationTests {
    func testDoNotSilentlyDiscardAnUnrecognizedDecision() throws {
        for json in [#"{"pitchCase":"thirdStrikePB","extraOut":true}"#,
                     #"{"battingCall":"futureCall"}"#, #"{"thirdOut":"futureAppeal"}"#,
                     #"{"pitchCase":"fourthBallPB","pitchAdvances":[2]}"#,
                     #"{"pitchCase":"rundownError","pitchRoute":[1,3,19]}"#,
                     #"{"battingCall":"awardAtThrow","battingAtThrow":[0,-1]}"#] {
            XCTAssertThrowsError(try JSONDecoder().decode(PlayRuling.self, from: Data(json.utf8)))
        }
    }
}

extension PlayRulingMigrationTests {
    func testRoomReturnsOnlyUpdatedGameAcrossBothFormatsAndColdStart() throws {
        let name = "exchange/ios-rulings-return"
        try XCTSkipUnless(FileManager.default.fileExists(atPath: exchange.appendingPathComponent(name + ".bmandroid").path),
                          "需要 Android 续记后返回的两个文件及原备份")
        let original = try external("source.bmbackup")
        let current = try external(name + ".bmbackup")
        let returned = try external(name + ".bmandroid")
        let changed = try XCTUnwrap(original.snapshot.games.first { $0.state.homeTeam.name == "C02" })
        XCTAssertEqual(original.snapshot.games.count, 17)
        for packet in [current, returned] {
            XCTAssertEqual(packet.snapshot.games.count, original.snapshot.games.count)
            XCTAssertTrue(packet.unavailable.isEmpty)
            let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            defer { try? FileManager.default.removeItem(at: folder) }
            let db = folder.appendingPathComponent("phone.sqlite")
            let receiver = GameStore(persistenceURL: db)
            try receiver.mergeBackup(receiver.previewMerge(original), selecting: Set(original.snapshot.games.map(\.id)))
            let update = try receiver.previewMerge(packet)
            XCTAssertEqual(update.continuations, [changed.id])
            XCTAssertEqual(update.rows.filter { $0.status == .duplicate }.count, 16)
            try receiver.mergeBackup(update, selecting: [], continuing: [changed.id])
            try receiver.persistenceStore.close()
            let reopened = GameStore(persistenceURL: db)
            defer { try? reopened.persistenceStore.close() }
            XCTAssertTrue(try reopened.previewMerge(packet).rows.allSatisfy { $0.status == .duplicate })
            reopened.openGame(id: changed.id)
            XCTAssertEqual(reopened.game.awayScore, 2)
            XCTAssertEqual(reopened.game.strikes, 1)
            XCTAssertEqual(reopened.game.earnedRunHalf, changed.state.earnedRunHalf)
            XCTAssertTrue(reopened.recordPitch(.ball))
            XCTAssertEqual(reopened.game.balls, 1)
            XCTAssertEqual(reopened.game.strikes, 1)
            try BackupGameVersion.validateIncoming(XCTUnwrap(reopened.activeStoredGame))
        }
    }
}

extension PlayRulingMigrationTests {
    func testReturnedAndroidCorrectionsRetainBothAuditsAndPitcherRuling() throws {
        let path = "exchange/ios-c08-c13-revised.bmbackup"
        try XCTSkipUnless(FileManager.default.fileExists(atPath: exchange.appendingPathComponent(path).path),
                          "需要 Android 对 iOS 原档的二次改判及自责分人工复核文件")
        let original = try external("source.bmbackup")
        let revisions = try external(path)
        let reviewed = try external("exchange/ios-c02-reviewed.bmbackup")
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let db = folder.appendingPathComponent("revisions.sqlite")
        let store = GameStore(persistenceURL: db)
        try store.mergeBackup(store.previewMerge(original), selecting: Set(original.snapshot.games.map(\.id)))
        func id(_ label: String) throws -> UUID {
            try XCTUnwrap(original.snapshot.games.first { $0.state.homeTeam.name == label }?.id)
        }
        let first = try store.previewMerge(revisions)
        XCTAssertEqual(first.continuations, try [id("C08"), id("C13")])
        try store.mergeBackup(first, selecting: [], continuing: first.continuations)
        let second = try store.previewMerge(reviewed)
        XCTAssertEqual(second.continuations, try [id("C02")])
        try store.mergeBackup(second, selecting: [], continuing: second.continuations)
        try store.persistenceStore.close()
        let reopened = GameStore(persistenceURL: db)
        defer { try? reopened.persistenceStore.close() }
        for label in ["C08", "C13", "C02"] {
            reopened.openGame(id: try id(label))
            let game = try XCTUnwrap(reopened.activeStoredGame)
            XCTAssertEqual(game.state.correctionRevisions?.count, label == "C02" ? 1 : 2, label)
            XCTAssertEqual(game.state.awayScore, label == "C13" ? 1 : 2, label)
            XCTAssertEqual(game.state.homeErrors, label == "C08" ? 1 : 0, label)
            if label == "C02" { XCTAssertEqual(game.state.pitching[game.state.currentPitcher.id]?.earnedRuns, 1) }
            try BackupGameVersion.validateIncoming(game)
            let previous = try reopened.draftRevertingCorrection(XCTUnwrap(game.state.correctionRevisions?.last))
            let preview = reopened.previewCorrection(previous)
            XCTAssertNil(preview.conflict, preview.conflict ?? label)
            XCTAssertEqual(preview.game.awayScore, label == "C08" ? 1 : 2, label)
        }
    }
}

extension PlayRulingMigrationTests {
    func testMixedProHitAndTagSurviveRoomReplay() throws {
        let path = "exchange/android-pro-95.bmandroid"
        try XCTSkipUnless(FileManager.default.fileExists(atPath: exchange.appendingPathComponent(path).path),
                          "需要 Android Pro 独立跑者 9→5 触杀整机备份")
        let packet = try external(path)
        XCTAssertTrue(packet.unavailable.isEmpty, packet.unavailable.map(\.reason).joined())
        XCTAssertEqual(packet.snapshot.games.count, 1)
        let game = try XCTUnwrap(packet.snapshot.games.first)
        try BackupGameVersion.validateIncoming(game)
        let state = game.state
        XCTAssertEqual(state.awayHits, 2)
        XCTAssertEqual(state.outs, 1)
        XCTAssertEqual(state.baseRunners.count, 1)
        XCTAssertEqual(state.baseRunners[.first]?.id, state.awayBattingOrderIDs[1])
        let right = try XCTUnwrap(state.homeTeam.players.first { $0.primaryPosition == .rightField })
        let third = try XCTUnwrap(state.homeTeam.players.first { $0.primaryPosition == .thirdBase })
        XCTAssertEqual(state.reportFielding[right.id]?.assists, 1)
        XCTAssertEqual(state.reportFielding[third.id]?.putouts, 1)
    }

    func testForcedWalkReplacesWildPitchWithTwoEventsOnReturn() throws {
        let path = "exchange/ios-c02-forced.bmbackup"
        try XCTSkipUnless(FileManager.default.fileExists(atPath: exchange.appendingPathComponent(path).path),
                          "需要 Android 把第四坏球改判为仅强迫进垒的回传文件")
        let source = try external("source.bmbackup")
        let original = try XCTUnwrap(source.snapshot.games.first { $0.state.homeTeam.name == "C02" })
        let packet = try external(path)
        let game = try XCTUnwrap(packet.snapshot.games.first { $0.id == original.id })
        try BackupGameVersion.validateIncoming(game)
        XCTAssertEqual(BackupGameVersion.compare(local: original, incoming: game), .continuation)
        XCTAssertEqual(game.state.awayScore, 1)
        XCTAssertEqual(game.state.baseRunners.count, 3)
        XCTAssertEqual(game.state.correctionRevisions?.count, 1)
        let operation = try XCTUnwrap(game.state.historyJournal?.operations.last)
        XCTAssertNil(operation.playRuling)
        let events = try XCTUnwrap(game.state.scoringEvents).suffix(2)
        XCTAssertEqual(operation.eventIDs, events.map(\.id))
        XCTAssertEqual(events.compactMap(\.notation), ["B", "BB"])
    }

    func testSecondAndroidReturnStillOnlyContinuesC02() throws {
        let path = "exchange/android-c02-resumed.bmandroid"
        try XCTSkipUnless(FileManager.default.fileExists(atPath: exchange.appendingPathComponent(path).path),
                          "需要 Android 原库二次续记与对应 iOS 回传备份")
        let previous = try external("sent-to-room.bmbackup")
        let packet = try external(path)
        XCTAssertTrue(packet.unavailable.isEmpty, packet.unavailable.map(\.reason).joined())
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let db = folder.appendingPathComponent("return.sqlite")
        let store = GameStore(persistenceURL: db)
        try store.mergeBackup(store.previewMerge(previous), selecting: Set(previous.snapshot.games.map(\.id)))
        let diff = try store.previewMerge(packet)
        XCTAssertEqual(diff.rows.filter { $0.status == .duplicate }.count, 19)
        XCTAssertEqual(diff.continuations.count, 1)
        let id = try XCTUnwrap(diff.continuations.first)
        let prior = try XCTUnwrap(previous.snapshot.games.first { $0.id == id })
        XCTAssertEqual(prior.state.balls, 0)
        XCTAssertEqual(prior.state.strikes, 1)
        try store.mergeBackup(diff, selecting: [], continuing: [id])
        try store.persistenceStore.close()
        let reopened = GameStore(persistenceURL: db)
        defer { try? reopened.persistenceStore.close() }
        XCTAssertTrue(try reopened.previewMerge(packet).rows.allSatisfy { $0.status == .duplicate })
        reopened.openGame(id: id)
        XCTAssertEqual(reopened.game.balls, 1)
        XCTAssertEqual(reopened.game.strikes, 1)
        XCTAssertEqual(reopened.game.awayScore, 2)
        XCTAssertEqual(reopened.game.baseRunners, prior.state.baseRunners)
        try BackupGameVersion.validateIncoming(XCTUnwrap(reopened.activeStoredGame))
    }
}

extension PlayRulingMigrationTests {
    func testSplitEarnedRunReturnsKeepTheReviewedPitcherAndAllowContinuation() throws {
        try verifySplitReturn(prefix: "split-er/ios-split-")
    }

    func testSplitEarnedRunAfterCancelledHomerSurvivesBothFormats() throws {
        try verifySplitReturn(prefix: "split-er/ios-split-cancel-")
    }

    private func verifySplitReturn(prefix: String) throws {
        let first = exchange.appendingPathComponent(prefix + "pending-return.bmandroid")
        try XCTSkipUnless(FileManager.default.fileExists(atPath: first.path),
                          "需要原始换投备份与 Android 复核、续记后回传的两种文件")
        for reviewed in [false, true] {
            let name = prefix + (reviewed ? "reviewed" : "pending")
            let original = try external(name + ".bmbackup")
            let game = try XCTUnwrap(original.snapshot.games.first)
            let reliever = game.state.currentPitcher.id
            let starter = try XCTUnwrap(game.state.pitching.keys.first { $0 != reliever })
            XCTAssertEqual(game.state.pitching[starter]?.earnedRuns, reviewed ? 1 : 0)
            XCTAssertEqual(game.state.pitching[reliever]?.earnedRuns, 0)
            XCTAssertEqual(game.state.scoringEvents?.contains { $0.needsReview }, !reviewed)
            for ext in ["bmbackup", "bmandroid"] {
                let packet = try external(name + "-return." + ext)
                XCTAssertTrue(packet.unavailable.isEmpty, packet.unavailable.map(\.reason).joined())
                let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
                defer { try? FileManager.default.removeItem(at: directory) }
                let db = directory.appendingPathComponent("return.sqlite")
                let receiver = GameStore(persistenceURL: db)
                defer { try? receiver.persistenceStore.close() }
                // Restore the exact source, including its original player IDs, before applying the return.
                try receiver.restoreBackup(LocalBackup.read(exchange.appendingPathComponent(name + ".bmbackup")))
                let active = try receiver.previewMerge(packet)
                XCTAssertEqual(active.rows.first?.canLeaveActive, true)
                XCTAssertTrue(active.continuations.isEmpty)
                try receiver.leaveActiveGameBeforeMerge(active, gameID: game.id)
                let preview = try receiver.previewMerge(packet)
                XCTAssertEqual(preview.continuations, [game.id], preview.rows.map(\.reason).joined())
                guard preview.continuations.contains(game.id) else { continue }
                try receiver.mergeBackup(preview, selecting: [], continuing: [game.id])
                try receiver.persistenceStore.close()
                let reopened = GameStore(persistenceURL: db)
                defer { try? reopened.persistenceStore.close() }
                XCTAssertTrue(try reopened.previewMerge(packet).rows.allSatisfy { $0.status == .duplicate })
                reopened.openGame(id: game.id)
                XCTAssertEqual(reopened.game.awayScore, 2)
                XCTAssertEqual(reopened.game.strikes, 1)
                XCTAssertEqual(reopened.game.balls, reviewed ? 1 : 0)
                XCTAssertEqual(reopened.game.scoringEvents?.contains { $0.needsReview }, false)
                XCTAssertEqual(reopened.game.pitching[starter]?.runs, 1)
                XCTAssertEqual(reopened.game.pitching[reliever]?.runs, 1)
                XCTAssertEqual(reopened.game.pitching[starter]?.earnedRuns, reviewed ? 1 : 0)
                XCTAssertEqual(reopened.game.pitching[reliever]?.earnedRuns, reviewed ? 0 : 1)
                XCTAssertTrue(reopened.recordPitch(.ball))
                XCTAssertEqual(reopened.game.balls, reviewed ? 2 : 1)
                try BackupGameVersion.validateIncoming(XCTUnwrap(reopened.activeStoredGame))
            }
        }
    }
}

extension PlayRulingMigrationTests {
    func testNativeCancelledHomerRetainsAuditWithoutCountingItTwice() throws {
        let path = "split-er/android-cancel-reviewed.bmandroid"
        try XCTSkipUnless(FileManager.default.fileExists(atPath: exchange.appendingPathComponent(path).path),
                          "需要 Android 原生取消本垒打并复核的 Room 导出")
        let packet = try external(path)
        XCTAssertTrue(packet.unavailable.isEmpty, packet.unavailable.map(\.reason).joined())
        let game = try XCTUnwrap(packet.snapshot.games.first)
        try BackupGameVersion.validateIncoming(game)
        let commands = try XCTUnwrap(game.state.historyJournal?.operations)
        XCTAssertEqual(commands.count, 6)
        XCTAssertTrue(commands.contains { if case .play(.homeRun, _, _, _) = $0.command { return true }; return false })
        let reliever = game.state.currentPitcher.id
        let starter = try XCTUnwrap(game.state.pitching.keys.first { $0 != reliever })
        XCTAssertEqual(game.state.pitching[starter]?.earnedRuns, 1)
        XCTAssertEqual(game.state.pitching[reliever]?.earnedRuns, 0)
        XCTAssertEqual(game.state.awayScore, 2)
        XCTAssertEqual(game.state.strikes, 1)
        XCTAssertEqual(game.state.batting.values.reduce(0) { $0 + $1.runsBattedIn }, 2)
        XCTAssertEqual(game.state.batting.values.reduce(0) { $0 + $1.homeRuns }, 0)
        XCTAssertEqual(game.state.batting.values.reduce(0) { $0 + $1.doubles }, 1)
    }
}
