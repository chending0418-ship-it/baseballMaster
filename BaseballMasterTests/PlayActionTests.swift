import XCTest
@testable import BaseballMaster

@MainActor
final class PlayActionTests: XCTestCase {
    private func newGame(home: Team? = nil, away: Team? = nil) -> GameStore {
        let store = GameStore(persistenceURL: nil)
        if let away { store.currentTeam = away }
        let lineup = store.currentTeam!.players.prefix(9).enumerated().map {
            LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: FieldPosition.allCases[$0.offset])
        }
        XCTAssertNotNil(store.startNewGame(opponent: home ?? store.opponentTeams[0], isHome: false, rules: GameRules(), lineup: lineup))
        return store
    }

    private func verifyReplay(_ store: GameStore, label: String) throws {
        let draft = try store.makeCorrectionDraft()
        let preview = store.previewCorrection(draft)
        XCTAssertNil(preview.conflict, "\(label) \(preview.conflict ?? "")")
        XCTAssertTrue(preview.game.historyScoreEquivalent(to: store.game), label)
        let copy = try JSONDecoder().decode(GameState.self, from: JSONEncoder().encode(store.game))
        XCTAssertEqual(copy.historyJournal?.operations.last?.followUps, store.game.scoringEvents?.last?.followUps, label)
        XCTAssertEqual(copy.reportFielding, store.game.reportFielding, label)
        let event = try XCTUnwrap(store.game.scoringEvents?.last)
        let live = LiveSnapshot(try XCTUnwrap(store.activeStoredGame), includeBoxScore: true)
        let entries = live.entries.flatMap(\.details).filter { $0.id == event.id.uuidString }
        XCTAssertEqual(entries.count, 1, label)
        XCTAssertEqual(entries.first?.text, event.title, label)
    }

    // Direct output of Android SamePlayActionTest. This adapter only drives native commands.
    // It neither restores backups nor imports Kotlin state into a Swift game.
    private struct Catalog: Decodable {
        struct Roster: Decodable {
            struct Member: Decodable { let id: UUID, name: String, number: String, position: Int }
            let name: String, players: [Member]
            func makeTeam() throws -> Team {
                let players = try players.map {
                    Player(id: $0.id, name: $0.name, number: try XCTUnwrap(Int($0.number)),
                           primaryPosition: try XCTUnwrap(FieldPosition(rawValue: $0.position)))
                }
                return Team(name: name, shortName: name, city: "", players: players)
            }
        }
        struct Scenario: Decodable {
            struct Decision: Decodable {
                struct Defense: Decodable { let catcherID: UUID }
                let playerID: UUID, origin: Int, destination: Int
                let runnerDefense: Defense?
            }
            struct Command: Decodable {
                let kind: String, outcome: String?, runnerKind: String?, pitch: String?
                let decisions: [Decision]?, followUps: [PlayAction]?
            }
            struct Situation: Decodable {
                let inning: Int, isTop: Bool, awayScore: Int, homeScore: Int
                let bases: [UUID?], outs: Int, balls: Int, strikes: Int, batterIndex: Int, pitcherID: UUID
            }
            struct Expected: Decodable {
                let after: Situation, finalDecisions: [Decision]
                let pitchDelta: Int, runDelta: Int, errorDelta: Int, hitDelta: Int, rbiDelta: Int
                let defense: [String: [String: Int]], pitching: [String: [String: Int]], batting: [String: [String: Int]]
            }
            let before: Situation, batterID: UUID
            let `case`: String, setup: [Command], command: Command, expected: Expected
        }
        let cases: [Scenario], home: Roster, away: Roster
    }

    private func compareSituation(_ game: GameState, _ expected: Catalog.Scenario.Situation, _ label: String) {
        XCTAssertEqual(game.inning, expected.inning, label)
        XCTAssertEqual(game.isTop, expected.isTop, label)
        XCTAssertEqual(game.awayScore, expected.awayScore, label)
        XCTAssertEqual(game.homeScore, expected.homeScore, label)
        XCTAssertEqual(game.awayBatterIndex, expected.batterIndex, label)
        XCTAssertEqual(game.outs, expected.outs, label)
        XCTAssertEqual(game.balls, expected.balls, label)
        XCTAssertEqual(game.strikes, expected.strikes, label)
        XCTAssertEqual(Base.allCases.map { game.baseRunners[$0]?.id }, expected.bases, label)
        XCTAssertEqual(game.currentPitcher.id, expected.pitcherID, label)
    }

    func testKotlinSamePlayCasesAgainstNativeScoringAndReplay() throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "same-play-cases", withExtension: "json"))
        let catalog = try JSONDecoder().decode(Catalog.self, from: Data(contentsOf: url))
        XCTAssertEqual(Set(catalog.cases.map(\.case)), ["A1", "A2", "B", "C01", "C04", "C06b", "C07-relay", "C07-tag", "C08-one", "C08-two"])
        for sample in catalog.cases {
            let label = sample.case
            let store = try newGame(home: catalog.home.makeTeam(), away: catalog.away.makeTeam())
            for command in sample.setup {
                let outcome = try XCTUnwrap(["single": PlayOutcome.single, "double": .double][command.outcome ?? ""])
                XCTAssertTrue(store.applyPlay(outcome), label)
            }
            let before = store.game
            compareSituation(before, sample.before, label + " before")
            XCTAssertEqual(before.currentBatter.id, sample.batterID, label)
            let command = sample.command
            let moves = try XCTUnwrap(command.decisions).map { item -> RunnerDecision in
                let origin: RunnerOrigin = item.origin == 0 ? .batter : .base(try XCTUnwrap(Base(rawValue: item.origin)))
                let player = try XCTUnwrap(before.battingTeam.players.first { $0.id == item.playerID })
                let destination: RunnerDestination
                switch item.destination {
                case 0: destination = .hold
                case 4: destination = .score
                case -1: destination = .out
                default: destination = .base(try XCTUnwrap(Base(rawValue: item.destination)))
                }
                return RunnerDecision(player: player, origin: origin, destination: destination,
                                      defense: item.runnerDefense.map { .passedBall(catcherID: $0.catcherID) })
            }
            let actions = try XCTUnwrap(command.followUps)
            if command.kind == "play" {
                XCTAssertEqual(command.outcome, "single")
                XCTAssertTrue(store.applyPlay(.single, decisions: moves, followUps: actions), label + (store.actionErrorMessage ?? ""))
            } else {
                let kind = try XCTUnwrap(["passedBall": RunnerEventKind.passedBall, "wildPitch": .wildPitch,
                                         "stolenBase": .stolenBase, "defensiveErrorAdvance": .defensiveErrorAdvance][command.runnerKind ?? ""])
                let pitch = try command.pitch.map { try XCTUnwrap(["ball": PitchAction.ball][$0]) }
                XCTAssertTrue(store.recordRunnerEvent(kind, decisions: moves, followUps: actions, runnerPitch: pitch), label + (store.actionErrorMessage ?? ""))
            }
            let game = store.game, expected = sample.expected
            let added = (game.scoringEvents ?? []).dropFirst(before.scoringEvents?.count ?? 0).filter { $0.category != .clock }
            XCTAssertEqual(added.count, 1, label)
            XCTAssertEqual((game.historyJournal?.operations.count ?? 0), (before.historyJournal?.operations.count ?? 0) + 1, label)
            XCTAssertEqual(game.scoringEvents?.last?.followUps, actions, label)
            XCTAssertEqual(game.homeErrors - before.homeErrors, expected.errorDelta, label)
            XCTAssertEqual(game.awayScore - before.awayScore, expected.runDelta, label)
            XCTAssertEqual(game.awayHits - before.awayHits, expected.hitDelta, label)
            compareSituation(game, expected.after, label + " after")
            let event = try XCTUnwrap(added.first)
            XCTAssertEqual(event.plateAppearanceBatterID, sample.batterID, label)
            XCTAssertEqual(event.runnerMovements.count, expected.finalDecisions.count, label)
            for decision in expected.finalDecisions {
                let movement = try XCTUnwrap(event.runnerMovements.first { $0.playerID == decision.playerID }, label)
                let from: RunnerOrigin = decision.origin == 0 ? .batter : .base(try XCTUnwrap(Base(rawValue: decision.origin)))
                let to: RunnerDestination = switch decision.destination {
                case 0: .hold
                case 4: .score
                case -1: .out
                default: .base(try XCTUnwrap(Base(rawValue: decision.destination)))
                }
                XCTAssertEqual(movement.origin, from.title, label)
                XCTAssertEqual(movement.destination, to.title, label)
            }
            let pitcher = expected.after.pitcherID
            XCTAssertEqual(game.pitching[pitcher, default: PitchingLine()].pitches - before.pitching[pitcher, default: PitchingLine()].pitches, expected.pitchDelta, label)
            XCTAssertEqual(BattingLine.aggregate(game.batting.values).runsBattedIn - BattingLine.aggregate(before.batting.values).runsBattedIn, expected.rbiDelta, label)
            try compareTotals(game.reportFielding, expected.defense, label)
            try compareTotals(game.pitching, expected.pitching, label)
            try compareTotals(game.batting, expected.batting, label)
            try verifyReplay(store, label: label)
            store.undo()
            XCTAssertTrue(before.historyScoreEquivalent(to: store.game), label)
            store.redo()
            XCTAssertTrue(game.historyScoreEquivalent(to: store.game), label)
        }
    }

    private func compareTotals<T: Encodable>(_ lines: [UUID: T], _ expected: [String: [String: Int]], _ label: String) throws {
        var reported = [String: [String: Int]]()
        for (id, line) in lines {
            let stats = try JSONDecoder().decode([String: Int].self, from: JSONEncoder().encode(line)).filter { $0.value != 0 }
            if !stats.isEmpty { reported[id.uuidString.lowercased()] = stats }
        }
        XCTAssertEqual(reported, expected.filter { !$0.value.isEmpty }, label)
    }

    func testPendingPassedBallThrowCanBeReassignedWithoutDuplicatingError() throws {
        let store = newGame()
        XCTAssertTrue(store.applyPlay(.double))
        let catcher = try XCTUnwrap(store.activeFielders.first { $0.primaryPosition == .catcher })
        let third = try XCTUnwrap(store.activeFielders.first { $0.primaryPosition == .thirdBase })
        let moves = RunnerDecision.assigningPassedBall(to: store.suggestedRunnerEventDecisions(for: .passedBall), catcherID: catcher.id)
        let leg = AdvanceLeg(origin: 2, from: 3, to: 4)
        let action = PlayAction(kind: .throwingError, legs: [leg], route: [2, 5], targetBase: 3)
        XCTAssertTrue(store.recordRunnerEvent(.passedBall, decisions: moves, followUps: [action], runnerPitch: .ball))
        XCTAssertTrue(store.game.scoringEvents?.last?.needsReview == true)
        XCTAssertEqual(store.game.homeErrors, 1)
        for position in [2, 5] {
            var draft = try store.makeCorrectionDraft()
            let index = try XCTUnwrap(draft.journal.operations.indices.last)
            draft.journal.operations[index].followUps = [PlayAction(kind: position == 2 ? .throwingError : .receivingError,
                legs: [leg], route: [2, 5], targetBase: 3, errorPosition: position)]
            draft.journal.operations[index].edited = true
            XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? "")
            XCTAssertEqual(store.game.homeErrors, 1)
            XCTAssertEqual(store.game.awayScore, 1)
            XCTAssertEqual(store.game.balls, 1)
            XCTAssertEqual(store.game.reportFielding[catcher.id]?.passedBalls, 1)
            XCTAssertEqual(store.game.fielding[catcher.id]?.errors ?? 0, position == 2 ? 1 : 0)
            XCTAssertEqual(store.game.fielding[third.id]?.errors ?? 0, position == 5 ? 1 : 0)
            XCTAssertFalse(store.game.scoringEvents?.last?.needsReview ?? true)
        }
    }

    func testExplicitPickoffAmendmentKeepsOnePitchAndOneEvent() throws {
        let store = newGame()
        XCTAssertTrue(store.applyPlay(.double))
        let pitcher = store.currentPitcher.id
        let runner = try XCTUnwrap(store.game.baseRunners[.second])
        store.recordPitch(.calledStrike)
        let prior = store.game
        let moves = [RunnerDecision(player: runner, origin: .base(.second), destination: .hold)]
        let action = PlayAction(kind: .throwingError, legs: [.init(origin: 2, from: 2, to: 4)],
                                route: [2], targetBase: 2, errorPosition: 2, pickoff: true)
        XCTAssertEqual(store.lastAttachablePitch, .calledStrike)
        XCTAssertFalse(store.recordRunnerEvent(.defensiveErrorAdvance, decisions: moves, followUps: [action], runnerPitch: .ball, amendLastPitch: true))
        XCTAssertTrue(store.recordRunnerEvent(.defensiveErrorAdvance, decisions: moves, followUps: [action], runnerPitch: .calledStrike, amendLastPitch: true), store.actionErrorMessage ?? "")
        XCTAssertNil(store.lastAttachablePitch)
        XCTAssertEqual(store.game.scoringEvents?.last?.id, prior.scoringEvents?.last?.id)
        XCTAssertEqual(store.game.playLog.count, prior.playLog.count)
        XCTAssertEqual(store.game.pitching[pitcher]?.pitches, prior.pitching[pitcher]?.pitches)
        XCTAssertEqual(store.game.strikes, 1)
        XCTAssertEqual(store.game.awayScore, 1)
        XCTAssertEqual(store.game.homeErrors, 1)
        XCTAssertTrue(store.game.playLog.last?.text.contains("传二垒牵制") == true)
        XCTAssertTrue(store.game.playLog.last?.text.contains("经三垒回本垒得分") == true)
        // Editing an already-saved pitch is an audited correction. The generic
        // undo stack must not silently cross that boundary.
        let revision = try XCTUnwrap(store.game.correctionRevisions?.last)
        store.undo()
        XCTAssertEqual(store.game.awayScore, 1)
        let reverting = try store.draftRevertingCorrection(revision)
        XCTAssertTrue(store.saveCorrection(reverting), store.actionErrorMessage ?? "")
        XCTAssertTrue(store.game.historyScoreEquivalent(to: prior))
    }

    func testSingleOnProFieldDoesNotTurnIntoTripleOrPermanentlyUnearnedRun() throws {
        let store = newGame()
        let batter = store.game.currentBatter, pitcher = store.currentPitcher
        let contact = BattedBallObservation(type: .hardGround, precision: .region, region: .right,
            fielding: BattedBallFielding(status: .recorded, route: [.rightField]))
        let error = PlayAction(kind: .fieldingError, legs: [.init(origin: 0, from: 1, to: 3)], errorPosition: 9)
        XCTAssertTrue(store.applyPlay(.single, observation: contact, followUps: [error]))
        XCTAssertEqual(store.game.batting[batter.id]?.totalBases, 1)
        XCTAssertEqual(store.game.baseRunners[.third]?.id, batter.id)
        try verifyReplay(store, label: "Pro")
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertEqual(store.game.pitching[pitcher.id]?.earnedRuns, 2)
    }

    func testInvalidActionsLeaveGameUnchanged() {
        // Reject malformed imported paths before the scorer or history view renders them.
        let invalid = #"{"kind":"fieldingError","legs":[{"origin":1,"from":5,"to":4}],"errorPosition":9}"#
        XCTAssertThrowsError(try JSONDecoder().decode(PlayAction.self, from: Data(invalid.utf8)))
        let store = newGame()
        XCTAssertTrue(store.applyPlay(.single))
        let before = store.game
        let leg = AdvanceLeg(origin: 0, from: 1, to: 2)
        for action in [
            PlayAction(kind: .fieldingError, legs: [leg], errorPosition: 9), // occupied
            PlayAction(kind: .fieldingError, legs: [.init(origin: 0, from: 2, to: 3)], errorPosition: 9),
            PlayAction(kind: .receivingError, legs: [leg], route: [9, 5], targetBase: 3, errorPosition: 9),
            PlayAction(kind: .fieldingError, legs: [leg, leg], errorPosition: 9)
        ] {
            XCTAssertFalse(store.applyPlay(.single, followUps: [action]))
            XCTAssertTrue(store.game == before)
        }
    }

    func testDoubleStealFailedLeadRunnerDoesNotAwardTrailingSteal() throws {
        let store = newGame()
        XCTAssertTrue(store.applyPlay(.single))
        XCTAssertTrue(store.applyPlay(.single))
        let lead = try XCTUnwrap(store.game.baseRunners[.second])
        let trailing = try XCTUnwrap(store.game.baseRunners[.first])
        var moves = store.suggestedRunnerEventDecisions(for: .doubleSteal)
        moves[try XCTUnwrap(moves.firstIndex { $0.id == lead.id })].destination = .out
        XCTAssertTrue(store.recordRunnerEvent(.doubleSteal, decisions: moves))
        XCTAssertEqual(store.game.batting[lead.id]?.caughtStealing, 1)
        XCTAssertEqual(store.game.batting[trailing.id]?.stolenBases, 0)
        XCTAssertEqual(store.game.baseRunners[.second]?.id, trailing.id)
        XCTAssertEqual(store.game.outs, 1)
        try verifyReplay(store, label: "C05")
        store.undo()
        XCTAssertTrue(store.recordRunnerEvent(.doubleSteal, decisions: store.suggestedRunnerEventDecisions(for: .doubleSteal)))
        XCTAssertEqual(store.game.batting[lead.id]?.stolenBases, 1)
        XCTAssertEqual(store.game.batting[trailing.id]?.stolenBases, 1)
    }

    func testOnlyLeadRunnerCrossesBeforeThirdOutAfterBatterReachedFirst() throws {
        let store = newGame()
        XCTAssertTrue(store.applyPlay(.groundOut))
        XCTAssertTrue(store.applyPlay(.groundOut))
        XCTAssertTrue(store.applyPlay(.single))
        XCTAssertTrue(store.applyPlay(.double))
        let batter = store.game.currentBatter
        let lead = try XCTUnwrap(store.game.baseRunners[.third])
        let late = try XCTUnwrap(store.game.baseRunners[.second])
        let tag = PlayAction(kind: .tagOut, legs: [.init(origin: 0, from: 1, to: -1)], route: [9, 6], targetBase: 2)
        var moves = store.suggestedRunnerDecisions(for: .single)
        moves[try XCTUnwrap(moves.firstIndex { $0.id == late.id })].destination = .score
        XCTAssertFalse(store.applyPlay(.single, decisions: moves, followUps: [tag]))
        let final = PlayAction.finalDecisions(moves, followUps: [tag])
        let timed = RunnerDecision.timed(moves, final: final, first: 1)
        XCTAssertTrue(store.applyPlay(.single, decisions: timed, timingRunCounts: true, followUps: [tag]))
        XCTAssertEqual(store.game.awayScore, 1)
        XCTAssertEqual(store.game.batting[batter.id]?.runsBattedIn, 1)
        XCTAssertEqual(store.game.batting[lead.id]?.runs, 1)
        XCTAssertEqual(store.game.batting[late.id]?.runs, 0)
        XCTAssertFalse(store.game.isTop)
        var draft = try store.makeCorrectionDraft()
        let index = try XCTUnwrap(draft.journal.operations.indices.last)
        XCTAssertTrue(store.previewCorrection(draft).game.historyScoreEquivalent(to: store.game))
        draft.journal.operations[index].command = .play(.single, nil, moves, true)
        draft.journal.operations[index].edited = true
        XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.awayScore, 2)
        XCTAssertEqual(store.game.batting[batter.id]?.runsBattedIn, 2)
    }
}
