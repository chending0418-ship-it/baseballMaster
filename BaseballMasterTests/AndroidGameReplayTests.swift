import XCTest
@testable import BaseballMaster

@MainActor
final class AndroidGameReplayTests: XCTestCase {
    private func fixture() throws -> Data {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "native-games", withExtension: "bmandroid"))
        return try Data(contentsOf: url)
    }

    func testNativeDeviceExportRebuildsCorrectableGames() throws {
        let source = try BackupMergeSource.decode(fixture())
        XCTAssertTrue(source.unavailable.isEmpty, source.unavailable.map { "\($0.title) \($0.reason)" }.joined(separator: "\n"))
        let games = source.snapshot.games
        XCTAssertEqual(games.count, 4)
        let repeated = try BackupMergeSource.decode(fixture()).snapshot.games
        for (first, next) in zip(games, repeated) {
            XCTAssertEqual(first.id, next.id)
            XCTAssertEqual(BackupGameVersion.compare(local: first, incoming: next), .identical, first.state.homeTeam.name)
        }
        XCTAssertEqual(games.filter { $0.status == .scheduled }.first?.scheduleVenue, "B 场")
        try LocalBackup.validate(source.snapshot)
        let backup = try LocalBackup(snapshot: source.snapshot)
        let reloaded = try BackupMergeSource.decode(JSONEncoder().encode(backup))
        XCTAssertEqual(games, reloaded.snapshot.games)
        for stored in games where stored.status != .scheduled {
            let journal = try XCTUnwrap(stored.state.historyJournal)
            XCTAssertFalse(journal.legacyPrefix)
            XCTAssertFalse(journal.operations.isEmpty)
            let store = GameStore(persistenceURL: nil).historyWorker(stored, state: stored.state)
            let preview = store.previewCorrection(try store.makeCorrectionDraft())
            XCTAssertTrue(preview.canSave, preview.conflict ?? "")
            XCTAssertEqual(preview.game.batting, stored.state.batting)
            XCTAssertEqual(preview.game.pitching, stored.state.pitching)
            XCTAssertEqual(preview.game.reportFielding, stored.state.reportFielding)
            XCTAssertEqual(preview.game.baseRunners, stored.state.baseRunners)
            XCTAssertEqual(preview.game.isFinal, stored.state.isFinal)
            XCTAssertEqual(preview.journal.operations.map(\.id), journal.operations.map(\.id))
        }
    }

    func testIndependentDHAndPassedBallWithCatcherThrowingError() throws {
        let games = try BackupMergeSource.decode(fixture()).snapshot.games
        let stored = try XCTUnwrap(games.first { $0.state.homeTeam.name == "甲队捕逸" })
        let game = stored.state
        XCTAssertEqual(stored.status, .ongoing)
        XCTAssertFalse(stored.isHome)
        XCTAssertEqual(game.awayScore, 1)
        XCTAssertEqual(game.awayHits, 1)
        XCTAssertEqual(game.homeErrors, 1)
        let dh = try XCTUnwrap(game.awayDesignatedHitterID)
        XCTAssertEqual(game.awayBattingOrderIDs.first, dh)
        XCTAssertFalse(game.awayFieldingPlayerIDs?.contains(dh) ?? true)
        XCTAssertEqual(game.batting[dh]?.doubles, 1)
        XCTAssertEqual(game.pitching[game.currentPitcher.id]?.earnedRuns, 0)
        let catcher = try XCTUnwrap(game.homeTeam.players.first { $0.primaryPosition == .catcher })
        XCTAssertEqual(game.reportFielding[catcher.id]?.passedBalls, 1)
        XCTAssertEqual(game.reportFielding[catcher.id]?.errors, 1)
        let operation = try XCTUnwrap(game.historyJournal?.operations.last)
        XCTAssertEqual(operation.followUps?.first?.route, [2, 5])
        XCTAssertEqual(operation.followUps?.first?.errorPosition, 2)
        let store = GameStore(persistenceURL: nil).historyWorker(stored, state: game)
        store.recordPitch(.ball)
        XCTAssertEqual(store.game.balls, 1)
        XCTAssertEqual(store.game.awayScore, 1)
    }

    func testCorrectedOutfielderAndPitcherChangePreserveRunnerOwnership() throws {
        let games = try BackupMergeSource.decode(fixture()).snapshot.games
        let final = try XCTUnwrap(games.first { $0.state.homeTeam.name == "乙队改判" })
        XCTAssertEqual(final.status, .completed)
        XCTAssertEqual(final.state.endReason, .scorerDecision)
        XCTAssertEqual(final.state.strikes, 1)
        let revision = try XCTUnwrap(final.state.correctionRevisions?.last)
        XCTAssertEqual(revision.reason, "回看核对中外野")
        XCTAssertEqual(revision.previousJournal.operations.first?.followUps?.first?.errorPosition, 9)
        XCTAssertEqual(final.state.historyJournal?.operations.first?.followUps?.first?.errorPosition, 8)
        XCTAssertEqual(revision.previousJournal.operations.first?.id, final.state.historyJournal?.operations.first?.id)
        let store = GameStore(persistenceURL: nil).historyWorker(final, state: final.state)
        let reverted = store.previewCorrection(try store.draftRevertingCorrection(revision))
        XCTAssertTrue(reverted.canSave, reverted.conflict ?? "")
        XCTAssertTrue(reverted.game.isFinal)
        XCTAssertEqual(reverted.game.strikes, 1)
        let right = try XCTUnwrap(final.state.homeTeam.players.first { $0.primaryPosition == .rightField })
        XCTAssertEqual(reverted.game.fielding[right.id]?.errors, 1)
        let live = try XCTUnwrap(games.first { $0.state.homeTeam.name == "丙队换投" }).state
        let runner = try XCTUnwrap(live.baseRunners[.first])
        XCTAssertEqual(runner.id, live.awayDesignatedHitterID)
        let owner = try XCTUnwrap(live.runnerPitcherIDs?[runner.id])
        XCTAssertNotEqual(owner, live.currentPitcher.id)
        XCTAssertEqual(live.pitching[owner]?.hits, 1)
        XCTAssertEqual(live.pitching[live.currentPitcher.id]?.pitches, 1)
        XCTAssertEqual(live.balls, 1)
    }

    private typealias Object = [String: Any]

    /// Change one game and recompute the envelope digest so the game-level verifier
    /// is exercised independently from the backup checksum.
    private func changing(_ title: String, payloadVersion: Int? = nil, _ edit: (inout Object) throws -> Void) throws -> Data {
        var envelope = try XCTUnwrap(JSONSerialization.jsonObject(with: fixture()) as? Object)
        let bytes = try XCTUnwrap(Data(base64Encoded: try XCTUnwrap(envelope["payload"] as? String)))
        var root = try XCTUnwrap(JSONSerialization.jsonObject(with: bytes) as? Object)
        var games = try XCTUnwrap(root["games"] as? [Object])
        let index = try XCTUnwrap(games.firstIndex { ($0["payload"] as? String)?.contains(title) == true })
        let original = try XCTUnwrap(games[index]["payload"] as? String)
        var game = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(original.utf8)) as? Object)
        try edit(&game)
        if let payloadVersion { games[index]["payloadVersion"] = payloadVersion }
        games[index]["payload"] = String(decoding: try JSONSerialization.data(withJSONObject: game), as: UTF8.self)
        root["games"] = games
        let payload = try JSONSerialization.data(withJSONObject: root)
        envelope["checksum"] = LocalBackup.digest(payload)
        envelope["payload"] = payload.base64EncodedString()
        return try JSONSerialization.data(withJSONObject: envelope)
    }

    func testUnsupportedOrContradictoryGameCannotBecomeEditableOrHideOtherGames() throws {
        let edits: [(inout Object) throws -> Void] = [
            { $0["homeErrors"] = 99 },
            { $0["publishedScheduleTeamID"] = UUID().uuidString },
            { $0["cursor"] = 1 },
            { $0["checkpoint"] = NSNull() },
            { game in
                var pitch = try XCTUnwrap(game["pitching"] as? Object)
                let id = try XCTUnwrap(pitch.keys.first)
                var line = try XCTUnwrap(pitch[id] as? Object)
                line["earnedRuns"] = 1
                pitch[id] = line
                game["pitching"] = pitch
            },
            { game in
                var history = try XCTUnwrap(game["journal"] as? [Object])
                var command = try XCTUnwrap(history[1]["command"] as? Object)
                command["kind"] = "future-command"
                history[1]["command"] = command
                game["journal"] = history
            }
        ]
        for edit in edits {
            let source = try BackupMergeSource.decode(changing("甲队捕逸", edit))
            XCTAssertEqual(source.unavailable.count, 1)
            XCTAssertTrue(source.unavailable.first?.title.contains("甲队捕逸") == true)
            XCTAssertFalse(source.snapshot.games.contains { $0.state.homeTeam.name == "甲队捕逸" })
            XCTAssertTrue(source.snapshot.games.contains { $0.state.homeTeam.name == "乙队改判" })
        }
    }

    // Synthetic variants built from the native roster, distinct from Android-authored games.
    func testCoachPitchAndTenFielderSlowPitch() throws {
        for mode in [GameMode.coachPitch, .slowPitch] {
            let slow = mode == .slowPitch
            let bytes = try changing("乙队改判") { game in
                let original = try XCTUnwrap(game["checkpoint"] as? String)
                var start = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(original.utf8)) as? Object)
                var rules = try XCTUnwrap(start["rules"] as? Object)
                rules["mode"] = mode.rawValue
                rules["initialBalls"] = slow ? 1 : 0
                rules["initialStrikes"] = slow ? 1 : 0
                start["rules"] = rules
                start["balls"] = rules["initialBalls"]
                start["strikes"] = rules["initialStrikes"]
                if slow {
                    for side in ["home", "away"] {
                        let team = try XCTUnwrap(start[side] as? Object)
                        let roster = try XCTUnwrap(team["players"] as? [Object])
                        let tenth = try XCTUnwrap(roster[9]["id"] as? String)
                        var positions = try XCTUnwrap(start[side + "Positions"] as? Object)
                        positions["10"] = tenth
                        start[side + "Positions"] = positions
                        start[side + "Order"] = try XCTUnwrap(start[side + "Order"] as? [String]) + [tenth]
                    }
                }
                var record = try XCTUnwrap((game["journal"] as? [Object])?[1])
                var entry = try XCTUnwrap((game["entries"] as? [Object])?[1])
                record["batterID"] = try XCTUnwrap((start["awayOrder"] as? [String])?.first)
                record["context"] = NSNull()
                record["bases"] = start["bases"]
                entry["before"] = NSNull()
                entry["after"] = NSNull()
                entry["batterID"] = record["batterID"]
                let revision = game["revision"]
                game = start
                game["revision"] = revision
                game["checkpoint"] = String(decoding: try JSONSerialization.data(withJSONObject: start), as: UTF8.self)
                game["journal"] = [record]
                game["entries"] = [entry]
                game["cursor"] = 1
                game["startedAt"] = entry["at"]
                game["clockRunningSince"] = entry["at"]
                game["clockHasStarted"] = true
                game["openingPitchRecorded"] = true
                game["appearancePitches"] = 1
                game["totalPitches"] = 1
                game["strikes"] = slow ? 2 : 1
                if slow {
                    var line = PitchingLine()
                    line.pitches = 1
                    line.strikes = 1
                    let pitcher = try XCTUnwrap(start["homePitcherID"] as? String)
                    game["pitching"] = [pitcher: try JSONSerialization.jsonObject(with: JSONEncoder().encode(line))]
                }
            }
            let source = try BackupMergeSource.decode(bytes)
            let stored = try XCTUnwrap(source.snapshot.games.first { $0.state.homeTeam.name == "乙队改判" },
                                       source.unavailable.map(\.reason).joined(separator: "\n"))
            XCTAssertEqual(stored.rules.gameMode, mode)
            XCTAssertEqual(stored.state.strikes, slow ? 2 : 1)
            XCTAssertEqual(stored.state.homeFieldingPlayerIDs?.count, slow ? 10 : 9)
            XCTAssertEqual(stored.state.plateAppearancePitchCount, 1)
            XCTAssertEqual(stored.state.pitching.values.reduce(0) { $0 + $1.pitches }, slow ? 1 : 0)
        }
    }

    /// Use the native v5 schedule's roster to synthesize the explicit v4
    /// MatchFactory.create(scheduledAt:) layout with separate P and DH.
    private func scheduledLineups(_ change: (inout Object) -> Void = { _ in }) throws -> BackupMergeSource {
        let data = try changing("丁队赛程", payloadVersion: 4) { game in
            game.removeValue(forKey: "scheduledSetupPending")
            var rules = try XCTUnwrap(game["rules"] as? Object)
            rules["designatedHitter"] = true
            game["rules"] = rules
            for team in ["home", "away"] {
                let roster = try XCTUnwrap(game[team] as? Object)
                let players = try XCTUnwrap(roster["players"] as? [Object])
                let ids = try players.map { try XCTUnwrap($0["id"] as? String) }
                game[team + "Order"] = [ids[9]] + Array(ids[1...8])
                game[team + "PitcherID"] = ids[0]
                game[team + "DesignatedHitterID"] = ids[9]
                game[team + "Positions"] = Dictionary(uniqueKeysWithValues: (1...9).map { (String($0), ids[$0 - 1]) })
                game[team + "RunsByInning"] = Array(repeating: 0, count: try XCTUnwrap(rules["innings"] as? Int))
            }
            change(&game)
        }
        return try BackupMergeSource.decode(data)
    }

    func testConfiguredSchedulePreservesBothLineupsAndStartsFromOpeningPitch() throws {
        let source = try scheduledLineups()
        let scheduled = try XCTUnwrap(source.snapshot.games.first { $0.status == .scheduled },
                                      source.unavailable.map(\.reason).joined(separator: "\n"))
        try BackupGameVersion.validateIncoming(scheduled)
        XCTAssertEqual(scheduled.scheduleVenue, "B 场")
        XCTAssertNil(scheduled.startedAt)
        XCTAssertNil(scheduled.state.historyJournal)
        XCTAssertNil(scheduled.state.currentPlateAppearanceID)
        XCTAssertEqual(scheduled.lineup.first?.designatedHitterID, scheduled.state.homeDesignatedHitterID)
        XCTAssertEqual(scheduled.secondaryLineup?.first?.designatedHitterID, scheduled.state.awayDesignatedHitterID)
        let store = GameStore(persistenceURL: nil)
        store.games = [scheduled]
        XCTAssertTrue(store.startScheduledGame(id: scheduled.id), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.currentBatter.id, scheduled.state.awayDesignatedHitterID)
        XCTAssertEqual(store.game.currentPitcher.id, scheduled.state.activeHomePitcherID)
        store.recordPitch(.calledStrike)
        XCTAssertEqual(store.game.strikes, 1)
    }

    func testConfiguredScheduleRejectsPartialLineupsAndStaleGameState() throws {
        let edits: [(inout Object) -> Void] = [
            { $0["homePositions"] = NSNull() },
            { $0["awayOrder"] = NSNull() },
            { $0["homePitcherID"] = $0["homeDesignatedHitterID"] },
            { $0["awayDesignatedHitterID"] = NSNull() },
            { $0["clockHasStarted"] = true },
            { $0["openingPitchRecorded"] = true },
            { $0["sharedRosterOrigin"] = ["id": "shared"] },
            { $0["balls"] = 1 }
        ]
        for edit in edits {
            let source = try scheduledLineups(edit)
            XCTAssertFalse(source.snapshot.games.contains { $0.status == .scheduled })
            XCTAssertEqual(source.unavailable.count, 1)
            XCTAssertTrue(source.unavailable.first?.title.contains("丁队赛程") == true)
        }
    }
}
