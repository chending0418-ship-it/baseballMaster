import XCTest
@testable import BaseballMaster

@MainActor
final class BackupMergeTests: XCTestCase {
    private func destination() -> URL {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("Merge-\(UUID())", isDirectory: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
        return directory.appendingPathComponent("BaseballMaster.sqlite")
    }

    private func start(_ store: GameStore) throws {
        let own = try XCTUnwrap(store.currentTeam)
        store.startNewGame(opponent: store.opponentTeams[0], isHome: false, innings: 6, lineup: Array(own.players.prefix(9)))
        XCTAssertNotNil(store.activeGameID)
        store.recordPitch(.ball)
    }

    private func scoringSource() throws -> GameStore {
        let source = GameStore(persistenceURL: nil)
        source.teams[0].name = "迁移本队"
        source.currentTeam = source.teams[0]
        source.opponentTeams[0].name = "迁移客队"
        try start(source)
        return source
    }

    private func incoming() throws -> BackupMergeSource {
        try backup(scoringSource())
    }

    private func backup(_ source: GameStore) throws -> BackupMergeSource {
        try BackupMergeSource(backup: LocalBackup(snapshot: source.makeRosterSnapshot()))
    }

    func testSplitAdjudicationRejectsAlteredReviewFlagsScorersAndLog() throws {
        let store = try scoringSource()
        store.recordIntentionalWalk()
        let relief = try XCTUnwrap(store.availablePitchers.first { $0.id != store.currentPitcher.id })
        store.changePitcher(to: relief)
        XCTAssertEqual(store.currentPitcher.id, relief.id)
        store.recordIntentionalWalk()
        var award = store.suggestedViolationAdjudication(for: .catcherInterference)
        award.countsAsAtBat = true
        award.battingCredit = .double
        award.runsBattedIn = 2
        award.earnedRuns = 1
        for i in award.runnerDecisions.indices {
            let batter = award.runnerDecisions[i].origin == .batter
            award.runnerDecisions[i].destination = batter ? .base(.second) : .score
        }
        XCTAssertTrue(store.recordViolation(.catcherInterference, adjudication: award))
        let original = try XCTUnwrap(backup(store).snapshot.games.first)
        let index = try XCTUnwrap(original.state.scoringEvents?.firstIndex { $0.category == .violation })
        let event = try XCTUnwrap(original.state.scoringEvents?[index])
        let scorers = try XCTUnwrap(event.effectiveScorerIDs)
        let log = try XCTUnwrap(original.state.playLog.firstIndex { $0.id == event.logEntryID })
        XCTAssertEqual(scorers.count, 2)
        XCTAssertTrue(event.needsReview)
        XCTAssertTrue(original.state.playLog[log].isIncomplete)
        try BackupGameVersion.validateIncoming(original)

        @MainActor func reject(_ change: (inout GameState) -> Void, line: UInt = #line) {
            var changed = original
            change(&changed.state)
            XCTAssertThrowsError(try BackupGameVersion.validateIncoming(changed), line: line)
            changed.state.earnedRunHalf = nil
            XCTAssertThrowsError(try BackupGameVersion.restoringHalf(changed), line: line)
        }
        reject { $0.scoringEvents?[index].needsReview = false }
        reject { $0.scoringEvents?[index].reviewNote = nil }
        reject { $0.scoringEvents?[index].effectiveScorerIDs = Array(scorers.reversed()) }
        reject { $0.scoringEvents?[index].effectiveScorerIDs = nil }
        reject { $0.scoringEvents?[index].ballStatus = .live }
        reject { $0.scoringEvents?[index].automaticRunnerRuns = 1 }
        reject { $0.scoringEvents?[index].logEntryID = nil }
        reject { $0.playLog[log].isIncomplete = false }
        reject { $0.playLog.remove(at: log) }
        reject { $0.playLog.append(original.state.playLog[log]) }
    }

    func testCancelledAdjudicationAndSubsequentTextReviewValidateAgainstVisibleEvents() throws {
        let store = try scoringSource()
        var award = store.suggestedViolationAdjudication(for: .obstruction)
        XCTAssertTrue(store.recordViolation(.obstruction, adjudication: award))
        let cancelled = try XCTUnwrap(store.game.scoringEvents?.last?.id)
        award.previousPlayDisposition = .cancel
        award.isFinalRuling = false
        XCTAssertTrue(store.recordViolation(.obstruction, adjudication: award))
        let pending = try XCTUnwrap(store.activeStoredGame)
        XCTAssertTrue(pending.state.historyJournal?.operations.contains { $0.eventIDs.contains(cancelled) } == true)
        XCTAssertFalse(pending.state.scoringEvents?.contains { $0.id == cancelled } == true)
        let event = try XCTUnwrap(pending.state.scoringEvents?.last)
        XCTAssertTrue(event.needsReview)
        try BackupGameVersion.validateIncoming(pending)
        XCTAssertTrue(store.reviewPendingEvent(id: event.id, title: "裁判确认活球", category: .violation,
                                               notation: event.notation, primaryPlayerID: event.primaryPlayerID,
                                               secondaryPlayerID: event.secondaryPlayerID, ballStatus: .live,
                                               resolvedOutcome: event.resolvedOutcome, note: "现场复核"))
        let reviewed = try XCTUnwrap(store.activeStoredGame)
        let confirmed = try XCTUnwrap(reviewed.state.scoringEvents?.first { $0.id == event.id })
        XCTAssertFalse(confirmed.needsReview)
        XCTAssertEqual(confirmed.ballStatus, .live)
        try BackupGameVersion.validateIncoming(reviewed)
    }

    func testAdjudicationAllowsEmptyScorersAndUnversionedLegacyFields() throws {
        let store = try scoringSource()
        XCTAssertTrue(store.recordViolation(.obstruction, adjudication: store.suggestedViolationAdjudication(for: .obstruction)))
        var game = try XCTUnwrap(store.activeStoredGame)
        let event = try XCTUnwrap(game.state.scoringEvents?.lastIndex { $0.category == .violation })
        let operation = try XCTUnwrap(game.state.historyJournal?.operations.indices.last)
        XCTAssertEqual(game.state.scoringEvents?[event].effectiveScorerIDs, [])
        game.state.scoringEvents?[event].effectiveScorerIDs = nil
        try BackupGameVersion.validateIncoming(game)
        game.state.historyJournal?.operations[operation].earnedRunVersion = nil
        game.state.earnedRunHalf = nil
        game.state.scoringEvents?[event].ballStatus = nil
        game.state.scoringEvents?[event].automaticRunnerRuns = nil
        game.state.scoringEvents?[event].logEntryID = nil
        try BackupGameVersion.validateIncoming(game)
    }

    func testMergePreservesActiveScoringAndRecoveryCopyAndCanResumeAfterRestart() throws {
        let url = destination()
        let store = GameStore(persistenceURL: url)
        defer { try? store.persistenceStore.close() }
        try start(store)
        let before = store.makeRosterSnapshot()
        let active = store.activeGameID
        let scoring = store.game
        let source = try incoming()
        let imported = try XCTUnwrap(source.snapshot.games.first)
        let preview = try store.previewMerge(source)
        XCTAssertEqual(preview.additions, [imported.id])
        XCTAssertEqual(store.makeRosterSnapshot(), before)
        XCTAssertTrue(store.mergeBackupURLs.isEmpty)
        try store.mergeBackup(preview, selecting: preview.additions)
        XCTAssertEqual(store.currentTeam?.id, before.currentTeamID)
        XCTAssertEqual(store.activeGameID, active)
        XCTAssertEqual(store.game, scoring)
        XCTAssertEqual(store.games.count, 2)
        XCTAssertEqual(store.teams.count, before.teams.count + 1)
        XCTAssertEqual(store.opponentTeams.count, before.opponentTeams.count + 1)
        let file = try XCTUnwrap(store.mergeBackupURLs.first)
        XCTAssertEqual(try LocalBackup.read(file).snapshot(), before)
        XCTAssertEqual(try store.previewMerge(source).rows.first?.status, .duplicate)
        try store.persistenceStore.close()
        let reopened = GameStore(persistenceURL: url)
        defer { try? reopened.persistenceStore.close() }
        XCTAssertFalse(reopened.requiresDataRecovery)
        XCTAssertEqual(reopened.games.count, 2)
        XCTAssertTrue(reopened.games.contains(imported))
        reopened.openGame(id: imported.id)
        XCTAssertEqual(reopened.game.balls, 1)
        reopened.recordPitch(.calledStrike)
        XCTAssertEqual(reopened.game.strikes, 1)
        XCTAssertEqual(try reopened.previewMerge(source).rows.first?.status, .duplicate)
        XCTAssertTrue(reopened.games.contains(before.games[0]))
    }

    func testMergeTwentyPlusEightDefaultsToFiveOnlyAndSkipsRepeat() throws {
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        let team = try XCTUnwrap(store.currentTeam)
        let opponent = store.opponentTeams[0]
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        for i in 0..<20 {
            store.scheduleGame(ourTeam: team, opponent: opponent, isHome: true, scheduledAt: start.addingTimeInterval(Double(i * 3600)))
        }
        let before = store.makeRosterSnapshot()
        var sourceRows = Array(before.games.prefix(3))
        sourceRows[2].scheduleVenue = "仅传入端修改"
        for i in 20..<25 {
            var game = before.games[0]
            game.id = UUID()
            game.scheduledAt = start.addingTimeInterval(Double(i * 3600))
            sourceRows.append(game)
        }
        let incoming = RosterSnapshot(teams: [team], opponentTeams: [opponent], currentTeamID: team.id,
                                      seasons: before.seasons, playerGameRecords: [], games: sourceRows)
        let source = try BackupMergeSource(backup: LocalBackup(snapshot: incoming))
        let preview = try store.previewMerge(source)
        XCTAssertEqual(preview.additions.count, 5)
        XCTAssertEqual(preview.rows.filter { $0.status == .duplicate }.count, 2)
        XCTAssertEqual(preview.rows.filter { $0.status == .conflict }.count, 1)
        XCTAssertThrowsError(try store.mergeBackup(preview, selecting: Set(sourceRows.map(\.id))))
        try store.mergeBackup(preview, selecting: preview.additions)
        XCTAssertEqual(store.games.count, 25)
        XCTAssertEqual(Array(store.games.prefix(20)), before.games)
        XCTAssertEqual(try store.persistenceStore.loadSnapshot()?.games.count, 25)
        XCTAssertTrue(try store.previewMerge(source).additions.isEmpty)
    }

    func testMergeStopsForStalePreviewOrFailedWriteWithoutPartialRows() throws {
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        try start(store)
        let source = try incoming()
        let old = try store.previewMerge(source)
        store.recordPitch(.calledStrike)
        let before = store.makeRosterSnapshot()
        XCTAssertThrowsError(try store.mergeBackup(old, selecting: old.additions))
        XCTAssertEqual(store.game.strikes, 1)
        XCTAssertTrue(store.mergeBackupURLs.isEmpty)
        let next = try store.previewMerge(source)
        // Validation also creates isolated in-memory stores. Inject the failure only once
        // the recovery copy exists and the destination is committing its staged batch.
        let backupCount = store.mergeBackupURLs.count
        var reachedCommit = false
        CoreDataRosterStore.writeFault = {
            guard store.mergeBackupURLs.count > backupCount else { return }
            reachedCommit = true
            throw LocalDataError.invalid("测试写入失败")
        }
        defer { CoreDataRosterStore.writeFault = nil }
        XCTAssertThrowsError(try store.mergeBackup(next, selecting: next.additions))
        XCTAssertTrue(reachedCommit)
        XCTAssertEqual(store.makeRosterSnapshot(), before)
        XCTAssertEqual(try store.persistenceStore.loadSnapshot(), before)
        XCTAssertEqual(store.mergeBackupURLs.count, 1)
    }

    func testMergeDoesNotAcquireSharingOrResolveSameNames() throws {
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        let source = try incoming()
        let id = try XCTUnwrap(source.snapshot.games.first?.id)
        let blocked = try BackupMergePreview(source: source, local: store.makeRosterSnapshot(), restrictions: .init(games: [id]))
        XCTAssertEqual(blocked.rows.first?.status, .unsupported)
        let data = source.snapshot
        var shared = data.games[0]
        shared.sharedGameID = UUID()
        let snapshot = RosterSnapshot(teams: data.teams, opponentTeams: data.opponentTeams,
                                      currentTeamID: data.currentTeamID, seasons: data.seasons, playerGameRecords: [], games: [shared])
        let sharedSource = try BackupMergeSource(backup: LocalBackup(snapshot: snapshot))
        XCTAssertEqual(try store.previewMerge(sharedSource).rows.first?.status, .unsupported)
        _ = store.addTeam(name: "迁移本队", shortName: "同名", city: "")
        XCTAssertEqual(try store.previewMerge(source).rows.first?.status, .conflict)
        XCTAssertTrue(store.games.isEmpty)
    }

    func testMergeRejectsSnapshotOnlyHistoryAndNeverSelectsAnUnrelatedGame() throws {
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        let data = try incoming().snapshot
        var game = try XCTUnwrap(data.games.first)
        let prior = try XCTUnwrap(game.state.historyJournal)
        let snapshot = try game.state.historyData()
        game.state.historyJournal?.operations[0].command = .unavailable("仅有快照", prior.checkpoint, snapshot)
        let unsupported = RosterSnapshot(teams: data.teams, opponentTeams: data.opponentTeams, currentTeamID: data.currentTeamID,
                                         seasons: data.seasons, playerGameRecords: [], games: [game])
        let source = try BackupMergeSource(backup: LocalBackup(snapshot: unsupported))
        let preview = try store.previewMerge(source)
        XCTAssertEqual(preview.rows.first?.status, .unsupported)
        XCTAssertThrowsError(try store.mergeBackup(preview, selecting: [game.id]))
        XCTAssertTrue(store.games.isEmpty)
        XCTAssertTrue(store.mergeBackupURLs.isEmpty)
    }

    func testMergeHonorsSelectionAndStopsOnDiskOnlyChange() throws {
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        let data = try incoming().snapshot
        let other = GameStore(persistenceURL: nil)
        let id = other.scheduleGame(ourTeam: other.teams[0], opponent: other.opponentTeams[0],
                                    isHome: true, scheduledAt: Date(timeIntervalSince1970: 1_810_000_000))
        let original = try XCTUnwrap(data.games.first)
        // Two distinct local teams would have matching sample names; use explicit unique names.
        other.teams[0].name = "不勾选的球队"
        other.opponentTeams[0].name = "不勾选的对手"
        let snapshot = RosterSnapshot(teams: data.teams + other.teams, opponentTeams: [data.opponentTeams[0], other.opponentTeams[0]],
                                      currentTeamID: data.currentTeamID, seasons: data.seasons, playerGameRecords: [],
                                      games: data.games + other.games)
        let source = try BackupMergeSource(backup: LocalBackup(snapshot: snapshot))
        let preview = try store.previewMerge(source)
        XCTAssertEqual(preview.additions, [original.id, id])
        try store.mergeBackup(preview, selecting: [original.id])
        XCTAssertEqual(store.games, [original])
        XCTAssertFalse(store.teams.contains { $0.id == other.teams[0].id })
        let next = try store.previewMerge(source)
        var changed = original
        changed.scheduleVenue = "外部写入"
        try store.persistenceStore.upsertGame(changed)
        XCTAssertThrowsError(try store.mergeBackup(next, selecting: [id]))
        XCTAssertEqual(try store.persistenceStore.loadSnapshot()?.games, [changed])
        XCTAssertEqual(store.mergeBackupURLs.count, 1)
    }

    func testOneSidedPitchRequiresSeparateConfirmationAndTwoSidedEditsStayLocal() throws {
        let destination = GameStore(persistenceURL: self.destination())
        defer { try? destination.persistenceStore.close() }
        try start(destination)
        let local = destination.activeGameID
        let active = destination.game
        let sender = try scoringSource()
        let id = try XCTUnwrap(sender.activeGameID)
        let first = try backup(sender)
        try destination.mergeBackup(destination.previewMerge(first), selecting: [id])
        sender.recordPitch(.calledStrike)
        let received = try backup(sender)
        let preview = try destination.previewMerge(received)
        XCTAssertEqual(preview.additions, [])
        XCTAssertEqual(preview.continuations, [id])
        XCTAssertEqual(preview.rows.first?.localIDs, [id])
        XCTAssertThrowsError(try destination.mergeBackup(preview, selecting: [id]))
        XCTAssertThrowsError(try destination.mergeBackup(preview, selecting: [], distinct: [id]))
        XCTAssertEqual(destination.mergeBackupURLs.count, 1)
        try destination.mergeBackup(preview, selecting: [], continuing: [id])
        XCTAssertEqual(destination.mergeBackupURLs.count, 2)
        XCTAssertEqual(destination.activeGameID, local)
        XCTAssertEqual(destination.game, active)
        XCTAssertTrue(destination.canUndo)
        XCTAssertEqual(destination.games.count, 2)
        XCTAssertEqual(destination.games.last?.state.strikes, 1)
        XCTAssertEqual(try destination.previewMerge(first).rows.first?.status, .duplicate)
        XCTAssertEqual(try destination.previewMerge(received).rows.first?.status, .duplicate)

        destination.openGame(id: id)
        destination.recordPitch(.ball)
        sender.recordPitch(.swingingStrike)
        let fork = try destination.previewMerge(backup(sender))
        XCTAssertEqual(fork.rows.first?.status, .conflict)
        XCTAssertEqual(fork.rows.first?.canLeaveActive, false)
        XCTAssertTrue(fork.continuations.isEmpty)
        XCTAssertThrowsError(try destination.mergeBackup(fork, selecting: [], continuing: [id]))
        XCTAssertThrowsError(try destination.mergeBackup(fork, selecting: [], distinct: [id]))
        XCTAssertEqual(destination.game.balls, 2)
        XCTAssertEqual(destination.game.strikes, 1)
        XCTAssertEqual(destination.mergeBackupURLs.count, 2)
    }

    func testLeaveActiveRequiresFreshConfirmationAndClearsOnlyTheSession() throws {
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        let sender = try scoringSource()
        let id = try XCTUnwrap(sender.activeGameID)
        try store.mergeBackup(store.previewMerge(backup(sender)), selecting: [id])
        sender.recordPitch(.calledStrike)
        let incoming = try backup(sender)
        let preview = try store.previewMerge(incoming)
        XCTAssertEqual(preview.continuations, [id])
        store.openGame(id: id)
        store.recordPitch(.ball)
        store.undo()
        XCTAssertTrue(store.canRedo)
        let original = store.makeRosterSnapshot()
        let active = store.game
        XCTAssertThrowsError(try store.mergeBackup(preview, selecting: [], continuing: [id]))
        XCTAssertThrowsError(try store.leaveActiveGameBeforeMerge(preview, gameID: id))
        let blocked = try store.previewMerge(incoming)
        XCTAssertEqual(blocked.rows.first?.canLeaveActive, true)
        XCTAssertTrue(blocked.continuations.isEmpty)
        XCTAssertEqual(store.game, active)
        XCTAssertTrue(store.canRedo)
        store.scheduleScoreRoute = id
        XCTAssertThrowsError(try store.leaveActiveGameBeforeMerge(blocked, gameID: id))
        XCTAssertEqual(store.activeGameID, id)
        store.scheduleScoreRoute = nil
        try store.leaveActiveGameBeforeMerge(blocked, gameID: id)
        XCTAssertEqual(store.makeRosterSnapshot(), original)
        XCTAssertNil(store.activeGameID)
        XCTAssertNil(store.game.clockRunningSince)
        XCTAssertFalse(store.canUndo)
        XCTAssertFalse(store.canRedo)
        XCTAssertThrowsError(try store.mergeBackup(blocked, selecting: [], continuing: [id]))
        let released = try store.previewMerge(incoming)
        try store.mergeBackup(released, selecting: [], continuing: [id])
        XCTAssertNil(store.activeGameID)
        XCTAssertEqual(store.games.first?.state.strikes, 1)
    }

    func testOneSidedCorrectionPreservesAuditHistoryAndSkipsOldVersion() throws {
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        let sender = try scoringSource()
        let id = try XCTUnwrap(sender.activeGameID)
        let first = try backup(sender)
        try store.mergeBackup(store.previewMerge(first), selecting: [id])
        var edit = try sender.makeCorrectionDraft()
        let pitch = try XCTUnwrap(edit.journal.operations.firstIndex { if case .pitch = $0.command { return true }; return false })
        edit.journal.operations[pitch].command = .pitch(.calledStrike)
        edit.journal.operations[pitch].edited = true
        XCTAssertTrue(sender.saveCorrection(edit), sender.actionErrorMessage ?? "")
        let corrected = try store.previewMerge(backup(sender))
        XCTAssertEqual(corrected.continuations, [id])
        try store.mergeBackup(corrected, selecting: [], continuing: [id])
        let saved = try XCTUnwrap(store.persistenceStore.loadSnapshot()?.games.first)
        XCTAssertEqual(saved.state.balls, 0)
        XCTAssertEqual(saved.state.strikes, 1)
        XCTAssertEqual(saved.state.correctionRevisions, sender.game.correctionRevisions)
        XCTAssertEqual(try store.previewMerge(first).rows.first?.status, .duplicate)
        XCTAssertTrue(try store.mergeBackupURLs.map { try LocalBackup.read($0).snapshot() }.contains { $0.games.first?.state.balls == 1 })
    }

    func testSimilarTimeAndTeamsRequireExplicitSeparateGameConfirmation() throws {
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        let localID = store.scheduleGame(ourTeam: store.teams[0], opponent: store.opponentTeams[0], isHome: true, scheduledAt: Date())
        let local = store.games[0]
        var away = local
        away.id = UUID()
        let source = try BackupMergeSource(backup: LocalBackup(snapshot: RosterSnapshot(
            teams: store.teams, opponentTeams: store.opponentTeams, currentTeamID: store.currentTeam?.id,
            seasons: store.seasons, playerGameRecords: [], games: [away])))
        let preview = try store.previewMerge(source)
        XCTAssertEqual(preview.distinctCandidates, [away.id])
        XCTAssertEqual(preview.rows.first?.localIDs, [localID])
        XCTAssertFalse(preview.additions.contains(away.id))
        XCTAssertThrowsError(try store.mergeBackup(preview, selecting: [away.id]))
        try store.mergeBackup(preview, selecting: [], distinct: [away.id])
        XCTAssertEqual(store.games.map(\.id), [local.id, away.id])
        XCTAssertEqual(try store.previewMerge(source).rows.first?.status, .duplicate)
    }

    func testRetiredPlayerStaysOffCurrentRosterWhileHistoricalGameCanContinue() throws {
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        let sender = try scoringSource()
        let id = try XCTUnwrap(sender.activeGameID)
        let team = sender.teams[0]
        let playerID = team.players[0].id
        try store.mergeBackup(store.previewMerge(backup(sender)), selecting: [id])
        store.deletePlayer(from: team.id, playerID: playerID)
        let active = try XCTUnwrap(store.teams.first { $0.id == team.id })
        let archive = store.archivedTeams
        XCTAssertFalse(active.players.contains { $0.id == playerID })
        XCTAssertTrue(archive.contains { $0.id == team.id })
        sender.recordPitch(.calledStrike)
        let preview = try store.previewMerge(backup(sender))
        XCTAssertEqual(preview.continuations, [id])
        try store.mergeBackup(preview, selecting: [], continuing: [id])
        let persisted = try XCTUnwrap(store.persistenceStore.loadSnapshot())
        XCTAssertEqual(persisted.teams.first { $0.id == team.id }, active)
        XCTAssertEqual(persisted.archivedTeams, archive)
        XCTAssertTrue(persisted.games[0].ourTeam.players.contains { $0.id == playerID })
        XCTAssertEqual(persisted.games[0].state.strikes, 1)
    }

    func testFullyArchivedTeamRemainsProtectedEvenWhenItsOldBackupArrives() throws {
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        let sender = try scoringSource()
        let team = sender.teams[0]
        store.archivedTeams = [team]
        try store.persistenceStore.replaceAll(with: store.makeRosterSnapshot())
        let preview = try store.previewMerge(backup(sender))
        XCTAssertEqual(preview.rows.first?.status, .unsupported)
        XCTAssertTrue(preview.additions.isEmpty)
        XCTAssertThrowsError(try store.mergeBackup(preview, selecting: [sender.games[0].id]))
        XCTAssertEqual(store.archivedTeams, [team])
        XCTAssertFalse(store.teams.contains { $0.id == team.id })
        XCTAssertTrue(store.mergeBackupURLs.isEmpty)
    }

    func testOverlappingPlayIDsCannotBeImportedAsSeparateEvenWithAnotherGameID() throws {
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        let sender = try scoringSource()
        let first = try backup(sender)
        let original = try XCTUnwrap(sender.activeGameID)
        try store.mergeBackup(store.previewMerge(first), selecting: [original])
        sender.games[0].id = UUID()
        let next = try store.previewMerge(backup(sender))
        XCTAssertEqual(next.rows.first?.status, .conflict)
        XCTAssertEqual(next.rows.first?.localIDs, [original])
        XCTAssertTrue(next.distinctCandidates.isEmpty)
        XCTAssertThrowsError(try store.mergeBackup(next, selecting: [], distinct: [sender.games[0].id]))
        XCTAssertEqual(store.games.map(\.id), [original])
    }

    func testSimilarSourceGamesCanBeComparedBeforeEitherIsImported() throws {
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        let sender = try scoringSource()
        let date = Date().addingTimeInterval(86_400)
        let first = sender.scheduleGame(ourTeam: sender.teams[0], opponent: sender.opponentTeams[0], isHome: true, scheduledAt: date)
        let second = sender.scheduleGame(ourTeam: sender.teams[0], opponent: sender.opponentTeams[0], isHome: false, scheduledAt: date)
        let preview = try store.previewMerge(backup(sender))
        XCTAssertEqual(preview.distinctCandidates, [first, second])
        XCTAssertEqual(preview.rows.first(where: { $0.gameID == first })?.incomingIDs, [second])
        XCTAssertEqual(preview.rows.first(where: { $0.gameID == second })?.incomingIDs, [first])
        XCTAssertTrue(preview.rows.allSatisfy { $0.localIDs.isEmpty })
        try store.mergeBackup(preview, selecting: [], distinct: [first])
        XCTAssertEqual(store.games.map(\.id), [first])
    }

    func testMixedBatchRollsBackUpdateNewGameAndPersonalRecordsTogether() throws {
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        let sender = try scoringSource()
        let id = try XCTUnwrap(sender.activeGameID)
        try store.mergeBackup(store.previewMerge(backup(sender)), selecting: [id])
        let original = store.makeRosterSnapshot()
        sender.recordPitch(.calledStrike)
        let newID = sender.scheduleGame(ourTeam: sender.teams[0], opponent: sender.opponentTeams[0],
                                       isHome: true, scheduledAt: Date().addingTimeInterval(86_400))
        let owner = sender.teams[0].players[0]
        let record = PlayerGameRecord(playerID: owner.id, seasonID: "2026", date: Date(),
                                      opponent: "练习赛", result: "1∶0", batting: BattingLine(plateAppearances: 1, atBats: 1, hits: 1))
        let generated = PlayerGameRecord(id: id, playerID: owner.id, seasonID: "2026", date: Date(),
                                         opponent: "比赛", result: "0∶0", batting: BattingLine())
        sender.playerGameRecords = [record, generated]
        let source = try backup(sender)
        let preview = try store.previewMerge(source)
        XCTAssertEqual(preview.continuations, [id])
        XCTAssertEqual(preview.additions, [newID])
        XCTAssertEqual(preview.recordAdditions, [record.id])
        // Validation also creates isolated in-memory stores. Inject the failure only once
        // the recovery copy exists and the destination is committing its staged batch.
        let backupCount = store.mergeBackupURLs.count
        var reachedCommit = false
        CoreDataRosterStore.writeFault = {
            guard store.mergeBackupURLs.count > backupCount else { return }
            reachedCommit = true
            throw LocalDataError.invalid("测试写入失败")
        }
        defer { CoreDataRosterStore.writeFault = nil }
        XCTAssertThrowsError(try store.mergeBackup(preview, selecting: [newID], continuing: [id], records: [record.id]))
        XCTAssertTrue(reachedCommit)
        XCTAssertEqual(store.makeRosterSnapshot(), original)
        XCTAssertEqual(try store.persistenceStore.loadSnapshot(), original)
        CoreDataRosterStore.writeFault = nil
        try store.mergeBackup(preview, selecting: [newID], continuing: [id], records: [record.id])
        XCTAssertEqual(store.games.first?.state.strikes, 1)
        XCTAssertEqual(store.games.last?.id, newID)
        XCTAssertEqual(try store.persistenceStore.loadSnapshot()?.playerGameRecords.map(\.id), [record.id])
        XCTAssertTrue(try store.previewMerge(source).recordAdditions.isEmpty)
        sender.playerGameRecords[0].batting.hits = 0
        let conflicting = try store.previewMerge(backup(sender))
        XCTAssertEqual(conflicting.recordRows.first?.status, .conflict)
        XCTAssertThrowsError(try store.mergeBackup(conflicting, selecting: [], records: [record.id]))
        XCTAssertEqual(store.playerGameRecords[0].batting.hits, 1)
    }

    func testIndependentRecordOnlyImportsSelectedPlayerAndPersistsLinksAcrossRestore() throws {
        let url = destination()
        let store = GameStore(persistenceURL: url)
        defer { try? store.persistenceStore.close() }
        let local = store.teams[0]
        let owner = local.players[0]
        let duplicate = Player(chineseName: owner.chineseName, englishName: owner.englishName, numbers: owner.numbers)
        let extra = Player(chineseName: "迁移新增队员", englishName: "", numbers: [])
        let team = Team(name: local.name, shortName: "异地", city: "传入资料", players: [duplicate, extra])
        let records = team.players.map { player in
            PlayerGameRecord(playerID: player.id, seasonID: "2026", date: Date(),
                             opponent: "练习赛", result: "1∶0", batting: BattingLine())
        }
        let source = try BackupMergeSource(backup: LocalBackup(snapshot: RosterSnapshot(
            teams: [team], opponentTeams: [], currentTeamID: team.id, seasons: store.seasons,
            playerGameRecords: records, games: [])))
        let unresolved = try store.previewMerge(source)
        XCTAssertTrue(unresolved.recordAdditions.isEmpty)
        var choices = BackupIdentityChoices()
        choices.links[team.id] = local.id
        XCTAssertTrue(try store.previewMerge(source, choices: choices).recordAdditions.isEmpty)
        choices.links[duplicate.id] = owner.id
        let preview = try store.previewMerge(source, choices: choices)
        XCTAssertEqual(preview.recordAdditions, Set(records.map(\.id)))
        try store.mergeBackup(preview, selecting: [], records: [records[0].id])
        XCTAssertTrue(store.games.isEmpty)
        XCTAssertEqual(store.teams, [local])
        XCTAssertEqual(store.playerGameRecords.first?.playerID, owner.id)
        XCTAssertEqual(store.playerGameRecords.first?.backupLinks?.count, 2)
        let first = store.makeRosterSnapshot()
        try store.persistenceStore.close()

        let reopened = GameStore(persistenceURL: url)
        defer { try? reopened.persistenceStore.close() }
        XCTAssertEqual(reopened.makeRosterSnapshot(), first)
        let next = try reopened.previewMerge(source)
        XCTAssertTrue(next.identity.issues.isEmpty)
        XCTAssertEqual(next.recordAdditions, [records[1].id])
        try reopened.mergeBackup(next, selecting: [], records: next.recordAdditions)
        XCTAssertEqual(reopened.teams.count, 1)
        XCTAssertEqual(reopened.currentTeam?.players, local.players + [extra])
        XCTAssertEqual(reopened.currentTeam?.city, local.city)
        XCTAssertTrue(try reopened.previewMerge(source).recordAdditions.isEmpty)
        let restored = try backup(reopened).snapshot
        try reopened.persistenceStore.replaceAll(with: restored)
        XCTAssertTrue(try XCTUnwrap(reopened.persistenceStore.loadSnapshot()).hasSameContents(as: restored))
    }

    func testAndroidPendingScheduleUsesNativeEncoderFixtureAndRejectsCorruption() throws {
        // Synthesized with 0.9.0 MatchFactory.schedule and AndroidDeviceBackup.encode/decode.
        // GameEntity payload version 5. The envelope has no backup timestamp.
        let bytes = Data(#"{"format":"BaseballMaster Android Device Backup","version":1,"payload":"eyJjdXJyZW50VGVhbUlEIjoiMDAwMDAwMDAtMDAwMC0wMDRkLTAwMDAtMDAwMDAwMDAwMDAyIiwidGVhbXMiOlt7ImlkIjoiMDAwMDAwMDAtMDAwMC0wMDRkLTAwMDAtMDAwMDAwMDAwMDAyIiwibmFtZSI6IkFuZHJvaWQg5pys6ZifIiwicGF5bG9hZCI6IntcImlkXCI6XCIwMDAwMDAwMC0wMDAwLTAwNGQtMDAwMC0wMDAwMDAwMDAwMDJcIixcIm5hbWVcIjpcIkFuZHJvaWQg5pys6ZifXCIsXCJwbGF5ZXJzXCI6W3tcImlkXCI6XCIwMDAwMDAwMC0wMDAwLTAwNGQtMDAwMC0wMDAwMDAwMDAwMDFcIixcIm5hbWVcIjpcIuekuuS+i+eQg+WRmFwiLFwibnVtYmVyXCI6XCIwMFwiLFwiZW5nbGlzaE5hbWVcIjpcIlNhbXBsZVwiLFwicG9zaXRpb25cIjowLFwiamVyc2V5TnVtYmVyc1wiOltcIjAwXCIsXCIyXCJdLFwiY2hpbmVzZU5hbWVcIjpcIuekuuS+i+eQg+WRmFwiLFwiYXJjaGl2ZWRcIjpmYWxzZX1dLFwiaXNPcHBvbmVudFwiOmZhbHNlLFwiY2l0eVwiOlwi5LiK5rW3XCIsXCJzaG9ydE5hbWVcIjpcIuacrOmYn1wiLFwiYXJjaGl2ZWRcIjpmYWxzZSxcInNvdXJjZVwiOlwibG9jYWxcIn0iLCJpc09wcG9uZW50IjpmYWxzZX0seyJpZCI6IjAwMDAwMDAwLTAwMDAtMDA0ZC0wMDAwLTAwMDAwMDAwMDAwMyIsIm5hbWUiOiJBbmRyb2lkIOWvueaJiyIsInBheWxvYWQiOiJ7XCJpZFwiOlwiMDAwMDAwMDAtMDAwMC0wMDRkLTAwMDAtMDAwMDAwMDAwMDAzXCIsXCJuYW1lXCI6XCJBbmRyb2lkIOWvueaJi1wiLFwicGxheWVyc1wiOltdLFwiaXNPcHBvbmVudFwiOnRydWUsXCJjaXR5XCI6XCJcIixcInNob3J0TmFtZVwiOlwi5a+55omLXCIsXCJhcmNoaXZlZFwiOmZhbHNlLFwic291cmNlXCI6XCJsb2NhbFwifSIsImlzT3Bwb25lbnQiOnRydWV9XSwiZ2FtZXMiOlt7ImlkIjoiMDAwMDAwMDAtMDAwMC0wMDRkLTAwMDAtMDAwMDAwMDAwMDA0IiwicGF5bG9hZCI6IntcImlkXCI6XCIwMDAwMDAwMC0wMDAwLTAwNGQtMDAwMC0wMDAwMDAwMDAwMDRcIixcImhvbWVcIjp7XCJpZFwiOlwiMDAwMDAwMDAtMDAwMC0wMDRkLTAwMDAtMDAwMDAwMDAwMDAyXCIsXCJuYW1lXCI6XCJBbmRyb2lkIOacrOmYn1wiLFwicGxheWVyc1wiOlt7XCJpZFwiOlwiMDAwMDAwMDAtMDAwMC0wMDRkLTAwMDAtMDAwMDAwMDAwMDAxXCIsXCJuYW1lXCI6XCLnpLrkvovnkIPlkZhcIixcIm51bWJlclwiOlwiMDBcIixcImVuZ2xpc2hOYW1lXCI6XCJTYW1wbGVcIixcInBvc2l0aW9uXCI6MCxcImplcnNleU51bWJlcnNcIjpbXCIwMFwiLFwiMlwiXSxcImNoaW5lc2VOYW1lXCI6XCLnpLrkvovnkIPlkZhcIixcImFyY2hpdmVkXCI6ZmFsc2V9XSxcImlzT3Bwb25lbnRcIjpmYWxzZSxcImNpdHlcIjpcIuS4iua1t1wiLFwic2hvcnROYW1lXCI6XCLmnKzpmJ9cIixcImFyY2hpdmVkXCI6ZmFsc2UsXCJzb3VyY2VcIjpcImxvY2FsXCJ9LFwiYXdheVwiOntcImlkXCI6XCIwMDAwMDAwMC0wMDAwLTAwNGQtMDAwMC0wMDAwMDAwMDAwMDNcIixcIm5hbWVcIjpcIkFuZHJvaWQg5a+55omLXCIsXCJwbGF5ZXJzXCI6W10sXCJpc09wcG9uZW50XCI6dHJ1ZSxcImNpdHlcIjpcIlwiLFwic2hvcnROYW1lXCI6XCLlr7nmiYtcIixcImFyY2hpdmVkXCI6ZmFsc2UsXCJzb3VyY2VcIjpcImxvY2FsXCJ9LFwicnVsZXNcIjp7XCJtb2RlXCI6XCJzdGFuZGFyZFwiLFwiaW5pdGlhbEJhbGxzXCI6MCxcImluaXRpYWxTdHJpa2VzXCI6MCxcImNvYWNoUGl0Y2hMaW1pdFwiOjYsXCJvbmVFeHRyYUZvdWxcIjp0cnVlLFwiaW5uaW5nc1wiOjYsXCJ0aW1lZFwiOmZhbHNlLFwidGltZUxpbWl0TWludXRlc1wiOm51bGwsXCJpbm5pbmdzTGltaXRcIjpudWxsLFwiaGFsZlJ1bkxpbWl0XCI6bnVsbCxcInBpdGNoTGltaXRcIjpudWxsLFwicGl0Y2hlcklubmluZ3NMaW1pdFwiOm51bGwsXCJyZWNvcmRpbmdNZXRob2RcIjpcInRyYWRpdGlvbmFsXCIsXCJkZXNpZ25hdGVkSGl0dGVyXCI6ZmFsc2UsXCJ0d29XYXlQbGF5ZXJcIjpmYWxzZSxcInRpbWVXYXJuaW5nTWludXRlc1wiOm51bGwsXCJwaXRjaFdhcm5pbmdSZW1haW5pbmdcIjpudWxsfSxcImlubmluZ1wiOjEsXCJpc1RvcFwiOnRydWUsXCJiYWxsc1wiOjAsXCJzdHJpa2VzXCI6MCxcIm91dHNcIjowLFwiaG9tZUJhdHRlckluZGV4XCI6MCxcImF3YXlCYXR0ZXJJbmRleFwiOjAsXCJhcHBlYXJhbmNlUGl0Y2hlc1wiOjAsXCJ0b3RhbFBpdGNoZXNcIjowLFwiZXh0cmFGb3VsVXNlZFwiOmZhbHNlLFwiYmFzZXNcIjpbbnVsbCxudWxsLG51bGxdLFwiaG9tZVJ1bnNcIjowLFwiYXdheVJ1bnNcIjowLFwicmV2aXNpb25cIjowLFwiZW50cmllc1wiOltdLFwiaG9tZU9yZGVyXCI6bnVsbCxcImF3YXlPcmRlclwiOm51bGwsXCJob21lUG9zaXRpb25zXCI6bnVsbCxcImF3YXlQb3NpdGlvbnNcIjpudWxsLFwiaG9tZURlc2lnbmF0ZWRIaXR0ZXJJRFwiOm51bGwsXCJhd2F5RGVzaWduYXRlZEhpdHRlcklEXCI6bnVsbCxcImhvbWVQaXRjaGVySURcIjpudWxsLFwiYXdheVBpdGNoZXJJRFwiOm51bGwsXCJleGl0ZWRQbGF5ZXJzXCI6W10sXCJiYXR0aW5nXCI6e30sXCJwaXRjaGluZ1wiOnt9LFwiZmllbGRpbmdcIjp7fSxcImhvbWVSdW5zQnlJbm5pbmdcIjpbMF0sXCJhd2F5UnVuc0J5SW5uaW5nXCI6WzBdLFwiaG9tZUhpdHNcIjowLFwiYXdheUhpdHNcIjowLFwiaG9tZUVycm9yc1wiOjAsXCJhd2F5RXJyb3JzXCI6MCxcInJ1bm5lclBpdGNoZXJJRHNcIjp7fSxcInVuZWFybmVkUnVubmVySURzXCI6W10sXCJhdXRvbWF0aWNSdW5uZXJJRHNcIjpbXSxcIndhbGtSZXNwb25zaWJsZVBpdGNoZXJJRFwiOm51bGwsXCJzdHJpa2VvdXRSZXNwb25zaWJsZUJhdHRlcklEXCI6bnVsbCxcImlzRmluYWxcIjpmYWxzZSxcImVuZFJlYXNvblwiOm51bGwsXCJlbmRlZEF0XCI6bnVsbCxcInNjaGVkdWxlZEF0XCI6MTgwMDAwMDAwMDAwMCxcInBsYXllZEF0XCI6bnVsbCxcInBsYXllZFRpbWVab25lSURcIjpcIkFzaWEvU2hhbmdoYWlcIixcImRhdGVSZXZpc2lvbnNcIjpbXSxcInBlbmRpbmdEZWNpc2lvblwiOm51bGwsXCJoYWxmRW5kZWRBd2FpdGluZ0RlY2lzaW9uXCI6ZmFsc2UsXCJkaXNtaXNzZWRSdW5MaW1pdEhhbGZcIjpudWxsLFwiZGlzbWlzc2VkV2Fsa09mZkhhbGZcIjpudWxsLFwiY2xvY2tFbGFwc2VkTXNcIjowLFwiY2xvY2tSdW5uaW5nU2luY2VcIjpudWxsLFwiY2xvY2tIYXNTdGFydGVkXCI6ZmFsc2UsXCJvcGVuaW5nUGl0Y2hSZWNvcmRlZFwiOmZhbHNlLFwicHJhY3RpY2VcIjpmYWxzZSxcImlzU2NoZWR1bGVkXCI6dHJ1ZSxcInNjaGVkdWxlZFNldHVwUGVuZGluZ1wiOnRydWUsXCJzdGFydGVkQXRcIjpudWxsLFwib3VyVGVhbUlEXCI6XCIwMDAwMDAwMC0wMDAwLTAwNGQtMDAwMC0wMDAwMDAwMDAwMDJcIixcImpvdXJuYWxcIjpbXSxcImN1cnNvclwiOjAsXCJjaGVja3BvaW50XCI6bnVsbCxcImluY29tcGxldGVQcmVmaXhcIjpmYWxzZSxcImNvcnJlY3Rpb25SZXZpc2lvbnNcIjpbXSxcImhpc3RvcnlSZXZpc2lvbnNcIjpbXSxcImNvcnJlY3Rpb25Cb3VuZGFyeVwiOjAsXCJzdGF0aXN0aWNzSW5jb21wbGV0ZVwiOmZhbHNlLFwicGl0Y2hlcklubmluZ3NcIjp7fSxcImV4dHJhSW5uaW5nQ29uZmlybWVkXCI6ZmFsc2UsXCJ0aWVicmVha1N0YXJ0SW5uaW5nXCI6bnVsbCxcInRpZWJyZWFrUnVubmVyQmFzZXNcIjpbMl0sXCJ0aWVicmVha1BsYWNlbWVudEtleXNcIjpbXSxcImNsb2NrRGlzcGxheU1vZGVcIjpcImVsYXBzZWRcIixcImhpc3RvcnlTb3VyY2VJRFwiOm51bGwsXCJ1cGRhdGVkQXRcIjowLFwiY3JlYXRlZEF0XCI6MTc5MDAwMDAwMDAwMCxcInNjaGVkdWxlVmVudWVcIjpcIkEg5Zy6XCJ9IiwicmV2aXNpb24iOjAsInVwZGF0ZWRBdCI6MTc5MDAwMDAwMDAwMCwicGF5bG9hZFZlcnNpb24iOjV9XSwib3BlcmF0aW9ucyI6W10sImRyYWZ0cyI6W119","checksum":"ca998b892d55dc403135101e64483e2f88e37dff428253051a7d379b3b872689"}"#.utf8)
        let input = try BackupMergeSource.decode(bytes)
        XCTAssertEqual(input.name, "Android")
        XCTAssertNil(input.createdAt)
        XCTAssertEqual(input.playerCount, 1)
        let store = GameStore(persistenceURL: destination())
        defer { try? store.persistenceStore.close() }
        let preview = try store.previewMerge(input)
        XCTAssertEqual(preview.additions.count, 1)
        try store.mergeBackup(preview, selecting: preview.additions)
        let scheduled = try XCTUnwrap(store.games.first)
        XCTAssertEqual(scheduled.status, .scheduled)
        XCTAssertEqual(scheduled.scheduleVenue, "A 场")
        XCTAssertEqual(scheduled.effectiveScheduledAt.timeIntervalSince1970, 1_800_000_000)
        XCTAssertEqual(scheduled.playedTimeZoneID, "Asia/Shanghai")
        XCTAssertEqual(scheduled.ourTeam.players.first?.numberTexts, ["00", "2"])
        XCTAssertTrue(scheduled.lineup.isEmpty)
        XCTAssertTrue(try store.previewMerge(input).additions.isEmpty)

        var envelope = try XCTUnwrap(JSONSerialization.jsonObject(with: bytes) as? [String: Any])
        let payload = try XCTUnwrap((envelope["payload"] as? String).flatMap { Data(base64Encoded: $0) })
        var root = try XCTUnwrap(JSONSerialization.jsonObject(with: payload) as? [String: Any])
        var games = try XCTUnwrap(root["games"] as? [[String: Any]])
        games[0]["payloadVersion"] = 4
        root["games"] = games
        let changed = try JSONSerialization.data(withJSONObject: root)
        envelope["payload"] = changed.base64EncodedString()
        XCTAssertThrowsError(try BackupMergeSource.decode(JSONSerialization.data(withJSONObject: envelope)))
        envelope["checksum"] = LocalBackup.digest(changed)
        let other = try BackupMergeSource.decode(JSONSerialization.data(withJSONObject: envelope))
        XCTAssertEqual(other.unavailable.count, 1)
        XCTAssertTrue(other.snapshot.games.isEmpty)
    }
}
