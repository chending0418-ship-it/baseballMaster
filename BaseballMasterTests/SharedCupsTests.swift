import XCTest
@testable import BaseballMaster

@MainActor
final class SharedCupsTests: XCTestCase {
    private struct Credential: TeamCredentialStorage {
        let value: String
        func loadOrCreate() throws -> String { value }
    }
    private final class Directory: TeamDirectoryStorage {
        var value = TeamDirectoryState()
        func load() throws -> TeamDirectoryState { value }
        func save(_ state: TeamDirectoryState) throws { value = state }
    }
    private final class Matches: SharedMatchStorage {
        var value = SharedMatchLocalState()
        func load() throws -> SharedMatchLocalState { value }
        func save(_ state: SharedMatchLocalState) throws { value = state }
    }

    private func client() throws -> TeamServiceClient {
        try TeamServiceClient(baseURL: XCTUnwrap(URL(string: "http://127.0.0.1:18788/api/v3")),
                              vault: Credential(value: TeamDeviceKeychain.randomSecret()))
    }

    private func makeGame() throws -> StoredGame {
        let store = GameStore(persistenceURL: nil)
        let lineup = try XCTUnwrap(store.currentTeam).players.prefix(9).enumerated().map {
            LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: FieldPosition.allCases[$0.offset])
        }
        let opponent = try XCTUnwrap(store.opponentTeams.first)
        XCTAssertNotNil(store.startNewGame(opponent: opponent, isHome: false, rules: GameRules(), lineup: lineup))
        XCTAssertTrue(store.recordPitch(.ball))
        return try XCTUnwrap(store.activeStoredGame)
    }

    private func document(_ game: StoredGame, team: UUID, responsible: UUID, deleted: Bool = false) -> SharedMatch {
        SharedMatch(id: UUID(), teamID: team, serverRevision: 1, writerEpoch: 1,
                    writerDeviceID: UUID(), responsibleMemberID: responsible, updatedAt: 1,
                    deleted: deleted, digest: "shared-cup-fixture", accessMode: .closed, accessVersion: 1, viewCode: "fixture",
                    liveEnabled: false, liveCode: nil, liveExpiresAt: nil, canWrite: false, writerActive: false,
                    canManageAccess: false, handoff: nil, payload: game).isolated
    }

    private func store(_ client: TeamServiceClient, team: SharedTeamSummary, matches: [SharedMatch]) -> GameStore {
        let store = GameStore(persistenceURL: nil)
        let directory = Directory(), documents = Matches()
        directory.value.teams = [team]
        documents.value.matches = matches
        documents.value.isolatedCopiesVersion = 1
        store.teamSharing = TeamSharingStore(service: client, storage: directory)
        store.teamSharing.loadCachedDirectory()
        store.sharedMatches = SharedMatchCoordinator(store: store, service: client, storage: documents)
        return store
    }

    func testThreeRolesRequireOwnDocumentAndServerPermission() throws {
        let teamID = UUID(), memberID = UUID()
        let game = try makeGame()
        let responsible = document(game, team: teamID, responsible: memberID)
        let denied = document(game, team: teamID, responsible: memberID)
        let other = document(game, team: teamID, responsible: UUID())
        let assigned = document(game, team: teamID, responsible: memberID)
        let cup = SharedCup(id: UUID(), name: "春季杯", gameIDs: [assigned.id], revision: 4)
        let page = SharedCupPage(teamID: teamID, cups: [cup], addableGameIDs: [responsible.id, other.id])
        try page.validate(for: teamID)
        func scope(_ role: SharedTeamRole) -> SharedCupScope {
            SharedCupScope(team: SharedTeamSummary(id: teamID, name: "红队", revision: 1, role: role, memberID: memberID),
                           page: page, games: [responsible, denied, other, assigned].compactMap(SharedCupGame.init))
        }
        let admin = scope(.admin), scorer = scope(.scorer), member = scope(.member)
        XCTAssertEqual(admin.available, [responsible.id, other.id])
        XCTAssertEqual(scorer.available, [responsible.id])
        XCTAssertTrue(member.available.isEmpty)
        let existing: Set<UUID> = [assigned.id, responsible.id]
        func edit(_ user: SharedCupScope, _ gameIDs: Set<UUID>, name: String = "春季杯", delete: Bool = false) throws -> SharedCupChange {
            try user.change(operationID: UUID(), id: cup.id, name: name, selected: gameIDs, revision: cup.revision, deleted: delete)
        }
        XCTAssertEqual(try edit(scorer, existing).expectedRevision, 4)
        XCTAssertThrowsError(try edit(scorer, [responsible.id]))
        XCTAssertThrowsError(try edit(scorer, [assigned.id, other.id]))
        XCTAssertThrowsError(try edit(scorer, [assigned.id, denied.id]))
        XCTAssertThrowsError(try edit(scorer, existing, name: "改名"))
        XCTAssertThrowsError(try edit(scorer, [], delete: true))
        XCTAssertThrowsError(try edit(member, existing))
        XCTAssertThrowsError(try edit(admin, [denied.id]))
        XCTAssertEqual(try edit(admin, [other.id], name: " 夏季杯 ").name, "夏季杯")
        XCTAssertTrue(try edit(admin, [], delete: true).deleted)
        for user in [admin, scorer, member] {
            let create = { try user.change(operationID: UUID(), id: UUID(), name: "新赛会", selected: [], revision: 0) }
            if user.team.role == .admin { XCTAssertEqual(try create().expectedRevision, 0) }
            else { XCTAssertThrowsError(try create()) }
        }
        XCTAssertThrowsError(try admin.change(operationID: UUID(), id: cup.id, name: cup.name, selected: [], revision: 3))
        XCTAssertThrowsError(try edit(admin, [], name: String(repeating: "⚾", count: 81)))
        XCTAssertTrue(SharedCupChange.validName("家庭赛 👨‍👩‍👦"))
        XCTAssertFalse(SharedCupChange.validName("春季\n杯"))
        XCTAssertThrowsError(try SharedCupPage(teamID: teamID, cups: [cup], addableGameIDs: [assigned.id]).validate(for: teamID))
        XCTAssertThrowsError(try page.validate(for: UUID()))
    }

    func testOnlyAuthorizedOfficialSourcesAreProjectedAndLateRepliesAreDiscarded() throws {
        let team = SharedTeamSummary(id: UUID(), name: "蓝队", revision: 1, role: .admin, memberID: UUID())
        let game = try makeGame()
        var imported = document(game, team: team.id, responsible: team.memberID)
        imported.historySourceID = UUID()
        let wire = document(game, team: team.id, responsible: team.memberID)
        let removed = document(game, team: team.id, responsible: team.memberID, deleted: true)
        let foreign = document(game, team: UUID(), responsible: team.memberID)
        var scheduled = document(game, team: team.id, responsible: team.memberID)
        scheduled.payload?.status = .scheduled
        let matches = [imported, wire, removed, foreign, scheduled]
        let store = try store(client(), team: team, matches: matches)
        let cup = SharedCup(id: UUID(), name: "校际杯", gameIDs: matches.map(\.id) + [UUID()], revision: 1)
        let page = SharedCupPage(teamID: team.id, cups: [cup], addableGameIDs: [])
        let directory = store.teamSharing.sharedCups
        let before = SeasonSnapshot(store)
        let initial = try XCTUnwrap(directory.begin(team.id, write: false))
        XCTAssertNil(directory.begin(team.id, write: false))
        let mutation = try XCTUnwrap(directory.begin(team.id, write: true))
        XCTAssertTrue(directory.finish(team.id, ticket: mutation, page: page))
        XCTAssertFalse(directory.finish(team.id, ticket: initial, page: nil))
        let projected = try XCTUnwrap(store.sharedSeasonCups.first)
        XCTAssertEqual(projected.id, "team:\(team.id.uuidString.lowercased()):\(cup.id.uuidString.lowercased())")
        XCTAssertEqual(projected.name, "球队 · 校际杯")
        XCTAssertEqual(projected.members, [try XCTUnwrap(imported.historySourceID).uuidString.lowercased(),
                                            game.id.uuidString.lowercased()])
        let withCups = SeasonSnapshot(store)
        XCTAssertEqual(withCups.sharedCups, [projected])
        XCTAssertTrue(withCups.canKeepShowing(before))
        XCTAssertFalse(before.canKeepShowing(withCups))
        XCTAssertTrue(try store.loadSeasonBook().cups.isEmpty)
        let late = try XCTUnwrap(directory.begin(team.id, write: false))
        let state = store.teamSharing.state
        var revoked = state
        revoked.teams.removeAll()
        try store.teamSharing.persist(revoked)
        XCTAssertFalse(SeasonSnapshot(store).canKeepShowing(withCups))
        XCTAssertFalse(SeasonSnapshot(store).canKeepShowing(before))
        XCTAssertTrue(store.sharedSeasonCups.isEmpty)
        try store.teamSharing.persist(state)
        XCTAssertFalse(directory.finish(team.id, ticket: late, page: page))
        XCTAssertTrue(store.sharedSeasonCups.isEmpty)
        store.teamSharing.handleCupAuthenticationFailure(TeamServiceError.response(404, "旧版"))
        XCTAssertEqual(store.teamSharing.teams, [team])
        store.teamSharing.handleCupAuthenticationFailure(TeamServiceError.response(401, "授权失效"))
        XCTAssertTrue(store.sharedCupTeams.isEmpty)
    }

    func testTeamCupsOverLocalService() async throws {
        let admin = try client()
        _ = try await admin.enroll(deviceName: "管理设备")
        let id = try await admin.createTeam(name: "赛会共享验证", nickname: "教练", operationID: UUID()).teamID
        func invited(_ role: SharedTeamRole) async throws -> TeamServiceClient {
            let guest = try client(), token = try TeamDeviceKeychain.randomSecret()
            _ = try await guest.enroll(deviceName: role.title)
            _ = try await admin.invite(teamID: id, role: role, token: token, operationID: UUID())
            _ = try await guest.join(token: token, nickname: role.title, operationID: UUID())
            return guest
        }
        let scorer = try await invited(.scorer), member = try await invited(.member)
        var game = try makeGame()
        game.minimumWriterFormat = 2
        game.postgameUploadTeamID = nil
        game.postgameTargetConfigured = nil
        _ = try await scorer.matchCommand(path: "teams/\(id.uuidString.lowercased())/games", method: "POST",
            body: .object(["operationID": .uuid(UUID()), "formatVersion": .number(2), "payload": try .encode(game),
                           "projection": try JSONDecoder().decode(MatchJSON.self, from: LiveSnapshot(game).data())]))
        let documents = try await scorer.matchPage(teamID: id, cursor: 0).games.map(\.isolated)
        let document = try XCTUnwrap(documents.first)
        let teams = try await scorer.teams().teams
        let team = try XCTUnwrap(teams.first)
        let scoring = store(scorer, team: team, matches: documents)
        let create = SharedCupChange(operationID: UUID(), id: UUID(), name: "球队联赛", gameIDs: [], expectedRevision: 0, deleted: false)
        let created = try await admin.updateCup(teamID: id, change: create)
        let repeated = try await admin.updateCup(teamID: id, change: create)
        XCTAssertEqual(repeated, created)
        await scoring.refreshSharedCups()
        let scope = try XCTUnwrap(scoring.sharedCupScope(team))
        let append = try scope.change(operationID: UUID(), id: create.id, name: create.name, selected: [document.id], revision: 1)
        do {
            try await scoring.saveSharedCup(team: team, change: append, confirmedForTeam: false)
            XCTFail("不能在确认前写入")
        } catch { XCTAssertTrue(scoring.sharedSeasonCups.first?.members.isEmpty == true) }
        try await scoring.saveSharedCup(team: team, change: append, confirmedForTeam: true)
        XCTAssertEqual(scoring.sharedSeasonCups.first?.members, [game.id.uuidString.lowercased()])
        let visible = try await member.cups(teamID: id)
        XCTAssertEqual(visible.cups.first?.gameIDs, [document.id])
        XCTAssertTrue(visible.addableGameIDs.isEmpty)
        let renamed = SharedCupChange(operationID: UUID(), id: create.id, name: "球队联赛决赛",
                                      gameIDs: [document.id], expectedRevision: 2, deleted: false)
        do {
            _ = try await member.updateCup(teamID: id, change: renamed)
            XCTFail("普通成员不能写入")
        } catch TeamServiceError.response(403, _) {}
        let revised = try await admin.updateCup(teamID: id, change: renamed)
        XCTAssertEqual(revised.cups.first?.revision, 3)
        let delete = SharedCupChange(operationID: UUID(), id: create.id, name: renamed.name,
                                     gameIDs: [], expectedRevision: 3, deleted: true)
        let result = try await admin.updateCup(teamID: id, change: delete)
        XCTAssertTrue(result.cups.isEmpty)
        XCTAssertEqual(result.addableGameIDs, [document.id])
        await scoring.refreshSharedCups()
        XCTAssertTrue(scoring.sharedSeasonCups.isEmpty)
    }
}
