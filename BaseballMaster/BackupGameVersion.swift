import Foundation

enum BackupGameRelation { case identical, older, continuation, conflict }

/// Only a shared opening and a complete operation prefix (including the
/// pre-correction audit trail) prove ancestry. A timestamp never wins a fork.
enum BackupGameVersion {
    private static func sameOpening(_ a: HistoryJournal, _ b: HistoryJournal) -> Bool {
        guard a.version == b.version, !a.legacyPrefix, !b.legacyPrefix else { return false }
        if a.checkpoint == b.checkpoint { return true }
        guard let first = try? JSONDecoder().decode(GameState.self, from: a.checkpoint),
              let second = try? JSONDecoder().decode(GameState.self, from: b.checkpoint) else { return false }
        return first == second
    }

    private static func sameRevision(_ a: GameCorrectionRevision, _ b: GameCorrectionRevision) -> Bool {
        a.id == b.id && a.date == b.date && a.reason == b.reason && a.summary == b.summary &&
            a.appliedOperationIDs == b.appliedOperationIDs &&
            sameOpening(a.previousJournal, b.previousJournal) && a.previousJournal.operations == b.previousJournal.operations
    }

    private static func validChain(_ state: GameState) -> Bool {
        let edits = state.correctionRevisions ?? []
        guard Set(edits.map(\.id)).count == edits.count else { return false }
        var next = state.historyJournal
        for edit in edits.reversed() {
            guard let after = next, !edit.reason.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  after.operations.lazy.map(\.id).starts(with: edit.appliedOperationIDs) else { return false }
            next = edit.previousJournal
        }
        return true
    }

    static func compare(local a: StoredGame, incoming b: StoredGame) -> BackupGameRelation {
        var x = a, y = b
        x.backupLinks = nil
        y.backupLinks = nil
        if x == y { return .identical }
        guard x.id == y.id, x.ourTeamID == y.ourTeamID, x.opponentTeamID == y.opponentTeamID,
              x.isHome == y.isHome, x.isObservation == y.isObservation, x.createdAt == y.createdAt,
              x.scheduledAt == y.scheduledAt, x.startedAt == y.startedAt, x.playedAt == y.playedAt,
              x.dateRevisions == y.dateRevisions, x.playedTimeZoneID == y.playedTimeZoneID,
              x.scheduleVenue == y.scheduleVenue, x.seasonID == y.seasonID, x.rules == y.rules,
              x.lineup == y.lineup, x.secondaryLineup == y.secondaryLineup,
              x.postgameTargetConfigured == y.postgameTargetConfigured,
              x.state.homeTeam.id == y.state.homeTeam.id, x.state.awayTeam.id == y.state.awayTeam.id,
              x.status != .scheduled, y.status != .scheduled, validChain(x.state), validChain(y.state),
              let left = x.state.historyJournal, let right = y.state.historyJournal else { return .conflict }
        let earlier = x.state.correctionRevisions ?? [], later = y.state.correctionRevisions ?? []
        guard zip(earlier, later).allSatisfy({ sameRevision($0, $1) }) else { return .conflict }
        let from = earlier.count > later.count ? earlier[later.count].previousJournal : left
        let to = later.count > earlier.count ? later[earlier.count].previousJournal : right
        guard sameOpening(from, to) else { return .conflict }
        if earlier.count == later.count && from.operations == to.operations {
            // Room updates the row timestamp on a restore even when no
            // scoring or roster data changed. Ignore that write time only
            // after proving the opening, revision chain and operations match.
            y.updatedAt = x.updatedAt
            // Checkpoint dictionaries may be serialized in a different order.
            x.state.historyJournal = nil
            y.state.historyJournal = nil
            x.state.correctionRevisions = nil
            y.state.correctionRevisions = nil
            return x == y ? .identical : .conflict
        }
        if earlier.count <= later.count && to.operations.starts(with: from.operations) { return .continuation }
        if later.count <= earlier.count && from.operations.starts(with: to.operations) { return .older }
        return .conflict
    }

    @MainActor
    static func validateIncoming(_ game: StoredGame) throws {
        _ = try validatedHalf(game, reconstructing: false)
    }

    // A partner can replay the rules without storing Swift's derived half-inning
    // cache. Restore only that cache after matching the score, credits and events.
    @MainActor
    static func restoringHalf(_ game: StoredGame) throws -> StoredGame {
        guard game.status != .scheduled, let journal = game.state.historyJournal, !journal.legacyPrefix,
              journal.operations.last?.earnedRunVersion == 1 else { return game }
        if game.state.earnedRunHalf != nil {
            try validateIncoming(game)
            return game
        }
        var result = game
        result.state.earnedRunHalf = try validatedHalf(game, reconstructing: true)
        return result
    }

    @MainActor
    private static func validatedHalf(_ game: StoredGame, reconstructing: Bool) throws -> EarnedRunHalf? {
        let state = game.state
        let invalid = LocalDataError.invalid("逐球回放与比赛记录不符，本机资料未修改。")
        guard validChain(state), (0..<(Int.max - 1)).contains(game.revision ?? 0) else { throw invalid }
        guard let journal = state.historyJournal else {
            guard (state.scoringEvents ?? []).isEmpty, !state.isFinal,
                  state.batting.isEmpty, state.pitching.isEmpty, state.fielding.isEmpty, state.baseRunners.isEmpty,
                  state.homeScore == 0, state.awayScore == 0, state.inning == 1, state.isTop, state.outs == 0,
                  state.balls == game.rules.startingBalls, state.strikes == game.rules.startingStrikes else { throw invalid }
            return nil
        }
        guard game.status != .scheduled else { throw invalid }
        for segment in (state.correctionRevisions ?? []).map(\.previousJournal) + [journal] {
            let start = try JSONDecoder().decode(GameState.self, from: segment.checkpoint)
            var opening = game
            opening.state = start
            opening.status = .ongoing
            try LocalBackup.validate(.init(teams: [], currentTeamID: nil, seasons: [], playerGameRecords: [], games: [opening]))
            guard !segment.legacyPrefix, (start.scoringEvents ?? []).isEmpty, start.earnedRunHalf == nil,
                  start.homeBattingOrderIDs.indices.contains(start.homeBatterIndex),
                  start.awayBattingOrderIDs.indices.contains(start.awayBatterIndex) else { throw invalid }
        }
        let scratch = GameStore(persistenceURL: nil).historyWorker(game, state: state)
        let result = scratch.previewCorrection(.init(gameID: game.id, baseRevision: game.revision ?? 0,
                                                     journal: journal), captureStates: false)
        let replay = result.game
        let recorded = state.scoringEvents ?? []
        let replayed = replay.scoringEvents ?? []
        guard recorded.count == replayed.count else { throw invalid }
        // A cancellation keeps the old operation in the journal. Check only the
        // surviving rulings, after any later statistics or text review has run.
        let adjudications = Set(result.journal.operations.filter { operation in
            if case .adjudication = operation.command { return operation.earnedRunVersion == 1 }
            return false
        }.flatMap(\.eventIDs))
        let logs = adjudications.isEmpty ? [:] : Dictionary(grouping: state.playLog, by: \.id)
        for (event, actual) in zip(recorded, replayed) {
            guard event.id == actual.id, event.category == actual.category,
                  event.inning == actual.inning, event.isTop == actual.isTop,
                  event.primaryPlayerID == actual.primaryPlayerID, event.secondaryPlayerID == actual.secondaryPlayerID,
                  event.plateAppearanceBatterID == actual.plateAppearanceBatterID,
                  event.resolvedOutcome == actual.resolvedOutcome, event.runnerMovements == actual.runnerMovements,
                  (event.followUps ?? []) == (actual.followUps ?? []), event.runnerPitch == actual.runnerPitch,
                  event.playRuling == actual.playRuling else { throw invalid }
            // The same operation may also have started the clock or ended the half.
            if adjudications.contains(actual.id), actual.plateAppearanceBatterID != nil {
                guard event.needsReview == actual.needsReview,
                      (event.effectiveScorerIDs ?? []) == (actual.effectiveScorerIDs ?? []),
                      event.ballStatus == actual.ballStatus, event.automaticRunnerRuns == actual.automaticRunnerRuns,
                      let logID = actual.logEntryID, event.logEntryID == logID,
                      let rows = logs[logID], rows.count == 1, rows[0].isIncomplete == actual.needsReview else { throw invalid }
                // This marker prevents a text-only review from settling a split ER.
                if actual.needsReview, actual.reviewNote == AdjudicationEarnedRuns.reviewNote,
                   event.reviewNote != actual.reviewNote { throw invalid }
            }
        }
        guard result.conflict == nil, replay.historyScoreEquivalent(to: state),
              replay.homeDesignatedHitterID == state.homeDesignatedHitterID,
              replay.awayDesignatedHitterID == state.awayDesignatedHitterID,
              replay.homeFieldingPlayerIDs == state.homeFieldingPlayerIDs,
              replay.awayFieldingPlayerIDs == state.awayFieldingPlayerIDs,
              replay.runnerPitcherIDs == state.runnerPitcherIDs,
              reconstructing || replay.earnedRunHalf == state.earnedRunHalf,
              Set(replay.unearnedRunnerIDs ?? []) == Set(state.unearnedRunnerIDs ?? []),
              replay.walkResponsiblePitcherID == state.walkResponsiblePitcherID,
              replay.strikeoutResponsibleBatterID == state.strikeoutResponsibleBatterID,
              replay.homeTeam == state.homeTeam, replay.awayTeam == state.awayTeam,
              replay.pendingDecision == state.pendingDecision,
              replay.plateAppearancePitchCount == state.plateAppearancePitchCount else { throw invalid }
        return replay.earnedRunHalf
    }
}
