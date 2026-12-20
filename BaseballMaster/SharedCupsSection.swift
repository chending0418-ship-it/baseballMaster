import SwiftUI

struct SharedCupsSection: View {
    @EnvironmentObject private var store: GameStore
    @State private var editing: SharedCupSelection?
    @State private var selection: UUID?
    @State private var search = ""
    let showStats: (UUID, String) -> Void

    var body: some View {
        let teams = store.sharedCupTeams
        if let team = teams.first(where: { $0.id == selection }) ?? teams.first {
            VStack(alignment: .leading, spacing: 12) {
                if teams.count > 1 {
                    Picker("共享球队", selection: Binding(get: { team.id }, set: { selection = $0 })) {
                        ForEach(teams) { club in Text(club.name).tag(club.id) }
                    }.pickerStyle(.menu).accessibilityIdentifier("shared-cup-team")
                }
                SectionHeader(title: "球队赛会", subtitle: "全队可见")
                teamCard(team)
            }
            .id(team.id)
            .onChange(of: team.id) { _ in search = "" }
            .task(id: store.sharedCupsRefreshKey) {
                await store.teamSharing.connectOnce()
                await store.refreshSharedCups(teamID: team.id)
            }
            .sheet(item: $editing) { selection in
                NavigationStack { SharedCupEditor(selection: selection) }
                    .tint(BMTheme.green)
            }
        }
    }

    private func teamCard(_ team: SharedTeamSummary) -> some View {
        let directory = store.teamSharing.sharedCups
        let scope = store.sharedCupScope(team)
        return BMCard {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text(team.name).font(.headline).foregroundStyle(BMTheme.navy)
                    Text(team.role.title).font(.footnote).foregroundStyle(BMTheme.secondaryText)
                    Spacer()
                    if directory.loading(team.id) {
                        ProgressView().frame(width: 44, height: 44)
                    } else {
                        Button {
                            Task {
                                await store.teamSharing.connect()
                                await store.refreshSharedCups(teamID: team.id)
                            }
                        } label: {
                            Image(systemName: "arrow.clockwise").frame(width: 44, height: 44)
                        }.accessibilityLabel("刷新\(team.name)的赛会")
                    }
                }
                if let message = directory.failures[team.id] {
                    Text(message).font(.subheadline).foregroundStyle(BMTheme.orange)
                }
                if let scope {
                    let synced = Set(scope.games.filter { !$0.observation }.map(\.id))
                    if scope.page.cups.isEmpty {
                        Text(team.role == .admin ? "新建赛会后，可把本队已共享的比赛分组。" : "球队还没有赛会，管理员创建后会显示在这里。")
                            .font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                    }
                    let searchable = scope.page.cups.count > 6
                    if searchable {
                        TextField("搜索球队赛会", text: $search)
                            .textFieldStyle(.roundedBorder).autocorrectionDisabled()
                    }
                    let choices = scope.page.cups.reversed().filter {
                        !searchable || search.isEmpty || $0.name.localizedCaseInsensitiveContains(search)
                    }
                    if searchable && choices.isEmpty {
                        Text("没有匹配的球队赛会").foregroundStyle(BMTheme.secondaryText)
                    }
                    ForEach(choices) { cup in
                        let ready = !synced.isDisjoint(with: cup.gameIDs)
                        Divider()
                        HStack(spacing: 12) {
                            Button {
                                editing = SharedCupSelection(team: team, cup: cup)
                            } label: {
                                HStack(spacing: 10) {
                                    Image(systemName: "trophy.fill").foregroundStyle(BMTheme.green)
                                    VStack(alignment: .leading, spacing: 5) {
                                        Text(cup.name).font(.headline).foregroundStyle(BMTheme.navy)
                                        Text("\(cup.gameIDs.count) 场 · " + actionTitle(team.role))
                                            .font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                                    }
                                    Spacer(minLength: 0)
                                    Image(systemName: "chevron.right").font(.caption)
                                }.frame(minHeight: 50).contentShape(Rectangle())
                            }.buttonStyle(.plain).accessibilityIdentifier("shared-cup-open-\(cup.name)")
                            if ready {
                                Button("查看统计") {
                                    showStats(team.id, cup.seasonID(teamID: team.id))
                                }.font(.subheadline.weight(.semibold)).frame(minHeight: 44)
                                    .accessibilityIdentifier("shared-cup-stats-\(cup.name)")
                            }
                        }
                        if !ready && !cup.gameIDs.isEmpty {
                            Text("还没有可统计的本队比赛，可刷新球队资料后再查看。")
                                .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                        }
                    }
                    if team.role == .admin {
                        Button {
                            editing = SharedCupSelection(team: team, cup: nil)
                        } label: {
                            Label("新建球队赛会", systemImage: "plus")
                        }.buttonStyle(SecondaryButtonStyle(color: BMTheme.green))
                            .accessibilityIdentifier("shared-cup-create-\(team.name)")
                    }
                }
            }
        }
    }

    private func actionTitle(_ role: SharedTeamRole) -> String {
        switch role {
        case .admin: return "管理赛会"
        case .scorer: return "查看或加入比赛"
        case .member: return "查看比赛"
        }
    }
}

private struct SharedCupSelection: Identifiable {
    let id = UUID()
    let team: SharedTeamSummary
    let cup: SharedCup?
}

private struct SharedCupEditor: View {
    @EnvironmentObject private var store: GameStore
    @Environment(\.dismiss) private var dismiss
    let selection: SharedCupSelection
    @State private var name: String
    @State private var selected: Set<UUID>
    @State private var search = ""
    @State private var proposed: SharedCupChange?
    @State private var lastAttempt: SharedCupChange?
    @State private var saving = false
    @State private var problem: String?

    init(selection: SharedCupSelection) {
        self.selection = selection
        _name = State(initialValue: selection.cup?.name ?? "")
        _selected = State(initialValue: Set(selection.cup?.gameIDs ?? []))
    }

    private var team: SharedTeamSummary { selection.team }
    private var admin: Bool { team.role == .admin }
    private var readOnly: Bool { team.role == .member }
    private var original: Set<UUID> { Set(selection.cup?.gameIDs ?? []) }

    var body: some View {
        let scope = store.sharedCupScope(team)
        let current = scope?.page.cups.first { $0.id == selection.cup?.id }
        Group {
            if let scope, current == selection.cup {
                editor(scope)
            } else {
                VStack(spacing: 16) {
                    Text(problem ?? "赛会或球队权限已变动，请返回刷新后重新选择。")
                    Button("返回赛会") { dismiss() }.buttonStyle(SecondaryButtonStyle())
                }.padding()
            }
        }
        .navigationTitle(admin ? (selection.cup == nil ? "新建球队赛会" : "管理球队赛会") : "球队赛会")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button(readOnly ? "完成" : "取消") { dismiss() }.disabled(saving)
            }
            if !readOnly, let scope, current == selection.cup {
                ToolbarItem(placement: .confirmationAction) {
                    if saving { ProgressView() }
                    else {
                        Button(admin ? "保存" : "加入赛会") { prepare(scope) }
                            .disabled(!SharedCupChange.validName(name.trimmingCharacters(in: .whitespacesAndNewlines))
                                      || (name == selection.cup?.name && selected == original))
                            .accessibilityIdentifier("shared-cup-save")
                    }
                }
            }
        }
        .interactiveDismissDisabled(saving)
        .alert(proposed?.deleted == true ? "删除全队的赛会？" : "确认全队可见？",
               isPresented: Binding(get: { proposed != nil }, set: { if !$0 { proposed = nil } }),
               presenting: proposed) { change in
            Button(change.deleted ? "确认删除" : "确认共享", role: change.deleted ? .destructive : nil) {
                Task { await commit(change) }
            }
            Button("取消", role: .cancel) {}
        } message: { change in
            if change.deleted {
                Text("将从「\(team.name)」全队移除赛会「\(change.name)」。比赛和逐球记录都会保留。")
            } else {
                Text("「\(team.name)」全体成员都能看到「\(change.name)」和其中的 \(change.gameIDs.count) 场比赛。只更新球队分组。")
            }
        }
    }

    private func editor(_ scope: SharedCupScope) -> some View {
        let available = scope.available
        let members = original
        let visible = scope.games.filter { members.contains($0.id) || available.contains($0.id) }
        let missing = members.subtracting(visible.map(\.id)).count
        return List {
            Section {
                if admin {
                    TextField("赛会名称", text: $name).accessibilityIdentifier("shared-cup-name")
                    if name.utf16.count > 80 { Text("名称最多 80 个字。").foregroundStyle(BMTheme.red) }
                } else {
                    Text(name).font(.headline)
                }
                if !readOnly {
                    Text(admin ? "只列出本赛会和未分组的球队比赛。取消勾选只解除关联。" :
                            "可加入你负责且尚未分组的比赛。调整已有比赛请联系管理员。")
                        .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                }
                if let problem { Text(problem).foregroundStyle(BMTheme.red) }
            } header: { Text("\(team.name) · 全队可见") }
            Section {
                if missing > 0 {
                    Text("另有 \(missing) 场比赛尚未同步，保留原有分组。")
                        .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                }
                if visible.isEmpty || (team.role == .scorer && available.isEmpty) {
                    Text(readOnly ? "暂时没有比赛。" : "暂无可加入的比赛。请先在球队中共享比赛，再回来刷新。")
                        .font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                }
                if visible.count > 6 { TextField("查找球队或日期", text: $search) }
                ForEach(visible.filter(matchesSearch)) { game in
                    if admin || available.contains(game.id) {
                        Button {
                            if selected.contains(game.id) { selected.remove(game.id) }
                            else { selected.insert(game.id) }
                        } label: {
                            HStack(spacing: 12) {
                                Image(systemName: selected.contains(game.id) ? "checkmark.circle.fill" : "circle")
                                    .font(.title2)
                                gameRow(game)
                            }.contentShape(Rectangle())
                        }.accessibilityValue(selected.contains(game.id) ? "已选择" : "未选择")
                            .accessibilityIdentifier("shared-cup-game-\(game.id.uuidString.lowercased())")
                    } else {
                        gameRow(game)
                    }
                }
            } header: { Text(readOnly ? "比赛 · \(members.count) 场" : "已选 \(selected.count) 场") }
            if admin, selection.cup != nil {
                Section {
                    Button("删除赛会", role: .destructive) { prepare(scope, deleting: true) }
                        .accessibilityIdentifier("shared-cup-delete")
                }
            }
        }
        .disabled(saving)
        .scrollContentBackground(.hidden).bmScreenBackground()
    }

    private func matchesSearch(_ game: SharedCupGame) -> Bool {
        search.isEmpty || game.title.localizedCaseInsensitiveContains(search)
            || game.dateLabel.contains(search)
    }

    private func gameRow(_ game: SharedCupGame) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text(game.title).font(.body.weight(.medium)).foregroundStyle(BMTheme.navy)
                Text(game.dateLabel)
                    .font(.footnote).foregroundStyle(BMTheme.secondaryText)
            }
            Spacer()
            Text(game.result).font(.subheadline.weight(.semibold)).foregroundStyle(BMTheme.navy)
        }.frame(minHeight: 48)
    }

    private func prepare(_ scope: SharedCupScope, deleting: Bool = false) {
        do {
            func makeChange(_ operation: UUID) throws -> SharedCupChange {
                try scope.change(operationID: operation, id: selection.cup?.id ?? selection.id,
                    name: deleting ? selection.cup?.name ?? name : name, selected: deleting ? [] : selected,
                    revision: selection.cup?.revision ?? 0, deleted: deleting)
            }
            let next = try makeChange(lastAttempt?.operationID ?? UUID())
            proposed = lastAttempt == nil || next == lastAttempt ? next : try makeChange(UUID())
            problem = nil
        } catch { problem = error.localizedDescription }
    }

    private func commit(_ change: SharedCupChange) async {
        guard !saving else { return }
        saving = true
        defer { saving = false }
        lastAttempt = change
        do {
            try await store.saveSharedCup(team: team, change: change, confirmedForTeam: true)
            dismiss()
        } catch {
            problem = error.localizedDescription
        }
    }
}
