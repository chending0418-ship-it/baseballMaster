// Opt in with scripts/validation/kmp-apple.py. The runner embeds pilot.json
// into a throwaway copy of the regular test host, never into a shipped build.
import XCTest
@testable import BaseballMaster

@MainActor
final class KMPAppleTests: XCTestCase {
    private typealias Object = [String: Any]

    private func fixture() throws -> Object {
        let bytes = try XCTUnwrap(Data(base64Encoded: kmpPilotFixtureBase64))
        return try XCTUnwrap(JSONSerialization.jsonObject(with: bytes) as? Object)
    }

    private func json(_ value: Any) throws -> String {
        String(decoding: try JSONSerialization.data(withJSONObject: value, options: [.sortedKeys]), as: UTF8.self)
    }

    @discardableResult
    private func check(_ adapter: KMPAppleAdapter, _ input: Object, _ expected: Object) throws -> Object {
        let bytes = Data(adapter.evaluate(try json(input)).utf8)
        let actual = try XCTUnwrap(JSONSerialization.jsonObject(with: bytes) as? Object)
        XCTAssertEqual(try json(actual), try json(["ok": true, "result": expected]))
        return try XCTUnwrap(actual["result"] as? Object)
    }

    // Deliberately create native snapshots independently from the JSON reference.
    // 00:30 Shanghai is still the preceding UTC date.
    private func fourGames() throws -> ([StoredGame], KMPAppleAdapter.Identities) {
        var ids = KMPAppleAdapter.Identities()
        let b7 = Player(name: "合成球员", number: 7, primaryPosition: .shortstop)
        ids.players[b7.id] = "B7"
        func team(_ key: String, _ players: [Player] = []) -> Team {
            let team = Team(name: key, shortName: key, city: "", players: players)
            ids.teams[team.id] = key
            return team
        }
        let a = team("A"), b = team("B", [b7]), c = team("C")
        func make(_ key: String, _ day: String, _ away: Team, _ awayRuns: Int,
                  _ home: Team, _ homeRuns: Int, atBats: Int? = nil, inCup: Bool = true) throws -> StoredGame {
            let date = try XCTUnwrap(ISO8601DateFormatter().date(from: day + "T00:30:00+08:00"))
            let observation = away.id != a.id && home.id != a.id
            var state = GameState(homeTeam: home, awayTeam: away)
            state.awayRunsByInning[0] = awayRuns
            state.homeRunsByInning[0] = homeRuns
            state.isFinal = true
            if let ab = atBats {
                state.batting[b7.id] = BattingLine(plateAppearances: ab, atBats: ab, hits: 1)
            }
            let stored = StoredGame(createdAt: date, updatedAt: date, startedAt: date, playedAt: date,
                                    playedTimeZoneID: "Asia/Shanghai", seasonID: String(day.prefix(4)),
                                    ourTeamID: observation ? nil : a.id,
                                    opponentTeamID: observation ? nil : (home.id == a.id ? away.id : home.id),
                                    isHome: home.id == a.id, isSpectator: observation, rules: GameRules(),
                                    lineup: [], status: .completed, state: state)
            ids.games[stored.id] = key
            if inCup { ids.cups[stored.id] = "cup" }
            return stored
        }
        let games = try [
            make("g1", "2026-12-30", a, 5, b, 3, atBats: 2),
            make("g2", "2026-12-30", b, 2, a, 0, inCup: false),
            make("g3", "2026-12-31", b, 4, c, 1, atBats: 3),
            make("g4", "2027-01-02", c, 2, a, 2)
        ]
        return (games, ids)
    }

    func testNativeStats() throws {
        let bridge = KMPAppleAdapter(), sample = try fixture()
        let (games, ids) = try fourGames()
        let rows = try games.map { try KMPAppleAdapter.fact($0, ids: ids) }
        let stats = try XCTUnwrap(sample["stats"] as? Object)
        XCTAssertEqual(try json(rows), try json(XCTUnwrap(stats["games"])))
        let cases = try XCTUnwrap(sample["statsCases"] as? [Object])
        XCTAssertGreaterThanOrEqual(cases.count, 6)
        for item in cases {
            let query = try XCTUnwrap(item["query"] as? Object)
            let expected = try XCTUnwrap(item["expected"] as? Object)
            let actual = try check(bridge, ["kind": "stats", "version": 1, "games": rows, "query": query], expected)
            print("KMP_APPLE stats \(try XCTUnwrap(item["name"] as? String)) \(try json(actual))")
        }
        var invalid = games[0]
        invalid.playedTimeZoneID = "invalid"
        XCTAssertThrowsError(try KMPAppleAdapter.fact(invalid, ids: ids))
        XCTAssertThrowsError(try KMPAppleAdapter.fact(games[0], ids: .init()))
    }

    func testNativeC02() throws {
        let sample = try fixture()
        let store = GameStore(persistenceURL: nil)
        XCTAssertFalse(store.liveBroadcasts.isEnabled)
        let team = try XCTUnwrap(store.currentTeam)
        let lineup = team.players.prefix(9).enumerated().map {
            LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1,
                             position: FieldPosition.allCases[$0.offset])
        }
        XCTAssertNotNil(store.startNewGame(opponent: try XCTUnwrap(store.opponentTeams.first),
                                          isHome: false, rules: GameRules(), lineup: lineup))
        for _ in 0..<3 { store.recordIntentionalWalk() }
        for _ in 0..<3 { XCTAssertTrue(store.recordPitch(.ball)) }

        let initial = store.game, hitter = initial.currentBatter.id, pitcher = initial.currentPitcher.id
        var players: [UUID: String] = [hitter: "H"]
        for base in Base.allCases { players[try XCTUnwrap(initial.baseRunners[base]).id] = "R\(base.rawValue)" }
        let start = try KMPAppleAdapter.start(initial, players: players)
        var operations = [Object](), steps = [Object]()
        func capture(_ operation: Object) throws {
            operations.append(operation)
            let game = store.game
            let runnerIDs = try Base.allCases.reversed().map { try XCTUnwrap(initial.baseRunners[$0]).id }
            let scored = runnerIDs.filter { (game.batting[$0]?.runs ?? 0) > (initial.batting[$0]?.runs ?? 0) }
            let bases: [Any] = try Base.allCases.map { base -> Any in
                guard let runner = game.baseRunners[base] else { return NSNull() }
                return try XCTUnwrap(players[runner.id])
            }
            let pitch = try XCTUnwrap(game.pitching[pitcher]), batting = try XCTUnwrap(game.batting[hitter])
            let step: Object = [
                "id": try XCTUnwrap(operation["id"]), "bases": bases, "scored": scored.compactMap { players[$0] },
                "balls": game.balls, "strikes": game.strikes, "runs": game.awayScore - initial.awayScore,
                "pitches": pitch.pitches - (initial.pitching[pitcher]?.pitches ?? 0),
                "plateAppearances": batting.plateAppearances, "walks": batting.walks, "rbi": batting.runsBattedIn,
                "wp": pitch.wildPitches, "pb": game.reportFielding.values.compactMap(\.passedBalls).reduce(0, +)
            ]
            steps.append(step)
        }
        XCTAssertTrue(store.recordPitch(.ball, playRuling: PitchRulingCase.fourthBallWP.ruling(advances: [2, 4])))
        let first = try XCTUnwrap(store.game.historyJournal?.operations.last)
        try capture(KMPAppleAdapter.pitch(first, id: "p1"))

        var correction = try store.makeCorrectionDraft()
        let last = try XCTUnwrap(correction.journal.operations.indices.last)
        correction.journal.operations[last].playRuling = nil
        correction.journal.operations[last].edited = true
        XCTAssertTrue(store.saveCorrection(correction), store.actionErrorMessage ?? "")
        let revision = try XCTUnwrap(store.game.correctionRevisions?.last)
        let corrected = try XCTUnwrap(store.game.historyJournal?.operations.last)
        XCTAssertEqual(corrected.id, first.id)
        XCTAssertNil(corrected.playRuling)
        XCTAssertEqual(corrected.eventIDs.count, 2)
        let events = try XCTUnwrap(store.game.scoringEvents).suffix(2)
        XCTAssertEqual(events.map(\.id), corrected.eventIDs)
        XCTAssertEqual(events.compactMap(\.notation), ["B", "BB"])
        var ids = [first.id: "p1", revision.id: "c1"]
        try capture(KMPAppleAdapter.correction(revision, current: corrected, ids: ids))

        let revert = try store.draftRevertingCorrection(revision)
        XCTAssertTrue(store.saveCorrection(revert), store.actionErrorMessage ?? "")
        let reverted = try XCTUnwrap(store.game.historyJournal?.operations.last)
        let latest = try XCTUnwrap(store.game.correctionRevisions?.last)
        XCTAssertEqual(reverted.playRuling, first.playRuling)
        ids[latest.id] = "r1"
        try capture(KMPAppleAdapter.correction(latest, current: reverted, ids: ids, reverting: revision))
        XCTAssertTrue(store.recordPitch(.calledStrike))
        try capture(KMPAppleAdapter.pitch(try XCTUnwrap(store.game.historyJournal?.operations.last), id: "p2"))

        let input: Object = ["version": 1, "kind": "c02", "start": start, "operations": operations]
        XCTAssertEqual(try json(input), try json(XCTUnwrap(sample["c02"])))
        XCTAssertEqual(try json(steps), try json(XCTUnwrap(sample["steps"])))
        let state = store.game, games = store.games
        let saved = try XCTUnwrap(store.persistenceStore.loadSnapshot())
        let bridge = KMPAppleAdapter()
        for count in 1...operations.count {
            var prefix = input
            prefix["operations"] = Array(operations.prefix(count))
            try check(bridge, prefix, ["steps": Array(steps.prefix(count))])
        }
        let actual = try check(bridge, input, ["steps": steps])
        XCTAssertEqual(store.game, state)
        XCTAssertEqual(store.games, games)
        XCTAssertEqual(try store.persistenceStore.loadSnapshot(), saved)
        XCTAssertTrue(store.liveBroadcasts.bindings.isEmpty)
        print("KMP_APPLE c02 \(try json(XCTUnwrap(actual["steps"])))")
    }

    private final class WeakNative {
        weak var object: AnyObject?
        init(_ object: AnyObject) { self.object = object }
    }

    func testReleaseBridge() async throws {
        // ARC should release the Swift facade immediately. Kotlin/Native can
        // retain its ObjC representation until a later collection and main-loop turn.
        let input = try json(XCTUnwrap(fixture()["c02"]))
        let before = residentBytes()
        var native = [WeakNative]()
        for _ in 0..<100 {
            weak var swift: KMPAppleAdapter?
            try autoreleasepool {
                let bridge = KMPAppleAdapter()
                swift = bridge
                native.append(WeakNative(bridge.nativeObject))
                XCTAssertNotNil(swift)
                XCTAssertNotNil(native.last?.object)
                let response = try JSONSerialization.jsonObject(with: Data(bridge.evaluate(input).utf8))
                XCTAssertEqual((response as? Object)?["ok"] as? Bool, true)
            }
            XCTAssertNil(swift)
        }
        let start = DispatchTime.now().uptimeNanoseconds
        let initial = native.filter { $0.object != nil }.count
        let workload = KMPAppleAdapter()
        var batches = 0
        // Use normal scoring calls to drive allocation. No GC calls, runtime
        // flags or production hooks. Yield the main actor between batches.
        while native.contains(where: { $0.object != nil }), batches < 100,
              DispatchTime.now().uptimeNanoseconds - start < 5_000_000_000 {
            autoreleasepool {
                for _ in 0..<64 { _ = workload.evaluate(input) }
            }
            batches += 1
            try await Task.sleep(nanoseconds: 40_000_000)
        }
        let elapsed = Double(DispatchTime.now().uptimeNanoseconds - start) / 1_000_000
        let remaining = native.filter { $0.object != nil }.count
        print("KMP_APPLE arc n=100 native_initial=\(initial) native_remaining=\(remaining) extra_calls=\(64 * batches) wait_ms=\(elapsed) rss_before=\(before) rss_after=\(residentBytes())")
        XCTAssertEqual(native.count, 100)
        XCTAssertEqual(remaining, 0)
    }

    func testMalformedInput() throws {
        let adapter = KMPAppleAdapter()
        let raw = adapter.evaluate("{")
        let error = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(raw.utf8)) as? Object)
        XCTAssertEqual(error["ok"] as? Bool, false)
        XCTAssertEqual(error["error"] as? String, "INVALID_INPUT")
        XCTAssertEqual(adapter.ping(), "scoring-ab/1")
    }

    func testFirstCallAndOverhead() throws {
        let sample = try fixture()
        let stats = try XCTUnwrap(sample["stats"] as? Object), c02 = try XCTUnwrap(sample["c02"] as? Object)
        let (games, ids) = try fourGames()
        let statsJSON = try json(stats), c02JSON = try json(c02)
        let rss = residentBytes()
        let start = DispatchTime.now().uptimeNanoseconds
        let adapter = KMPAppleAdapter()
        let version = adapter.ping()
        let first = DispatchTime.now().uptimeNanoseconds - start
        XCTAssertEqual(version, "scoring-ab/1")

        func measureCalls(_ label: String, _ action: () throws -> String) throws {
            var microseconds = [Double]()
            var length = 0
            for i in 0..<105 {
                let t = DispatchTime.now().uptimeNanoseconds
                let result = try autoreleasepool(invoking: action)
                let elapsed = DispatchTime.now().uptimeNanoseconds - t
                if i >= 5 { microseconds.append(Double(elapsed) / 1_000) }
                length += result.utf8.count
            }
            XCTAssertGreaterThan(length, 0)
            microseconds.sort()
            print("KMP_APPLE bench \(label) n=100 p50_us=\(microseconds[49]) p95_us=\(microseconds[94]) rss=\(residentBytes())")
        }
        print("KMP_APPLE first_ping_us=\(Double(first) / 1_000) rss_before=\(rss) rss_after_ping=\(residentBytes())")
        try measureCalls("ping") { adapter.ping() }
        try measureCalls("stats_input") {
            var input = stats
            input["games"] = try games.map { try KMPAppleAdapter.fact($0, ids: ids) }
            return try self.json(input)
        }
        try measureCalls("stats") { adapter.evaluate(statsJSON) }
        try measureCalls("c02") { adapter.evaluate(c02JSON) }
        let reply = adapter.evaluate(statsJSON)
        try measureCalls("stats_output") {
            let object = try JSONSerialization.jsonObject(with: Data(reply.utf8)) as? Object
            return try XCTUnwrap((object?["result"] as? Object)?["average"] as? String)
        }
    }

    private func residentBytes() -> UInt64 {
        var info = mach_task_basic_info()
        var count = mach_msg_type_number_t(MemoryLayout.size(ofValue: info) / MemoryLayout<natural_t>.size)
        let result = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
                task_info(mach_task_self_, task_flavor_t(MACH_TASK_BASIC_INFO), $0, &count)
            }
        }
        XCTAssertEqual(result, KERN_SUCCESS)
        return info.resident_size
    }
}
