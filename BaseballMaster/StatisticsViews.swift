import SwiftUI

struct StatsOverviewView: View {
    @EnvironmentObject private var store: GameStore
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @FocusState private var searchFocused: Bool
    private let initialTeamID: UUID?
    private let initialCupID: String?
    private enum Page: Identifiable, Hashable {
        case filter, analysis, player(String)
        var id: Self { self }
    }
    @State private var page: Page?
    @State private var analysis: GameAnalysisSource?
    @State private var category = StatisticsCategory.batting
    @State private var metric = StatisticsMetric.average
    @State private var ascending = false
    @State private var query = ""
    @State private var recordsOnly = true
    @ScaledMetric(relativeTo: .body) private var metricWidth = 92

    init(initialTeamID: UUID? = nil, initialCupID: String? = nil) {
        self.initialTeamID = initialTeamID
        self.initialCupID = initialCupID
    }

    var body: some View {
        SeasonHub(initialTeamID: initialTeamID, initialCupID: initialCupID, access: store.teamSharing, invalidate: {
            page = nil
            analysis = nil
        }) { scope, save in
            statistics(scope, save: save)
                .onAppear { store.mainTabSelection.statisticsTeam = scope.query.team }
                .onChange(of: scope.query.team) { store.mainTabSelection.statisticsTeam = $0 }
        }
        .task(id: store.sharedCupsRefreshKey) { await store.refreshSharedCups() }
        .navigationTitle("统计")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func statistics(_ scope: SeasonScope, save: @escaping (SeasonBook, SeasonQuery) -> Void) -> some View {
        let team = scope.team
        let summary = scope.summary
        let seasonID = scope.query.year ?? MatchYear.current
        let modeFilter = scope.query.mode == "baseball" ? GameMode.standard : scope.query.mode.flatMap(GameMode.init(rawValue:))
        let selectedGameIDs = scope.query.selected
        let playerGameIDs = scope.gameIDs
        let traditional = scope.annual && scope.book.playerLinks.isEmpty && scope.book.teamLinks.isEmpty
            && summary.games.allSatisfy { !$0.isObservation && ($0.sharedTeamID ?? $0.ourTeamID) == team?.id }
        let apply: (SeasonBook, SeasonQuery) -> Void = { book, next in
            page = nil
            save(book, next)
        }
        return ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if let team {
                    scopeSelection(scope, save: save)
                    GameModeFilter(selection: Binding(get: { modeFilter }, set: { mode in
                        var next = scope.query
                        next.chooseMode(mode == .standard ? "baseball" : mode?.rawValue)
                        save(scope.book, next)
                    }))
                    if let count = scope.result.conflictingSources, count > 0 {
                        Text("比赛库中有 \(count) 场的本机与共享记录不一致，暂未计入。其他比赛照常统计。")
                            .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                    }
                    teamSummary(summary)
                    if !summary.games.isEmpty {
                        let filtered = !scope.annual || selectedGameIDs != nil || modeFilter != nil
                        Button {
                            if traditional {
                                analysis = GameAnalysisSource(summary: summary, teamName: team.name, year: seasonID, filtered: filtered)
                            } else {
                                page = .analysis
                            }
                        } label: {
                            Label(filtered ? "分析筛选比赛" : "分析全年比赛", systemImage: "text.document")
                        }
                        .buttonStyle(SecondaryButtonStyle())
                        .accessibilityIdentifier("open-season-analysis")
                    }
                    Text("仅统计该队已完成的比赛，含观赛记录。练习和进行中的比赛不计入。")
                        .font(.footnote)
                        .foregroundStyle(BMTheme.secondaryText)
                    if store.teamSharing.teams.contains(where: { $0.id == team.id }) {
                        SharedStatisticsSyncNotice(coordinator: store.sharedMatches, teamID: team.id)
                    }
                    if summary.pendingCount > 0 {
                        Label("有 \(summary.pendingCount) 条待确认记录，统计将随赛后复核更新。", systemImage: "exclamationmark.circle")
                            .font(.footnote)
                            .foregroundStyle(BMTheme.orange)
                            .accessibilityIdentifier("stats-pending-notice")
                    }
                    Picker("统计分类", selection: $category) {
                        ForEach(StatisticsCategory.allCases) { Text($0.rawValue).tag($0) }
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("stats-category")

                    if category == .pitching && modeFilter == .coachPitch { Text("教练投手模式：投手数据不适用") }
                    else if !summary.games.isEmpty && scope.result.totals.values(category.seasonKey).isEmpty {
                        Text("所选比赛没有记录本项明细。").foregroundStyle(BMTheme.secondaryText)
                    } else { StatisticsMetricsGrid(category: category,
                        batting: summary.batting, pitching: summary.pitching, fielding: summary.fielding
                    ) }
                    if traditional && modeFilter != .coachPitch && selectedGameIDs == nil {
                        let legacyPlayers = store.historicalPersonalPlayers(teamID: team.id)
                        if !legacyPlayers.isEmpty {
                            Text("旧版个人记录").font(.headline)
                            ForEach(legacyPlayers) { player in
                                NavigationLink(player.compactName, destination: PlayerDetailView(player: player, initialSeasonID: seasonID, statisticsTeamID: team.id))
                            }
                        }
                    }
                    if selectedGameIDs != nil && scope.result.selectedIds.isEmpty && !scope.result.matches.isEmpty {
                        emptyState("还没有勾选比赛", detail: "点“全选当前范围”可恢复，或打开“筛选比赛”逐场选择。", id: "stats-no-games")
                    } else if summary.games.isEmpty {
                        emptyState(scope.annual && selectedGameIDs == nil ? "这个年度还没有已结束的比赛" :
                            (scope.result.matches.isEmpty ? "当前筛选范围没有比赛" : "所选比赛尚未完赛"),
                            detail: "可重新选择比赛；完成并保存比赛后会自动加入可选范围。", id: "stats-no-games")
                    }
                    playerControls
                    let rows = summary.filteredPlayers(
                        category: category, metric: metric, ascending: ascending,
                        query: query, recordsOnly: recordsOnly
                    )
                    Text("\(rows.count) 名球员 · 点击查看逐场数据")
                        .font(.footnote)
                        .foregroundStyle(BMTheme.secondaryText)
                    if rows.isEmpty {
                        emptyState(
                            team.players.isEmpty && summary.players.isEmpty ? "球队还没有球员" : "没有符合条件的球员",
                            detail: "可清空搜索或关闭“仅显示有记录球员”；也可前往球队页面添加球员。",
                            id: "stats-no-players"
                        )
                    } else {
                        LazyVStack(spacing: 10) {
                            ForEach(rows) { row in
                                Group {
                                    if traditional {
                                        NavigationLink(destination: PlayerDetailView(
                                            player: row.player, initialSeasonID: seasonID,
                                            statisticsTeamID: team.id, initialCategory: category,
                                            initialGameIDs: playerGameIDs, initialMode: modeFilter
                                        )) { playerRow(row, modeFilter: modeFilter) }
                                    } else {
                                        Button { page = .player(row.id.uuidString.lowercased()) } label: {
                                            playerRow(row, modeFilter: modeFilter)
                                        }.disabled(row.gamesPlayed == 0)
                                    }
                                }
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("stats-player-\(row.player.name)")
                            }
                        }
                    }
                    if traditional, store.playerGameRecords.contains(where: { record in
                        record.yearID == seasonID && team.players.contains(where: { $0.id == record.playerID })
                    }) {
                        Text("旧版个人打击记录保留在球员详情中，因缺少完整比赛信息，不计入本页球队统计。")
                            .font(.footnote)
                            .foregroundStyle(BMTheme.secondaryText)
                    }
                } else {
                    emptyState("还没有球队", detail: "先在球队页面创建球队并添加球员。", id: "stats-no-teams")
                }
            }
            .padding(BMTheme.horizontalPadding)
        }
        .scrollDismissesKeyboard(.immediately)
        .bmScreenBackground()
        .task(id: sharedRefreshScope(for: team)) {
            guard let scope = sharedRefreshScope(for: team) else { return }
            let directory = store.teamSharing
            let coordinator = store.sharedMatches
            // Changing tabs should not cancel an in-flight shared data refresh.
            _ = Task { @MainActor in
                guard directory.foregroundGeneration == scope.foregroundGeneration else { return }
                await directory.refreshPageOnce("statistics-\(scope.teamID)") {
                    await directory.connectOnce()
                    guard !coordinator.busy else { return false }
                    await coordinator.synchronize(teamID: scope.teamID)
                    return coordinator.message == nil
                }
            }
        }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                if let team {
                    ReportExportButton(title: "导出 PDF", identifier: "export-team-season-pdf",
                                       previewTitle: traditional ? "球队年度报告" : "球队统计报告") {
                        if traditional {
                            return try TeamSeasonPDFReport(team: team, seasonID: seasonID, summary: summary,
                                isFiltered: selectedGameIDs != nil || modeFilter != nil).write()
                        }
                        return try scope.report.export()
                    }.disabled(summary.games.isEmpty)
                }
            }
        }
        .sheet(item: $analysis) { GameAnalysisView(source: $0) }
        .fullScreenCover(item: $page) { choice in
            NavigationStack {
                switch choice {
                case .filter: SeasonFilterScreen(input: scope.input, catalog: scope.catalog, book: scope.book,
                                                teamCups: scope.teamCups, save: apply)
                case .analysis:
                    SeasonBreakdown(report: scope.report).toolbar {
                        ToolbarItem(placement: .navigationBarTrailing) {
                            SeasonAnalysisButton(report: scope.report, snapshot: scope.snapshot, book: scope.book)
                        }
                    }
                case .player(let id):
                    SeasonPlayerLoader(snapshot: scope.snapshot, request: scope.input, expected: scope.result, playerID: id,
                                       category: category)
                }
            }.tint(BMTheme.green)
        }
        .onChange(of: category) { value in
            metric = value.metrics[0]
            ascending = metric.ascendingByDefault
        }
        .onChange(of: metric) { ascending = $0.ascendingByDefault }
    }

    private struct SharedRefreshScope: Equatable {
        let teamID: UUID
        let foregroundGeneration: Int
    }

    private func sharedRefreshScope(for team: Team?) -> SharedRefreshScope? {
        guard let team, store.teamSharing.teams.contains(where: { $0.id == team.id }) else { return nil }
        return SharedRefreshScope(teamID: team.id, foregroundGeneration: store.teamSharing.foregroundGeneration)
    }

    private func scopeSelection(_ scope: SeasonScope, save: @escaping (SeasonBook, SeasonQuery) -> Void) -> some View {
        let filter = scope.query
        let result = scope.result
        let years = store.statisticsSeasons
        let period = filter.year ?? (filter.from == nil ? "" : "custom")
        return BMCard {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Picker("球队", selection: Binding(get: { filter.team ?? "" }, set: { id in
                        var next = filter
                        next.chooseTeam(id)
                        save(scope.book, next)
                    })) {
                        ForEach(result.teams) { team in
                            let role = scope.snapshot.origins[team.id] ?? "历史"
                            Text(team.name + " · " + (role == "本队" ? "本机" : role)).tag(team.id)
                        }
                    }.accessibilityIdentifier("stats-team-picker")
                    Spacer()
                    Picker("年度", selection: Binding(get: { period }, set: { year in
                        var next = filter
                        if year == "custom" { page = .filter; return }
                        next.chooseYear(year.isEmpty ? nil : year)
                        save(scope.book, next)
                    })) {
                        Text("全部时间").tag("")
                        ForEach(years) { Text($0.name).tag($0.id) }
                        if period == "custom" { Text(filter.period).tag("custom") }
                    }.accessibilityIdentifier("stats-season-picker")
                }
                if !scope.teamCups.isEmpty {
                    Divider()
                    SeasonCupMenu(cups: scope.teamCups, selection: filter.cup) { id in
                        var next = filter
                        next.chooseCup(id)
                        save(scope.book, next)
                    }
                }
                Divider()
                HStack {
                    Button { page = .filter } label: {
                        Label("筛选比赛", systemImage: "line.3.horizontal.decrease.circle")
                    }.accessibilityIdentifier("stats-open-game-filter")
                    Spacer()
                    VStack(alignment: .trailing, spacing: 2) {
                        Text("已选 \(result.selectedIds.count) / \(result.matches.count) 场")
                            .accessibilityIdentifier("stats-game-scope")
                        if !result.excluded.isEmpty {
                            Text("计入 \(result.ids.count) 场").foregroundStyle(BMTheme.green)
                                .accessibilityIdentifier("stats-counted-games")
                        }
                    }.font(.caption)
                }
                if !result.excluded.isEmpty {
                    Text(result.exclusionSummary + "，暂不计入战绩。")
                        .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityIdentifier("stats-excluded-reasons")
                }
                if filter.selected != nil {
                    Button(result.selectedIds.isEmpty ? "全选当前范围" : "恢复全部比赛") {
                        var next = filter
                        next.selected = nil
                        save(scope.book, next)
                    }.accessibilityIdentifier("stats-reset-games")
                }
            }
            .pickerStyle(.menu)
            .tint(BMTheme.green)
        }
    }

    private func teamSummary(_ summary: TeamSeasonStatistics) -> some View {
        BMCard {
            VStack(alignment: .leading, spacing: 14) {
                if summary.hasIncompleteGames {
                    Text("含过程或责任待确认的比赛 · 统计可能不完整").font(.caption.bold()).foregroundStyle(BMTheme.orange)
                }
                Text("\(summary.games.count) 场比赛 · \(summary.wins)胜\(summary.losses)负\(summary.ties)平")
                    .font(.title3.bold())
                    .foregroundStyle(BMTheme.navy)
                    .accessibilityIdentifier("stats-team-record")
                LazyVGrid(columns: [GridItem(.adaptive(minimum: metricWidth), alignment: .leading)], spacing: 14) {
                    StatisticsValue(label: "累计得分", value: "\(summary.runs)")
                    StatisticsValue(label: "累计失分", value: "\(summary.runsAllowed)")
                    StatisticsValue(label: "净胜分", value: "\(summary.runs - summary.runsAllowed)")
                }
            }
        }
    }

    private var playerControls: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("球员表现").font(.title3.bold()).foregroundStyle(BMTheme.navy)
            HStack {
                Image(systemName: "magnifyingglass").foregroundStyle(BMTheme.secondaryText)
                TextField("搜索姓名、英文名或背号", text: $query)
                    .autocorrectionDisabled()
                    .focused($searchFocused)
                    .submitLabel(.search)
                    .onSubmit { searchFocused = false }
                    .accessibilityIdentifier("stats-search")
                if !query.isEmpty {
                    Button {
                        query = ""
                        searchFocused = false
                    } label: { Image(systemName: "xmark.circle.fill") }
                        .accessibilityLabel("清空搜索")
                }
            }
            .padding(12)
            .background(BMTheme.surface, in: RoundedRectangle(cornerRadius: 12))
            Toggle("仅显示有记录球员", isOn: $recordsOnly)
                .font(.subheadline)
                .tint(BMTheme.green)
                .accessibilityIdentifier("stats-records-only")
            Group {
                if dynamicTypeSize.isAccessibilitySize {
                    VStack(alignment: .leading, spacing: 12) {
                        sortPicker
                        sortDirection
                    }
                } else {
                    HStack {
                        sortPicker
                        Spacer()
                        sortDirection
                    }
                }
            }
            .tint(BMTheme.green)
        }
    }

    private var sortPicker: some View {
        Menu {
            Picker("排序指标", selection: $metric) {
                ForEach(category.metrics) { Text($0.rawValue).tag($0) }
            }
        } label: {
            Label(metric.rawValue, systemImage: "arrow.up.arrow.down")
                .font(.subheadline)
                .fixedSize(horizontal: false, vertical: true)
                .frame(minHeight: 44, alignment: .leading)
        }
        .accessibilityLabel("排序指标，\(metric.rawValue)")
        .accessibilityIdentifier("stats-sort-picker")
    }

    private var sortDirection: some View {
        Button { ascending.toggle() } label: {
            Label(ascending ? "升序" : "降序", systemImage: ascending ? "arrow.up" : "arrow.down")
                .font(.subheadline.bold())
                .fixedSize(horizontal: false, vertical: true)
                .frame(minHeight: 44)
        }
        .accessibilityIdentifier("stats-sort-direction")
    }

    private func playerRow(_ row: PlayerSeasonStatistics, modeFilter: GameMode?) -> some View {
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 5) {
                Text(row.player.name).font(.headline)
                Text("\(row.player.numbersText) · \(row.gamesPlayed) 场\(row.isUnlinked ? " · 未关联球员" : row.isCurrentRoster ? "" : " · 历史球员")")
                    .font(.caption).foregroundStyle(BMTheme.secondaryText)
                Text(category == .pitching && modeFilter == .coachPitch ? "投手数据不适用" : rowDescription(row)).font(.caption).foregroundStyle(BMTheme.secondaryText)
            }
            Spacer(minLength: 4)
            VStack(alignment: .trailing, spacing: 5) {
                Text(category == .pitching && modeFilter == .coachPitch ? "不适用" : metric.formattedValue(for: row)).font(.title3.bold().monospacedDigit())
                Text(metric.rawValue).font(.caption2)
            }
            .foregroundStyle(BMTheme.green)
            Image(systemName: "chevron.right").font(.caption).padding(.top, 5)
        }
        .foregroundStyle(BMTheme.navy)
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(BMTheme.surface, in: RoundedRectangle(cornerRadius: 14))
        .accessibilityElement(children: .combine)
    }

    private func rowDescription(_ row: PlayerSeasonStatistics) -> String {
        switch category {
        case .batting: "\(row.batting.hits) 安打 · \(row.batting.atBats) 打数 · \(row.batting.runsBattedIn) 打点"
        case .pitching: "\(row.pitching.inningsText) 局 · \(row.pitching.strikeouts) 三振 · \(row.pitching.earnedRuns) 自责分"
        case .fielding: "\(row.fielding.putouts) 刺杀 · \(row.fielding.assists) 助杀 · \(row.fielding.errors) 失误"
        }
    }

    private func emptyState(_ title: String, detail: String, id: String) -> some View {
        BMCard {
            VStack(alignment: .leading, spacing: 8) {
                Text(title).font(.headline).foregroundStyle(BMTheme.navy)
                Text(detail).font(.subheadline).foregroundStyle(BMTheme.secondaryText)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityIdentifier(id)
    }
}

struct StatisticsValue: View {
    let label: String
    let value: String

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(value).font(.title3.bold().monospacedDigit()).foregroundStyle(BMTheme.navy)
            Text(label).font(.caption).foregroundStyle(BMTheme.secondaryText)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(label)：\(value)")
    }
}

struct StatisticsMetricsGrid: View {
    let category: StatisticsCategory
    let batting: BattingLine
    let pitching: PitchingLine
    let fielding: FieldingLine
    @ScaledMetric(relativeTo: .body) private var metricWidth = 92

    init(category: StatisticsCategory, batting: BattingLine, pitching: PitchingLine, fielding: FieldingLine) {
        self.category = category
        self.batting = batting
        self.pitching = pitching
        self.fielding = fielding
    }

    init(category: StatisticsCategory, row: PlayerSeasonStatistics) {
        self.init(category: category, batting: row.batting, pitching: row.pitching, fielding: row.fielding)
    }

    private var values: [(String, String)] {
        let b = batting
        let p = pitching
        let f = fielding
        switch category {
        case .batting:
            return [("打率 AVG", b.atBats > 0 ? statText(b.average) : "—"),
                    ("上垒率 OBP", b.atBats + b.walks + b.hitByPitch + b.sacrifices > 0 ? statText(b.onBasePercentage) : "—"),
                    ("长打率 SLG", b.atBats > 0 ? statText(b.slugging) : "—"),
                    ("攻击指数 OPS", b.atBats > 0 ? statText(b.ops) : "—"),
                    ("打席 PA", "\(b.plateAppearances)"), ("打数 AB", "\(b.atBats)"),
                    ("安打 H", "\(b.hits)"), ("打击总垒数 TB", "\(b.totalBases)"), ("本垒打 HR", "\(b.homeRuns)"),
                    ("打点 RBI", "\(b.runsBattedIn)"), ("保送 BB", "\(b.walks)"),
                    ("三振 SO", "\(b.strikeouts)"), ("盗垒 SB", "\(b.stolenBases)")]
        case .pitching:
            return [("投球局数 IP", p.inningsText), ("防御率 ERA", p.outsRecorded > 0 ? String(format: "%.2f", p.era) : "—"),
                    ("每局被上垒率 WHIP", p.outsRecorded > 0 ? String(format: "%.2f", p.whip) : "—"), ("用球数 P", "\(p.pitches)"),
                    ("好球 S", "\(p.strikes)"), ("面对打者 BF", "\(p.battersFaced)"),
                    ("被安打 H", "\(p.hits)"), ("失分 R", "\(p.runs)"), ("自责分 ER", "\(p.earnedRuns)"),
                    ("保送 BB", "\(p.walks)"), ("三振 SO", "\(p.strikeouts)"), ("暴投 WP", "\(p.wildPitches)")]
        case .fielding:
            return [("守备率 FPCT", f.percentage.map(statText) ?? "—"),
                    ("守备机会 TC", "\(f.chances)"), ("刺杀 PO", "\(f.putouts)"),
                    ("助杀 A", "\(f.assists)"), ("失误 E", "\(f.errors)"), ("参与双杀 DP", "\(f.doublePlays)"),
                    ("捕手阻杀 CCS", f.catcherCaughtStealingText), ("捕逸 PB", f.passedBallsText)]
        }
    }

    var body: some View {
        BMCard {
            VStack(alignment: .leading, spacing: 14) {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: metricWidth), alignment: .leading)], alignment: .leading, spacing: 16) {
                    ForEach(values, id: \.0) { label, value in
                        StatisticsValue(label: label, value: value)
                    }
                }
                if category == .pitching {
                    Text("ERA 按 7 局计算；局数小数位表示出局数，0.1 为 1 人出局。")
                        .font(.caption).foregroundStyle(BMTheme.secondaryText)
                } else if category == .fielding {
                    Text("守备率 =（刺杀 + 助杀）÷ 守备机会。CCS 与 PB 只汇总已确认捕手归属的事件。")
                        .font(.caption).foregroundStyle(BMTheme.secondaryText)
                }
                Text("“—”表示没有计算该比率所需的记录。")
                    .font(.caption).foregroundStyle(BMTheme.secondaryText)
            }
        }
        .accessibilityIdentifier("stats-metrics-\(category.rawValue)")
    }
}

struct GameModeFilter: View {
    @Binding var selection: GameMode?
    var body: some View {
        Picker("比赛模式筛选", selection: $selection) {
            Text("全部模式").tag(Optional<GameMode>.none)
            ForEach(GameMode.allCases) { Text($0.title).tag(Optional($0)) }
        }.pickerStyle(.segmented).accessibilityIdentifier("statistics-mode-filter")
    }
}
