import Foundation
import ScoringKit

enum PitchExample: String, CaseIterable, Identifiable {
    case loaded, timing, walkoff
    var id: String { rawValue }

    var title: String {
        switch self {
        case .loaded: return "满垒三坏"
        case .timing: return "第三出局"
        case .walkoff: return "末局平分"
        }
    }

    var initial: PitchStart {
        switch self {
        case .loaded:
            return PitchStart(inning: 3, top: true, outs: 1, balls: 3, strikes: 1, bases: [1, 2, 3], awayRuns: 1, homeRuns: 2)
        case .timing:
            return PitchStart(inning: 5, top: true, outs: 2, balls: 0, strikes: 1, bases: [1, 2, 3], awayRuns: 2, homeRuns: 2)
        case .walkoff:
            return PitchStart(inning: 6, top: false, outs: 1, balls: 1, strikes: 1, bases: [0, 2, 3], awayRuns: 3, homeRuns: 3)
        }
    }
}

struct PitchStart: Encodable, Equatable {
    let mode = "standard"
    let inning: Int
    let innings = 6
    let top: Bool
    let outs, balls, strikes: Int
    let bases: [Int]
    let batter = 4
    let awayRuns, homeRuns: Int
}

enum PitchCommand: String, Codable, CaseIterable {
    case ball, calledStrike, swingingStrike, foul, hitByPitch
    case single, double, triple, homeRun, groundOut, flyOut
    case fourthBallWP, fourthBallPB
    case timingTag, timingForce
    case confirm, reopen

    var title: String {
        switch self {
        case .ball: return "坏球"
        case .calledStrike: return "好球"
        case .swingingStrike: return "挥空"
        case .foul: return "界外"
        case .hitByPitch: return "触身球"
        case .single: return "一垒安打"
        case .double: return "二垒安打"
        case .triple: return "三垒安打"
        case .homeRun: return "本垒打"
        case .groundOut: return "滚地出局"
        case .flyOut: return "飞球出局"
        case .fourthBallWP: return "四坏保送 · 暴投"
        case .fourthBallPB: return "四坏保送 · 捕逸"
        case .timingTag: return "触杀出局"
        case .timingForce: return "封杀出局"
        case .confirm: return "确认判定"
        case .reopen: return "重新开启比赛"
        }
    }
}

struct PitchStep: Codable, Equatable {
    let id: String
    let at: Int64
    var action: PitchCommand
    var before: [Int]?
}

struct PitchInput: Encodable {
    let version = 1
    let initial: PitchStart
    let steps: [PitchStep]
}

struct PitchEvent: Decodable, Identifiable, Equatable {
    let id, action: String
    let runs, rbi: Int
}

struct PitchResult: Decodable, Equatable {
    let inning: Int
    let top: Bool
    let outs, balls, strikes: Int
    let bases: [Int]
    let batter, awayRuns, homeRuns, pitches, rbi, walks, wildPitches, passedBalls: Int
    let pending: String
    let final: Bool
    let revision, lastRuns: Int
    let events: [PitchEvent]

    var loaded: Bool { bases.count == 3 && bases.allSatisfy { $0 != 0 } }
    var fourthBallChoice: Bool { balls == 3 && loaded }
}

enum PitchBridge {
    struct Failure: Error, Equatable {
        let code: String
        let message: String
    }
    private struct Response: Decodable {
        let ok: Bool
        let result: PitchResult?
        let error, message: String?
    }

    static func request(_ data: Data) -> Data {
        let text = PitchEngine().evaluate(input: String(decoding: data, as: UTF8.self))
        return Data(text.utf8)
    }

    static func evaluate(_ input: PitchInput) throws -> PitchResult {
        let response = try JSONDecoder().decode(Response.self, from: request(JSONEncoder().encode(input)))
        guard response.ok, let result = response.result else {
            throw Failure(code: response.error ?? "INVALID_RESPONSE",
                          message: response.message ?? "这一步没有记入，请核对当前局面。")
        }
        guard result.bases.count == 3 else {
            throw Failure(code: "INVALID_RESPONSE", message: "垒况不完整，仍保留上一球。")
        }
        return result
    }
}

enum PitchOperation {
    case record(PitchCommand, before: [Int]? = nil)
    case correct(PitchCommand)
    case undo, redo
}

/// Every accepted operation is re-evaluated by KMP. An editor never changes the
/// current revision unless the entire replacement sequence validates.
struct PitchSession {
    struct Version: Equatable {
        var steps: [PitchStep] = []
        var correction = false
        var lastWasWalk = false
    }

    let example: PitchExample
    private(set) var current = Version()
    private(set) var result: PitchResult
    private(set) var past = [Version]()
    private(set) var future = [Version]()
    private var sequence = 0

    init(_ example: PitchExample) throws {
        self.example = example
        result = try PitchBridge.evaluate(PitchInput(initial: example.initial, steps: []))
    }

    var canUndo: Bool { !past.isEmpty }
    var canRedo: Bool { !future.isEmpty }
    var canCorrectWalk: Bool { current.lastWasWalk && !result.final }
    var undoTitle: String { current.correction ? "撤销改判" : "撤回上一球" }

    func applying(_ operation: PitchOperation, at: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) throws -> Self {
        var next = self
        let invalid = PitchBridge.Failure(code: "INVALID_ACTION", message: "当前无法这样操作，请核对上一球。")
        switch operation {
        case let .record(action, before):
            next.past.append(current)
            next.future = []
            next.sequence += 1
            let time = max(at, (current.steps.last?.at ?? 0) + 1)
            next.current.steps.append(PitchStep(id: "op\(next.sequence)", at: time, action: action, before: before))
            next.current.lastWasWalk = action == .fourthBallWP || action == .fourthBallPB || (action == .ball && result.fourthBallChoice)
            next.current.correction = false
        case .correct(let action):
            guard canCorrectWalk, let last = current.steps.indices.last,
                  [.ball, .fourthBallWP, .fourthBallPB].contains(action), current.steps[last].action != action else { throw invalid }
            next.past.append(current)
            next.future = []
            next.current.steps[last].action = action
            next.current.correction = true
        case .undo:
            guard let previous = next.past.popLast() else { throw invalid }
            next.future.append(current)
            next.current = previous
        case .redo:
            guard let previous = next.future.popLast() else { throw invalid }
            next.past.append(current)
            next.current = previous
        }
        next.result = try PitchBridge.evaluate(PitchInput(initial: example.initial, steps: next.current.steps))
        return next
    }
}
