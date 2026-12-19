import XCTest
@testable import BaseballMaster

/// Independent native replay of the same input. This path creates its own
/// transient GameStore and has no access to the KMP trial's document.
@MainActor final class MatchLabComparisonTests: XCTestCase {
    typealias Payload = [String: Any]

    func testSameSeasonPlayOnNativeGameStore() throws {
        let rows = try XCTUnwrap(JSONSerialization.jsonObject(with: offlineLabCases) as? [Payload])
        let initial = try XCTUnwrap(rows.first?["request"] as? Payload)
        let opening = try XCTUnwrap(initial["opening"] as? Payload)
        let positions = try XCTUnwrap(opening["positions"] as? [Int]).compactMap(FieldPosition.init(rawValue:))
        let rules = try XCTUnwrap(opening["rules"] as? Payload)
        let length = try XCTUnwrap(rules["innings"] as? Int)
        func team(_ key: String) throws -> Team {
            let names = try XCTUnwrap(opening[key] as? [String])
            let players = names.enumerated().map { i, code in
                Player(name: code, number: i + 1, primaryPosition: i < positions.count ? positions[i] : .leftField)
            }
            return Team(name: key, shortName: key, city: "合成比赛", players: players)
        }
        func lineup(_ team: Team) -> [LineupAssignment] {
            positions.enumerated().map { i, position in
                LineupAssignment(playerID: team.players[i].id, battingOrder: i + 1, position: position)
            }
        }
        let away = try team("away"), home = try team("home")
        let players = away.players + home.players
        let labels = Dictionary(uniqueKeysWithValues: players.map { ($0.id, $0.name) })
        let store = GameStore(persistenceURL: nil)
        store.teams = [away]
        store.currentTeam = away
        store.opponentTeams = [home]
        XCTAssertNotNil(store.startNewGame(opponent: home, isHome: false, rules: GameRules(scheduledInnings: length),
                                           lineup: lineup(away), opponentLineup: lineup(home)))
        var ordered = [String]()
        let start = Date()
        for row in rows {
            let label = try XCTUnwrap(row["name"] as? String)
            let request = try XCTUnwrap(row["request"] as? Payload)
            let expected = try XCTUnwrap(row["expected"] as? Payload)
            let steps = try XCTUnwrap(request["steps"] as? [Payload])
            for step in steps {
                let operation = try XCTUnwrap(step["action"] as? String)
                let id = try XCTUnwrap(step["id"] as? String)
                switch operation {
                case "ball": XCTAssertTrue(store.recordPitch(.ball), id)
                case "calledStrike": XCTAssertTrue(store.recordPitch(.calledStrike), id)
                case "pitcher", "pinchRunner":
                    let code = try XCTUnwrap(step["playerID"] as? String)
                    let player = try XCTUnwrap(players.first { $0.name == code })
                    if operation == "pitcher" {
                        store.changePitcher(to: player)
                    } else {
                        XCTAssertEqual(step["position"] as? Int, 1)
                        store.replaceRunner(on: .first, with: player)
                    }
                case "correct":
                    var draft = try store.makeCorrectionDraft()
                    let target = try XCTUnwrap(step["target"] as? String)
                    let index = try XCTUnwrap(ordered.firstIndex(of: target))
                    XCTAssertEqual(step["replacement"] as? String, "swingingStrike")
                    XCTAssertEqual(draft.journal.operations[index].command, .pitch(.calledStrike))
                    draft.journal.operations[index].command = .pitch(.swingingStrike)
                    draft.journal.operations[index].edited = true
                    draft.reason = try XCTUnwrap(step["reason"] as? String)
                    let before = store.game
                    XCTAssertNil(store.previewCorrection(draft, captureStates: false).conflict)
                    XCTAssertEqual(store.game, before)
                    XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? id)
                case "revert":
                    let edit = try XCTUnwrap(store.game.correctionRevisions?.last)
                    let draft = try store.draftRevertingCorrection(edit)
                    XCTAssertTrue(store.saveCorrection(draft), store.actionErrorMessage ?? id)
                case "confirm":
                    XCTAssertEqual(store.game.pendingDecision, .regulationHalf)
                    store.finishGame(reason: .regulation)
                default: return XCTFail("Unsupported operation: \(operation)")
                }
                ordered.append(id)
            }
            let game = store.game
            let counts = Dictionary(uniqueKeysWithValues: try game.pitching.compactMap { id, line -> (String, Int)? in
                guard line.pitches > 0 else { return nil }
                return (try XCTUnwrap(labels[id]), line.pitches)
            })
            let bases = [Base.first, .second, .third].map { game.baseRunners[$0]?.name ?? "" }
            let actual: Payload = [
                "pitches": counts.values.reduce(0, +), "pitchCounts": counts,
                "inning": game.inning, "top": game.isTop, "outs": game.outs,
                "balls": game.balls, "strikes": game.strikes, "batter": game.currentBatter.name,
                "pitcher": game.currentPitcher.name, "bases": bases,
                "awayRuns": game.awayScore, "homeRuns": game.homeScore,
                "pending": game.pendingDecision?.rawValue ?? "", "final": game.isFinal
            ]
            let projection = expected.filter { actual.keys.contains($0.key) }
            let bytes = try JSONSerialization.data(withJSONObject: actual, options: [.sortedKeys])
            print("BM_SWIFT_GAME \(label) " + String(decoding: bytes, as: UTF8.self))
            XCTAssertEqual(NSDictionary(dictionary: actual), NSDictionary(dictionary: projection), label)
            if label == "substitutions" {
                XCTAssertEqual(game.runnerPitcherIDs?[away.players[9].id], home.players[8].id)
            }
            if label == "inherited" {
                XCTAssertEqual(game.pitching[home.players[8].id]?.runs, 1)
                XCTAssertEqual(game.pitching[home.players[9].id]?.runs ?? 0, 0)
            }
        }
        XCTAssertEqual(store.game.correctionRevisions?.count, 2)
        XCTAssertEqual(store.game.historyJournal?.operations[21].command, .pitch(.calledStrike))
        try verifyNativeHistory(store.game)
        print("BM_SWIFT_ORACLE steps=\(ordered.count) ms=\(Int(Date().timeIntervalSince(start) * 1000))")
    }
}

extension MatchLabComparisonTests {
    private func verifyNativeHistory(_ game: GameState) throws {
        struct Source: Encodable {
            let version = 1
            let source = "apple"
            let state: GameState
        }
        let request = try JSONEncoder().encode(Source(state: game))
        let raw = OfflineTrialStore.history(String(decoding: request, as: UTF8.self))
        let response = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(raw.utf8)) as? Payload)
        XCTAssertEqual(response["ok"] as? Bool, true, response["error"] as? String ?? "")
        XCTAssertEqual(response["writable"] as? Bool, false)
        let result = try XCTUnwrap(response["result"] as? Payload)
        let journal = try XCTUnwrap(result["journal"] as? Payload)
        let normalized = try XCTUnwrap(journal["operations"] as? [Payload])
        let revisions = try XCTUnwrap(result["revisions"] as? [Payload])
        let source = try XCTUnwrap(JSONSerialization.jsonObject(with: request) as? Payload)
        let original = try XCTUnwrap(source["state"] as? Payload)
        let history = try XCTUnwrap(original["historyJournal"] as? Payload)
        let operations = try XCTUnwrap(history["operations"] as? [Payload])
        XCTAssertEqual(journal["checkpoint"] as? String, history["checkpoint"] as? String)
        XCTAssertEqual(journal["legacyPrefix"] as? Bool, history["legacyPrefix"] as? Bool)
        XCTAssertEqual(normalized.count, operations.count)
        for (row, step) in zip(normalized, operations) {
            XCTAssertEqual(row["id"] as? String, step["id"] as? String)
            XCTAssertEqual(row["eventIDs"] as? [String], step["eventIDs"] as? [String])
            XCTAssertEqual(row["logIDs"] as? [String], step["logIDs"] as? [String])
            XCTAssertEqual(row["original"] as? NSDictionary, step as NSDictionary)
        }
        XCTAssertEqual(revisions.count, 2)
        XCTAssertEqual(revisions as NSArray, original["correctionRevisions"] as? NSArray)
        XCTAssertEqual(result["events"] as? NSArray, original["scoringEvents"] as? NSArray)
        XCTAssertEqual(result["logs"] as? NSArray, original["playLog"] as? NSArray)
        print("BM_SWIFT_INDEX operations=\(normalized.count) events=\(game.scoringEvents?.count ?? 0) logs=\(game.playLog.count) revisions=\(revisions.count) writable=false")
    }
}
