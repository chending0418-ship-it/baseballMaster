import XCTest
@testable import BaseballMaster

@MainActor
final class StartingLineupTests: XCTestCase {
    private let rules = GameRules(usesDesignatedHitter: true)

    private func team(_ name: String, count: Int = 10) -> Team {
        let players = (1...count).map { Player(name: name + String($0), number: $0, primaryPosition: .rightField) }
        return Team(name: name, shortName: name, city: "", players: players)
    }

    private func slots(_ team: Team, dhOrder: Int) -> [LineupAssignment] {
        var order = team.players.prefix(9).enumerated().map {
            LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: FieldPosition.allCases[$0.offset])
        }
        order[0].designatedHitterID = team.players[9].id
        order.swapAt(0, dhOrder - 1)
        for i in order.indices { order[i].battingOrder = i + 1 }
        return order
    }

    func testTenStartersSwapInPlaceAndCanUseBenchIndependently() throws {
        let exact = team("十人")
        let original = slots(exact, dhOrder: 4)
        let starting = StartingLineup(slots: original)
        let swapped = try XCTUnwrap(starting.selectingPitcher(exact.players[9].id))
        XCTAssertNil(StartingLineup(slots: swapped).validationMessage(team: exact, rules: rules))
        XCTAssertEqual(swapped[3].playerID, exact.players[9].id)
        XCTAssertEqual(swapped[3].designatedHitterID, exact.players[0].id)
        XCTAssertEqual(swapped.filter { $0.position != .pitcher }, original.filter { $0.position != .pitcher })
        let reassign = try XCTUnwrap(starting.selectingDH(exact.players[8].id, atOwnSlot: true))
        XCTAssertEqual(reassign[8].designatedHitterID, exact.players[8].id)
        XCTAssertEqual(reassign[3].playerID, exact.players[9].id)
        XCTAssertEqual(reassign[3].position, .rightField)
        XCTAssertNil(StartingLineup(slots: reassign).validationMessage(team: exact, rules: rules))
        let extra = team("有替补", count: 11)
        let roster = StartingLineup(slots: slots(extra, dhOrder: 4))
        let newDH = try XCTUnwrap(roster.selectingDH(extra.players[10].id))
        XCTAssertEqual(newDH[3].playerID, roster.pitcherID)
        XCTAssertEqual(newDH[3].designatedHitterID, extra.players[10].id)
        let newP = try XCTUnwrap(roster.selectingPitcher(extra.players[10].id))
        XCTAssertEqual(newP[3].playerID, extra.players[10].id)
        XCTAssertEqual(newP[3].designatedHitterID, roster.hitterID)
    }

    func testInvalidDHIsNotSilentlyReplacedByFirstBenchPlayer() throws {
        let store = GameStore(persistenceURL: nil)
        let away = team("客队", count: 12), home = team("主队")
        var bad = slots(away, dhOrder: 1)
        for invalid in [nil, away.players[0].id, away.players[4].id, UUID()] as [UUID?] {
            bad[0].designatedHitterID = invalid
            XCTAssertNil(store.createObservedGame(awayTeam: away, homeTeam: home, rules: rules,
                                                  awayLineup: bad, homeLineup: slots(home, dhOrder: 9)))
            XCTAssertTrue(store.actionErrorMessage?.contains("DH") == true)
        }
        let initial = StartingLineup(slots: slots(away, dhOrder: 1))
        var deleted = away
        deleted.players.removeFirst()
        XCTAssertNotNil(initial.validationMessage(team: deleted, rules: rules))
        var legacySlots = initial.slots
        legacySlots[0].designatedHitterID = nil
        let draft = StartingLineup(slots: legacySlots)
        XCTAssertNil(draft.selectingDH(away.players[3].id))
        let selected = try XCTUnwrap(draft.selectingDH(away.players[3].id, atOwnSlot: true, replacement: away.players[11].id))
        XCTAssertEqual(selected[0].playerID, away.players[11].id)
        XCTAssertEqual(selected[0].position, .secondBase)
        XCTAssertEqual(selected[3].designatedHitterID, away.players[3].id)
    }

    func testScheduledDHSurvivesReorderingLegacySnapshotBackupAndNineBatters() throws {
        let source = GameStore(persistenceURL: nil)
        let away = team("客队", count: 12), home = team("主队", count: 11)
        source.opponentTeams = [away, home]
        let a = slots(away, dhOrder: 9), h = slots(home, dhOrder: 1)
        let id = try XCTUnwrap(source.createObservedGame(awayTeam: away, homeTeam: home, rules: rules,
            awayLineup: a, homeLineup: h, startImmediately: false))
        var legacy = try XCTUnwrap(source.games.first { $0.id == id })
        legacy.lineup[8].designatedHitterID = nil
        legacy.secondaryLineup?[0].designatedHitterID = nil
        XCTAssertEqual(legacy.savedStartingLineup(home: false), a)
        XCTAssertEqual(legacy.savedStartingLineup(home: true), h)
        XCTAssertTrue(source.saveScheduledLineups(id: id, rules: rules, awayLineup: a, homeLineup: h))
        let store = GameStore(persistenceURL: nil)
        try store.restoreBackup(LocalBackup.read(source.exportBackup()))
        store.opponentTeams[0].players.reverse()
        store.opponentTeams[1].players.reverse()
        XCTAssertTrue(store.startScheduledObservedGame(id: id, rules: rules), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.awayDesignatedHitterID, away.players[9].id)
        XCTAssertEqual(store.game.homeDesignatedHitterID, home.players[9].id)
        XCTAssertEqual(store.game.activeAwayPitcherID, away.players[0].id)
        XCTAssertEqual(store.game.activeHomePitcherID, home.players[0].id)
        XCTAssertEqual(store.previousLineup(for: away.id), a)
        XCTAssertEqual(store.previousLineup(for: home.id), h)
        XCTAssertEqual(store.game.awayBattingOrderIDs.count, 9)
        XCTAssertFalse(store.game.awayBattingOrderIDs.contains(away.players[0].id))
        XCTAssertEqual(store.game.startingAssignments(for: away.id, rules: rules), a)
        let first = store.currentBatter.id
        for _ in 0..<8 { XCTAssertTrue(store.applyPlay(.homeRun)) }
        XCTAssertEqual(store.currentBatter.id, away.players[9].id)
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertEqual(store.currentBatter.id, first)
    }
}

extension StartingLineupTests {
    func testPregameSharedProposalSwapsPitcherAndDHButLiveSwapIsUnavailable() throws {
        let store = GameStore(persistenceURL: nil)
        let away = team("客"), home = team("主")
        let id = try XCTUnwrap(store.createObservedGame(awayTeam: away, homeTeam: home, rules: rules,
            awayLineup: slots(away, dhOrder: 4), homeLineup: slots(home, dhOrder: 9)))
        let saved = try XCTUnwrap(store.games.first { $0.id == id })
        let field = try store.preparedScheduleField(saved)
        let remote = LiveLineupDraft(game: field.state, isHomeTeam: false, allowsTwoWayPlayer: false, isPregame: true)
        var edit = remote
        XCTAssertTrue(edit.swapStartingDH(with: away.players[0].id))
        XCTAssertNil(edit.validationMessage)
        let proposal = ScheduleProposal(version: 1, baseline: HistoryLineup(remote), lastPlay: field.lastPlay, lineup: HistoryLineup(edit))
        let wire = try JSONEncoder().encode(proposal)
        let received = try JSONDecoder().decode(ScheduleProposal.self, from: wire)
        XCTAssertNil(received.draft(on: store.game, pregame: false), "A stale pregame swap must not be applied after opening")
        let local = try XCTUnwrap(received.draft(on: store.game, pregame: true))
        XCTAssertTrue(store.saveLineup(local), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.activeAwayPitcherID, away.players[9].id)
        XCTAssertEqual(store.game.awayBattingOrderIDs[3], away.players[0].id)
        XCTAssertEqual(store.activeStoredGame?.lineup[3].designatedHitterID, away.players[0].id)
        XCTAssertNil(store.openingDHMessage(store.game, rules: rules))
        var invalid = store.game
        invalid.awayDesignatedHitterID = nil
        XCTAssertNotNil(store.openingDHMessage(invalid, rules: rules))
        store.recordPitch(.ball)
        var live = store.lineupDraft(forHomeTeam: false)
        XCTAssertFalse(live.swapStartingDH(with: away.players[9].id))
    }

    func testLiveReplacementKeepsTheOtherRoleAndInheritedRunnerLiability() throws {
        let store = GameStore(persistenceURL: nil)
        let away = team("客", count: 12), home = team("主", count: 12)
        let a = slots(away, dhOrder: 1), h = slots(home, dhOrder: 4)
        XCTAssertNotNil(store.createObservedGame(awayTeam: away, homeTeam: home, rules: rules, awayLineup: a, homeLineup: h))
        let original = store.currentPitcher, runner = store.currentBatter
        XCTAssertTrue(store.applyPlay(.single))
        let oldBatting = store.game.batting[runner.id]
        let oldPitching = store.game.pitching[original.id]
        var pitching = store.lineupDraft(forHomeTeam: true)
        XCTAssertTrue(pitching.replace(original.id, with: home.players[11].id))
        XCTAssertTrue(store.saveLineup(pitching), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.homeDesignatedHitterID, home.players[9].id)
        XCTAssertEqual(store.game.homeBattingOrderIDs[3], home.players[9].id)
        XCTAssertEqual(store.game.runnerPitcherIDs?[runner.id], original.id)
        XCTAssertEqual(store.game.pitching[original.id], oldPitching)
        var batting = store.lineupDraft(forHomeTeam: false)
        XCTAssertTrue(batting.replace(runner.id, with: away.players[11].id))
        XCTAssertTrue(store.saveLineup(batting), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.awayDesignatedHitterID, away.players[11].id)
        XCTAssertEqual(store.game.awayBattingOrderIDs[0], away.players[11].id)
        XCTAssertEqual(store.game.activeAwayPitcherID, away.players[0].id)
        XCTAssertEqual(store.game.runnerPitcherIDs?[away.players[11].id], original.id)
        XCTAssertEqual(store.game.batting[runner.id], oldBatting)
        XCTAssertEqual(store.activeStoredGame?.lineup, a)
    }

    func testMovingLivePitcherToFieldPromptsBeforeLosingDH() throws {
        let store = GameStore(persistenceURL: nil)
        let away = team("客"), home = team("主")
        XCTAssertNotNil(store.createObservedGame(awayTeam: away, homeTeam: home, rules: rules,
            awayLineup: slots(away, dhOrder: 4), homeLineup: slots(home, dhOrder: 4)))
        store.recordPitch(.calledStrike)
        let initial = store.game
        let fielder = try XCTUnwrap(store.activeFielders.first { $0.primaryPosition == .shortstop })
        XCTAssertFalse(store.requestLineupChange(.pitcher(fielder)))
        let pending = try XCTUnwrap(store.pendingPitcherChange)
        XCTAssertTrue(pending.cancelsDH)
        XCTAssertEqual(store.game, initial)
        XCTAssertTrue(store.confirmPitcherChange(id: pending.id), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.activeHomePitcherID, fielder.id)
        XCTAssertNil(store.game.homeDesignatedHitterID)
        XCTAssertEqual(store.game.homeBattingOrderIDs[3], home.players[0].id)
        XCTAssertTrue(store.exitedPlayerIDs(forHomeTeam: true).contains(home.players[9].id))
        XCTAssertEqual(Set(store.game.homeBattingOrderIDs), Set(try XCTUnwrap(store.game.homeFieldingPlayerIDs)))
        store.undo()
        XCTAssertEqual(store.game.homeDesignatedHitterID, initial.homeDesignatedHitterID)
    }

    func testTwoWayCanReplaceBattingRoleOnlyAfterOpening() throws {
        let store = GameStore(persistenceURL: nil)
        let away = team("客"), home = team("主")
        let twoWay = GameRules(usesDesignatedHitter: true, allowsTwoWayPlayer: true)
        XCTAssertNotNil(store.createObservedGame(awayTeam: away, homeTeam: home, rules: twoWay))
        let p = try XCTUnwrap(store.game.activeAwayPitcherID)
        var pregame = store.lineupDraft(forHomeTeam: false)
        XCTAssertFalse(pregame.replace(p, with: away.players[9].id, battingOnly: true))
        store.recordPitch(.ball)
        var game = store.lineupDraft(forHomeTeam: false)
        XCTAssertTrue(game.replace(p, with: away.players[9].id, battingOnly: true))
        XCTAssertTrue(store.saveLineup(game), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.currentBatter.id, away.players[9].id)
        XCTAssertEqual(store.game.activeAwayPitcherID, p)
        XCTAssertEqual(store.game.awayDesignatedHitterID, away.players[9].id)
        XCTAssertFalse(store.exitedPlayerIDs(forHomeTeam: false).contains(p))
    }
}

extension StartingLineupTests {
    func testOwnTeamBothSidesImmediateAndScheduledUseChosenNonDefaultDH() throws {
        for isHome in [false, true] {
            for scheduled in [false, true] {
                let store = GameStore(persistenceURL: nil)
                let own = team("本队", count: 12), opponent = team("对手", count: 12)
                store.teams = [own]; store.currentTeam = own; store.opponentTeams = [opponent]
                var ours = slots(own, dhOrder: 4), theirs = slots(opponent, dhOrder: 9)
                ours[3].designatedHitterID = own.players[11].id
                theirs[8].designatedHitterID = opponent.players[10].id
                let id = try XCTUnwrap(store.startNewGame(opponent: opponent, isHome: isHome, rules: rules,
                    lineup: ours, opponentLineup: theirs, startImmediately: !scheduled))
                if scheduled {
                    XCTAssertTrue(store.saveScheduledLineups(id: id, rules: rules,
                        awayLineup: isHome ? theirs : ours, homeLineup: isHome ? ours : theirs))
                    store.opponentTeams[0].players.reverse()
                    XCTAssertTrue(store.startScheduledGame(id: id, rules: rules, lineup: ours))
                }
                XCTAssertEqual(store.activeStoredGame?.lineup, ours)
                XCTAssertEqual(store.activeStoredGame?.secondaryLineup, theirs)
                XCTAssertEqual(store.previousLineup(for: own.id), ours)
                XCTAssertEqual(store.previousLineup(for: opponent.id), theirs)
                XCTAssertEqual((isHome ? store.game.homeBattingOrderIDs : store.game.awayBattingOrderIDs)[3], own.players[11].id)
                XCTAssertEqual((isHome ? store.game.awayBattingOrderIDs : store.game.homeBattingOrderIDs)[8], opponent.players[10].id)
                let snapshot = LiveSnapshot(try XCTUnwrap(store.activeStoredGame))
                let live = try XCTUnwrap((isHome ? snapshot.home : snapshot.away).lineup)
                XCTAssertEqual(live.first { $0.position == "DH" }?.player.id, own.players[11].id.uuidString)
                XCTAssertEqual(live.first { $0.order == nil }?.player.id, own.players[0].id.uuidString)
            }
        }
    }

    func testTwoWayPinchHitterAndRunnerKeepOriginalPitcher() throws {
        for pinchRun in [false, true] {
            let store = GameStore(persistenceURL: nil)
            let away = team("客"), home = team("主")
            let twoWay = GameRules(usesDesignatedHitter: true, allowsTwoWayPlayer: true)
            XCTAssertNotNil(store.createObservedGame(awayTeam: away, homeTeam: home, rules: twoWay))
            if pinchRun {
                XCTAssertTrue(store.applyPlay(.single))
                store.replaceRunner(on: .first, with: away.players[9])
                XCTAssertEqual(store.game.baseRunners[.first]?.id, away.players[9].id)
            } else {
                store.recordPitch(.ball)
                store.replaceCurrentBatter(with: away.players[9])
                XCTAssertEqual(store.currentBatter.id, away.players[9].id)
            }
            XCTAssertEqual(store.game.activeAwayPitcherID, away.players[0].id)
            XCTAssertEqual(store.game.awayDesignatedHitterID, away.players[9].id)
        }
    }
}

extension StartingLineupTests {
    func testRegisteringNewPinchRunnerInSameLineupCommandReplaysAfterHandoff() throws {
        let store = GameStore(persistenceURL: nil)
        let away = team("客队"), home = team("主队")
        store.opponentTeams = [away, home]
        _ = try XCTUnwrap(store.createObservedGame(awayTeam: away, homeTeam: home, rules: rules,
            awayLineup: slots(away, dhOrder: 4), homeLineup: slots(home, dhOrder: 4), startImmediately: true))
        let pitcher = store.currentPitcher.id
        store.recordIntentionalWalk()
        let original = try XCTUnwrap(store.game.baseRunners[.first])
        let late = Player(chineseName: "临场代跑", englishName: "", numbers: [99])
        var draft = store.lineupDraft(forHomeTeam: false)
        XCTAssertTrue(draft.addBenchPlayer(late))
        XCTAssertTrue(draft.replace(original.id, with: late.id))
        XCTAssertTrue(store.saveLineup(draft), store.actionErrorMessage ?? "")
        XCTAssertEqual(store.game.baseRunners[.first]?.id, late.id)
        try BackupGameVersion.validateIncoming(XCTUnwrap(store.activeStoredGame))
        let move = RunnerDecision(player: late, origin: .base(.first), destination: .base(.second))
        let error = PlayAction(kind: .throwingError, legs: [.init(origin: 1, from: 2, to: 4)],
                               route: [2, 5], targetBase: 3, errorPosition: 2)
        XCTAssertTrue(store.recordRunnerEvent(.wildPitch, decisions: [move], followUps: [error], runnerPitch: .ball))
        XCTAssertTrue(store.recordPitch(.ball))
        var packet = try XCTUnwrap(store.activeStoredGame)
        let expected = packet.state.earnedRunHalf
        packet.state.earnedRunHalf = nil
        let restored = try BackupGameVersion.restoringHalf(packet)
        XCTAssertEqual(restored.state.earnedRunHalf, expected)
        XCTAssertEqual(restored.state.awayTeam.players.filter { $0.id == late.id }.count, 1)
        XCTAssertEqual(restored.state.batting[late.id]?.runs, 1)
        XCTAssertEqual(restored.state.pitching[pitcher]?.runs, 1)
        XCTAssertEqual(restored.state.balls, 2)
        XCTAssertEqual(restored.state.homeErrors, 1)
        try BackupGameVersion.validateIncoming(restored)
    }
}
