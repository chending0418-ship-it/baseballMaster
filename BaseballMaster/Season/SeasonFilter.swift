import SwiftUI

/// All options are visible without opening the editor. Long names wrap on
/// phones and the same controls use the available columns on iPad.
struct SeasonCupChoices: View {
    let cups: [SeasonCup]
    let selection: String?
    let select: (String?) -> Void

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 220), spacing: 12, alignment: .leading)], spacing: 0) {
            option("不限赛会", id: nil)
            ForEach(cups) { cup in option(cup.name, id: cup.id) }
        }
    }

    private func option(_ name: String, id: String?) -> some View {
        let active = selection == id
        return Button {
            if !active { select(id) }
        } label: {
            HStack(spacing: 10) {
                Image(systemName: active ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(active ? BMTheme.green : BMTheme.secondaryText)
                Text(name).font(.subheadline.weight(active ? .semibold : .regular))
                    .foregroundStyle(active ? BMTheme.green : BMTheme.navy)
                    .multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
        }.buttonStyle(.plain)
            .accessibilityLabel(name)
            .accessibilityAddTraits(active ? .isSelected : [])
            .accessibilityIdentifier("stats-cup-" + (id ?? "all"))
    }
}

struct SeasonFilterScreen: View {
    private enum Period: String, CaseIterable {
        case all = "全部", year = "按年", day = "单日", range = "自定义"
    }
    let input: SeasonRequest
    let catalog: SeasonResult
    let book: SeasonBook
    let teamCups: [SeasonCup]
    let save: (SeasonBook, SeasonQuery) -> Void
    var allGames: Bool { input.query.team == nil }
    @Environment(\.dismiss) private var dismiss
    @Environment(\.horizontalSizeClass) private var horizontal
    @State private var draft: SeasonQuery
    @State private var period: Period
    @State private var preview: SeasonResult?
    @State private var current: SeasonQuery?
    @State private var editor: SeasonCup?
    @State private var error = false

    init(input: SeasonRequest, catalog: SeasonResult, book: SeasonBook, teamCups: [SeasonCup] = [],
         save: @escaping (SeasonBook, SeasonQuery) -> Void) {
        self.input = input
        self.catalog = catalog
        self.book = book
        self.teamCups = teamCups
        self.save = save
        var q = input.query
        if q.team == nil { q.selected = [] }
        _draft = State(initialValue: q)
        _period = State(initialValue: q.from == nil ? .all : q.from == q.to ? .day : q.period.hasSuffix("年") ? .year : .range)
    }

    private var years: [String] {
        Set(catalog.matches.compactMap { $0.date.map { String($0.prefix(4)) } }).sorted(by: >)
    }
    private var anchor: String {
        draft.from ?? preview?.matches.compactMap(\.date).min() ?? catalog.matches.compactMap(\.date).min() ?? day(Date())
    }

    private func day(_ date: Date) -> String { date.formatted(.iso8601.year().month().day()) }
    private func date(_ string: String?) -> Date {
        guard let string else { return Date() }
        return (try? Date(string, strategy: .iso8601.year().month().day())) ?? Date()
    }

    var body: some View {
        ScrollView {
            if horizontal == .regular {
                HStack(alignment: .top, spacing: 18) {
                    VStack(spacing: 14) { conditions; actions }
                    matchChoices
                }.padding(20).frame(maxWidth: 1130)
            } else {
                VStack(spacing: 14) {
                    conditions
                    if allGames { actions }
                    matchChoices
                    if !allGames { actions }
                }.padding(16)
            }
        }
        .bmScreenBackground().navigationTitle(allGames ? "全部比赛" : "筛选比赛").navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if !allGames { ToolbarItem(placement: .cancellationAction) {
                Button("取消") { dismiss() }.accessibilityIdentifier("season-cancel")
            } }
            if !allGames { ToolbarItem(placement: .confirmationAction) {
                Button("应用") {
                    var confirmed = draft
                    if confirmed.selected != nil {
                        let selected = preview?.selectedIds ?? []
                        confirmed.selected = !selected.isEmpty && selected.count == preview?.matches.count ? nil : selected
                    }
                    save(book, confirmed)
                }.disabled(current != draft || preview == nil).accessibilityIdentifier("stats-apply-game-filter")
            } }
        }
        .task(id: draft) {
            let selection = draft
            var reduced = selection
            reduced.summaryOnly = true
            let value = await Task.detached(priority: .userInitiated) { [input, reduced] in try? input.evaluate(reduced) }.value
            guard !Task.isCancelled else { return }
            current = selection
            preview = value
            error = value == nil
        }
        .sheet(item: $editor) { cup in
            NavigationStack {
                SeasonCupEditor(cup: cup, catalog: catalog, book: book, input: input, query: draft, save: save)
            }.tint(BMTheme.green)
        }
    }

    private var conditions: some View {
        BMCard {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Text(allGames ? "全部球队" : catalog.name(draft.team)).font(.title3.bold()).foregroundStyle(BMTheme.navy)
                    Spacer()
                    Button("重置筛选") {
                        draft = SeasonQuery(team: draft.team, selected: allGames ? [] : nil)
                        period = .all
                    }
                        .font(.subheadline).accessibilityIdentifier("season-reset")
                }
                Divider()
                if allGames && !catalog.cups.isEmpty {
                    Menu {
                        Button("全部比赛") { changeCup(nil) }
                        ForEach(catalog.cups) { cup in Button(cup.name) { changeCup(cup.id) } }
                    } label: {
                        SeasonControlRow(icon: "trophy", title: "赛会", value: catalog.cup(draft.cup) ?? "全部比赛")
                    }
                } else if !teamCups.isEmpty {
                    SeasonCupChoices(cups: teamCups, selection: draft.cup, select: changeCup)
                }
                Text("比赛当地日期").font(.subheadline.weight(.medium)).foregroundStyle(BMTheme.navy)
                Picker("时间范围", selection: Binding(get: { period }, set: changePeriod)) {
                    ForEach(Period.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                }.pickerStyle(.segmented)
                if period == .year {
                    Picker("年度", selection: Binding(get: { String(anchor.prefix(4)) }, set: chooseYear)) {
                        ForEach(years, id: \.self) { year in Text("\(year) 年").tag(year) }
                    }.pickerStyle(.menu)
                }
                if period == .day || period == .range {
                    calendar
                }
                Text("比赛模式").font(.subheadline.weight(.medium)).foregroundStyle(BMTheme.navy)
                GameModeFilter(selection: Binding(
                    get: { draft.mode == "baseball" ? .standard : draft.mode.flatMap(GameMode.init(rawValue:)) },
                    set: { mode in draft.mode = mode == .standard ? "baseball" : mode?.rawValue }))
            }
        }
    }

    private var calendar: some View {
        VStack {
            DatePicker(period == .day ? "比赛日期" : "开始日期", selection: Binding(get: { date(draft.from) }, set: { value in
                draft.from = day(value)
                if period == .day || day(value) > (draft.to ?? "") { draft.to = day(value) }
            }), displayedComponents: .date)
            if period == .range {
                DatePicker("结束日期", selection: Binding(get: { date(draft.to) }, set: { value in
                    draft.to = day(value)
                    }), in: date(draft.from)..., displayedComponents: .date)
            }
        }.environment(\.timeZone, TimeZone(secondsFromGMT: 0)!)
    }

    private func changeCup(_ id: String?) {
        draft.chooseCup(id)
        if allGames { draft.selected = []; draft.mode = nil }
        period = .all
    }

    private func chooseYear(_ year: String) {
        draft.from = "\(year)-01-01"
        draft.to = "\(year)-12-31"
    }

    private func changePeriod(_ choice: Period) {
        let initial = anchor
        period = choice
        switch choice {
        case .all: draft.from = nil; draft.to = nil
        case .year: chooseYear(String(initial.prefix(4)))
        case .day: draft.from = initial; draft.to = initial
        case .range:
            draft.from = initial
            draft.to = max(initial, preview?.matches.compactMap(\.date).max() ?? initial)
        }
    }

    private var matchChoices: some View {
        BMCard {
            VStack(spacing: 15) {
                if error {
                    Text("无法读取所选比赛，请核对筛选条件。").foregroundStyle(BMTheme.orange)
                } else if let preview {
                    let selectedIDs = Set(preview.selectedIds)
                    HStack {
                        Text("已选 \(preview.selectedIds.count) 场").font(.headline).foregroundStyle(BMTheme.navy)
                        Text("可计入 \(preview.ids.count) 场").font(.subheadline.weight(.medium)).foregroundStyle(BMTheme.green)
                        Spacer()
                        Button("全选") { draft.selected = preview.matches.map(\.source) }
                        Button("清空") { draft.selected = [] }.accessibilityIdentifier("season-clear")
                    }.font(.subheadline)
                    if allGames, let previous = draft.selected, previous.count > selectedIDs.count {
                        Text("范围外的 \(previous.count - selectedIDs.count) 场不加入赛会。")
                            .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                    }
                    if preview.matches.isEmpty {
                        Text("当前条件下没有比赛").foregroundStyle(BMTheme.secondaryText)
                    }
                    ForEach(preview.matches) { match in
                        Divider()
                        let selected = selectedIDs.contains(match.source)
                        let mode = match.mode == "baseball" ? "普通比赛" : GameMode(rawValue: match.mode)?.title ?? match.mode
                        Button {
                            var ids = selectedIDs
                            if selected { ids.remove(match.source) } else { ids.insert(match.source) }
                            draft.selected = ids.sorted()
                        } label: {
                            HStack(spacing: 15) {
                                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                                    .font(.title2).foregroundStyle(selected ? BMTheme.green : BMTheme.secondaryText)
                                SeasonMatchRow(result: preview, match: match)
                            }.contentShape(Rectangle())
                        }.accessibilityIdentifier("stats-select-game-\(match.id)")
                            .accessibilityLabel("\(match.date ?? "日期待核")，\(preview.name(match.away)) 对 \(preview.name(match.home))，\(match.score)，\(mode)\(match.observation ? "，观赛" : "")")
                            .accessibilityValue(selected ? "已选择" : "未选择")
                    }
                } else { ProgressView() }
            }.frame(maxWidth: .infinity)
        }.disabled(current != draft)
    }

    private var actions: some View {
        Menu {
            Button("新建赛会") {
                editor = SeasonCup(id: UUID().uuidString, name: "", members: preview?.selectedIds ?? [])
            }
            ForEach(catalog.cups) { cup in
                Button("加入「" + cup.name + "」") {
                    var edited = cup
                    edited.members = Set(cup.members + (preview?.selectedIds ?? [])).sorted()
                    editor = edited
                }
            }
        } label: {
            Label("将所选比赛加入赛会", systemImage: "trophy")
                .font(.headline).frame(maxWidth: .infinity, minHeight: 52)
                .background(BMTheme.surface, in: RoundedRectangle(cornerRadius: 10))
        }
            .disabled(current != draft || preview?.selectedIds.isEmpty != false)
            .accessibilityIdentifier("season-add-selected")
    }
}

struct SeasonAllGamesLink: View {
    @EnvironmentObject private var store: GameStore

    var body: some View {
        NavigationLink(destination: SeasonAllGames(access: store.teamSharing)) { Text("全部比赛").font(.subheadline.weight(.medium)) }
            .accessibilityIdentifier("season-all-games")
    }
}

private struct SeasonAllGames: View {
    struct Work: Equatable {
        let snapshot: SeasonSnapshot
        let revision: Int
    }
    struct StateValue {
        let work: Work
        let request: SeasonRequest
        let catalog: SeasonResult
        let book: SeasonBook
    }

    @EnvironmentObject private var store: GameStore
    @ObservedObject var access: TeamSharingStore
    @Environment(\.dismiss) private var dismiss
    @AppStorage("bm.statistics.season.revision") private var revision = 0
    @State private var view: StateValue?
    @State private var error = false
    @State private var stale = false

    var body: some View {
        let work = Work(snapshot: SeasonSnapshot(store), revision: revision)
        return Group {
            if let view, work == view.work {
                SeasonFilterScreen(input: view.request, catalog: view.catalog, book: view.book) { book, _ in
                    do {
                        try store.saveSeasonBook(book, replacing: view.book, snapshot: view.work.snapshot)
                        revision &+= 1
                        dismiss()
                    } catch SeasonBook.Problem.stale {
                        self.stale = true
                    } catch { self.error = true }
                }
            } else if error {
                Text("暂时无法读取比赛或赛会。")
            } else { ProgressView("正在读取比赛") }
        }
        .task(id: work) {
            do {
                let book = try store.loadSeasonBook()
                let content = try await Task.detached(priority: .userInitiated) {
                    let input = try work.snapshot.project(book, query: SeasonQuery()).prepared()
                    let catalog = try input.evaluate(SeasonQuery(summaryOnly: true))
                    return StateValue(work: work, request: input, catalog: catalog, book: book)
                }.value
                guard !Task.isCancelled else { return }
                view = content
            } catch { if !Task.isCancelled { self.error = true } }
        }
        .alert("暂时无法读取或保存赛会，比赛未变。", isPresented: $error) { Button("好") { dismiss() } }
        .alert("比赛、权限或赛会已变动。请重新打开全部比赛后再选择。", isPresented: $stale) { Button("好") { dismiss() } }
    }
}
