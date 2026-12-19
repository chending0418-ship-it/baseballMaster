import XCTest
@testable import BaseballMaster

// The generated exchange host compiles this file alongside the existing in-memory
// directory fixtures. It never connects to the live or collaboration servers.
@MainActor final class MatchLabExchangeTests: XCTestCase {
    let games: Set<String> = ["g1", "g3", "g4"]
    let teams: Set<String> = ["club-A", "club-B", "club-C"]

    private func packet(local: String? = "club-B") -> SeasonRecovery {
        SeasonRecovery(version: 1, teams: [.init(source: "B", local: local)],
                       cups: [.init(id: "cup", title: "跨年杯", teamIds: ["A", "B", "C"], gameIds: games.sorted())])
    }

    func testCupAndTeamRestoreNeedsConfirmationAndPreservesLocalAssignments() throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let file = folder.appendingPathComponent("book.json")
        let exchange = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Cross37")
        let bytes = try Data(contentsOf: exchange.appendingPathComponent("android-cups.json"))
        let remote = try JSONDecoder().decode(SeasonRecovery.self, from: bytes)
        XCTAssertEqual(remote, packet())
        let empty = SeasonBook()
        let preview = try remote.preview(book: empty, games: games, locals: teams)
        XCTAssertTrue(preview.ready)
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        let restored = try preview.commit(to: file, games: games, teams: teams)
        XCTAssertEqual(try SeasonBook.load(from: file), restored)
        XCTAssertEqual(restored.teamLinks, ["B": "club-B"])
        XCTAssertEqual(restored.cups, [SeasonCup(id: "cup", name: "跨年杯", members: games.sorted())])
        XCTAssertThrowsError(try preview.commit(to: file, games: games, teams: teams))
        let repeated = try remote.preview(book: restored, games: games, locals: teams)
        XCTAssertEqual(try repeated.commit(to: file, games: games, teams: teams), restored)
        let missing = try remote.preview(book: restored, games: games.subtracting(["g1"]), locals: teams)
        XCTAssertEqual(missing.unavailableGames, ["g1"])
        XCTAssertThrowsError(try missing.commit(to: file, games: games.subtracting(["g1"]), teams: teams))
        let other = try packet(local: "club-C").preview(book: restored, games: games, locals: teams)
        XCTAssertTrue(other.conflicts.contains("B"))
        XCTAssertThrowsError(try other.commit(to: file, games: games, teams: teams))
        let old = SeasonBook(cups: [SeasonCup(id: "other", name: "旧赛会", members: ["g3"])])
        try old.persist(to: file)
        let conflict = try remote.preview(book: old, games: games, locals: teams)
        XCTAssertEqual(conflict.conflicts, ["g3"])
        XCTAssertThrowsError(try conflict.commit(to: file, games: games, teams: teams))
        XCTAssertEqual(try SeasonBook.load(from: file), old)
        try empty.persist(to: file)
        for unmapped in [packet(local: nil), packet(local: "missing")] {
            let review = try unmapped.preview(book: empty, games: games, locals: teams)
            XCTAssertEqual(review.unresolved, ["B"])
            XCTAssertThrowsError(try review.commit(to: file, games: games, teams: teams))
            XCTAssertEqual(try SeasonBook.load(from: file), empty)
            let mapped = try review.commit(to: file, games: games, teams: teams, confirmed: ["B": "club-B"])
            XCTAssertEqual(mapped, restored)
            try empty.persist(to: file)
        }
        let unknown = SeasonRecovery(version: 99, teams: remote.teams, cups: remote.cups)
        XCTAssertThrowsError(try unknown.preview(book: empty, games: games, locals: teams))
        let export = SeasonRecovery(version: 1,
            teams: restored.teamLinks.map { SeasonRecovery.Link(source: $0.key, local: $0.value) },
            cups: restored.cups.map { SeasonRecovery.Competition(id: $0.id, title: $0.name, teamIds: ["A", "B", "C"], gameIds: $0.members) })
        try JSONEncoder().encode(export).write(to: exchange.appendingPathComponent("apple-cups.json"), options: .atomic)
        print("BM_RECOVERY teamLinks=1 cups=1 games=3 stale=blocked conflict=blocked unresolved=confirmed")
    }

    func testScoringRoleRecheckedAtCommitAcrossHandoffAndRevocation() throws {
        let store = GameStore(persistenceURL: nil)
        let lineup = try XCTUnwrap(store.currentTeam).players.prefix(9).enumerated().map {
            LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: FieldPosition.allCases[$0.offset])
        }
        XCTAssertNotNil(store.startNewGame(opponent: store.opponentTeams[0], isHome: false, rules: GameRules(), lineup: lineup))
        let id = try XCTUnwrap(store.activeStoredGame?.id)
        let index = try XCTUnwrap(store.games.firstIndex { $0.id == id })
        let team = UUID(), member = UUID(), epoch = UUID(), lineupEditor = UUID()
        store.games[index].schedulePublication = LocalSchedulePublication(teamID: team)
        let directory = V30DirectoryMemoryStorage()
        let service = V30DirectoryService()
        func install(_ roleName: String = "scorer", _ holder: Bool = true, opening: Bool = true,
                     transferring: Bool = false, stale: Bool = false, revoked: Bool = false, closed: Bool = false) {
            let role = ScheduleRole(transfer: transferring ? .init(id: UUID(), targetName: "另一名记分员") : nil,
                                    canPrepare: true, openingReady: true, openingConfirmed: opening, hasCheckpoint: true,
                                    epoch: 1, role: roleName, scorer: member, lineup: lineupEditor,
                                    scorerName: "记分员", lineupName: "阵容员", active: true, closed: closed, holdsDevice: holder)
            directory.state.teams = revoked ? [] : [
                SharedTeamSummary(id: team, name: "海鹰", revision: 1, role: .admin, memberID: member, accessEpoch: 2)
            ]
            directory.state.recoveryEpoch = epoch
            directory.state.scheduleWriters = [
                SavedScheduleWriter(team: team, game: id, member: member, recovery: epoch, accessEpoch: stale ? 1 : 2, role: role)
            ]
            store.teamSharing = TeamSharingStore(service: service, storage: directory)
            store.teamSharing.loadCachedDirectory()
        }
        func blocked() {
            let snapshot = store.activeStoredGame
            XCTAssertFalse(store.canEditCurrentMatch)
            XCTAssertFalse(store.recordPitch(.ball))
            XCTAssertEqual(store.activeStoredGame, snapshot)
        }
        install("lineup"); blocked()
        install(opening: false); blocked()
        install(transferring: true); blocked()
        install("scorer", false); blocked()
        install(stale: true); blocked()
        install(closed: true); blocked()
        install()
        XCTAssertTrue(store.canEditCurrentMatch)
        install(revoked: true); blocked()
        install()
        XCTAssertTrue(store.recordPitch(.ball))
        XCTAssertEqual(store.game.balls, 1)
        XCTAssertEqual(store.game.historyJournal?.operations.count, 1)
        install("scorer", false); blocked()
        XCTAssertEqual(store.game.historyJournal?.operations.count, 1)
        print("BM_WRITER rejected=lineup,unconfirmed,handoff,otherDevice,stale,closed,revoked committed=1")
    }
}
