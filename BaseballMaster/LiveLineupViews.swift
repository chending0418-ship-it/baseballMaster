import SwiftUI

/// Edits stay local until the entire lineup is validated and saved as one action.
struct LiveLineupEditor: View {
    @EnvironmentObject private var store: GameStore
    @State var draft: LiveLineupDraft
    let onCancel: () -> Void
    let onSaved: () -> Void
    var sharedRosterID: UUID? = nil
    var submitRemote: ((LiveLineupDraft) -> Bool)? = nil
    @State private var addingPlayer = false
    @State private var editingPlayer: Player?
    @State private var replacement: LineupReplacement?
    @State private var saved = false
    @State private var confirmExit = false
    @State private var proposedDH: Player?
    @State private var returnAfterPitcherConfirmation = false

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text(submitRemote != nil || store.activeStoredGame?.schedulePublication != nil ? "确认双方阵容后提交；生效位置由局面记录端核对。" : store.isPregame ? "开赛前可修改先发、棒次和守位，确认后按新阵容开赛。" : "姓名与号码更正同步球队名单。赛中排序保留当前打者及球数，换人接替原棒次和守位。")
                        .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                }
                if saved && !draft.hasChanges {
                    Section { Label("已保存，可继续调整或点完成返回", systemImage: "checkmark.circle.fill")
                        .foregroundStyle(BMTheme.green).accessibilityIdentifier("lineup-saved") }
                }
                if draft.allowsPregameOrderChanges && !draft.bench.isEmpty {
                    Section("开赛前增加打者") {
                        ForEach(draft.bench) { player in
                            Button("加入打序 · \(player.compactName)") { draft.addExtraHitter(player.id) }
                        }
                    }
                }
                if draft.isPregame, !draft.allowsTwoWayPlayer, draft.designatedHitterID != nil,
                   let p = draft.pitcherID, let pitcher = draft.player(p) {
                    Section("先发投手 P · 不打击") {
                        playerMenu(pitcher)
                        Button("投手和 DH 互换") { proposedDH = pitcher }
                    }
                }
                Section("打序 · 长按右侧把手拖动") {
                    ForEach(Array(draft.battingOrderIDs.enumerated()), id: \.element) { index, id in
                        if let player = draft.player(id) {
                            HStack(spacing: 6) {
                                Text("\(index + 1)").font(.headline.monospacedDigit())
                                    .frame(width: 26)
                                playerMenu(player)
                                Spacer(minLength: 0)
                                Button { draft.moveBatter(from: index, to: index - 1) } label: {
                                    Image(systemName: "arrow.up").frame(width: 40, height: 44)
                                }
                                .buttonStyle(.borderless).disabled(index == 0)
                                .accessibilityLabel("\(player.name) 棒次前移")
                                .accessibilityIdentifier("lineup-up-\(index + 1)")
                                Button { draft.moveBatter(from: index, to: index + 1) } label: {
                                    Image(systemName: "arrow.down").frame(width: 40, height: 44)
                                }
                                .buttonStyle(.borderless).disabled(index == draft.battingOrderIDs.count - 1)
                                .accessibilityLabel("\(player.name) 棒次后移")
                                .accessibilityIdentifier("lineup-down-\(index + 1)")
                            }
                        }
                    }
                    .onMove { offsets, destination in draft.moveBatters(from: offsets, to: destination) }
                }
                let defenseOnly = draft.fieldingIDs.filter { !draft.battingOrderIDs.contains($0) }
                if !defenseOnly.isEmpty && !(draft.isPregame && !draft.allowsTwoWayPlayer && draft.designatedHitterID != nil) {
                    Section("只参与守备") {
                        ForEach(defenseOnly, id: \.self) { id in
                            if let player = draft.player(id) { playerMenu(player) }
                        }
                    }
                }
                Section("替补 · 包括已换下球员") {
                    Button("添加本场队员", systemImage: "person.badge.plus") { addingPlayer = true }
                        .accessibilityIdentifier("lineup-add-player").disabled(draft.players.count >= 200)
                    if draft.bench.isEmpty { Text("暂无可替换球员").foregroundStyle(.secondary) }
                    ForEach(draft.bench) { player in
                        Button { editingPlayer = player } label: { playerLabel(player, active: false) }
                            .accessibilityIdentifier("lineup-bench-\(player.id)")
                    }
                }
                if draft.hasChanges {
                    Section("待保存的调整") {
                        ForEach(Array(draft.changes.enumerated()), id: \.offset) { _, change in
                            Text(change).font(.footnote)
                        }
                    }
                }
                if let issue = draft.validationMessage {
                    Section { Text(issue).foregroundStyle(BMTheme.orange) }
                }
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle("\(draft.team.shortName) · 阵容")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(draft.hasChanges ? "返回" : "完成") {
                        if draft.hasChanges { confirmExit = true } else { onCancel() }
                    }.accessibilityIdentifier("lineup-finish")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存", action: save)
                        .disabled(!draft.hasChanges || draft.validationMessage != nil)
                        .accessibilityIdentifier("lineup-save")
                }
            }
            .sheet(isPresented: $addingPlayer) {
                let own = store.activeStoredGame
                let cloud = own?.isHome == draft.isHomeTeam ? own?.schedulePublication?.teamID : nil
                MatchBenchAddition(draft: $draft, sharedRosterID: submitRemote == nil ? cloud : sharedRosterID)
            }
            .sheet(item: $editingPlayer) { player in
                MatchPlayerProfileEditor(player: player, matchOnly: submitRemote != nil || store.activeStoredGame?.schedulePublication != nil) { chinese, english, numbers in
                    draft.updateProfile(playerID: player.id, chineseName: chinese, englishName: english, numberTexts: numbers)
                }
            }
            .sheet(item: $replacement) { selection in
                NavigationStack {
                    List {
                        Section {
                            Text(selection.battingOnly ? "新球员接替 DH 棒次，原投手继续投球。" :
                                 (selection.pitchingOnly ? "新投手接管投球，原投手继续担任 DH。" : "新球员接管原球员的棒次、守位和垒位。"))
                                .font(.footnote)
                        }
                        ForEach(draft.replacementCandidates(for: selection.player.id)) { player in
                            Button {
                                if draft.replace(selection.player.id, with: player.id, pitchingOnly: selection.pitchingOnly, battingOnly: selection.battingOnly) {
                                    replacement = nil
                                }
                            } label: { playerLabel(player, active: false) }
                                .accessibilityIdentifier("lineup-replace-with-\(player.id)")
                        }
                        if draft.replacementCandidates(for: selection.player.id).isEmpty { Text("暂无可替换球员") }
                    }
                    .navigationTitle("替换 \(selection.player.name)")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { replacement = nil } } }
                }
            }
            .alert("确认调整先发？", isPresented: Binding(get: { proposedDH != nil }, set: { if !$0 { proposedDH = nil } }),
                   presenting: proposedDH) { player in
                Button("确认") { draft.swapStartingDH(with: player.id); proposedDH = nil }
                Button("取消", role: .cancel) { proposedDH = nil }
            } message: { player in
                if let dh = draft.designatedHitterID.flatMap(draft.player) {
                    Text("\(player.compactName) 担任 DH，\(dh.compactName) 接替\(player.primaryPosition.fullName)。")
                }
            }
            .interactiveDismissDisabled(draft.hasChanges)
            .confirmationDialog("还有未保存的阵容调整", isPresented: $confirmExit, titleVisibility: .visible) {
                Button("保存并返回") {
                    returnAfterPitcherConfirmation = true
                    if saveDraft() { onCancel() }
                }
                    .disabled(draft.validationMessage != nil)
                Button("放弃调整并返回", role: .destructive, action: onCancel)
                Button("继续调整", role: .cancel) {}
            }
            .pitcherChangeConfirmation(store, isLineupEditor: true) {
                didSaveDraft()
                if returnAfterPitcherConfirmation { onCancel() }
            }
            .gameActionErrorAlert(store)
        }
    }

    private func save() { returnAfterPitcherConfirmation = false; _ = saveDraft() }

    @discardableResult
    private func saveDraft() -> Bool {
        if let submitRemote { return submitRemote(draft) }
        guard store.requestLineupChange(.lineup(draft)) else { return false }
        didSaveDraft()
        return true
    }

    private func didSaveDraft() {
        draft = store.lineupDraft(forHomeTeam: draft.isHomeTeam)
        saved = true
        onSaved()
    }

    private func playerLabel(_ player: Player, active: Bool) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("\(player.numbersText) \(player.name)").font(.subheadline.bold())
                .foregroundStyle(BMTheme.navy)
            if active {
                Text(role(for: player)).font(.caption).foregroundStyle(BMTheme.green)
            }
        }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
    }

    private func role(for player: Player) -> String {
        var roles: [String] = []
        if draft.fieldingIDs.contains(player.id) { roles.append(player.primaryPosition.fullName) }
        if draft.designatedHitterID == player.id { roles.append("DH") }
        if draft.batterAnchorID == player.id {
            roles.append(draft.source.isTop != draft.isHomeTeam ? "当前打者" : "下一位打者")
        }
        if let base = Base.allCases.first(where: { draft.runners[$0]?.id == player.id }) { roles.append(base.title + "跑者") }
        return roles.joined(separator: " · ")
    }

    private func playerMenu(_ player: Player) -> some View {
        Menu {
            if draft.allowsPregameOrderChanges && !draft.fieldingIDs.contains(player.id) {
                Button("移出打序", role: .destructive) { draft.removeExtraHitter(player.id) }
                    .disabled(draft.battingOrderIDs.count <= 10)
            }
            Button("更正姓名／号码") { editingPlayer = player }
            Button("换人（接替棒次与守位）") { replacement = LineupReplacement(player: player, pitchingOnly: false) }
            if draft.isPregame, !draft.allowsTwoWayPlayer, draft.designatedHitterID != nil,
               draft.fieldingIDs.contains(player.id), player.id != draft.pitcherID {
                Button("指定打击 DH") { proposedDH = player }
            }
            if !draft.isPregame, draft.allowsTwoWayPlayer, player.id == draft.pitcherID, player.id == draft.designatedHitterID {
                Button("只换 DH（保留原投手）") { replacement = LineupReplacement(player: player, pitchingOnly: false, battingOnly: true) }
                Button("只换投手（原投手继续 DH）") { replacement = LineupReplacement(player: player, pitchingOnly: true) }
            }
            if draft.source.rulesSnapshot?.isSlowPitch == true && !draft.fieldingIDs.contains(player.id) {
                Menu("进入守备（棒次不变）") {
                    ForEach(draft.fieldingIDs, id: \.self) { outgoingID in
                        if let outgoing = draft.player(outgoingID) {
                            Button("接替 \(outgoing.name) · \(outgoing.primaryPosition.shortName)") { draft.rotateIntoFielding(playerID: player.id, replacing: outgoingID) }
                        }
                    }
                }
            }
            if draft.fieldingIDs.contains(player.id) {
                Menu("调整守位") {
                    ForEach(draft.source.rulesSnapshot?.positions ?? store.availableFieldPositions) { position in
                        Button(position.fullName) { draft.changePosition(playerID: player.id, to: position) }
                    }
                }
            }
        } label: { playerLabel(player, active: true) }
            .accessibilityIdentifier("lineup-player-\(player.id)")
    }
}

private struct MatchBenchAddition: View {
    @EnvironmentObject private var store: GameStore
    @Environment(\.dismiss) private var dismiss
    @Binding var draft: LiveLineupDraft
    let sharedRosterID: UUID?
    @State private var name = ""
    @State private var number = ""
    @State private var duplicate: Player?

    private var available: [Player] {
        let local = (store.teams + store.opponentTeams).filter { $0.id == draft.team.id }
        let mapped = store.teamSharing.state.bindings.first { $0.localTeamID == draft.team.id }?.cloudTeamID
        let sources = local + store.teamSharing.sharedRosterTeams.filter {
            $0.id == draft.team.id || $0.id == (sharedRosterID ?? mapped)
        }
        let occupied = Set((draft.players + (draft.isHomeTeam ? draft.source.awayTeam : draft.source.homeTeam).players).map(\.id))
        var seen = occupied
        return sources.flatMap(\.players)
            .filter { seen.insert($0.id).inserted }.sorted(by: Player.rosterOrder)
    }

    private func add(_ player: Player) {
        if draft.addBenchPlayer(player) { dismiss() }
    }

    private func check(_ player: Player) {
        let names = [player.chineseName, player.englishName].filter { !$0.isEmpty }
        if draft.players.contains(where: {
            !Set($0.numberTexts).isDisjoint(with: player.numberTexts) ||
            names.contains($0.chineseName) || names.contains($0.englishName)
        }) { duplicate = player } else { add(player) }
    }

    var body: some View {
        NavigationStack {
            Form {
                if !available.isEmpty {
                    Section("从球队名册补选") {
                        ForEach(available) { player in Button(player.compactName) { check(player) } }
                    }
                }
                Section("登记本场临时队员") {
                    TextField("姓名（选填）", text: $name).accessibilityIdentifier("bench-player-name")
                    TextField("背号（0、00 或 1–99）", text: $number).keyboardType(.numberPad).accessibilityIdentifier("bench-player-number")
                    Button("加入替补") {
                        var player = Player(chineseName: name.trimmingCharacters(in: .whitespacesAndNewlines),
                                            englishName: "", numbers: [Int(number) ?? 0])
                        player.jerseyNumbers = [number]
                        check(player)
                    }.disabled(!Player.validNumberTexts([number]) || name.count > 80).accessibilityIdentifier("bench-player-add")
                }
            }
            .navigationTitle("添加本场队员")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
            .alert("本场已有同名或同背号队员", isPresented: Binding(get: { duplicate != nil }, set: { if !$0 { duplicate = nil } }), presenting: duplicate) { player in
                Button("确认是另一名队员") { add(player) }
                Button("返回核对", role: .cancel) {}
            }
        }
    }
}

private struct LineupReplacement: Identifiable {
    let id = UUID()
    let player: Player
    let pitchingOnly: Bool
    var battingOnly = false
}

private struct MatchPlayerProfileEditor: View {
    @Environment(\.dismiss) private var dismiss
    let player: Player
    let matchOnly: Bool
    let onSave: (String, String, [String]) -> Bool
    @State private var chineseName: String
    @State private var englishName: String
    @State private var numbers: String

    init(player: Player, matchOnly: Bool, onSave: @escaping (String, String, [String]) -> Bool) {
        self.player = player
        self.matchOnly = matchOnly
        self.onSave = onSave
        _chineseName = State(initialValue: player.chineseName)
        _englishName = State(initialValue: player.englishName)
        _numbers = State(initialValue: player.numberTexts.joined(separator: ", "))
    }
    private var numberTexts: [String] {
        numbers.replacingOccurrences(of: "，", with: ",").components(separatedBy: ",")
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
    }
    var body: some View {
        NavigationStack {
            Form {
                Section(matchOnly ? "本场球员资料" : "球员资料 · 同步球队名单") {
                    TextField("中文名", text: $chineseName).accessibilityIdentifier("lineup-chinese-name")
                    TextField("英文名", text: $englishName).accessibilityIdentifier("lineup-english-name")
                    TextField("背号", text: $numbers).accessibilityIdentifier("lineup-numbers")
                    Text("支持 0、00、1–99；多个背号用逗号分隔。姓名可留空，沿用号码显示。")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                Section {
                    Text(matchOnly ? "订正本场姓名和背号，保留球员身份和已有逐球记录。" : "保留同一球员的全部本场统计。已有逐球文字保留原文，保存阵容时同时更新球队名单，以后新建比赛使用更正后的资料。")
                        .font(.footnote)
                }
            }
            .navigationTitle("更正球员资料")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") { if onSave(chineseName, englishName, numberTexts) { dismiss() } }
                        .disabled(!Player.validNumberTexts(numberTexts))
                        .accessibilityIdentifier("lineup-profile-done")
                }
            }
        }
    }
}

/// Only the runners who are out need to be identified when a double/triple play ends the half.
struct HalfEndingOutsSheet: View {
    @Environment(\.dismiss) private var dismiss
    let runners: [RunnerDecision]
    let requiredOuts: Int
    let onConfirm: (Set<UUID>) -> Void
    @State private var selected: Set<UUID> = []

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text("打者已出局，再选择 \(requiredOuts) 名实际出局的跑者。确认后交换攻守，无需安排其余跑者的垒位。")
                }
                ForEach(runners) { runner in
                    Button {
                        if !selected.insert(runner.player.id).inserted { selected.remove(runner.player.id) }
                    } label: {
                        HStack {
                            Text("\(runner.origin.title) · \(runner.player.compactName)")
                            Spacer()
                            Image(systemName: selected.contains(runner.player.id) ? "checkmark.circle.fill" : "circle")
                        }.frame(minHeight: 44)
                    }
                    .accessibilityIdentifier("terminal-out-\(runner.player.id)")
                }
            }
            .navigationTitle("确认出局者")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("交换攻守") { onConfirm(selected) }
                        .disabled(selected.count != requiredOuts)
                        .accessibilityIdentifier("confirm-terminal-outs")
                }
            }
        }
    }
}

struct HalfEndingRunnerSheet: View {
    @Environment(\.dismiss) private var dismiss
    let runners: [RunnerDecision]
    let allowsScoring: Bool
    let onConfirm: (UUID, Set<UUID>) -> Void
    @State private var outID: UUID?
    @State private var scorerIDs: Set<UUID> = []

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text(allowsScoring
                         ? "选择第三出局的跑者。如同球有人回本垒，勾选后确认得分先后；其余跑者无需安排垒位。"
                         : "选择被封杀的跑者，形成第三出局后直接交换攻守。")
                        .font(.footnote)
                }
                Section("谁出局了？") {
                    ForEach(runners) { runner in
                        Button {
                            outID = runner.player.id
                            scorerIDs.remove(runner.player.id)
                        } label: {
                            HStack {
                                Text("\(runner.origin.title) · \(runner.player.compactName)")
                                Spacer()
                                Image(systemName: outID == runner.player.id ? "checkmark.circle.fill" : "circle")
                            }.frame(minHeight: 44)
                        }
                        .accessibilityIdentifier("third-out-runner-\(runner.player.id)")
                    }
                }
                if allowsScoring, outID != nil, runners.count > 1 {
                    Section("同球回本垒的跑者（如有）") {
                        ForEach(runners.filter { $0.player.id != outID }) { runner in
                            Toggle(runner.player.compactName, isOn: Binding(
                                get: { scorerIDs.contains(runner.player.id) },
                                set: { if $0 { scorerIDs.insert(runner.player.id) } else { scorerIDs.remove(runner.player.id) } }
                            ))
                        }
                    }
                }
            }
            .navigationTitle("第三出局")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(scorerIDs.isEmpty ? "交换攻守" : "确认得分先后") {
                        if let outID { onConfirm(outID, scorerIDs) }
                    }
                    .disabled(outID == nil)
                    .accessibilityIdentifier("confirm-third-out-runner")
                }
            }
        }
    }
}
