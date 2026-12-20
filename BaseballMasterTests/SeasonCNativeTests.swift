#if DEBUG
import PDFKit
import XCTest
@testable import BaseballMaster

@MainActor final class SeasonCNativeTests: XCTestCase {
    private func data(_ name: String) -> Data {
        try! Data(contentsOf: Bundle(for: SeasonCNativeTests.self).url(forResource: name, withExtension: "json")!)
    }
    private var seasonCData: Data { data("season") }
    private var seasonCPilot: Data { data("pilot") }
    private var seasonCLegacy: Data { data("legacy") }

    typealias Object = [String: Any]

    private func loaded() throws -> GameStore {
        let store = GameStore(persistenceURL: nil)
        try SeasonCFixture.load(store, data: seasonCData)
        return store
    }
    private func key(_ id: String) -> String { SeasonCFixture.key(id) }

    private func inspect(_ result: SeasonResult, name: String, extra: Object = [:]) throws {
        var values: Object = ["ids": result.ids, "wins": result.wins, "losses": result.losses, "ties": result.ties,
                              "runs": result.runs, "allowed": result.allowed]
        values.merge(extra) { _, new in new }
        let data = try JSONSerialization.data(withJSONObject: values, options: [.sortedKeys])
        print("BM_SEASON \(name) " + String(decoding: data, as: UTF8.self))
    }

    func testSixSharedQueries() throws {
        let pilot = try XCTUnwrap(JSONSerialization.jsonObject(with: seasonCPilot) as? Object)
        let cases = try XCTUnwrap(pilot["statsCases"] as? [Object])
        XCTAssertEqual(cases.count, 6)
        let store = try loaded()
        let snapshot = SeasonSnapshot(store)
        let immutable = store.games
        let current = store.currentTeam
        var input = try XCTUnwrap(JSONSerialization.jsonObject(with: seasonCData) as? Object)
        for test in cases {
            let name = try XCTUnwrap(test["name"] as? String)
            var query = try XCTUnwrap(test["query"] as? Object)
            query.removeValue(forKey: "player")
            input["query"] = query
            let result = try SeasonResult.evaluate(JSONSerialization.data(withJSONObject: input))
            let expected = try XCTUnwrap(test["expected"] as? Object)
            XCTAssertEqual(result.ids, expected["ids"] as? [String])
            let original = try JSONDecoder().decode(SeasonQuery.self, from: JSONSerialization.data(withJSONObject: query))
            var projected = original
            projected.team = original.team.map(key)
            let native = try snapshot.project(SeasonCFixture.book, query: projected).evaluate()
            XCTAssertEqual(native.ids, result.ids.map(key))
            XCTAssertEqual(native.totals.batting, result.totals.batting)
            XCTAssertEqual(native.totals.pitching, result.totals.pitching)
            XCTAssertEqual(native.totals.fielding, result.totals.fielding)
            XCTAssertEqual(native.incomplete, result.incomplete)
            for (field, raw, real) in [("wins", result.wins, native.wins), ("losses", result.losses, native.losses),
                                       ("ties", result.ties, native.ties), ("runs", result.runs, native.runs),
                                       ("allowed", result.allowed, native.allowed)] {
                if let target = expected[field] as? Int { XCTAssertEqual(raw, target) }
                XCTAssertEqual(raw, real)
            }
            var extras = Object()
            if name == "cupB" {
                let person = try XCTUnwrap(result.players.first { $0.id == "B7" })
                XCTAssertEqual(person.average, ".400")
                XCTAssertEqual(native.players.first { $0.id == key("B7") }?.average, person.average)
                XCTAssertEqual(native.totals.average, ".250")
                XCTAssertEqual(native.totals.innings, "12.0")
                XCTAssertEqual(native.totals.fieldingPercentage, ".962")
                extras = ["average": try XCTUnwrap(person.average), "hits": try XCTUnwrap(person.batting["hits"]),
                          "atBats": try XCTUnwrap(person.batting["atBats"])]
            }
            try inspect(result, name: name, extra: extras)
        }
        XCTAssertEqual(store.games, immutable)
        XCTAssertEqual(store.currentTeam, current)
        XCTAssertTrue(store.sharedMatches.state.pending.isEmpty)
    }

    func testTournamentSelectionFollowsTheTeamWithoutChangingTheScoringClub() throws {
        let store = try loaded()
        let scoring = store.currentTeam
        var book = SeasonCFixture.book
        book.cups.append(SeasonCup(id: "other", name: "同城杯", members: [key("g2")]))
        let snapshot = SeasonSnapshot(store)
        let initial = SeasonQuery(team: key("B"), cup: "other", selected: [key("g2")])
        let first = try SeasonScope(snapshot: snapshot, book: book, query: initial)
        XCTAssertEqual(first.teamCups.map(\.name), ["跨年杯", "同城杯"])
        var shared = initial
        shared.chooseTeam(key("A"))
        let alsoInCup = try SeasonScope(snapshot: snapshot, book: book, query: shared, previous: first)
        XCTAssertEqual(alsoInCup.query.cup, "other")
        XCTAssertEqual(alsoInCup.result.ids, [key("g2")])
        let stale = SeasonQuery(team: key("D"), cup: "other", selected: [key("g2")])
        let switched = try SeasonScope(snapshot: snapshot, book: book, query: stale, previous: alsoInCup)
        XCTAssertNil(switched.query.cup)
        XCTAssertNil(switched.query.selected)
        XCTAssertTrue(switched.teamCups.isEmpty)
        XCTAssertEqual(switched.result.ids.count, 2)
        book.cups[1].members = [key("g5"), key("g6")]
        let edited = try SeasonScope(snapshot: snapshot, book: book, query: initial, previous: first)
        XCTAssertNil(edited.query.cup)
        XCTAssertEqual(edited.teamCups.map(\.name), ["跨年杯"])
        XCTAssertEqual(edited.result.ids.count, 3)
        XCTAssertEqual(store.currentTeam, scoring)
    }

    func testInvalidSharedUpdateCannotPreventReopeningTheLastGoodCopy() throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let file = folder.appendingPathComponent("team.sqlite")
        let sample = try loaded()
        var incoming = try XCTUnwrap(sample.games.first(where: { $0.id == SeasonCFixture.uuid("g2") }))
        incoming.sharedTeamID = incoming.ourTeamID
        incoming.sharedGameID = UUID()
        do {
            let receiving = GameStore(persistenceURL: file)
            try receiving.installSharedCopy(incoming)
            var broken = incoming
            broken.state.awayBattingOrderIDs = []
            XCTAssertThrowsError(try receiving.installSharedCopy(broken))
            XCTAssertEqual(receiving.games.first?.state.awayBattingOrderIDs, incoming.state.awayBattingOrderIDs)
        }
        let reopened = GameStore(persistenceURL: file)
        XCTAssertFalse(reopened.requiresDataRecovery)
        XCTAssertEqual(reopened.games.first?.state.awayBattingOrderIDs, incoming.state.awayBattingOrderIDs)
    }

    func testManualPicksStayOnlyWithinTheSameStatisticsFiltersOrBulkSelection() {
        let games = [key("g2")]
        var query = SeasonQuery(team: key("A"), mode: "baseball", selected: games)
        query.chooseMode("baseball")
        query.chooseTeam(key("A"))
        query.choosePeriod(nil, nil)
        XCTAssertEqual(query.selected, games)
        query.chooseMode(nil)
        XCTAssertNil(query.selected)
        query.selected = games
        query.choosePeriod("2026-12-31", "2026-12-31")
        XCTAssertNil(query.selected)
        var grouping = SeasonQuery(selected: games)
        grouping.chooseYear("2027")
        grouping.chooseMode("baseball")
        XCTAssertEqual(grouping.selected, games)
    }

    func testYearSwitchDiscardsManualPicksFromPreviousYear() throws {
        let store = try loaded()
        var query = SeasonQuery(team: key("A"), selected: [key("g2")])
        query.chooseYear("2027")
        XCTAssertNil(query.selected)
        let result = try SeasonScope(snapshot: SeasonSnapshot(store), book: SeasonCFixture.book, query: query).result
        XCTAssertEqual(result.ids, [key("g4")])
        XCTAssertEqual(result.ties, 1)
    }

    func testAssignNewGameKeepsOtherGroupsAndDoesNotMoveGamesImplicitly() throws {
        let store = try loaded()
        let original = store.games
        let cup = SeasonCup(id: "new", name: "秋季杯", members: [])
        var book = SeasonCFixture.book
        try book.save(cup, visible: [], transfer: false)
        try store.saveSeasonBook(book, replacing: store.loadSeasonBook(), snapshot: SeasonSnapshot(store))
        let id = SeasonCFixture.uuid("g2")
        store.assignNewGame(id, toPersonalCup: nil)
        XCTAssertEqual(try store.loadSeasonBook(), book)
        store.assignNewGame(id, toPersonalCup: cup.id)
        store.assignNewGame(id, toPersonalCup: cup.id)
        let saved = try store.loadSeasonBook()
        XCTAssertEqual(saved.cups.last?.members, [key("g2")])
        XCTAssertEqual(saved.cups.first, book.cups.first)
        XCTAssertNil(store.actionErrorMessage)
        store.assignNewGame(SeasonCFixture.uuid("g1"), toPersonalCup: cup.id)
        XCTAssertNotNil(store.actionErrorMessage)
        XCTAssertEqual(try store.loadSeasonBook(), saved)
        store.actionErrorMessage = nil
        store.assignNewGame(id, toPersonalCup: "removed")
        XCTAssertNotNil(store.actionErrorMessage)
        XCTAssertEqual(try store.loadSeasonBook(), saved)
        XCTAssertEqual(store.games, original)
    }

    func testPreparedScopeFollowsCorrectionsMembershipAndRevocation() throws {
        let store = try loaded()
        var book = SeasonCFixture.book
        let query = SeasonQuery(team: key("B"), cup: "cup")
        func scope(_ old: SeasonScope?, _ selection: SeasonQuery) throws -> SeasonScope {
            try SeasonScope(snapshot: SeasonSnapshot(store), book: book, query: selection, previous: old)
        }
        let before = try scope(nil, query)
        XCTAssertEqual(before.summary.runs, 7)
        XCTAssertEqual(before.summary.runsAllowed, 6)
        XCTAssertEqual(before.summary.wins, 1)
        XCTAssertEqual(before.summary.games.count, 2)
        XCTAssertEqual(before.summary.players.first { $0.id == SeasonCFixture.uuid("B7") }?.batting.average, 0.4)
        var single = query
        single.selected = [key("g1")]
        let choice = try scope(before, single)
        XCTAssertTrue(before.input.index === choice.input.index)
        XCTAssertEqual(choice.summary.losses, 1)
        XCTAssertEqual(choice.summary.games.count, 1)
        let i = try XCTUnwrap(store.games.firstIndex { $0.id == SeasonCFixture.uuid("g1") })
        store.games[i].state.homeRunsByInning[0] = 11
        let corrected = try scope(choice, single)
        XCTAssertFalse(corrected.input.index === choice.input.index)
        XCTAssertEqual(corrected.summary.wins, 1)
        XCTAssertEqual(corrected.summary.runs, 11)
        book.cups[0].members = [key("g3")]
        let reduced = try scope(corrected, query)
        XCTAssertFalse(reduced.input.index === corrected.input.index)
        XCTAssertEqual(reduced.result.ids, [key("g3")])
        let shared = try scope(reduced, SeasonQuery(team: key("F")))
        XCTAssertEqual(shared.summary.games.count, 1)
        try store.teamSharing.persist(TeamDirectoryState())
        let revoked = try scope(shared, query)
        XCTAssertFalse(revoked.input.index === shared.input.index)
        XCTAssertFalse(revoked.catalog.teams.contains { $0.id == key("F") })
        XCTAssertFalse(revoked.catalog.matches.contains { $0.source == key("g6") })
    }

    func testPreparedQueriesEqualFullResults() throws {
        let store = try loaded()
        let input = SeasonSnapshot(store).project(SeasonCFixture.book, query: SeasonQuery())
        let prepared = try input.prepared()
        let queries = [
            SeasonQuery(summaryOnly: true), SeasonQuery(team: key("B"), summaryOnly: true),
            SeasonQuery(team: key("A"), cup: "cup"), SeasonQuery(team: key("B"), cup: "cup", selected: []),
            SeasonQuery(team: key("B"), cup: "cup", from: "2026-12-30", to: "2026-12-30"),
            SeasonQuery(team: key("B"), cup: "cup", detailPlayer: key("B7")),
            SeasonQuery(team: key("C"), mode: "baseball"), SeasonQuery(team: key("G"))
        ]
        for query in queries {
            XCTAssertEqual(try prepared.evaluate(query), try input.evaluate(query))
        }
        var revised = prepared
        revised.cups.removeAll()
        XCTAssertNil(revised.index)
        XCTAssertTrue(try revised.evaluate(SeasonQuery(team: key("B"), cup: "cup")).ids.isEmpty)
        // Alternate orders in one process, after the parity checks have warmed both paths.
        func elapsed(_ request: SeasonRequest) throws -> Double {
            let start = ProcessInfo.processInfo.systemUptime
            for query in queries { _ = try request.evaluate(query) }
            return (ProcessInfo.processInfo.systemUptime - start) * 1000 / Double(queries.count)
        }
        var full = [Double](), cached = [Double]()
        for n in 0..<4 {
            if n.isMultiple(of: 2) { full.append(try elapsed(input)); cached.append(try elapsed(prepared)) }
            else { cached.append(try elapsed(prepared)); full.append(try elapsed(input)) }
        }
        print("BM_SEASON_BENCH games=\(input.games.count) filters=\(queries.count) full_ms=\(full) prepared_ms=\(cached)")
    }

    func testConcurrentBookEditsAndRevokedAccessCannotOverwriteNewerState() throws {
        let store = try loaded()
        let snapshot = SeasonSnapshot(store)
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".json")
        defer { try? FileManager.default.removeItem(at: url) }
        let original = SeasonCFixture.book
        try original.persist(to: url)
        var first = original
        first.cups[0].name = "第一窗口"
        try first.persist(to: url, replacing: original, snapshot: snapshot, in: store)
        var second = original
        second.cups[0].members.removeAll()
        XCTAssertThrowsError(try second.persist(to: url, replacing: original, snapshot: snapshot, in: store))
        try store.teamSharing.persist(TeamDirectoryState())
        XCTAssertThrowsError(try second.persist(to: url, replacing: first, snapshot: snapshot, in: store))
        XCTAssertEqual(try SeasonBook.load(from: url), first)
    }

    func testAnalysisRejectsChangedPlayerLineEvenIfScoreAndSourceAreUnchanged() throws {
        let store = try loaded()
        let query = SeasonQuery(team: key("B"), cup: "cup")
        let book = SeasonCFixture.book
        let before = try SeasonScope(snapshot: SeasonSnapshot(store), book: book, query: query)
        XCTAssertEqual(try before.report.analysisSource(snapshot: before.snapshot, book: book).input.games.count, 2)
        let game = try XCTUnwrap(store.games.firstIndex { $0.id == SeasonCFixture.uuid("g1") })
        store.games[game].state.batting[SeasonCFixture.uuid("B7")]?.hits += 1
        let after = SeasonSnapshot(store)
        let revised = try SeasonScope(snapshot: after, book: book, query: query, previous: before)
        XCTAssertEqual(revised.result.runs, before.result.runs)
        XCTAssertNotEqual(revised.result.players, before.result.players)
        XCTAssertThrowsError(try before.report.analysisSource(snapshot: after, book: book))
        XCTAssertEqual(try revised.report.analysisSource(snapshot: after, book: book).input.games.count, 2)
    }

    func testLegacy35() throws {
        let fixture = try XCTUnwrap(JSONSerialization.jsonObject(with: seasonCLegacy) as? Object)
        let source = try XCTUnwrap(fixture["request"] as? Object)
        let expected = try XCTUnwrap(fixture["expected"] as? Object)
        let result = try SeasonResult.evaluate(JSONSerialization.data(withJSONObject: source))
        let totals = ["batting": result.totals.batting, "pitching": result.totals.pitching, "fielding": result.totals.fielding]
        var count = 0
        for (category, line) in totals {
            let prior = try XCTUnwrap(expected[category] as? [String: Int])
            XCTAssertEqual(line, prior)
            count += prior.count
        }
        for (name, actual) in ["games": result.ids.count, "wins": result.wins, "losses": result.losses,
                               "ties": result.ties, "runs": result.runs, "runsAllowed": result.allowed] {
            XCTAssertEqual(actual, expected[name] as? Int)
            count += 1
        }
        XCTAssertEqual(count, 35)
        try inspect(result, name: "legacy", extra: ["totals": totals])
    }

    func testPlayerPointsAndPDFUseCurrentSources() throws {
        let store = try loaded()
        let request = SeasonSnapshot(store).project(SeasonCFixture.book, query: SeasonQuery(team: key("B"), cup: "cup"))
        for (selection, average) in [(nil as [String]?, ".400"), ([key("g1")], ".500")] {
            var query = request.query
            query.selected = selection
            let result = try request.evaluate(query)
            let source = try SeasonReport(query: query, result: result).analysisSource(snapshot: SeasonSnapshot(store), book: SeasonCFixture.book)
            XCTAssertEqual(source.input.games.count, result.ids.count)
            XCTAssertEqual(source.input.scope, .filtered)
            let person = try XCTUnwrap(result.players.first { $0.id == key("B7") })
            let report = SeasonReport(query: query, result: result, player: person)
            XCTAssertEqual(report.sources, result.ids)
            XCTAssertEqual(report.matches.map(\.source), result.ids)
            XCTAssertEqual(person.average, average)
            XCTAssertEqual(person.lines?.compactMap(\.source), result.ids)
            XCTAssertTrue(report.analysis.joined().contains(average))
            XCTAssertEqual(report.contacts.count, person.points?.count)
            XCTAssertFalse(report.contacts.isEmpty)
            XCTAssertTrue(report.contacts.allSatisfy { mark in result.ids.contains { mark.id.hasPrefix($0) } })
            let text = try XCTUnwrap(PDFDocument(data: report.pdf())?.string)
            XCTAssertTrue(text.contains(average))
            XCTAssertTrue(text.contains("2026-12-30"))
            XCTAssertEqual(text.contains("2026-12-31"), selection == nil)
        }
        XCTAssertTrue(try request.evaluate(SeasonQuery(team: key("B"), cup: "cup", selected: [])).ids.isEmpty)
        XCTAssertTrue(try request.evaluate(SeasonQuery(team: key("G"))).ids.isEmpty)
    }

    func testContactsKeepRecordedTypesAndOutcomesOnlyForExactEvents() throws {
        let store = try loaded()
        func report(_ selections: [String]? = nil) throws -> SeasonReport {
            let query = SeasonQuery(team: key("B"), cup: "cup", selected: selections, detailPlayer: key("B7"))
            let snapshot = SeasonSnapshot(store)
            let input = snapshot.project(SeasonCFixture.book, query: query)
            let value = try input.evaluate()
            let player = try XCTUnwrap(value.players.first { $0.id == key("B7") })
            return SeasonReport(query: query, result: value, player: player,
                                contactDetails: snapshot.contactDetails(result: value, player: player, input: input))
        }
        let full = try report()
        XCTAssertEqual(full.contacts.map(\.observation.type), [.line, .ground, .hardGround, .ground, .fly])
        XCTAssertEqual(full.contacts.compactMap(\.outcome), [.single, .groundOut, .double, .groundOut, .flyOut])
        let filtered = try report([key("g3")])
        XCTAssertEqual(filtered.contacts.map(\.observation.type), [.hardGround, .ground, .fly])
        XCTAssertTrue(filtered.contacts.allSatisfy { $0.id.hasPrefix(key("g3")) })
        XCTAssertTrue(filtered.contactDetails.keys.allSatisfy { $0.source == key("g3") })

        // A new observation with the same label must follow the scorer's type.
        // Another hitter at the same coordinate must not be mistaken for this hitter.
        let index = try XCTUnwrap(store.games.firstIndex { $0.id == SeasonCFixture.uuid("g1") })
        var events = try XCTUnwrap(store.games[index].state.scoringEvents)
        var other = events[0]
        other.primaryPlayerID = SeasonCFixture.uuid("B9")
        events.append(other)
        events[0].battedBall?.type = .popup
        store.games[index].state.scoringEvents = events
        XCTAssertEqual(try report().contacts.first?.observation.type, .popup)
        events[0].battedBall?.type = .unknown
        events[0].resolvedOutcome = nil
        store.games[index].state.scoringEvents = events
        let unknown = try XCTUnwrap(report().contacts.first)
        XCTAssertEqual(unknown.observation.type, .unknown)
        XCTAssertNil(unknown.outcome)
        events.append(events[1])
        store.games[index].state.scoringEvents = events
        let ambiguous = try report([key("g1")])
        XCTAssertTrue(ambiguous.contacts.allSatisfy { $0.observation.type == .unknown && $0.outcome == nil })
    }

    func testSummaryFetchesOnlyTheSelectedPlayersDetails() throws {
        let store = try loaded()
        let query = SeasonQuery(team: key("B"), cup: "cup", summaryOnly: true)
        let request = SeasonSnapshot(store).project(SeasonCFixture.book, query: query)
        let summary = try request.evaluate()
        XCTAssertTrue(summary.players.allSatisfy { ($0.lines ?? []).isEmpty && ($0.points ?? []).isEmpty })
        let detail = try request.evaluate(SeasonQuery(team: key("B"), cup: "cup", detailPlayer: key("B7")))
        XCTAssertEqual(summary.ids, detail.ids)
        XCTAssertEqual(summary.players.compactMap(\.id), detail.players.compactMap(\.id))
        XCTAssertEqual(summary.totals.batting, detail.totals.batting)
        XCTAssertTrue(detail.players.filter { $0.id != key("B7") }.allSatisfy { ($0.lines ?? []).isEmpty && ($0.points ?? []).isEmpty })
        let player = try XCTUnwrap(detail.players.first { $0.id == key("B7") })
        XCTAssertEqual(player.lines?.count, 2)
        XCTAssertFalse((player.points ?? []).isEmpty)
    }

    func testSharedVisibilityAndMissingDetails() throws {
        let store = try loaded()
        var draft = try XCTUnwrap(store.sharedMatches.state.matches.first?.officialGame)
        draft.state.awayRunsByInning[0] = 99
        store.games.append(draft)
        let selection = SeasonQuery(team: key("F"))
        let visible = try SeasonSnapshot(store).project(SeasonCFixture.book, query: selection).evaluate()
        XCTAssertEqual(visible.ids, [key("g6")])
        XCTAssertEqual(visible.runs, 1)
        XCTAssertEqual(visible.incomplete, 1)
        XCTAssertNil(visible.totals.average)
        XCTAssertTrue(visible.totals.batting.isEmpty)
        XCTAssertTrue(visible.players.isEmpty)
        try store.teamSharing.persist(TeamDirectoryState())
        let revoked = try SeasonSnapshot(store).project(SeasonCFixture.book, query: selection).evaluate()
        XCTAssertTrue(revoked.ids.isEmpty)
        XCTAssertFalse(revoked.teams.contains { $0.id == key("F") })
        XCTAssertNil(revoked.totals.innings)
    }

    func testSharedObservationKeepsBothParticipantsAndDeduplicatesItsLocalOriginal() throws {
        struct Documents: SharedMatchStorage {
            let value: SharedMatchLocalState
            func load() throws -> SharedMatchLocalState { value }
            func save(_ state: SharedMatchLocalState) throws {}
        }
        let store = try loaded()
        let original = try XCTUnwrap(store.games.first { $0.id == SeasonCFixture.uuid("g3") })
        XCTAssertTrue(original.isObservation)
        var documents = store.sharedMatches.state
        var archived = original
        archived.id = documents.matches[0].id
        documents.matches[0].historySourceID = original.id
        documents.matches[0].payload = archived
        documents.matches[0].playerLinks = [.init(sourceID: SeasonCFixture.uuid("B7"), targetID: UUID())]
        store.sharedMatches = SharedMatchCoordinator(store: store, service: store.sharedMatches.service,
                                                     storage: Documents(value: documents))
        let query = SeasonQuery(team: key("B"), cup: "cup", detailPlayer: key("B7"))
        let book = SeasonCFixture.book
        let withOriginal = try SeasonSnapshot(store).project(book, query: query).prepared().evaluate()
        XCTAssertEqual(withOriginal.ids, [key("g1"), key("g3")])
        XCTAssertEqual(withOriginal.runs, 7)
        store.games.removeAll { $0.id == original.id }
        let snapshot = SeasonSnapshot(store)
        let request = try snapshot.project(book, query: query).prepared()
        let onlyArchive = try request.evaluate()
        XCTAssertEqual(onlyArchive.ids, withOriginal.ids)
        XCTAssertEqual(onlyArchive.players, withOriginal.players)
        let player = try XCTUnwrap(onlyArchive.players.first { $0.id == key("B7") })
        XCTAssertEqual(snapshot.contactDetails(result: onlyArchive, player: player, input: request).count, 5)
        XCTAssertTrue(try request.evaluate(SeasonQuery(team: key("F"))).ids.isEmpty)
        XCTAssertTrue(try request.evaluate(SeasonQuery(team: key("C"))).ids.contains(key("g3")))
        try store.teamSharing.persist(TeamDirectoryState())
        let revoked = try SeasonSnapshot(store).project(book, query: query).prepared().evaluate()
        XCTAssertEqual(revoked.ids, [key("g1")])
    }

    func testFinishedCupAfterPinchRunErrorAndMissedPitchingChange() throws {
        func side(_ label: String) -> (Team, [LineupAssignment]) {
            let players = (1...10).map { n in
                Player(name: label + String(n), number: n, primaryPosition: n == 10 ? .pitcher : FieldPosition.allCases[n - 1])
            }
            let order = players.prefix(9).enumerated().map { offset, player in
                LineupAssignment(playerID: player.id, battingOrder: offset + 1, position: player.primaryPosition)
            }
            return (Team(name: label, shortName: label, city: "", players: players), order)
        }
        let store = GameStore(persistenceURL: nil)
        let (away, visitors) = side("东岸")
        let (home, hosts) = side("西岸")
        store.teams = [away]
        store.currentTeam = away
        store.opponentTeams = [home]
        let id = try XCTUnwrap(store.startNewGame(opponent: home, isHome: false, rules: GameRules(),
                                                 lineup: visitors, opponentLineup: hosts))
        let starter = store.currentPitcher
        let hitter = store.currentBatter
        let shortstop = try XCTUnwrap(store.activeFielders.first { $0.primaryPosition == .shortstop })
        XCTAssertTrue(store.applyPlay(.single))
        let runner = try XCTUnwrap(store.battingBenchPlayers.first)
        store.replaceRunner(on: .first, with: runner)
        XCTAssertEqual(store.game.baseRunners[.first]?.id, runner.id)
        let relief = try XCTUnwrap(store.fieldingBenchPlayers.first)
        XCTAssertEqual(runner.numberText, relief.numberText)
        XCTAssertNotEqual(runner.id, relief.id)

        let before = store.game
        let index = try XCTUnwrap(before.historyJournal?.operations.count)
        store.recordPitch(.ball)
        let correction = try XCTUnwrap(store.game.historyJournal?.operations.count)
        let secondHitter = store.currentBatter
        XCTAssertTrue(store.applyPlay(.single))
        XCTAssertTrue(store.applyPlay(.homeRun))
        XCTAssertEqual(store.game.batting[secondHitter.id]?.hits, 1)
        var draft = try store.makeCorrectionDraft()
        guard case .play(.single, _, let moves, _) = draft.journal.operations[correction].command else {
            return XCTFail("Expected the second hit to be the corrected play")
        }
        draft.journal.operations[correction].command = .play(.error, .error(at: .shortstop), moves, nil)
        draft.journal.operations[correction].edited = true
        draft.reason = "补记换投并把第二支安打改为游击手失误"
        draft.journal.operations.insert(HistoryOperation(command: .pitcher(relief.id), before: before, inserted: true), at: index)
        XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? "")
        store.finishGame()
        let complete = store.previewCorrection(try store.makeCorrectionDraft(), captureStates: false)
        XCTAssertNil(complete.conflict)
        XCTAssertEqual(complete.game.awayScore, 3)
        XCTAssertEqual(complete.game.pitching[starter.id]?.runs, 1)
        XCTAssertEqual(complete.game.pitching[relief.id]?.runs, 2)
        XCTAssertEqual(complete.game.fielding[shortstop.id]?.errors, 1)
        XCTAssertEqual(complete.game.batting[runner.id]?.runs, 1)

        let saved = try XCTUnwrap(store.games.first { $0.id == id })
        let source = (saved.historySourceID ?? saved.id).uuidString.lowercased()
        let book = SeasonBook(cups: [SeasonCup(id: "test", name: "两岸杯", members: [source])])
        let snapshot = SeasonSnapshot(store)
        func result(_ team: Team) throws -> SeasonResult {
            try snapshot.project(book, query: SeasonQuery(team: team.id.uuidString.lowercased(), cup: "test")).evaluate()
        }
        let offense = try result(away)
        let defense = try result(home)
        XCTAssertEqual(offense.ids, [source])
        XCTAssertEqual(defense.ids, [source])
        XCTAssertEqual(offense.runs, 3)
        XCTAssertEqual(defense.allowed, 3)
        XCTAssertEqual(offense.wins, 1)
        XCTAssertEqual(defense.losses, 1)
        func player(_ p: Player, in team: SeasonResult) throws -> SeasonFigures {
            try XCTUnwrap(team.players.first { $0.id == p.id.uuidString.lowercased() })
        }
        XCTAssertEqual(try player(hitter, in: offense).batting["hits"], 1)
        XCTAssertEqual(try player(secondHitter, in: offense).batting["hits"], 0)
        XCTAssertEqual(offense.totals.batting["hits"], 2)
        XCTAssertEqual(try player(shortstop, in: defense).fielding["errors"], 1)
        XCTAssertEqual(try player(starter, in: defense).pitching["runs"], 1)
        let substitute = try player(runner, in: offense)
        let pitcher = try player(relief, in: defense)
        XCTAssertEqual(substitute.batting["runs"], 1)
        XCTAssertEqual(pitcher.pitching["runs"], 2)
        XCTAssertFalse(offense.players.contains { $0.id == relief.id.uuidString.lowercased() })
        XCTAssertFalse(defense.players.contains { $0.id == runner.id.uuidString.lowercased() })
        for (team, data, person, other) in [(away, offense, substitute, relief), (home, defense, pitcher, runner)] {
            let report = SeasonReport(query: SeasonQuery(team: team.id.uuidString.lowercased(), cup: "test"), result: data, player: person)
            XCTAssertEqual(report.sources, [source])
            let name = try XCTUnwrap(person.name)
            XCTAssertTrue(report.title.contains(name))
            let pdf = report.pdf()
            let attachment = XCTAttachment(data: pdf, uniformTypeIdentifier: "com.adobe.pdf")
            attachment.name = name + ".pdf"
            attachment.lifetime = .keepAlways
            add(attachment)
            let raw = try XCTUnwrap(PDFDocument(data: pdf)?.string)
            // PDFKit can insert spaces between CJK glyphs and the adjacent number.
            let text = raw.precomposedStringWithCompatibilityMapping.filter { !$0.isWhitespace }
            XCTAssertTrue(text.contains(name), String(raw.prefix(180)))
            XCTAssertTrue(text.contains("两岸杯"))
            XCTAssertFalse(text.contains(other.name))
        }
    }

    func testScheduleAndCorrectionInvalidateResults() throws {
        let store = try loaded()
        var book = SeasonCFixture.book
        let query = SeasonQuery(team: key("B"), cup: "cup")
        func run() throws -> SeasonResult { try SeasonSnapshot(store).project(book, query: query).evaluate() }
        let index = try XCTUnwrap(store.games.firstIndex { $0.id == SeasonCFixture.uuid("g2") })
        store.games[index].status = .scheduled
        store.games[index].scheduledAt = Date(timeIntervalSince1970: 1_798_764_200)
        store.games[index].playedTimeZoneID = "America/Los_Angeles"
        book.cups[0].members.append(key("g2"))
        let planned = try run()
        XCTAssertEqual(planned.selectedIds.count, 3)
        XCTAssertEqual(planned.ids.count, 2)
        XCTAssertEqual(planned.excluded.first?.reason, "scheduled")
        let day = try XCTUnwrap(planned.matches.first { $0.source == key("g2") }?.date)
        store.games[index].status = .completed
        let completed = try run()
        XCTAssertEqual(completed.ids.count, 3)
        XCTAssertNotEqual(completed.matches.first { $0.source == key("g2") }?.date, day)
        store.games[index].state.homeRunsByInning[0] = 8
        XCTAssertEqual(try run().losses, 2)
        store.games[index].playedTimeZoneID = "Unknown/Zone"
        XCTAssertNil(try run().matches.first { $0.source == key("g2") }?.date)
        store.games[index].state.awayTeam.name = "海鹰新版"
        XCTAssertEqual(try run().ids.count, 3)
    }

    func testCoachPitchDoesNotContributeLegacyPitcherCountsToMixedSeason() throws {
        let store = try loaded()
        let index = try XCTUnwrap(store.games.firstIndex { $0.id == SeasonCFixture.uuid("g1") })
        store.games[index].rules.mode = .coachPitch
        let query = SeasonQuery(team: key("B"), cup: "cup")
        let all = try SeasonScope(snapshot: SeasonSnapshot(store), book: SeasonCFixture.book, query: query)
        XCTAssertEqual(all.summary.games.count, 2)
        XCTAssertEqual(all.summary.pitching.pitches, 78)
        let coach = try all.input.evaluate(SeasonQuery(team: key("B"), cup: "cup", mode: "coachPitch"))
        XCTAssertEqual(coach.ids, [key("g1")])
        XCTAssertEqual(coach.incomplete, 0)
        XCTAssertTrue(coach.totals.pitching.isEmpty)
        XCTAssertTrue(coach.players.allSatisfy { $0.pitching.isEmpty })
        XCTAssertFalse(coach.totals.fielding.isEmpty)
        XCTAssertFalse(coach.totals.batting.isEmpty)
        XCTAssertEqual(store.games[index].state.pitching[SeasonCFixture.uuid("B18")]?.pitches, 98)
    }

    func testBookTransferCancellationRestartAndUndo() throws {
        let store = try loaded()
        let games = store.games
        let visible = Set(games.map { $0.id.uuidString.lowercased() })
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".json")
        defer { try? FileManager.default.removeItem(at: url) }
        var book = SeasonCFixture.book
        let second = SeasonCup(id: "winter", name: "冬季赛", members: [key("g1"), key("g2")])
        XCTAssertEqual(book.conflicts(second).first?.members, [key("g1")])
        XCTAssertThrowsError(try book.save(second, visible: visible, transfer: false))
        XCTAssertEqual(book, SeasonCFixture.book)
        try book.save(second, visible: visible, transfer: true)
        XCTAssertFalse(book.cups[0].members.contains(key("g1")))
        var changed = second
        changed.name = "邀请赛"
        changed.members = [key("g2")]
        try book.save(changed, visible: visible, transfer: false)
        try book.persist(to: url)
        XCTAssertEqual(try SeasonBook.load(from: url), book)
        book.cups.removeAll { $0.id == second.id }
        let snapshot = SeasonSnapshot(store)
        let selection = SeasonQuery(team: key("B"))
        book.teamLinks[key("G")] = key("B")
        XCTAssertEqual(try snapshot.project(book, query: SeasonQuery(team: key("G"))).evaluate().ids.count, 3)
        book.teamLinks = [:]
        XCTAssertTrue(try snapshot.project(book, query: SeasonQuery(team: key("G"))).evaluate().ids.isEmpty)
        book.teamLinks[key("A")] = key("B")
        XCTAssertThrowsError(try snapshot.project(book, query: selection).evaluate())
        book.teamLinks = [:]
        book.playerLinks = [SeasonPlayerLink(team: key("B"), from: key("B36"), to: key("B2"))]
        let joined = try snapshot.project(book, query: selection).evaluate()
        XCTAssertEqual(joined.players.first { $0.id == key("B2") }?.games, 2)
        book.playerLinks = []
        XCTAssertEqual(try snapshot.project(book, query: selection).evaluate().players.first { $0.id == key("B2") }?.games, 1)
        XCTAssertEqual(games, store.games)
    }
}

#endif
