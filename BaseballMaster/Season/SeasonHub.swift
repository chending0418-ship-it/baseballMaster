import SwiftUI

extension SeasonBook {
    static var file: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--season-c-preview") { return base.appendingPathComponent("test-season-c.json") }
        #endif
        return base.appendingPathComponent("SeasonStats/groups-v1.json")
    }
}

// This root replaces only the Statistics tab in the opt-in build.
// The old screen is still live, can be selected in either direction and never loads a new result.
struct SeasonHub: View {
    @EnvironmentObject private var store: GameStore
    @AppStorage("bm.statistics.season.enabled") private var enabled = true
    @State private var query = SeasonQuery()
    @AppStorage("bm.statistics.season.revision") private var revision = 0
    @State private var book = SeasonBook()
    @State private var ready = false
    @State private var failed = false
    @State private var saveError = false
    @State private var rendered: Output?
    @State private var rejected: Work?

    private struct Work: Equatable {
        let snapshot: SeasonSnapshot
        let query: SeasonQuery
        let book: SeasonBook
        let ready: Bool
    }
    private struct Output {
        let work: Work
        let input: SeasonRequest
        let result: SeasonResult
        let catalog: SeasonResult
    }
    var body: some View {
        if enabled {
            content(Work(snapshot: SeasonSnapshot(store), query: query, book: book, ready: ready))
                .navigationTitle("统计")
                .navigationBarTitleDisplayMode(.inline)
                .onAppear(perform: open)
                .onChange(of: revision) { _ in
                    do {
                        book = try SeasonBook.load(from: SeasonBook.file)
                        if let active = query.cup, !book.cups.contains(where: { $0.id == active }) { query.chooseCup(nil) }
                    } catch { failed = true }
                }
                .alert("暂时无法保存赛会或关联。原记录未变。", isPresented: $saveError) { Button("好") {} }
        } else {
            StatsOverviewView().toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button("赛会统计") { enabled = true }.accessibilityIdentifier("season-enable")
                }
            }
        }
    }

    private func open() {
        guard !ready else { return }
        do {
            book = try SeasonBook.load(from: SeasonBook.file)
            let directory = SeasonSnapshot(store).directory
            let initial = store.currentTeam?.id.uuidString.lowercased()
            let visible = directory.first { $0.id == initial }?.id ?? directory.first?.id
            query.team = visible.map { book.teamLinks[$0] ?? $0 }
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--season-c-preview") {
                if !FileManager.default.fileExists(atPath: SeasonBook.file.path) { book = SeasonCFixture.book }
                query = SeasonQuery(team: SeasonCFixture.key("B"), cup: book.cups.first?.id)
            }
            #endif
            failed = false
            ready = true
        } catch { failed = true }
    }

    private func commit(_ next: SeasonBook, _ filter: SeasonQuery) {
        do {
            if next != book {
                try next.persist(to: SeasonBook.file)
                book = next
            }
            query = filter
        } catch { saveError = true }
    }

    private func content(_ work: Work) -> some View {
        Group {
            if failed || rejected == work {
                VStack(spacing: 16) {
                    Image(systemName: "exclamationmark.triangle").font(.largeTitle).foregroundStyle(BMTheme.orange)
                    Text(failed ? "暂时无法读取本机赛会" : "请核对比赛来源或关联").font(.headline)
                    Text("原比赛和逐球记录已保留。").foregroundStyle(BMTheme.secondaryText)
                    Button("查看原版统计") { enabled = false }.buttonStyle(SecondaryButtonStyle())
                }.padding()
            } else if let rendered, rendered.work == work {
                SeasonDashboard(snapshot: work.snapshot, input: rendered.input, result: rendered.result, catalog: rendered.catalog,
                    origins: work.snapshot.origins, book: work.book, save: commit, fallback: { enabled = false })
            } else {
                ProgressView("正在统计比赛")
            }
        }
        .task(id: work) {
            guard work.ready else { return }
            let operation = Task.detached(priority: .userInitiated) { () throws -> Output in
                let input = work.snapshot.project(work.book, query: work.query)
                var reduced = work.query
                reduced.summaryOnly = true
                let result = try input.evaluate(reduced)
                try Task.checkCancellation()
                let catalog = try input.evaluate(SeasonQuery(summaryOnly: true))
                return Output(work: work, input: input, result: result, catalog: catalog)
            }
            do {
                let output = try await withTaskCancellationHandler(operation: { try await operation.value },
                    onCancel: { operation.cancel() })
                guard !Task.isCancelled else { return }
                rejected = nil
                rendered = output
            } catch {
                guard !Task.isCancelled else { return }
                rendered = nil
                rejected = work
            }
        }
    }
}

private enum SeasonPage: Hashable, Identifiable {
    case teams, filter, cups, player(String), analysis, links
    var id: Self { self }
}

struct SeasonDashboard: View {
    @EnvironmentObject private var store: GameStore
    let snapshot: SeasonSnapshot
    let input: SeasonRequest
    let result, catalog: SeasonResult
    let origins: [String: String]
    let book: SeasonBook
    let save: (SeasonBook, SeasonQuery) -> Void
    let fallback: () -> Void
    @State private var page: SeasonPage?
    @State private var category = StatisticsCategory.batting
    @Environment(\.horizontalSizeClass) private var horizontal
    @Environment(\.dynamicTypeSize) private var typeSize
    var query: SeasonQuery { input.query }
    var report: SeasonReport { SeasonReport(query: query, result: result) }
    var team: String { result.name(query.team) }
    var role: String { origins[query.team ?? ""] ?? "" }
    var wide: Bool { horizontal == .regular && !typeSize.isAccessibilitySize }
    private var hasNumbers: Bool {
        !result.totals.batting.isEmpty || !result.totals.pitching.isEmpty || !result.totals.fielding.isEmpty
    }
    private var filtered: Bool { query.cup != nil || query.from != nil || query.to != nil || query.mode != nil }
    private var hasChoices: Bool { !catalog.matches.isEmpty || !catalog.cups.isEmpty }

    var body: some View {
        ScrollView {
            if result.teams.isEmpty {
                BMCard {
                    VStack(spacing: 16) {
                        Text("还没有可查看的球队").font(.headline).foregroundStyle(BMTheme.navy)
                        Button("前往球队") { store.selectedTab = 1 }.buttonStyle(PrimaryButtonStyle())
                    }
                }.frame(maxWidth: 560).padding(18).frame(maxWidth: .infinity)
            } else if wide {
                // Changing the selection must not move the team and filter controls.
                HStack(alignment: .top, spacing: 18) {
                    VStack(spacing: 14) {
                        controls
                        if hasNumbers { record; matchList }
                    }.frame(maxWidth: 425)
                    VStack(spacing: 14) {
                        if hasNumbers { data; players }
                        else { record; matchList }
                    }.frame(maxWidth: .infinity)
                }
                .padding(22).frame(maxWidth: 1180).frame(maxWidth: .infinity)
            } else if !hasNumbers {
                VStack(spacing: 14) { controls; record; matchList }
                    .padding(.horizontal, 16).padding(.vertical, 12).frame(maxWidth: 620).frame(maxWidth: .infinity)
            } else {
                VStack(spacing: 14) { controls; record; data; players; matchList }
                    .padding(.horizontal, 16).padding(.vertical, 12)
            }
        }
        .bmScreenBackground()
        .toolbar {
            ToolbarItem(placement: .navigationBarLeading) {
                if hasChoices {
                    Button { page = .cups } label: { Label("赛会", systemImage: "trophy") }
                        .accessibilityIdentifier("season-tournament")
                }
            }
            ToolbarItem(placement: .navigationBarTrailing) {
                Menu {
                    if hasChoices {
                        Button { page = .cups } label: { Label("管理赛会", systemImage: "trophy") }
                    }
                    if input.teams.count > 1 || result.players.count > 1 {
                        Button { page = .links } label: { Label("关联球队和球员", systemImage: "person.2") }
                    }
                    Button(action: fallback) { Label("查看原版统计", systemImage: "clock.arrow.circlepath") }
                        .accessibilityIdentifier("season-disable")
                } label: { Image(systemName: "ellipsis.circle") }.accessibilityIdentifier("season-options")
            }
        }
        .fullScreenCover(item: $page) { current in
            NavigationStack {
                switch current {
                case .teams:
                    SeasonTeamList(result: result, selected: query.team, origins: origins) { id in
                        var next = query
                        next.chooseTeam(id)
                        finish(book, next)
                    }
                case .filter:
                    SeasonFilterScreen(input: input, catalog: catalog, book: book, save: finish)
                case .cups:
                    SeasonTournaments(input: input, catalog: catalog, book: book, save: finish)
                case .player(let id):
                    SeasonPlayerLoader(snapshot: snapshot, request: input, expected: result, playerID: id)
                case .analysis:
                    SeasonBreakdown(report: report).toolbar {
                        ToolbarItem(placement: .navigationBarTrailing) {
                            SeasonAnalysisButton(report: report, snapshot: snapshot, book: book)
                        }
                    }
                case .links: SeasonLinkScreen(input: input, catalog: catalog, book: book, save: finish)
                }
            }.tint(BMTheme.green)
        }
    }

    private func finish(_ updated: SeasonBook, _ next: SeasonQuery) {
        page = nil
        save(updated, next)
    }

    private var controls: some View {
        VStack(spacing: 12) {
            BMCard {
                VStack(spacing: 7) {
                    Button { page = .teams } label: {
                        HStack(spacing: 12) {
                            SeasonBadge(text: String(team.prefix(1)))
                            Text(team).font(.title2.bold()).foregroundStyle(BMTheme.navy)
                            Text(role).font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                            Spacer()
                            HStack(spacing: 5) {
                                Text("切换球队").fixedSize()
                                Image(systemName: "chevron.up.chevron.down")
                            }.font(.subheadline.weight(.medium))
                        }.contentShape(Rectangle())
                    }.accessibilityIdentifier("season-team")
                    if hasChoices {
                        Divider()
                        Button { page = .cups } label: {
                            SeasonControlRow(icon: "trophy", title: "赛会", value: result.cup(query.cup) ?? "全部比赛")
                        }.accessibilityIdentifier("season-cup")
                        Divider()
                        Button { page = .filter } label: {
                            SeasonControlRow(icon: "line.3.horizontal.decrease", title: "筛选比赛", value: "已计入 \(result.ids.count) 场")
                        }.accessibilityIdentifier("season-filter")
                    }
                    if query.from != nil || query.selected != nil {
                        Text("\(query.period) · 已选 \(result.selectedIds.count) 场")
                            .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                            .frame(maxWidth: .infinity, alignment: .trailing)
                    }
                }
            }
            if !catalog.matches.isEmpty {
                GameModeFilter(selection: Binding(
                    get: { query.mode == "baseball" ? .standard : query.mode.flatMap(GameMode.init(rawValue:)) },
                    set: { mode in
                        var next = query
                        next.mode = mode == .standard ? "baseball" : mode?.rawValue
                        save(book, next)
                    }))
            }
        }
    }

    private var record: some View {
        VStack(spacing: 12) {
            BMCard {
                VStack(alignment: .leading, spacing: 14) {
                    HStack {
                        Text("\(result.ids.count) 场比赛").font(.title3.bold())
                        Spacer()
                        if !result.ids.isEmpty { Text(result.record).font(.headline).foregroundStyle(BMTheme.green) }
                    }
                    .foregroundStyle(BMTheme.navy)
                    if !result.ids.isEmpty {
                        HStack(spacing: 0) {
                            SeasonStat(value: "\(result.runs)", label: "累计得分")
                            Divider()
                            SeasonStat(value: "\(result.allowed)", label: "累计失分")
                            Divider()
                            let margin = result.runs - result.allowed
                            SeasonStat(value: margin > 0 ? "+\(margin)" : "\(margin)", label: "净胜分",
                                       color: margin >= 0 ? BMTheme.green : BMTheme.red)
                        }.fixedSize(horizontal: false, vertical: true)
                        Text(result.counted.contains { $0.observation } ? "仅计已完赛，含观赛记录" : "仅计已完赛")
                            .font(.caption).foregroundStyle(BMTheme.secondaryText)
                    }
                    if result.ids.isEmpty {
                        empty
                    } else if let message = report.note {
                        Label(message, systemImage: "info.circle.fill")
                            .font(.subheadline).foregroundStyle(BMTheme.orange)
                            .padding(12).frame(maxWidth: .infinity, alignment: .leading)
                            .background(BMTheme.orangeSoft, in: RoundedRectangle(cornerRadius: BMTheme.smallRadius))
                            .accessibilityIdentifier("season-note")
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
            if !result.ids.isEmpty {
                HStack(spacing: 10) {
                    if hasNumbers {
                        Button { page = .analysis } label: { Label("分析筛选比赛", systemImage: "chart.bar.xaxis") }
                            .accessibilityIdentifier("season-analysis")
                    }
                    ReportExportButton(title: "导出 PDF", identifier: "season-pdf", previewTitle: report.title, generate: report.export)
                }.buttonStyle(SecondaryButtonStyle(color: BMTheme.green))
            }
        }
    }

    private var empty: some View {
        VStack(spacing: 14) {
            if query.selected != nil, result.selectedIds.isEmpty, !result.matches.isEmpty {
                Text("还没有勾选比赛").font(.headline)
                Button("全选当前范围") {
                    var next = query
                    next.selected = nil
                    save(book, next)
                }.buttonStyle(PrimaryButtonStyle())
            } else if filtered && result.matches.isEmpty {
                Text("当前筛选没有匹配的比赛").font(.headline)
                Button("重置筛选") { save(book, SeasonQuery(team: query.team)) }.buttonStyle(PrimaryButtonStyle())
            } else if !result.matches.isEmpty && query.selected != nil {
                Text("所选比赛尚未完赛").font(.headline)
                Button("重新选择比赛") { page = .filter }.buttonStyle(PrimaryButtonStyle())
            } else {
                Text(filtered ? "当前范围还没有已完赛的比赛" : "这支球队还没有已完赛的比赛").font(.headline)
                if filtered {
                    Button("重置筛选") { save(book, SeasonQuery(team: query.team)) }.buttonStyle(PrimaryButtonStyle())
                } else if catalog.teams.count > 1 {
                    Button("切换球队") { page = .teams }.buttonStyle(PrimaryButtonStyle())
                } else {
                    Button("前往比赛") { store.selectedTab = 0 }.buttonStyle(PrimaryButtonStyle())
                }
            }
        }.frame(maxWidth: .infinity).foregroundStyle(BMTheme.navy)
    }

    private var data: some View {
        Group {
            if !result.ids.isEmpty {
                SeasonValues(figures: result.totals, category: $category, games: result.ids.count)
            }
        }
    }

    private var players: some View {
        Group {
            if !result.players.isEmpty {
                SeasonPlayerRows(players: result.players, category: category) { person in
                    if let id = person.id { page = .player(id) }
                }
            }
        }
    }

    private var matchList: some View {
        Group {
            if !result.ids.isEmpty { SeasonMatchList(report: report) }
        }
    }
}
