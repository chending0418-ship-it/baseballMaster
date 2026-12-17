import SwiftUI

/// Shared by traditional scoring and the situation review sheet. The original
/// decisions remain editable when the umpire's award supersedes the play.
struct BattingRulingEditor: View {
    let game: GameState
    let outcome: PlayOutcome
    @Binding var decisions: [RunnerDecision]
    @Binding var playRuling: PlayRuling?
    var followUps: [PlayAction] = []
    var defense: DefensivePlay?
    @State private var expanded = false

    private var call: BattingCall? { playRuling?.battingDecision }
    private var third: BattingThirdOut? { playRuling?.thirdDecision }
    private var observed: [RunnerDecision] { PlayAction.finalDecisions(decisions, followUps: followUps) }
    private var fielders: [Player] {
        game.fieldingTeam.players.filter { game.fieldingPlayerIDs.contains($0.id) }
            .sorted { $0.primaryPosition.rawValue < $1.primaryPosition.rawValue }
    }
    private var canChooseThird: Bool {
        game.outs + observed.filter { $0.destination == .out }.count == 3 && call != .interferenceAward
    }
    private var calls: [BattingCall] {
        BattingCall.allCases.filter {
            $0.available(for: outcome, game: game) && (followUps.isEmpty || !$0.replacesDefense)
        }
    }

    var body: some View {
        if (!calls.isEmpty || canChooseThird || playRuling != nil) && (game.rulesSnapshot?.gameMode ?? .standard) == .standard {
            Button {
                expanded.toggle()
            } label: {
                HStack {
                    Text(playRuling?.battingExplanation.isEmpty == false
                         ? (playRuling?.battingExplanation ?? "") : "补充传接、判垒或申诉")
                        .font(.subheadline.weight(.semibold)).multilineTextAlignment(.leading)
                    Spacer(minLength: 8)
                    Image(systemName: expanded ? "chevron.up" : "chevron.down").font(.footnote)
                }.frame(minHeight: 44)
            }
            .accessibilityIdentifier("batting-ruling")
            .onAppear {
                if playRuling != nil { expanded = true }
                if playRuling == nil && [.sacrificeBunt, .sacrificeFly].contains(outcome)
                        && decisions.contains(where: { $0.origin == .batter && $0.destination == .base(.first) }) {
                    expanded = true
                    selectCall(.sacrificeError)
                }
            }
            if expanded {
                VStack(alignment: .leading, spacing: 10) {
                    if !calls.isEmpty {
                        RunnerAssignmentPicker(title: "判罚或传接", value: call?.title ?? "沿用击球结果",
                                               identifier: "batting-call", selection: Binding(get: { call }, set: selectCall)) {
                            Text("沿用击球结果").tag(nil as BattingCall?)
                            ForEach(calls) { item in Text(item.title).tag(Optional(item)) }
                        }
                    }
                    if let call { editor(for: call) }
                    if canChooseThird || third != nil { thirdEditor }
                    if outcome == .homeRun, let winning = BattingRuling.winningRunNumber(game: game),
                       observed.filter({ $0.destination == .score }).count >= winning {
                        Toggle("合法越墙本垒打", isOn: Binding(get: { (playRuling?.walkOffBases ?? 4) == 4 },
                            set: { enabled in edit { $0.walkOffBases = enabled ? 4 : 1 } }))
                        Text("越墙且全员合法踏垒时计全部得分。场内安打计至致胜分，按实际推进判安打价值。")
                            .font(.caption)
                    }
                    if playRuling != nil {
                        Button("移除补充裁决") { selectCall(nil); playRuling = nil }
                            .font(.footnote.bold()).foregroundStyle(BMTheme.red)
                    }
                }.padding(.top, 6)
            }
        }
    }

    @ViewBuilder private func editor(for call: BattingCall) -> some View {
        if call.incompleteDoublePlay {
            ForEach(0..<3, id: \.self) { index in
                fielderPicker(["传球人", "封杀接球人", "一垒接应人"][index], selection: routeBinding(index))
            }
            Text(call == .doublePlayDrop ? "记接球失误和转传者助杀，不加打点。" : "只计封杀，未额外进垒不加失误。")
                .font(.footnote)
        } else if call == .sacrificeError {
            Text(outcome == .sacrificeFly ? "即使接住也能合法得分，才保留牺牲高飞。仅靠漏接得分请改记失误。"
                                         : "请确认触击已推进跑者，打者本应出局。")
                .font(.footnote)
            fielderPicker("失误责任", selection: errorBinding)
        } else if call.throwAward {
            fielderPicker("出界传球人", selection: errorBinding)
            if call != .awardAtPitch {
                Text("出手时最后合法到达的垒位").font(.footnote.bold())
                ForEach(decisions) { move in
                    Picker(move.player.compactName, selection: throwBinding(move.originNumber)) {
                        ForEach(move.originNumber...4, id: \.self) { base in
                            Text(base == 0 ? "未到一垒" : Base(rawValue: base)?.title ?? "本垒").tag(base)
                        }
                    }
                }
            }
            Text("传球出界后为死球，自选定时间点起判给两垒。").font(.footnote)
        }
        if call.throwAward || call == .interferenceAward {
            if call == .interferenceAward && observed.allSatisfy({ $0.arrivalNumber > $0.originNumber }) {
                Text("击跑员及所有原跑者均已推进，沿用击球结果。").font(.footnote)
            } else {
                let awarded = playRuling?.awarded(observed) ?? observed
                Text("判罚后 " + awarded.map { $0.player.compactName + " " + $0.destination.title }.joined(separator: "、"))
                    .font(.footnote).foregroundStyle(BMTheme.green)
                    .accessibilityIdentifier("batting-awarded-preview")
            }
        }
    }

    private var thirdEditor: some View {
        VStack(alignment: .leading, spacing: 8) {
            RunnerAssignmentPicker(title: "有效第三出局", value: third?.title ?? "按本球处理",
                                   identifier: "batting-third-out", selection: Binding(get: { third }, set: selectThird)) {
                Text("按本球处理").tag(nil as BattingThirdOut?)
                ForEach(BattingThirdOut.allCases) { choice in
                    Text(choice.title).tag(Optional(choice))
                }
            }
            if BattingRuling.batterRetirementEndsHalf(game: game, outcome: outcome, decisions: observed) {
                Text("打者未安全到达一垒即构成第三出局，回本垒不计分。").font(.footnote)
            }
            if third?.appeal == true {
                Picker("申诉对象", selection: Binding(get: { playRuling?.appealOrigin }, set: selectRunner)) {
                    Text("请选择").tag(nil as Int?)
                    ForEach(observed.filter { $0.originNumber > 0 || third != .appealEarly }) { move in
                        Text(move.origin.title + " " + move.player.compactName).tag(Optional(move.originNumber))
                    }
                }
                if third == .appealMiss {
                    Picker("漏踩垒位", selection: Binding(get: { playRuling?.appealBase },
                        set: { base in edit { $0.appealBase = base } })) {
                        Text("请选择").tag(nil as Int?)
                        ForEach(1...4, id: \.self) { base in
                            Text(Base(rawValue: base)?.title ?? "本垒").tag(Optional(base))
                        }
                    }
                }
                Text("申诉成立后以裁判认定的第三出局重新核分，只计三个出局。").font(.footnote)
            }
        }
    }

    private func edit(_ change: (inout PlayRuling) -> Void) {
        var value = playRuling ?? PlayRuling()
        change(&value)
        playRuling = value == PlayRuling() ? nil : value
    }

    private func selectCall(_ selected: BattingCall?) {
        let previous = call
        var value = playRuling ?? PlayRuling()
        value.battingCall = selected?.rawValue
        value.battingRoute = nil
        value.battingAtThrow = nil
        value.battingError = nil
        if previous == .sacrificeError && selected != .sacrificeError,
           let index = decisions.firstIndex(where: { $0.origin == .batter }) { decisions[index].destination = .out }
        if let selected {
            let route = defense?.routePositions.map(\.rawValue) ?? []
            if selected.incompleteDoublePlay {
                let combined: [Int]
                if route.count >= 3 {
                    combined = Array(route.suffix(3))
                } else {
                    // Quick ground-out routes often end with the first baseman.
                    // The middle receiver must be a separate, editable choice.
                    let thrower = route.first ?? 6
                    let pivot = route.count == 2 && route[1] != 3 ? route[1] : (thrower == 4 ? 6 : 4)
                    combined = [thrower, pivot, 3]
                }
                value.battingRoute = combined
                if selected == .doublePlayDrop { value.battingError = combined.last }
                for index in decisions.indices {
                    let runner = decisions[index]
                    if runner.originNumber == 1 { decisions[index].destination = .out }
                    else if runner.originNumber == 0 { decisions[index].destination = .base(.first) }
                    else if runner.destination == .out { decisions[index].destination = .hold }
                }
            } else if selected == .sacrificeError {
                if let index = decisions.firstIndex(where: { $0.origin == .batter }) { decisions[index].destination = .base(.first) }
                value.battingError = defense?.errorPosition?.rawValue
                value.battingRoute = route.isEmpty ? nil : route
            } else if selected.throwAward {
                let position = defense?.errorPosition?.rawValue ?? route.last
                value.battingError = position
                value.battingRoute = position.map { [$0] }
                if selected != .awardAtPitch {
                    var positions = Array(repeating: -1, count: 4)
                    for runner in decisions {
                        positions[runner.originNumber] = runner.originNumber + (selected == .awardAllAdvanced ? 1 : 0)
                    }
                    value.battingAtThrow = positions
                }
            } else if selected == .interferenceAward {
                value.battingError = 2
                value.thirdOut = nil
                value.appealOrigin = nil
                value.appealBase = nil
            }
        }
        playRuling = value == PlayRuling() ? nil : value
    }

    private func selectThird(_ choice: BattingThirdOut?) {
        edit { $0.thirdOut = choice?.rawValue; $0.appealOrigin = nil; $0.appealBase = nil }
    }
    private func selectRunner(_ origin: Int?) {
        edit {
            $0.appealOrigin = origin
            $0.appealBase = origin.map { $0 + (third == .appealEarly ? 0 : 1) }
        }
    }
    private func routeBinding(_ index: Int) -> Binding<Int?> {
        Binding(get: {
            guard let positions = playRuling?.battingRoute, positions.indices.contains(index) else { return nil }
            return positions[index]
        }, set: { position in
            guard let position, var route = playRuling?.battingRoute, route.indices.contains(index) else { return }
            route[index] = position
            edit {
                $0.battingRoute = route
                if call == .doublePlayDrop { $0.battingError = route.last }
            }
        })
    }
    private var errorBinding: Binding<Int?> {
        Binding(get: { playRuling?.battingError }, set: { position in
            edit {
                $0.battingError = position
                if call?.throwAward == true { $0.battingRoute = position.map { [$0] } }
            }
        })
    }
    private func throwBinding(_ origin: Int) -> Binding<Int> {
        Binding(get: {
            guard let bases = playRuling?.battingAtThrow, bases.indices.contains(origin) else { return origin }
            return bases[origin]
        }, set: { base in
            guard var bases = playRuling?.battingAtThrow, bases.indices.contains(origin) else { return }
            bases[origin] = base
            edit { $0.battingAtThrow = bases }
        })
    }
    private func fielderPicker(_ label: String, selection: Binding<Int?>) -> some View {
        let selected = fielders.first { $0.primaryPosition.rawValue == selection.wrappedValue }
        return RunnerAssignmentPicker(title: label, value: selected.map { $0.primaryPosition.fullName + " " + $0.compactName } ?? "请选择",
                                      identifier: "batting-fielder-" + label, selection: selection) {
            if call?.incompleteDoublePlay != true { Text("请选择").tag(nil as Int?) }
            ForEach(fielders) { player in
                Text(player.primaryPosition.fullName + " " + player.compactName).tag(Optional(player.primaryPosition.rawValue))
            }
        }
    }
}
