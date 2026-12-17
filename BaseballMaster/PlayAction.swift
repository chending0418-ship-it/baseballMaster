import Foundation

/// The batter is 0, bases are 1...3, home is 4 and an out is -1.
/// origin never changes, even if this runner advances on several successive throws.
struct AdvanceLeg: Codable, Hashable {
    var origin: Int
    var from: Int
    var to: Int
}

enum ActionKind: String, Codable, CaseIterable, Hashable {
    case fieldingError, throwingError, receivingError, relay, tagOut

    var title: String {
        switch self {
        case .fieldingError: "处理失误"
        case .throwingError: "传球失误"
        case .receivingError: "接球失误"
        case .relay: "借传进垒"
        case .tagOut: "触杀出局"
        }
    }

    var isError: Bool { self != .relay && self != .tagOut }
}

extension RunnerDecision {
    /// The order is the scorer's explicit order on the runner sheet, not roster order.
    static func timed(_ initial: [RunnerDecision], final: [RunnerDecision], first count: Int?) -> [RunnerDecision] {
        let scorers = final.filter { $0.destination == .score }
        let valid = Set(scorers.prefix(count ?? 0).map(\.id))
        return initial.map { runner in
            var copy = runner
            copy.scoredBeforeThirdOut = count != nil && scorers.contains(where: { $0.id == runner.id }) ? valid.contains(runner.id) : nil
            return copy
        }
    }

    var originNumber: Int {
        if case .base(let base) = origin { return base.rawValue }
        return 0
    }

    var arrivalNumber: Int {
        switch destination {
        case .hold: originNumber
        case .base(let base): base.rawValue
        case .score: 4
        case .out: -1
        }
    }
}

/// A single misplay can move several runners. Two misplays by the same
/// fielder are separate actions, so credits are never deduplicated by position.
struct PlayAction: Codable, Hashable {
    var kind: ActionKind
    var legs: [AdvanceLeg]
    var route: [Int] = []
    var targetBase: Int?
    var errorPosition: Int?
    var pickoff = false

    var pending: Bool { kind.isError && errorPosition == nil }

    static func finalDecisions(_ initial: [RunnerDecision], followUps: [PlayAction]) -> [RunnerDecision] {
        guard !followUps.isEmpty else { return initial }
        var moves = initial
        for action in followUps {
            for leg in action.legs {
                guard let index = moves.firstIndex(where: { $0.originNumber == leg.origin }) else { continue }
                if let base = Base(rawValue: leg.to) { moves[index].destination = .base(base) }
                else if leg.to == 4 { moves[index].destination = .score }
                else if leg.to == -1 { moves[index].destination = .out }
            }
        }
        return moves
    }

    private func validationError(active: Set<Int>) -> String? {
        guard !legs.isEmpty, Set(legs.map(\.origin)).count == legs.count else { return "请核对本次处理涉及的跑者。" }
        guard route.count <= 50, Set(route).isSubset(of: active),
              errorPosition.map({ kind.isError && active.contains($0) }) ?? true else { return "请选择当时在场的守备员。" }
        if let targetBase, !(1...4).contains(targetBase) { return "请核对传球目标。" }
        switch kind {
        case .fieldingError:
            guard route.isEmpty, targetBase == nil else { return "传接失误请选传球或接球失误。" }
        case .throwingError, .receivingError:
            guard (1...2).contains(route.count), Set(route).count == route.count, targetBase != nil else { return "请核对传球人、目标垒及接应人。" }
            if let errorPosition {
                let responsible = kind == .throwingError ? route.first : route.dropFirst().first
                guard responsible == errorPosition else { return "请核对传接路线与失误责任人。" }
            }
        case .relay:
            guard !route.isEmpty, targetBase != nil else { return "请核对借传时的传球人和目标垒。" }
        case .tagOut:
            guard legs.count == 1, !route.isEmpty else { return "请记录触杀的守备路线。" }
        }
        if pickoff {
            guard [.throwingError, .receivingError].contains(kind),
                  legs.contains(where: { $0.from == $0.origin && $0.from == targetBase }) else { return "牵制目标应为跑者原垒。" }
        }
        return nil
    }

    static func validationError(_ actions: [PlayAction], initial: [RunnerDecision], outs: Int,
                                fielders: [Player], outcome: PlayOutcome? = nil, runnerKind: RunnerEventKind? = nil) -> String? {
        guard !actions.isEmpty else { return nil }
        let isPickoff = runnerKind == .defensiveErrorAdvance
        if let outcome, let value = [PlayOutcome.single: 1, .double: 2, .triple: 3][outcome] {
            guard initial.first(where: { $0.origin == .batter })?.arrivalNumber == value else { return "请先确认安打本身的垒数。" }
        } else if isPickoff {
            guard actions.first?.pickoff == true, initial.allSatisfy({ $0.destination == .hold }) else { return "牵制前请保留跑者原垒。" }
        } else {
            guard let runnerKind, [RunnerEventKind.passedBall, .wildPitch, .stolenBase, .doubleSteal, .delayedSteal].contains(runnerKind),
                  initial.contains(where: \.advances) else { return "请先核对原始跑垒事件和进垒跑者。" }
        }
        var positions: [Int: Int] = [:]
        for move in initial { positions[move.originNumber] = move.arrivalNumber }
        func ordered() -> Bool {
            let occupied = positions.keys.sorted().compactMap { positions[$0] }.filter { $0 > 0 }
            return zip(occupied, occupied.dropFirst()).allSatisfy { $0 < $1 || ($0 == 4 && $1 == 4) }
        }
        let active = Set(fielders.map { $0.primaryPosition.rawValue })
        let conflict = "请核对各段去向，跑者不能重垒或越过前位跑者。"
        guard positions.count == initial.count, ordered() else { return conflict }
        for (index, action) in actions.enumerated() {
            if let error = action.validationError(active: active) { return error }
            guard !action.pickoff || (isPickoff && index == 0) else { return "请核对牵制发生的顺序。" }
            guard outs + positions.values.filter({ $0 == -1 }).count < 3 else { return "第三出局后不能继续进垒。" }
            for leg in action.legs {
                guard (1...3).contains(leg.from), positions[leg.origin] == leg.from else { return "连续进垒的起点与上一段不符。" }
                guard action.kind == .tagOut ? leg.to == -1 : (leg.from + 1...4).contains(leg.to) else { return "请确认后续进垒或出局的去向。" }
                positions[leg.origin] = leg.to
            }
            guard ordered() else { return conflict }
        }
        return nil
    }

    func description(initial: [RunnerDecision], fielders: [Player], scorers: [UUID]) -> String {
        func base(_ n: Int) -> String { Base(rawValue: n)?.title ?? "本垒" }
        func fielder(_ n: Int) -> String {
            let person = fielders.first { $0.primaryPosition.rawValue == n }
            return (FieldPosition(rawValue: n)?.fullName ?? "") + (person.map { " " + $0.compactName } ?? "")
        }
        let responsibility = errorPosition.map { "（E\($0)）" } ?? (pending ? "（责任人待确认）" : "")
        let detail: String
        if let first = route.first, let targetBase, kind != .tagOut {
            let receiver = route.dropFirst().first.map { "，接应" + fielder($0) } ?? ""
            let purpose = pickoff ? "牵制" : ""
            detail = "\(fielder(first))传\(base(targetBase))\(purpose)\(receiver)（\(route.map(String.init).joined(separator: "–"))）\(kind.title)"
        } else if kind == .tagOut {
            detail = route.map(fielder).joined(separator: " → ") + "触杀"
        } else {
            detail = (errorPosition.map(fielder) ?? "") + kind.title
        }
        let moves = legs.compactMap { leg -> String? in
            guard let runner = initial.first(where: { $0.originNumber == leg.origin }) else { return nil }
            let destination: String
            switch leg.to {
            case -1: destination = "出局"
            case 4:
                let through = (leg.from + 1..<4).map(base).joined(separator: "、")
                destination = (through.isEmpty ? "" : "经" + through) + (scorers.contains(runner.id) ? "回本垒得分" : "回本垒（不计分）")
            default: destination = "到" + base(leg.to)
            }
            return "\(runner.player.compactName)从\(base(leg.from))\(destination)"
        }
        return detail + responsibility + "，" + moves.joined(separator: "、")
    }
}

// Kotlin serializers may omit default-valued fields. Missing responsibility
// means pending, never an inferred receiver based on the target base.
extension PlayAction {
    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        kind = try values.decode(ActionKind.self, forKey: .kind)
        legs = try values.decode([AdvanceLeg].self, forKey: .legs)
        let isOut = kind == .tagOut
        guard !legs.isEmpty, legs.allSatisfy({ leg in
            (0...3).contains(leg.origin) && (1...3).contains(leg.from) &&
            (isOut ? leg.to == -1 : (leg.from < leg.to && leg.to <= 4))
        }) else {
            throw DecodingError.dataCorruptedError(forKey: .legs, in: values, debugDescription: "Invalid follow-up runner path")
        }
        route = try values.decodeIfPresent([Int].self, forKey: .route) ?? []
        targetBase = try values.decodeIfPresent(Int.self, forKey: .targetBase)
        errorPosition = try values.decodeIfPresent(Int.self, forKey: .errorPosition)
        pickoff = try values.decodeIfPresent(Bool.self, forKey: .pickoff) ?? false
    }
}
