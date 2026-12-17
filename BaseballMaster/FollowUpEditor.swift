import SwiftUI

/// Add to the current draft only. The first result is kept separately, so removing
/// a later action never turns a single into a triple or erases a passed ball.
struct FollowUpEditor: View {
    @Binding var decisions: [RunnerDecision]
    @Binding var followUps: [PlayAction]
    let fielders: [Player]
    var runnerKind: RunnerEventKind?
    var errorResponsibility: Binding<RunnerErrorResponsibility?>?
    var outcome: PlayOutcome?
    var suggestedFielder: FieldPosition?
    var selectedRunner: UUID?

    private var pickoff: Bool { runnerKind == .defensiveErrorAdvance }
    private var final: [RunnerDecision] { PlayAction.finalDecisions(decisions, followUps: followUps) }
    private var canBegin: Bool {
        guard RunnerBaseLayout(decisions: decisions).conflictingBases.isEmpty else { return false }
        if let runnerKind {
            let supported: [RunnerEventKind] = [.passedBall, .wildPitch, .stolenBase, .delayedSteal, .doubleSteal, .defensiveErrorAdvance]
            return supported.contains(runnerKind) && decisions.contains(where: \.advances)
                && (!pickoff || !decisions.contains { $0.destination == .out })
        }
        guard let outcome, let batter = decisions.first(where: { $0.origin == .batter }) else { return false }
        return [.single, .double, .triple].firstIndex(of: outcome).map { $0 + 1 == batter.arrivalNumber } ?? false
    }

    var body: some View {
        if !followUps.isEmpty || canBegin {
            if !followUps.isEmpty {
                if !pickoff {
                    VStack(alignment: .leading, spacing: 4) {
                        Text((outcome?.rawValue ?? runnerKind?.shortTitle ?? "本球") + " · 最初去向")
                            .font(.subheadline.weight(.semibold))
                        ForEach(decisions) { runner in
                            Text("\(runner.origin.title) \(runner.player.compactName) → \(runner.destination.title)")
                                .font(.footnote)
                        }
                    }
                    .foregroundStyle(BMTheme.navy)
                }
                ForEach(Array(followUps.enumerated()), id: \.offset) { index, action in
                    let before = PlayAction.finalDecisions(decisions, followUps: Array(followUps.prefix(index)))
                    FollowUpCard(index: index, action: action, before: before, fielders: fielders,
                                 suggestedFielder: suggestedFielder, last: index == followUps.count - 1) { value in
                        guard followUps.indices.contains(index) else { return }
                        followUps[index] = value
                    } remove: {
                        guard index == followUps.count - 1 else { return }
                        if action.pickoff {
                            // Without detailed routing this is an ordinary error advance.
                            decisions = final
                            let responsible = fielders.first { $0.primaryPosition.rawValue == action.errorPosition }
                            errorResponsibility?.wrappedValue = responsible.map { .fielder($0.id) } ?? .pending
                        }
                        followUps.removeLast()
                    }
                }
            }
            if pickoff && followUps.isEmpty {
                Button("补充传接 · 捕手牵制", action: startPickoff)
                    .buttonStyle(SecondaryButtonStyle(color: BMTheme.green))
                    .accessibilityIdentifier("add-pickoff")
            } else if let runner = nextRunner, RunnerBaseLayout(decisions: final).conflictingBases.isEmpty {
                if followUps.isEmpty {
                    Button("因失误继续进垒") {
                        append(runner, kind: runnerKind == nil ? .fieldingError : .throwingError)
                    }
                    .buttonStyle(SecondaryButtonStyle(color: BMTheme.orange))
                    .accessibilityIdentifier("add-follow-up")
                    if outcome != nil {
                        Button("借传进垒或抢垒出局") { append(runner, kind: .relay) }
                            .buttonStyle(SecondaryButtonStyle(color: BMTheme.green))
                            .accessibilityIdentifier("add-relay")
                    }
                } else {
                    Button("再记录一次独立处理") { append(runner, kind: .fieldingError) }
                        .buttonStyle(SecondaryButtonStyle(color: BMTheme.green))
                        .accessibilityIdentifier("add-next-action")
                }
            }
        }
    }

    private var nextRunner: RunnerDecision? {
        let active = final.filter { (1...3).contains($0.arrivalNumber) }
        return active.first { $0.id == selectedRunner && ($0.advances || $0.origin == .batter) }
            ?? active.first { $0.origin == .batter } ?? active.last(where: \.advances) ?? active.last
    }

    private func append(_ runner: RunnerDecision, kind: ActionKind) {
        let from = runner.arrivalNumber
        let leg = AdvanceLeg(origin: runner.originNumber, from: from, to: from + 1)
        switch kind {
        case .throwingError:
            followUps.append(PlayAction(kind: kind, legs: [leg], route: [2], targetBase: from, errorPosition: 2))
        case .relay:
            followUps.append(PlayAction(kind: kind, legs: [leg], route: [suggestedFielder?.rawValue].compactMap { $0 }))
        default:
            followUps.append(PlayAction(kind: kind, legs: [leg]))
        }
    }

    private func startPickoff() {
        let legs = decisions.filter(\.advances).map {
            AdvanceLeg(origin: $0.originNumber, from: $0.originNumber, to: $0.arrivalNumber)
        }
        guard let target = decisions.first(where: { $0.id == selectedRunner && $0.advances })?.originNumber ?? legs.last?.from else { return }
        decisions = decisions.map { var value = $0; value.destination = .hold; return value }
        errorResponsibility?.wrappedValue = nil
        followUps = [PlayAction(kind: .throwingError, legs: legs, route: [2], targetBase: target, errorPosition: 2, pickoff: true)]
    }
}

private struct FollowUpCard: View {
    let index: Int
    let action: PlayAction
    let before: [RunnerDecision]
    let fielders: [Player]
    let suggestedFielder: FieldPosition?
    let last: Bool
    let update: (PlayAction) -> Void
    let remove: () -> Void
    @State private var expanded = true

    private var players: [Player] { fielders.sorted { $0.primaryPosition.rawValue < $1.primaryPosition.rawValue } }
    private var sender: Int? { action.route.first }
    private var receiver: Int? { action.route.dropFirst().first }
    private var choices: [ActionKind] {
        if action.pickoff { return [.throwingError, .receivingError] }
        return ActionKind.allCases.filter { last || ($0 == .tagOut) == (action.kind == .tagOut) }
    }

    var body: some View {
        BMCard {
            VStack(alignment: .leading, spacing: 8) {
                DisclosureGroup(isExpanded: $expanded) {
                    controls
                } label: {
                    Text(action.pickoff ? "牵制原垒" : "后续处理 \(index + 1)")
                        .font(.subheadline.weight(.bold))
                        .foregroundStyle(BMTheme.navy)
                }
                Text(summary)
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(action.kind.isError ? BMTheme.orange : BMTheme.green)
                    .accessibilityIdentifier("follow-summary-\(index)")
                if last {
                    Button(action.pickoff ? "移除传接明细" : "撤掉这一段", action: remove)
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(BMTheme.red)
                        .frame(minHeight: 44)
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier("remove-follow-up-\(index)")
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    @ViewBuilder private var controls: some View {
        RunnerAssignmentPicker(title: "处理方式", value: action.kind.title, identifier: "action-kind-\(index)",
                               selection: Binding(get: { action.kind }, set: changeKind)) {
            ForEach(choices, id: \.self) { Text($0.title).tag($0) }
        }
        switch action.kind {
        case .fieldingError:
            fielderMenu("失误责任人", id: "error", value: action.errorPosition, placeholder: "责任人待确认", options: players) { position in
                var next = action
                next.errorPosition = position
                update(next)
            }
        case .tagOut: tagRoute
        default: throwDetails
        }
        if last {
            Divider()
            ForEach(before.filter { (1...3).contains($0.arrivalNumber) }) { runner in
                runnerDestination(runner)
            }
        }
    }

    @ViewBuilder private var throwDetails: some View {
        fielderMenu("传球人", id: "thrower", value: sender, options: players) { position in
            guard let position else { return }
            let other = position == receiver ? nil : receiver
            var next = action
            next.route = [position, other].compactMap { $0 }
            if action.kind == .throwingError { next.errorPosition = position }
            if action.kind == .receivingError { next.errorPosition = other }
            update(next)
        }
        let targets = action.pickoff ? action.legs.map(\.origin).sorted() : [1, 2, 3, 4]
        RunnerAssignmentPicker(title: "传向", value: action.targetBase.map(targetTitle) ?? "请选择", identifier: "action-target-\(index)",
                               selection: Binding(get: { action.targetBase }, set: { target in
            var next = action
            next.targetBase = target
            update(next)
        })) {
            if action.targetBase == nil { Text("请选择").tag(nil as Int?) }
            ForEach(targets, id: \.self) { Text(targetTitle($0)).tag(Optional($0)) }
        }
        let dropped = action.kind == .receivingError
        fielderMenu(dropped ? "漏接责任人" : "接应人", id: "receiver", value: receiver,
                    placeholder: dropped ? "责任人待确认" : "未指定", options: players.filter { $0.primaryPosition.rawValue != sender }) { position in
            var next = action
            next.route = [sender, position].compactMap { $0 }
            if dropped { next.errorPosition = position }
            update(next)
        }
        .disabled(sender == nil)
        if action.kind == .throwingError, let sender {
            fielderMenu("失误责任人", id: "error", value: action.errorPosition, placeholder: "责任人待确认",
                        options: players.filter { $0.primaryPosition.rawValue == sender }) { position in
                var next = action
                next.errorPosition = position
                update(next)
            }
        }
    }

    private func fielderMenu(_ title: String, id: String, value: Int?, placeholder: String? = nil,
                             options: [Player], change: @escaping (Int?) -> Void) -> some View {
        let name = options.first { $0.primaryPosition.rawValue == value }.map { "\($0.primaryPosition.fullName) · \($0.compactName)" }
        let empty = placeholder ?? "请选择"
        return RunnerAssignmentPicker(title: title, value: name ?? empty, identifier: "action-\(id)-\(index)",
                                      selection: Binding(get: { value }, set: change)) {
            if placeholder != nil || value == nil { Text(empty).tag(nil as Int?) }
            ForEach(options) { player in
                Text("\(player.primaryPosition.fullName) · \(player.compactName)").tag(Optional(player.primaryPosition.rawValue))
            }
        }
    }

    @ViewBuilder private var tagRoute: some View {
        Text("按传接顺序点选，最后一人记刺杀。").font(.footnote).foregroundStyle(BMTheme.secondaryText)
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 62))]) {
            ForEach(players) { player in
                let position = player.primaryPosition
                Button("\(position.rawValue) \(position.shortName)") {
                    var next = action
                    next.route.append(position.rawValue)
                    update(next)
                }
                .buttonStyle(.bordered)
                .disabled(action.route.last == position.rawValue || action.route.count >= 50)
                .accessibilityIdentifier("tag-route-\(index)-\(position.rawValue)")
            }
        }
        if !action.route.isEmpty {
            Button("撤回最后一人") {
                var next = action
                next.route.removeLast()
                update(next)
            }
            .buttonStyle(.borderless)
        }
    }

    private func runnerDestination(_ runner: RunnerDecision) -> some View {
        let leg = action.legs.first { $0.origin == runner.originNumber }
        var values = action.kind == .tagOut ? [-1] : Array((runner.arrivalNumber + 1)...4)
        if leg == nil || action.legs.count > 1 { values.insert(0, at: 0) }
        return RunnerAssignmentPicker(title: "\(runner.player.compactName) · 从\(base(runner.arrivalNumber))",
                                      value: base(leg?.to ?? 0), identifier: "follow-\(index)-\(runner.originNumber)",
                                      selection: Binding(get: { leg?.to ?? 0 }, set: { to in
            var next = action
            next.legs.removeAll { $0.origin == runner.originNumber || action.kind == .tagOut }
            if to != 0 {
                next.legs.append(AdvanceLeg(origin: runner.originNumber, from: runner.arrivalNumber, to: to))
            }
            guard !next.legs.isEmpty else { return }
            if next.pickoff && !next.legs.contains(where: { $0.origin == next.targetBase }) {
                next.targetBase = next.legs.first?.origin
            }
            update(next)
        })) {
            ForEach(values, id: \.self) { Text(base($0)).tag($0) }
        }
    }

    private func changeKind(_ kind: ActionKind) {
        guard kind != action.kind, let first = action.legs.first else { return }
        var next = action
        next.kind = kind
        if kind == .tagOut {
            next.legs = [AdvanceLeg(origin: first.origin, from: first.from, to: -1)]
        } else if action.kind == .tagOut {
            next.legs = [AdvanceLeg(origin: first.origin, from: first.from, to: first.from + 1)]
        }
        if kind == .fieldingError || kind == .tagOut {
            next.route = []
            next.targetBase = nil
            next.errorPosition = nil
        } else {
            let thrower = sender ?? action.errorPosition ?? suggestedFielder?.rawValue
            let other = action.kind == .tagOut ? nil : receiver
            next.route = [thrower, other].compactMap { $0 }
            next.targetBase = action.targetBase ?? (kind == .relay ? nil : first.from)
            next.errorPosition = kind == .throwingError ? thrower : kind == .receivingError ? other : nil
        }
        update(next)
    }

    private func targetTitle(_ number: Int) -> String { number == 4 ? "本垒" : base(number) }

    private func base(_ number: Int) -> String {
        switch number {
        case -1: "出局"
        case 0: "不变"
        case 4: "得分"
        default: Base(rawValue: number)?.title ?? "未知"
        }
    }

    private var summary: String {
        var parts: [String] = []
        if action.kind == .tagOut {
            let route = action.route.map(String.init).joined(separator: " → ")
            parts.append(route.isEmpty ? "请选择守备员" : route)
        } else if action.kind != .fieldingError {
            let thrower = sender.flatMap(FieldPosition.init(rawValue:))?.fullName ?? "请选择传球人"
            let target = action.targetBase.map(targetTitle) ?? "请选择目标垒"
            parts.append("\(thrower)传\(target)" + (action.pickoff ? "牵制" : ""))
            if let receiver, let position = FieldPosition(rawValue: receiver) { parts.append("\(position.fullName)接应") }
        }
        parts.append(action.kind.title)
        if action.kind.isError { parts.append(action.errorPosition.map { "E\($0)" } ?? "责任人待确认") }
        for leg in action.legs {
            let name = before.first { $0.originNumber == leg.origin }?.player.compactName ?? ""
            let via = leg.from == 2 && leg.to == 4 ? "三垒 → " : ""
            parts.append("\(name) \(base(leg.from)) → \(via)\(base(leg.to))")
        }
        return parts.joined(separator: " · ")
    }
}
