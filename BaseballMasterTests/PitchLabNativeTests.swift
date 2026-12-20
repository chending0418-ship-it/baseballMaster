import XCTest
@testable import BaseballMaster

final class PitchLabNativeTests: XCTestCase {
    typealias Object = [String: Any]

    func testPublishedCasesAgainstNativeLibrary() throws {
        let cases = try XCTUnwrap(JSONSerialization.jsonObject(with: pitchLabExamples) as? [Object])
        XCTAssertFalse(cases.isEmpty)
        for example in cases {
            let name = try XCTUnwrap(example["name"] as? String)
            let request = try XCTUnwrap(example["request"] as? Object)
            let expected = try XCTUnwrap(example["expected"] as? Object)
            let received = PitchBridge.request(try JSONSerialization.data(withJSONObject: request))
            let envelope = try XCTUnwrap(JSONSerialization.jsonObject(with: received) as? Object, name)
            XCTAssertEqual(envelope["ok"] as? Bool, true, name)
            let result = try XCTUnwrap(envelope["result"] as? Object, name)
            let actual = Dictionary(uniqueKeysWithValues: try expected.keys.map { key in
                (key, try XCTUnwrap(result[key], "\(name) / \(key)"))
            })
            let bytes = try JSONSerialization.data(withJSONObject: actual, options: [.sortedKeys])
            XCTAssertEqual(bytes, try JSONSerialization.data(withJSONObject: expected, options: [.sortedKeys]), name)
            print("BM_PITCH \(name) " + String(decoding: bytes, as: UTF8.self))
        }
    }

    func testCorrectionReplayAndBranchingKeepPitchIdentity() throws {
        let initial = try PitchSession(.loaded)
        let wild = try initial.applying(.record(.fourthBallWP), at: 1000)
        XCTAssertTrue(wild.canCorrectWalk)
        XCTAssertEqual(wild.result.awayRuns, 3)
        XCTAssertEqual(wild.result.bases, [4, 1, 0])
        XCTAssertEqual(wild.result.rbi, 1)
        XCTAssertEqual(wild.result.wildPitches, 1)
        let corrected = try wild.applying(.correct(.ball))
        XCTAssertEqual(corrected.current.steps.map(\.id), wild.current.steps.map(\.id))
        XCTAssertEqual(corrected.current.steps.map(\.at), wild.current.steps.map(\.at))
        XCTAssertEqual(corrected.result.awayRuns, 2)
        XCTAssertEqual(corrected.result.bases, [4, 1, 2])
        XCTAssertEqual(corrected.result.wildPitches, 0)
        XCTAssertEqual(corrected.result.walks, 1)
        XCTAssertEqual(corrected.result.pitches, 1)
        XCTAssertThrowsError(try corrected.applying(.correct(.ball)))
        let restored = try corrected.applying(.undo)
        XCTAssertEqual(restored.result, wild.result)
        let branched = try restored.applying(.record(.calledStrike), at: 900)
        XCTAssertFalse(branched.canRedo)
        XCTAssertEqual(branched.current.steps.last?.at, 1001)
        XCTAssertEqual(branched.result.awayRuns, 3)
        let redone = try restored.applying(.redo)
        XCTAssertEqual(redone.result, corrected.result)
        let next = try redone.applying(.record(.calledStrike))
        XCTAssertEqual(next.result.awayRuns, 2)
        XCTAssertEqual(next.result.strikes, 1)
        XCTAssertEqual(next.result.pitches, 2)
        XCTAssertFalse(next.canCorrectWalk)
        let passed = try wild.applying(.correct(.fourthBallPB))
        XCTAssertEqual(passed.result.passedBalls, 1)
        XCTAssertEqual(passed.result.wildPitches, 0)
        XCTAssertEqual(try wild.applying(.undo).result, initial.result)
    }

    func testThirdOutRequiresValidRunnerOrder() throws {
        let game = try PitchSession(.timing)
        XCTAssertThrowsError(try game.applying(.record(.timingTag, before: [2])))
        XCTAssertFalse(game.canUndo)
        for before in [[], [3], [3, 2]] {
            let play = try game.applying(.record(.timingTag, before: before))
            XCTAssertEqual(play.result.awayRuns, 2 + before.count)
            XCTAssertEqual(play.result.inning, 5)
            XCTAssertFalse(play.result.top)
            XCTAssertEqual(play.result.outs, 0)
        }
        let force = try game.applying(.record(.timingForce))
        XCTAssertEqual(force.result.awayRuns, 2)
        XCTAssertFalse(force.result.top)
    }

    func testPendingAndFinalRejectNewPitchesUntilReopened() throws {
        let initial = try PitchSession(.walkoff)
        XCTAssertThrowsError(try initial.applying(.record(.confirm)))
        let walkoff = try initial.applying(.record(.single))
        XCTAssertEqual(walkoff.result.pending, "finish")
        XCTAssertEqual(walkoff.result.homeRuns, 4)
        XCTAssertThrowsError(try walkoff.applying(.record(.ball)))
        let finished = try walkoff.applying(.record(.confirm))
        XCTAssertTrue(finished.result.final)
        XCTAssertThrowsError(try finished.applying(.record(.ball)))
        let reopened = try finished.applying(.record(.reopen))
        XCTAssertFalse(reopened.result.final)
        XCTAssertEqual(reopened.result.pending, "")
        XCTAssertEqual(reopened.result.bases, walkoff.result.bases)
        XCTAssertEqual(try reopened.applying(.record(.ball)).result.balls, 1)
    }
}
