import SwiftUI

/// Only ask when several participants are possible and the current team
/// cannot be used. Selecting a team changes the statistics query only.
private struct CupTeamChoice: Identifiable, View {
    let id = UUID()
    let title: String
    let teams: [SeasonClub]
    let select: (String) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section("选择要查看统计的参赛球队。") {
                    ForEach(teams) { team in
                        Button(team.name) { select(team.id) }
                            .accessibilityIdentifier("season-team-" + team.id)
                    }
                }
            }.navigationTitle(title).navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
        }.tint(BMTheme.green).presentationDetents([.medium, .large])
    }
}

struct SeasonTournamentHome: View {
    @EnvironmentObject private var store: GameStore
    @State private var path: [String] = []

    @State private var shared = false

    var body: some View {
        NavigationStack(path: $path) {
            VStack(spacing: 0) {
                let available = !store.sharedCupTeams.isEmpty
                if available {
                    Picker("赛会范围", selection: $shared) {
                        Text("个人赛会").tag(false)
                        Text("球队赛会").tag(true)
                    }.pickerStyle(.segmented)
                        .padding(.horizontal, BMTheme.horizontalPadding)
                        .padding(.top, 8).frame(maxWidth: 1050)
                }
                if available && shared {
                    ScrollView {
                        SharedCupsSection { team, cup in
                            store.mainTabSelection.showStatistics(team: team, cup: cup)
                        }.padding(BMTheme.horizontalPadding).frame(maxWidth: 1050)
                    }
                } else {
                    personal(nil)
                }
            }.bmScreenBackground()
                .navigationTitle("赛会")
                .navigationBarTitleDisplayMode(.inline)
                .navigationDestination(for: String.self) { id in personal(id) }
        }
    }

    private func personal(_ id: String?) -> some View {
        SeasonHub(initialTeamID: nil, access: store.teamSharing, invalidate: {}, didSave: { before, after in
            if let id, !after.cups.contains(where: { $0.id == id }) {
                path = []
            } else if id == nil, after.cups.count > before.cups.count, let new = after.cups.last {
                path = [new.id]
            }
        }) { scope, save in
            SeasonTournaments(input: scope.input, catalog: scope.catalog, book: scope.book,
                              detailID: id, path: $path, save: save)
        }
    }
}

private struct SeasonTournaments: View {
    @EnvironmentObject private var store: GameStore
    @State private var search = ""
    @FocusState private var searching: Bool
    let input: SeasonRequest
    let catalog: SeasonResult
    let book: SeasonBook
    let detailID: String?
    @Binding var path: [String]
    let save: (SeasonBook, SeasonQuery) -> Void
    @State private var editing: SeasonCup?
    @State private var teamChoice: CupTeamChoice?
    @State private var deleting: SeasonCup?
    @Environment(\.horizontalSizeClass) private var horizontal

    private var personal: [SeasonCup] {
        let ids = Set(book.cups.map(\.id))
        return catalog.cups.filter { ids.contains($0.id) }
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 15) {
                if let detailID {
                    if let cup = personal.first(where: { $0.id == detailID }) {
                        summary(cup)
                    } else {
                        Text("这个赛会已删除，原比赛仍保留。").foregroundStyle(BMTheme.secondaryText)
                    }
                } else {
                    personalList
                }
            }.padding(BMTheme.horizontalPadding).frame(maxWidth: 1050)
        }.bmScreenBackground()
        .navigationTitle(detailID == nil ? "赛会" : "个人赛会")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $editing) { cup in
            NavigationStack {
                SeasonCupEditor(cup: cup, catalog: catalog, book: book, input: input, query: SeasonQuery()) { next, _ in
                    save(next, input.query)
                }
            }.tint(BMTheme.green)
        }
        .sheet(item: $teamChoice) { $0 }
        .alert("删除赛会？", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
               presenting: deleting) { cup in
            Button("删除赛会", role: .destructive) {
                var next = input.query
                if next.cup == cup.id { next.chooseCup(nil) }
                var updated = book
                updated.cups.removeAll { $0.id == cup.id }
                save(updated, next)
            }
            Button("取消", role: .cancel) {}
        } message: { cup in Text("将解除「\(cup.name)」与比赛的关联。比赛、名单和逐球记录都会保留。") }
    }

    @ViewBuilder private var personalList: some View {
        let cups = personal
        HStack {
            Label("个人赛会", systemImage: "lock").font(.headline).foregroundStyle(BMTheme.navy)
            Spacer()
            Button {
                editing = SeasonCup(id: UUID().uuidString, name: "", members: [])
            } label: {
                Label("新建个人赛会", systemImage: "plus").font(.subheadline.weight(.medium))
                    .frame(minHeight: 44)
            }.accessibilityIdentifier("season-create")
        }
        Text("仅保存在本机。可以选择不同球队和日期的比赛，不影响球队赛会。")
            .font(.footnote).foregroundStyle(BMTheme.secondaryText)
        if cups.count > 6 {
            TextField("搜索个人赛会", text: $search)
                .textFieldStyle(.roundedBorder).autocorrectionDisabled().focused($searching)
        }
        if cups.isEmpty {
            BMCard {
                VStack(alignment: .leading, spacing: 6) {
                    Text("还没有个人赛会").font(.headline).foregroundStyle(BMTheme.navy)
                    Text("先建一个赛会，之后也可以再添加比赛。")
                        .font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
        } else {
            let included = Set(catalog.ids)
            let choices = cups.reversed().filter { search.isEmpty || $0.name.localizedCaseInsensitiveContains(search) }
            if choices.isEmpty { Text("没有匹配的个人赛会").foregroundStyle(BMTheme.secondaryText) }
            ForEach(choices) { cup in
                let count = cup.members.filter(included.contains).count
                Button {
                    searching = false
                    path = [cup.id]
                } label: {
                    BMCard {
                        HStack(spacing: 12) {
                            Image(systemName: "trophy.fill").font(.title2).foregroundStyle(BMTheme.green)
                            VStack(alignment: .leading, spacing: 5) {
                                Text(cup.name).font(.headline).foregroundStyle(BMTheme.navy)
                                Text(cup.members.isEmpty ? "待添加比赛" : "共 \(cup.members.count) 场 · 已完赛 \(count) 场")
                                    .font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                            }
                            Spacer()
                            Image(systemName: "chevron.right").foregroundStyle(BMTheme.secondaryText)
                        }.contentShape(Rectangle())
                    }
                }.buttonStyle(.plain).accessibilityIdentifier("season-card-" + cup.name)
            }
        }
    }

    private func openStats(_ team: UUID, _ cup: String) {
        path = []
        store.mainTabSelection.showStatistics(team: team, cup: cup)
    }

    private func summary(_ cup: SeasonCup) -> some View {
        let membership = Set(cup.members)
        let matches = catalog.matches.filter { membership.contains($0.source) }
        let roster = input.index?.participants(sources: cup.members, preferred: store.mainTabSelection.statisticsTeam ?? input.query.team)
        let teams = Set(roster?.teamIds ?? [])
        let dates = matches.compactMap(\.date).sorted()
        let start = dates.first ?? "日期待定"
        let end = dates.last == dates.first ? "" : " 至 \(dates.last ?? "")"
        return BMCard {
            VStack(alignment: .leading, spacing: 18) {
                HStack(spacing: 13) {
                    Image(systemName: "trophy.fill").font(.title2).foregroundStyle(BMTheme.green)
                        .frame(width: 48, height: 48).background(BMTheme.greenSoft, in: RoundedRectangle(cornerRadius: BMTheme.smallRadius))
                    VStack(alignment: .leading, spacing: 4) {
                        Text(cup.name).font(.title2.bold()).foregroundStyle(BMTheme.navy)
                        Text(start + end).font(.footnote).foregroundStyle(BMTheme.secondaryText)
                    }
                    Spacer()
                    Menu {
                        Button("编辑赛会") { editing = cup }
                        Button("删除赛会", role: .destructive) { deleting = cup }
                    } label: { Image(systemName: "ellipsis.circle").font(.title3).frame(minWidth: 44, minHeight: 44) }
                    .accessibilityLabel("管理" + cup.name)
                    .accessibilityIdentifier("season-more-\(cup.name)")
                }
                HStack {
                    SeasonStat(value: "\(teams.count)", label: "参赛球队")
                    Divider()
                    SeasonStat(value: "\(matches.count)", label: "全部比赛")
                    Divider()
                    SeasonStat(value: "\(matches.filter { $0.status == "final" }.count)", label: "已完赛", color: BMTheme.green)
                }
                Divider()
                if matches.isEmpty {
                    Text("还没有可查看的比赛").font(.headline).foregroundStyle(BMTheme.navy)
                    if catalog.matches.isEmpty {
                        Text("新建比赛时，在「个人赛会」选择「\(cup.name)」。")
                            .foregroundStyle(BMTheme.secondaryText)
                        Button("前往比赛") { store.returnToGameHome() }.buttonStyle(PrimaryButtonStyle())
                    } else {
                        Text("可以从已有比赛中添加，或在新建比赛时选择「\(cup.name)」。")
                            .foregroundStyle(BMTheme.secondaryText)
                        Button("添加已有比赛") { editing = cup }.buttonStyle(PrimaryButtonStyle())
                            .accessibilityIdentifier("season-add-games")
                    }
                } else {
                    if horizontal == .regular {
                        HStack(alignment: .top, spacing: 28) {
                            participants(cup, teams)
                            lineup(matches)
                        }
                    } else {
                        participants(cup, teams)
                        Divider()
                        lineup(matches)
                    }
                    HStack(spacing: 12) {
                        Button("管理比赛") { editing = cup }.buttonStyle(SecondaryButtonStyle(color: BMTheme.green))
                        Button("查看统计") {
                            if let team = roster?.suggestedTeam {
                                choose(cup, team: team)
                            } else {
                                teamChoice = CupTeamChoice(title: "选择参赛球队", teams: catalog.teams.filter { teams.contains($0.id) }) {
                                    teamChoice = nil
                                    choose(cup, team: $0)
                                }
                            }
                        }.buttonStyle(PrimaryButtonStyle()).disabled(teams.isEmpty)
                            .accessibilityIdentifier("season-use-\(cup.name)")
                    }
                }
            }
        }
    }

    private func participants(_ cup: SeasonCup, _ ids: Set<String>) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("参赛球队").font(.headline).foregroundStyle(BMTheme.navy)
            ForEach(catalog.teams.filter { ids.contains($0.id) }) { team in
                Button { choose(cup, team: team.id) } label: {
                    HStack(spacing: 12) {
                        SeasonBadge(text: String(team.name.prefix(1)))
                        Text(team.name).font(.body.weight(.medium)).foregroundStyle(BMTheme.navy)
                        Spacer()
                        Text("查看统计").font(.subheadline)
                        Image(systemName: "chevron.right").font(.caption.bold())
                    }.contentShape(Rectangle())
                }
            }
        }.frame(maxWidth: .infinity, alignment: .leading)
    }

    private func lineup(_ matches: [SeasonMatch]) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("赛会对阵").font(.headline).foregroundStyle(BMTheme.navy)
            ForEach(matches) { match in
                SeasonMatchRow(result: catalog, match: match)
                if match.id != matches.last?.id { Divider() }
            }
        }.frame(maxWidth: .infinity, alignment: .leading)
    }

    private func choose(_ cup: SeasonCup, team: String) {
        guard let id = UUID(uuidString: team) else { return }
        openStats(id, cup.id)
    }
}

struct SeasonCupEditor: View {
    @State private var cup: SeasonCup
    let catalog: SeasonResult
    let book: SeasonBook
    let input: SeasonRequest
    let query: SeasonQuery
    let save: (SeasonBook, SeasonQuery) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var confirm = false
    @State private var error = false
    @State private var search = ""
    @State private var teamChoice: CupTeamChoice?

    init(cup: SeasonCup, catalog: SeasonResult, book: SeasonBook, input: SeasonRequest, query: SeasonQuery,
         save: @escaping (SeasonBook, SeasonQuery) -> Void) {
        _cup = State(initialValue: cup)
        self.catalog = catalog
        self.book = book
        self.input = input
        self.query = query
        self.save = save
    }

    private var conflicts: [SeasonCup] { book.conflicts(cup) }

    var body: some View {
        let members = Set(cup.members)
        let assigned = Dictionary(book.cups.flatMap { group in
            group.members.map { ($0, group.name) }
        }, uniquingKeysWith: { first, _ in first })
        List {
            Section("赛会名称") {
                TextField("输入名称", text: $cup.name).accessibilityIdentifier("season-cup-name")
                TextField("查找球队或日期", text: $search)
            }
            Section("全部比赛 · 已选 \(cup.members.count) 场") {
                ForEach(catalog.matches.filter(visible)) { match in
                    let selected = members.contains(match.source)
                    Button {
                        if selected { cup.members.removeAll { $0 == match.source } }
                        else { cup.members.append(match.source) }
                    } label: {
                        HStack(spacing: 16) {
                            Image(systemName: selected ? "checkmark.circle.fill" : "circle").font(.title2)
                            SeasonMatchRow(result: catalog, match: match, supplementary: assigned[match.source])
                        }.padding(.vertical, 5).contentShape(Rectangle())
                    }.accessibilityIdentifier("season-member-\(match.id)")
                        .accessibilityValue(selected ? "已选择" : "未选择")
                }
            }
        }.scrollContentBackground(.hidden).bmScreenBackground()
        .navigationTitle(book.cups.contains { $0.id == cup.id } ? "编辑个人赛会" : "新建个人赛会").navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
            ToolbarItem(placement: .confirmationAction) {
                Button("保存") { if conflicts.isEmpty { apply(false) } else { confirm = true } }
                    .disabled(cup.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || cup.name.count > 60)
            }
        }
        .alert("转入其他赛会的比赛？", isPresented: $confirm) {
            Button("确认转入") { apply(true) }
            Button("取消", role: .cancel) {}
        } message: { Text(transferText) }
        .alert("比赛范围已变动，请重新选择。", isPresented: $error) { Button("好") {} }
        .sheet(item: $teamChoice) { $0 }
    }

    private func visible(_ match: SeasonMatch) -> Bool {
        search.isEmpty || [match.date ?? "", catalog.name(match.away), catalog.name(match.home)].contains { $0.contains(search) }
    }

    private var transferText: String {
        conflicts.flatMap { other in
            catalog.matches.filter { other.members.contains($0.source) }.map {
                "\(other.name) · \($0.date ?? "日期待核") · \(catalog.name($0.away)) 对 \(catalog.name($0.home))"
            }
        }.joined(separator: "\n")
    }

    private func apply(_ transfer: Bool) {
        var edited = book
        do {
            try edited.save(cup, visible: Set(catalog.matches.map(\.source)), transfer: transfer)
            // Creating from the global match list doesn't select a statistics team.
            guard let current = query.team, let index = input.index else {
                dismiss()
                save(edited, query)
                return
            }
            let target = index.participants(sources: cup.members, preferred: current)
            if let team = target.suggestedTeam {
                finish(edited, team: team)
            } else if target.teamIds.isEmpty {
                finish(edited, team: nil)
            } else {
                let ids = Set(target.teamIds)
                teamChoice = CupTeamChoice(title: "选择球队并保存", teams: catalog.teams.filter { ids.contains($0.id) }) {
                    teamChoice = nil
                    finish(edited, team: $0)
                }
            }
        } catch { self.error = true }
    }

    private func finish(_ edited: SeasonBook, team: String?) {
        var next = query
        next.chooseCup(team == nil ? nil : cup.id)
        next.team = team ?? query.team
        dismiss()
        save(edited, next)
    }
}
