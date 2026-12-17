import SwiftUI

enum PitchRulingEntry {
    case walk, strikeout, looseBall, indifference, rundown

    var title: String {
        switch self {
        case .walk: "第四坏球漏接"
        case .strikeout: "第三好球未接住"
        case .looseBall: "漏球后传杀"
        case .indifference: "守方不防守"
        case .rundown: "投手牵制与夹杀"
        }
    }
}

extension PlayRuling {
    /// A fourth-ball cause can be selected before editing destinations. If the
    /// scorer leaves only forced advances, submit an ordinary walk to history.
    /// Do not normalize imported commands or discard conflicting fields.
    func editorSubmission(for command: HistoryCommand) -> PlayRuling? {
        guard case .pitch(.ball) = command, supports(command),
              pitchOrigin == nil, pitchErrorPosition == nil, pitchRoute == nil,
              pitchAdvances?.isEmpty != false else { return self }
        return nil
    }
}

private extension HistoryCommand {
    func pitchMoves(before: GameState, ruling: PlayRuling?) -> [RunnerDecision] {
        switch self {
        case .pitch(.ball):
            let forced = before.forcedAdvanceDecisions(for: before.currentBatter)
            return ruling?.walkDecisions(forced: forced, validateOrder: false) ?? forced
        case .droppedThirdStrike(let moves), .runner(_, let moves, _, _): return moves
        default: return []
        }
    }
}

/// Both live input and historical corrections edit the same command. In
/// particular, editing a walk never turns the forced run into a WP/PB run.
struct PitchRulingCorrectionEditor: View {
    @Binding var ruling: PlayRuling?
    @Binding var command: HistoryCommand
    let before: GameState
    let fielders: [Player]
    var entry: PitchRulingEntry? = nil
    var selected: UUID? = nil

    private var choice: PitchRulingCase? { ruling?.pitchDecision }
    private var route: [Int] { ruling?.pitchRoute ?? [] }
    private var moves: [RunnerDecision] { command.pitchMoves(before: before, ruling: ruling) }
    private var automatic: Bool { before.outs < 2 && before.baseRunners[.first] != nil }
    private var choices: [PitchRulingCase] {
        switch command {
        case .pitch(.ball) where before.balls == 3: return [.fourthBallWP, .fourthBallPB]
        case .droppedThirdStrike:
            return automatic ? [.thirdStrikeAutomatic, .thirdStrikeWP, .thirdStrikePB]
                : [.thirdStrikeWP, .thirdStrikePB, .thirdStrikeOut, .thirdStrikeThrowError, .thirdStrikeCatchError]
        case .runner(let kind, _, _, _):
            if entry == .looseBall { return [.looseBallOut] }
            if entry == .indifference { return [.defensiveIndifference] }
            let rundown: [PitchRulingCase] = [.rundownBack, .rundownForward, .rundownEscape, .rundownError]
            if entry == .rundown { return rundown }
            if kind == .tagOut { return [.looseBallOut] }
            if kind == .relayAdvance { return [.defensiveIndifference] }
            return rundown.contains(where: { $0.runnerKind == kind }) ? rundown : []
        default: return []
        }
    }

    private var editsWalk: Bool {
        if case .pitch(.ball) = command { return true }
        return false
    }

    var body: some View {
        if !choices.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                if choices.count > 1 || entry == nil {
                    RunnerAssignmentPicker(title: "判定", value: choice?.title ?? (editsWalk ? "只有强迫进垒" : "待确认"), identifier: "pitch-ruling",
                                           selection: Binding(get: { choice }, set: choose)) {
                        if entry == nil || entry == .walk || (entry == .strikeout && !automatic) {
                            Text(editsWalk ? "只有强迫进垒" : (entry == .strikeout ? "待确认" : "移除补充判定")).tag(nil as PitchRulingCase?)
                        }
                        ForEach(choices) { Text($0.title).tag(Optional($0)) }
                    }
                }
                guidance
                if let choice, choice.runnerKind != nil, choice != .defensiveIndifference {
                    RunnerAssignmentPicker(title: "目标跑者",
                                           value: moves.first(where: { $0.originNumber == ruling?.pitchOrigin })?.player.compactName ?? "请选择",
                                           identifier: "pitch-target-runner",
                                           selection: Binding(get: { ruling?.pitchOrigin }, set: { origin in
                        changeRunner(choice, origin: origin)
                    })) {
                        ForEach(moves) { runner in
                            Text("\(runner.origin.title) · \(runner.player.compactName)").tag(Optional(runner.originNumber))
                        }
                    }
                }
                if entry != nil || (editsWalk && choice != nil) {
                    ForEach(moves.filter { selected == nil || $0.id == selected }) { runner in
                        RunnerEditorHeading(decision: runner)
                        let options = destinations(runner)
                        if options.count > 1 {
                            RunnerDestinationGrid(decision: runner, destinations: options) { set(runner, to: $0) }
                        } else {
                            Text(runner.destination.title).font(.subheadline.weight(.semibold))
                        }
                    }
                }
                if let choice, needsRoute(choice) { routeEditor(choice) }
            }
        }
    }

    @ViewBuilder private var guidance: some View {
        Group {
            switch command {
            case .pitch(.ball):
                Text("已计保送和强迫进垒。只在有人多进垒时另记暴投或捕逸。")
            case .droppedThirdStrike where automatic:
                Text("一垒有人且不足两出局，打者直接出局。其他跑者因漏球推进时，选择暴投或捕逸。")
            case .droppedThirdStrike:
                Text("保留三振。捡球后打者出局时，其他跑者借机进垒按野手选择。")
            case .runner where choice == .defensiveIndifference:
                Text("确认守方无意阻止才这样记。没有传球也可能是盗垒。")
            case .runner where choice == .looseBallOut:
                Text("无人因漏球进垒，记录传杀，不加暴投、捕逸或盗垒失败。")
            case .runner where choice != nil:
                Text("按实际顺序记录投手牵制和后续传接，牵制不增加投球数。")
            default: EmptyView()
            }
        }
        .font(.footnote).foregroundStyle(BMTheme.secondaryText)
    }

    private func needsRoute(_ value: PitchRulingCase) -> Bool {
        value.isError || (value.creditsPutout && value != .thirdStrikeAutomatic) || value == .rundownEscape
    }

    private func routeEditor(_ value: PitchRulingCase) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(value.isError ? "按传接顺序点选，最后一位记失误" :
                    (value.creditsPutout ? "按传接顺序点选，最后一位记刺杀" : "按传接顺序点选守位"))
                .font(.footnote)
            HStack {
                Text(route.isEmpty ? "尚未选择守位" : route.map(String.init).joined(separator: " → "))
                    .font(.headline)
                Spacer()
                Button("撤回一步") { updateRoute(Array(route.dropLast()), value) }
                    .buttonStyle(.borderless)
                    .disabled(route.isEmpty || (value.runnerKind != nil && route.count == 1))
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 76))], spacing: 6) {
                ForEach(fielders.sorted { $0.primaryPosition.rawValue < $1.primaryPosition.rawValue }) { player in
                    let position = player.primaryPosition.rawValue
                    Button {
                        updateRoute(route + [position], value)
                    } label: {
                        Text("\(position) \(player.primaryPosition.shortName)").font(.subheadline.weight(.semibold))
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background(BMTheme.background, in: RoundedRectangle(cornerRadius: 10))
                    }
                    .buttonStyle(.plain)
                    .disabled(route.last == position || route.count >= 50)
                    .accessibilityIdentifier("pitch-route-\(position)")
                    .accessibilityLabel("\(player.primaryPosition.fullName) \(player.compactName)")
                }
            }
        }
    }

    private func updateRoute(_ positions: [Int], _ value: PitchRulingCase) {
        ruling = value.ruling(route: positions, origin: ruling?.pitchOrigin, error: value.isError ? positions.last : nil)
    }

    private func choose(_ new: PitchRulingCase?) {
        guard let new else { ruling = nil; return }
        switch command {
        case .pitch(.ball):
            ruling = new.ruling(advances: ruling?.pitchAdvances ?? [])
        case .droppedThirdStrike(var runners):
            guard let i = runners.firstIndex(where: { $0.origin == .batter }) else { return }
            runners[i].destination = automatic || new.creditsPutout ? .out : .base(.first)
            command = .droppedThirdStrike(runners)
            let positions: [Int] = switch new {
            case .thirdStrikeOut, .thirdStrikeCatchError: [2, 3]
            case .thirdStrikeThrowError: [2]
            default: []
            }
            ruling = new.ruling(route: positions, error: new.isError ? positions.last : nil)
        case .runner:
            changeRunner(new, origin: ruling?.pitchOrigin ?? moves.first { $0.destination != .hold }?.originNumber ?? moves.first?.originNumber)
        default: break
        }
    }

    private func changeRunner(_ new: PitchRulingCase, origin: Int?) {
        guard case .runner(_, var runners, let timing, _) = command, let kind = new.runnerKind else { return }
        let oldOrigin = ruling?.pitchOrigin
        let positions = new == .defensiveIndifference ? [] : (route.isEmpty ? [new == .looseBallOut ? 2 : 1] : route)
        for i in runners.indices {
            runners[i].defense = nil
            if runners[i].originNumber == origin {
                if new.creditsPutout { runners[i].destination = .out }
                else if !runners[i].advances { runners[i].destination = Self.destination(runners[i].originNumber + 1) }
            } else if runners[i].originNumber == oldOrigin || runners[i].destination == .out {
                runners[i].destination = .hold
            }
        }
        command = .runner(kind, runners, timing)
        ruling = new.ruling(route: positions, origin: new == .defensiveIndifference ? nil : origin, error: new.isError ? positions.last : nil)
    }

    private static func destination(_ base: Int) -> RunnerDestination {
        Base(rawValue: base).map(RunnerDestination.base) ?? .score
    }

    private func destinations(_ runner: RunnerDecision) -> [RunnerDestination] {
        switch command {
        case .pitch(.ball):
            guard choice != nil, let forced = before.forcedAdvanceDecisions(for: before.currentBatter)
                .first(where: { $0.id == runner.id }) else { return [] }
            return [forced.destination] + ((forced.arrivalNumber + 1)..<5).map(Self.destination)
        case .droppedThirdStrike where choice == nil && !automatic:
            // A pending legacy ruling still accepts the actual end locations.
            let bases = ((runner.originNumber + 1)..<5).map(Self.destination)
            return (runner.origin == .batter ? [] : [.hold]) + bases + [.out]
        case .droppedThirdStrike where runner.origin == .batter: return []
        case .runner where choice == .looseBallOut: return []
        case .runner where choice == nil: return []
        default:
            let primary = choice?.runnerKind != nil && runner.originNumber == ruling?.pitchOrigin
            if primary && choice?.creditsPutout == true { return [] }
            return (primary ? [] : [.hold]) + ((runner.originNumber + 1)..<5).map(Self.destination)
        }
    }

    private func set(_ runner: RunnerDecision, to destination: RunnerDestination) {
        var changed = moves
        guard let index = changed.firstIndex(where: { $0.id == runner.id }) else { return }
        changed[index].destination = destination
        switch command {
        case .pitch(.ball):
            let forced = before.forcedAdvanceDecisions(for: before.currentBatter)
            var extra: [Int] = []
            for (initial, final) in zip(forced, changed) where final.arrivalNumber > initial.arrivalNumber {
                extra += [final.originNumber, final.arrivalNumber]
            }
            ruling = choice?.ruling(advances: extra).editorSubmission(for: command)
        case .droppedThirdStrike: command = .droppedThirdStrike(changed)
        case .runner(let kind, _, let timing, let responsibility):
            command = .runner(kind, changed, timing, responsibility: responsibility)
        default: break
        }
    }
}

struct PitchRulingSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var store: GameStore
    let entry: PitchRulingEntry
    @State private var before: GameState
    @State private var command: HistoryCommand
    @State private var ruling: PlayRuling?
    @State private var pitch: RunnerPitchEntry = .independent
    @State private var selected: UUID?
    @State private var preview = false
    @State private var timing = false

    init(_ entry: PitchRulingEntry, store: GameStore) {
        self.entry = entry
        let game = store.game
        _before = State(initialValue: game)
        let initial: HistoryCommand
        var value: PlayRuling?
        switch entry {
        case .walk:
            initial = .pitch(.ball)
        case .strikeout:
            let runners = store.canReachOnDroppedThirdStrike ? store.fourthBallDecisions() : store.droppedThirdStrikeDecisions()
            initial = .droppedThirdStrike(runners)
            if !store.canReachOnDroppedThirdStrike { value = PitchRulingCase.thirdStrikeAutomatic.ruling() }
        case .rundown, .looseBall:
            let loose = entry == .looseBall
            let kind: RunnerEventKind = loose ? .tagOut : .pickoff
            let runners = store.suggestedRunnerEventDecisions(for: kind)
            initial = .runner(kind, runners, nil)
            value = (loose ? PitchRulingCase.looseBallOut : .rundownBack)
                .ruling(route: [loose ? 2 : 1], origin: runners.first?.originNumber)
        case .indifference:
            initial = .runner(.relayAdvance, store.suggestedRunnerEventDecisions(for: .relayAdvance), nil)
            value = PitchRulingCase.defensiveIndifference.ruling()
        }
        _command = State(initialValue: initial)
        _ruling = State(initialValue: value)
        let moves = initial.pitchMoves(before: game, ruling: value)
        _selected = State(initialValue: moves.first { $0.arrivalNumber != 4 && $0.destination != .hold }?.id ?? moves.first?.id)
    }

    private var moves: [RunnerDecision] { command.pitchMoves(before: before, ruling: ruling) }

    var body: some View {
        if timing {
            ThirdOutTimingSheet(title: entry.title, final: moves) { runCounts, count in
                save(runCounts: runCounts, count: count)
            }
        } else {
            NavigationStack {
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        RunnerBoardOverview(decisions: moves, selectedRunnerID: $selected, showsPreview: preview)
                        if !preview {
                            BMCard {
                                PitchRulingCorrectionEditor(ruling: $ruling, command: $command, before: before,
                                                            fielders: store.activeFielders, entry: entry, selected: selected)
                            }
                            if entry == .looseBall { RunnerPitchPicker(selection: $pitch) }
                        } else {
                            if let ruling { Text(ruling.pitchDescription).font(.headline) }
                            ForEach(moves) { runner in
                                Text("\(runner.origin.title) \(runner.player.compactName) → \(runner.destination.title)")
                            }
                        }
                    }.padding(18)
                }
                .safeAreaInset(edge: .top) {
                    RunnerBoardModePicker(showsPreview: $preview)
                        .padding(.horizontal, 18).padding(.vertical, 8).background(BMTheme.background)
                }
                .safeAreaInset(edge: .bottom) {
                    Button("确认本球") {
                        if case .runner(let kind, let moves, _, _) = command,
                           store.runnerEventNeedsTimingDecision(kind, decisions: moves) {
                            timing = true
                        } else { save() }
                    }
                    .buttonStyle(PrimaryButtonStyle())
                    .disabled(!RunnerBaseLayout(decisions: moves).conflictingBases.isEmpty)
                    .accessibilityIdentifier("confirm-runners")
                    .padding(.horizontal, 18).padding(.vertical, 10).background(BMTheme.background)
                }
                .bmScreenBackground()
                .navigationTitle(entry.title)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("返回") { dismiss() } }
                }
                .onChange(of: ruling?.pitchOrigin) { origin in
                    if let origin { selected = moves.first { $0.originNumber == origin }?.id }
                }
            }
        }
    }

    private func save(runCounts: Bool? = nil, count: Int? = nil) {
        guard before.scoringEvents?.last?.id == store.game.scoringEvents?.last?.id,
              before.situationSnapshot == store.game.situationSnapshot else {
            store.actionErrorMessage = "场上局面已变化，请返回重新核对。"
            return
        }
        let success: Bool
        switch command {
        case .pitch(.ball): success = store.recordPitch(.ball, playRuling: ruling)
        case .droppedThirdStrike(let decisions):
            success = store.recordDroppedThirdStrike(decisions: decisions, playRuling: ruling)
        case .runner(let kind, let decisions, _, _):
            let result = RunnerDecision.timed(decisions, final: decisions, first: count)
            success = store.recordRunnerEvent(kind, decisions: result, timingRunCounts: runCounts,
                                              runnerPitch: pitch.pitch, amendLastPitch: pitch.amendsLast, playRuling: ruling)
        default: return
        }
        if success && store.actionErrorMessage == nil { dismiss() } else { timing = false }
    }
}

struct RunnerPitchPicker: View {
    @EnvironmentObject private var store: GameStore
    @Binding var selection: RunnerPitchEntry

    var body: some View {
        BMCard {
            VStack(alignment: .leading, spacing: 4) {
                RunnerAssignmentPicker(title: "原投球", value: selection.title,
                                       identifier: "runner-pitch", selection: $selection) {
                    Text("独立跑垒").tag(RunnerPitchEntry.independent)
                    if let last = store.lastAttachablePitch {
                        Text("补入上一球 · \(last.title)").tag(RunnerPitchEntry.previous(last))
                    }
                    if store.game.balls < 3 {
                        Text("本球坏球").tag(RunnerPitchEntry.current(.ball))
                    }
                    if store.game.strikes < 2 {
                        Text("本球看好球").tag(RunnerPitchEntry.current(.calledStrike))
                        Text("本球挥空").tag(RunnerPitchEntry.current(.swingingStrike))
                    }
                }
                Text(selection.amendsLast ? "保留上一球的投球结果，合为一条记录。" :
                     selection.pitch == nil ? "本条不增加投球数。" : "本次投球和跑垒一起记录。")
                    .font(.footnote).foregroundStyle(BMTheme.secondaryText)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
