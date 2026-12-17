import XCTest
@testable import BaseballMaster

@MainActor
final class BackupIdentityTests: XCTestCase {
    private func destination() -> URL {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        addTeardownBlock { try? FileManager.default.removeItem(at: folder) }
        return folder.appendingPathComponent("test.sqlite")
    }

    private func source(_ store: GameStore) throws -> BackupMergeSource {
        try BackupMergeSource(backup: LocalBackup(snapshot: store.makeRosterSnapshot()))
    }

    func testConfirmationRewritesAllCheckpointsWithoutRenamingCurrentPlayer() throws {
        let sender = GameStore(persistenceURL: nil)
        let url = destination()
        let receiver = GameStore(persistenceURL: url)
        let team = try XCTUnwrap(receiver.currentTeam)
        let original = team.players[0]
        var member = Player(name: original.name, number: 0, primaryPosition: original.primaryPosition)
        member.jerseyNumbers = ["00"]
        var players = team.players
        players[0] = member
        let own = Team(name: team.name, shortName: "同名", city: "另一地", players: players)
        sender.teams = [own]
        sender.currentTeam = own
        sender.opponentTeams = [receiver.opponentTeams[0]]
        sender.startNewGame(opponent: sender.opponentTeams[0], isHome: false, innings: 6, lineup: Array(players.prefix(9)))
        sender.recordPitch(.ball)
        var edit = try sender.makeCorrectionDraft()
        edit.journal.operations[0].command = .pitch(.calledStrike)
        edit.journal.operations[0].edited = true
        XCTAssertTrue(sender.saveCorrection(edit))
        let id = try XCTUnwrap(sender.activeGameID)
        let record = PlayerGameRecord(playerID: member.id, seasonID: "2026", date: Date(),
                                      opponent: "独立记录", result: "2∶1", batting: BattingLine())
        sender.playerGameRecords = [record]
        let packet = try source(sender)
        let preview = try receiver.previewMerge(packet)
        XCTAssertTrue(preview.additions.isEmpty)
        XCTAssertEqual(preview.identity.issues.first?.id, own.id)
        var choices = BackupIdentityChoices(links: [own.id: team.id])
        let partial = try receiver.previewMerge(packet, choices: choices)
        XCTAssertTrue(partial.additions.isEmpty)
        XCTAssertTrue(partial.recordAdditions.isEmpty)
        XCTAssertTrue(partial.identity.issues.contains { $0.id == member.id })
        choices.links[member.id] = original.id
        let resolved = try receiver.previewMerge(packet, choices: choices)
        XCTAssertEqual(resolved.additions, [id])
        XCTAssertEqual(resolved.recordAdditions, [record.id])
        try receiver.mergeBackup(resolved, selecting: [id], records: [record.id])
        XCTAssertEqual(receiver.currentTeam, team)
        XCTAssertEqual(receiver.playerGameRecords[0].playerID, original.id)
        let saved = try XCTUnwrap(receiver.games.first)
        XCTAssertEqual(saved.ourTeamID, team.id)
        XCTAssertEqual(saved.ourTeam.players.first(where: { $0.id == original.id })?.numberText, "00")
        XCTAssertEqual(saved.state.correctionRevisions?.first?.id, sender.game.correctionRevisions?.first?.id)
        XCTAssertEqual(saved.state.historyJournal?.operations.first?.id, sender.game.historyJournal?.operations.first?.id)
        XCTAssertEqual(saved.backupLinks?.count, 2)
        try receiver.persistenceStore.close()
        let reopened = GameStore(persistenceURL: url)
        defer { try? reopened.persistenceStore.close() }
        let repeatImport = try reopened.previewMerge(packet)
        XCTAssertTrue(repeatImport.identity.issues.isEmpty)
        XCTAssertEqual(repeatImport.rows.first?.status, .duplicate)
        XCTAssertEqual(repeatImport.recordRows.first?.status, .duplicate)
        sender.recordPitch(.ball)
        let whileOpen = try reopened.previewMerge(source(sender))
        XCTAssertTrue(whileOpen.rows[0].canLeaveActive, whileOpen.rows[0].reason)
        try reopened.leaveActiveGameBeforeMerge(whileOpen, gameID: id)
        let update = try reopened.previewMerge(source(sender))
        XCTAssertEqual(update.continuations, [id])
        try reopened.mergeBackup(update, selecting: [], continuing: [id])
        XCTAssertEqual(reopened.games.count, 1)
        XCTAssertEqual(reopened.games.first?.state.balls, 1)
        XCTAssertEqual(reopened.games.first?.state.strikes, 1)
        XCTAssertEqual(reopened.currentTeam, team)
    }

    func testIncomingMetadataCannotAuthorizeMergingOrConfuseZeroAndDoubleZero() throws {
        let receiver = GameStore(persistenceURL: destination())
        defer { try? receiver.persistenceStore.close() }
        let sender = GameStore(persistenceURL: nil)
        var a = Player(name: "甲", number: 0, primaryPosition: .catcher)
        a.jerseyNumbers = ["00"]
        let b = Player(name: "乙", number: 0, primaryPosition: .catcher)
        let home = Team(name: "重名", shortName: "甲", city: "", players: [a])
        let remote = Team(name: "重名", shortName: "乙", city: "", players: [b])
        receiver.teams = [home]
        receiver.currentTeam = home
        sender.teams = [remote]
        sender.currentTeam = remote
        var record = PlayerGameRecord(playerID: b.id, seasonID: "2026", date: Date(), opponent: "测试", result: "1", batting: BattingLine())
        record.backupLinks = [.init(sourceID: remote.id, localID: home.id), .init(sourceID: b.id, localID: a.id)]
        sender.playerGameRecords = [record]
        let packet = try source(sender)
        XCTAssertTrue(try receiver.previewMerge(packet).recordAdditions.isEmpty)
        let linked = try receiver.previewMerge(packet, choices: .init(links: [remote.id: home.id]))
        XCTAssertFalse(linked.identity.issues.contains { $0.id == b.id })
        XCTAssertEqual(linked.identity.resolved.snapshot.playerGameRecords[0].playerID, b.id)
        let separate = try receiver.previewMerge(packet, choices: .init(separate: [remote.id]))
        XCTAssertEqual(separate.recordAdditions, [record.id])
        XCTAssertNil(separate.identity.resolved.snapshot.playerGameRecords[0].backupLinks)
    }
}

extension BackupIdentityTests {
    func testConfirmedPlayersAndPitcherRemapHalfInningAcrossMergeRestartAndCorrection() throws {
        let db = destination()
        let receiver = GameStore(persistenceURL: db)
        let team = try XCTUnwrap(receiver.currentTeam)
        let localPitcher = receiver.opponentTeams[0].players[0]
        var away = team, home = receiver.opponentTeams[0]
        func visitor(_ player: Player, _ number: Int) -> Player {
            Player(name: player.name, number: number, primaryPosition: player.primaryPosition)
        }
        away.players[0] = visitor(team.players[0], 76)
        away.players[1] = visitor(team.players[1], 77)
        home.players[0] = visitor(localPitcher, 78)
        let sender = GameStore(persistenceURL: nil)
        sender.teams = [away]
        sender.currentTeam = away
        sender.opponentTeams = [home]
        func lineup(_ team: Team) -> [LineupAssignment] {
            team.players.prefix(9).enumerated().map {
                LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: FieldPosition.allCases[$0.offset])
            }
        }
        XCTAssertNotNil(sender.startNewGame(opponent: home, isHome: false, rules: GameRules(),
                                            lineup: lineup(away), opponentLineup: lineup(home)))
        let incomingPitcher = home.players[0].id
        XCTAssertEqual(sender.currentPitcher.id, incomingPitcher)
        XCTAssertTrue(sender.applyPlay(.triple))
        let passed = RunnerDecision.assigningPassedBall(
            to: sender.suggestedRunnerEventDecisions(for: .passedBall), catcherID: home.players[1].id)
        XCTAssertTrue(sender.recordRunnerEvent(.passedBall, decisions: passed))
        XCTAssertTrue(sender.applyPlay(.error, defensivePlay: .error(at: .shortstop)))
        var draft = try sender.makeCorrectionDraft()
        let last = try XCTUnwrap(draft.journal.operations.indices.last)
        draft.journal.operations[last].statisticsRuling = HistoryStatisticsRuling(
            runsBattedIn: 0, earnedRuns: [incomingPitcher: 0], unearnedRunnerIDs: [away.players[1].id])
        draft.journal.operations[last].edited = true
        XCTAssertTrue(sender.saveCorrection(draft), sender.actionErrorMessage ?? "")

        let id = try XCTUnwrap(sender.activeGameID)
        let packet = try source(sender)
        let links = [away.players[0].id: team.players[0].id, away.players[1].id: team.players[1].id,
                     incomingPitcher: localPitcher.id]
        XCTAssertTrue(try receiver.previewMerge(packet).additions.isEmpty)
        let preview = try receiver.previewMerge(packet, choices: .init(links: links))
        XCTAssertEqual(preview.additions, [id])
        try receiver.mergeBackup(preview, selecting: [id])
        try receiver.persistenceStore.close()

        let reopened = GameStore(persistenceURL: db)
        defer { try? reopened.persistenceStore.close() }
        let restored = try XCTUnwrap(reopened.games.first { $0.id == id })
        let half = try XCTUnwrap(restored.state.earnedRunHalf)
        let runner = team.players[1].id
        XCTAssertEqual(half.missedOuts, [localPitcher.id: 1])
        XCTAssertEqual(half.retired, [runner: [localPitcher.id]])
        XCTAssertEqual(half.cleanBases, [runner: 0])
        XCTAssertEqual(half.excluded, [runner])
        XCTAssertEqual(half.earlyRuns.first?.pitcher, localPitcher.id)
        XCTAssertEqual(half.earlyRuns.first?.eventIndex, sender.game.earnedRunHalf?.earlyRuns.first?.eventIndex)
        XCTAssertEqual(restored.state.scoringEvents?.map(\.id), sender.game.scoringEvents?.map(\.id))
        XCTAssertEqual(restored.state.historyJournal?.operations.map(\.id), sender.game.historyJournal?.operations.map(\.id))
        if case .play(_, _, let decisions, _)? = restored.state.historyJournal?.operations.last?.command {
            XCTAssertEqual(decisions.first?.id, runner)
            XCTAssertEqual(decisions.first?.player.id, runner)
        } else { XCTFail("Missing batter decision after merge") }
        XCTAssertEqual(restored.state.historyJournal?.operations.last?.statisticsRuling?.earnedRuns, [localPitcher.id: 0])
        try BackupGameVersion.validateIncoming(restored)
        let duplicate = try reopened.previewMerge(packet)
        XCTAssertTrue(duplicate.identity.issues.isEmpty)
        XCTAssertEqual(duplicate.rows.first?.status, .duplicate)
        XCTAssertEqual(reopened.currentTeam, team)
        reopened.openGame(id: id)
        XCTAssertTrue(reopened.applyPlay(.homeRun))
        XCTAssertEqual(reopened.game.pitching[localPitcher.id]?.runs, 3)
        XCTAssertEqual(reopened.game.pitching[localPitcher.id]?.earnedRuns, 2)
        XCTAssertNil(reopened.game.pitching[incomingPitcher])
        let replay = reopened.previewCorrection(try reopened.makeCorrectionDraft())
        XCTAssertNil(replay.conflict)
        XCTAssertTrue(replay.game.historyScoreEquivalent(to: reopened.game))
        XCTAssertEqual(replay.game.earnedRunHalf, reopened.game.earnedRunHalf)
    }
}
