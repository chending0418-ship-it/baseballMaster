import Foundation

/// The same stable names are used by the Android replay command. The familiar
/// .pitch, .droppedThirdStrike and .runner commands still own the play.
enum PitchRulingCase: String, Identifiable {
    case fourthBallWP, fourthBallPB
    case thirdStrikeWP, thirdStrikePB, thirdStrikeOut, thirdStrikeThrowError, thirdStrikeCatchError, thirdStrikeAutomatic
    case looseBallOut, defensiveIndifference
    case rundownBack, rundownForward, rundownEscape, rundownError

    var id: String { rawValue }

    var title: String {
        switch self {
        case .fourthBallWP, .thirdStrikeWP: "暴投 WP"
        case .fourthBallPB, .thirdStrikePB: "捕逸 PB"
        case .thirdStrikeOut: "捡球后打者出局"
        case .thirdStrikeThrowError: "传球失误上垒"
        case .thirdStrikeCatchError: "接球失误上垒"
        case .thirdStrikeAutomatic: "一垒有人，打者直接出局"
        case .looseBallOut: "漏球后传杀"
        case .defensiveIndifference: "守方不防守 · 野手选择"
        case .rundownBack: "回原垒被触杀"
        case .rundownForward: "转向下一垒被杀 · 盗垒失败"
        case .rundownEscape: "摆脱夹杀进垒 · 盗垒"
        case .rundownError: "夹杀时失误进垒"
        }
    }

    var runnerKind: RunnerEventKind? {
        switch self {
        case .looseBallOut: .tagOut
        case .defensiveIndifference: .relayAdvance
        case .rundownBack: .pickoff
        case .rundownForward: .caughtStealing
        case .rundownEscape: .stolenBase
        case .rundownError: .defensiveErrorAdvance
        default: nil
        }
    }

    var creditsPutout: Bool {
        [.thirdStrikeOut, .thirdStrikeAutomatic, .looseBallOut, .rundownBack, .rundownForward].contains(self)
    }

    var isError: Bool {
        [.thirdStrikeThrowError, .thirdStrikeCatchError, .rundownError].contains(self)
    }

    var isPassedBall: Bool { self == .fourthBallPB || self == .thirdStrikePB }

    func ruling(route: [Int] = [], origin: Int? = nil, error: Int? = nil, advances: [Int] = []) -> PlayRuling {
        var result = PlayRuling()
        result.pitchCase = rawValue
        result.pitchRoute = route.isEmpty ? nil : route
        result.pitchOrigin = origin
        result.pitchErrorPosition = error
        result.pitchAdvances = advances.isEmpty ? nil : advances
        return result
    }
}

extension PlayRuling {
    var pitchDecision: PitchRulingCase? {
        pitchCase.flatMap(PitchRulingCase.init(rawValue:))
    }

    var pitchDescription: String {
        guard let decision = pitchDecision else { return "" }
        var title = decision.title
        if let route = pitchRoute, !route.isEmpty { title += "（" + route.map(String.init).joined(separator: " → ") + "）" }
        if let error = pitchErrorPosition { title += " E\(error)" }
        return title
    }

    /// Only *extra* bases go into pitchAdvances. Recomputing forced bases
    /// from the pre-pitch state keeps the walk RBI separate from WP/PB.
    func walkDecisions(forced: [RunnerDecision], validateOrder: Bool = true) -> [RunnerDecision]? {
        guard pitchDecision == .fourthBallWP || pitchDecision == .fourthBallPB,
              pitchOrigin == nil, pitchErrorPosition == nil, (pitchRoute ?? []).isEmpty else { return nil }
        let advances = pitchAdvances ?? []
        guard advances.count.isMultiple(of: 2), advances.count <= 2 * forced.count else { return nil }
        var result = forced
        var seen = Set<Int>()
        for i in stride(from: 0, to: advances.count, by: 2) {
            let origin = advances[i], target = advances[i + 1]
            guard seen.insert(origin).inserted,
                  let index = forced.firstIndex(where: { $0.originNumber == origin }),
                  target > forced[index].arrivalNumber, target <= 4 else { return nil }
            if let base = Base(rawValue: target) { result[index].destination = .base(base) }
            else { result[index].destination = .score }
        }
        return !validateOrder || Self.legalOrder(result) ? result : nil
    }

    static func legalOrder(_ decisions: [RunnerDecision]) -> Bool {
        let ordered = decisions.filter { $0.destination != .out }.sorted { $0.originNumber < $1.originNumber }
        return zip(ordered, ordered.dropFirst()).allSatisfy { behind, ahead in
            ahead.arrivalNumber == 4 || behind.arrivalNumber < ahead.arrivalNumber
        }
    }

    private func validRoute(_ fielders: [Player]) -> Bool {
        let active = Set(fielders.map { $0.primaryPosition.rawValue })
        let route = pitchRoute ?? []
        return route.count <= 50 && Set(route).isSubset(of: active)
            && !zip(route, route.dropFirst()).contains(where: { $0 == $1 })
            && (pitchErrorPosition.map { active.contains($0) && route.contains($0) } ?? true)
    }

    func validThirdStrike(_ decisions: [RunnerDecision], mayReach: Bool, fielders: [Player]) -> Bool {
        guard let batter = decisions.first(where: { $0.origin == .batter }),
              decisions.allSatisfy({ $0.defense == nil && ($0.origin == .batter || $0.destination != .out) }),
              pitchOrigin == nil, (pitchAdvances ?? []).isEmpty, validRoute(fielders),
              Self.legalOrder(decisions), let choice = pitchDecision, choice.isError == (pitchErrorPosition != nil) else { return false }
        let route = pitchRoute ?? []
        switch choice {
        case .thirdStrikeWP, .thirdStrikePB:
            return route.isEmpty && (mayReach ? batter.destination == .base(.first)
                                     : batter.destination == .out && decisions.contains(where: \.advances))
        case .thirdStrikeOut:
            return mayReach && batter.destination == .out && !route.isEmpty
        case .thirdStrikeAutomatic:
            return !mayReach && batter.destination == .out && route.isEmpty && !decisions.contains(where: \.advances)
        case .thirdStrikeThrowError, .thirdStrikeCatchError:
            return mayReach && batter.destination == .base(.first) && pitchErrorPosition == route.last
                && (choice == .thirdStrikeThrowError || route.count >= 2)
        default: return false
        }
    }

    func validRunner(_ decisions: [RunnerDecision], kind: RunnerEventKind, fielders: [Player]) -> Bool {
        guard let choice = pitchDecision, choice.runnerKind == kind,
              (pitchAdvances ?? []).isEmpty, validRoute(fielders), Self.legalOrder(decisions),
              choice.isError == (pitchErrorPosition != nil), decisions.allSatisfy({ $0.defense == nil }) else { return false }
        let route = pitchRoute ?? []
        if choice == .defensiveIndifference {
            return route.isEmpty && pitchOrigin == nil && decisions.contains(where: \.advances)
                && !decisions.contains { $0.destination == .out }
        }
        guard let main = decisions.first(where: { $0.originNumber == pitchOrigin }),
              !route.isEmpty, decisions.allSatisfy({ $0.id == main.id || $0.destination != .out }) else { return false }
        if choice == .looseBallOut {
            return route.first == 2 && route.count >= 2 && main.destination == .out && !decisions.contains(where: \.advances)
        }
        guard route.first == 1 else { return false }
        if choice.creditsPutout { return main.destination == .out }
        return main.advances && (choice != .rundownError || pitchErrorPosition == route.last)
    }
}

extension GameState {
    func forcedAdvanceDecisions(for batter: Player) -> [RunnerDecision] {
        var decisions: [RunnerDecision] = []
        if let runner = baseRunners[.third], baseRunners[.second] != nil, baseRunners[.first] != nil {
            decisions.append(RunnerDecision(player: runner, origin: .base(.third), destination: .score))
        } else if let runner = baseRunners[.third] {
            decisions.append(RunnerDecision(player: runner, origin: .base(.third), destination: .hold))
        }
        if let runner = baseRunners[.second] {
            decisions.append(RunnerDecision(player: runner, origin: .base(.second), destination: baseRunners[.first] == nil ? .hold : .base(.third)))
        }
        if let runner = baseRunners[.first] {
            decisions.append(RunnerDecision(player: runner, origin: .base(.first), destination: .base(.second)))
        }
        decisions.append(RunnerDecision(player: batter, origin: .batter, destination: .base(.first)))
        return decisions
    }
}

extension RunnerEventKind {
    /// The original pitch and the advance can be entered together even
    /// when there is no subsequent misplay to describe.
    var acceptsSamePitch: Bool {
        [.stolenBase, .delayedSteal, .doubleSteal, .passedBall, .wildPitch].contains(self)
    }
}
