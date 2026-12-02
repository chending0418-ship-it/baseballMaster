import SwiftUI

struct StatsOverviewView: View {
    @EnvironmentObject private var store: GameStore
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @FocusState private var searchFocused: Bool
    @State private var selectedTeamID: UUID?
    @State private var selectedSeasonID = ""
    @State private var category = StatisticsCategory.batting
    @State private var metric = StatisticsMetric.average
    @State private var ascending = false
    @State private var query = ""
    @State private var recordsOnly = true
    @State private var modeFilter: GameMode?
    @State private var selectedGameIDs: Set<UUID>?
    @State private var showGameFilter = false
    @State private var analysis: GameAnalysisSource?
    @ScaledMetric(relativeTo: .body) private var metricWidth = 92

    init(initialTeamID: UUID? = nil) { _selectedTeamID = State(initialValue: initialTeamID) }

    private func team(in teams: [Team]) -> Team? {
        let currentID = store.currentTeam?.id
        let localID = currentID.map(store.localStatisticsScope)
        let preferredID = selectedTeamID ?? (teams.contains { $0.id == localID } ? localID : currentID)
        return teams.first { $0.id == preferredID } ?? teams.first
    }
    private func seasonID(in seasons: [Season]) -> String {
        seasons.contains(where: { $0.id == selectedSeasonID }) ? selectedSeasonID : MatchYear.current
    }

    var body: some View {
        let teams = store.statisticsTeams
        let seasons = store.statisticsSeasons
        let team = team(in: teams)
        let seasonID = seasonID(in: seasons)
        let overview = team.map {
            store.statisticsOverview(for: $0, seasonID: seasonID, mode: modeFilter, selectedIDs: selectedGameIDs)
        }
        let eligibleGames = overview?.eligibleGames ?? []
        let eligibleIDs = overview?.eligibleIDs ?? []
        let effectiveGameIDs = overview?.selectedIDs
        let playerGameIDs = effectiveGameIDs ?? eligibleIDs

        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if let team, let summary = overview?.summary {
                    scopeSelection(team: team, teams: teams, seasonID: seasonID, seasons: seasons,
                                   selectedCount: playerGameIDs.count, eligibleCount: eligibleGames.count)
                    GameModeFilter(selection: $modeFilter)
                    teamSummary(summary)
                    if !summary.games.isEmpty {
                        let filtered = effectiveGameIDs != nil || modeFilter != nil
                        Button {
                            analysis = GameAnalysisSource(summary: summary, teamName: team.name, year: seasonID, filtered: filtered)
                        } label: {
                            Label(filtered ? "分析筛选比赛" : "分析全年比赛", systemImage: "text.document")
                        }
                        .buttonStyle(SecondaryButtonStyle())
                        .accessibilityIdentifier("open-season-analysis")
                    }
                    Text("仅统计已结束的本队比赛；观赛、练习和进行中比赛不计入。")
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
                        ForEach(StatisticsCategory.allCases) { Text(AppLanguage.label($0.rawValue)).tag($0) }
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("stats-category")

                    if category == .pitching && modeFilter == .coachPitch { Text("教练投手模式：投手数据不适用") }
                    else { StatisticsMetricsGrid(category: category,
                        batting: summary.batting, pitching: summary.pitching, fielding: summary.fielding
                    ) }
                    if modeFilter != .coachPitch && selectedGameIDs == nil {
                        let legacyPlayers = store.historicalPersonalPlayers(teamID: team.id)
                        if !legacyPlayers.isEmpty {
                            Text("旧版个人记录").font(.headline)
                            ForEach(legacyPlayers) { player in
                                NavigationLink(player.compactName, destination: PlayerDetailView(player: player, initialSeasonID: seasonID, statisticsTeamID: team.id))
                            }
                        }
                    }
                    if summary.games.isEmpty {
                        emptyState(selectedGameIDs == nil ? String(localized: "这个年度还没有已结束的比赛") : String(localized: "当前筛选范围没有比赛"), detail: String(localized: "可重新选择比赛；完成并保存比赛后会自动加入可选范围。"), id: "stats-no-games")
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
                            team.players.isEmpty && summary.players.isEmpty ? String(localized: "球队还没有球员") : String(localized: "没有符合条件的球员"),
                            detail: String(localized: "可清空搜索或关闭“仅显示有记录球员”；也可前往球队页面添加球员。"),
                            id: "stats-no-players"
                        )
                    } else {
                        LazyVStack(spacing: 10) {
                            ForEach(rows) { row in
                                NavigationLink(destination: PlayerDetailView(
                                    player: row.player, initialSeasonID: seasonID,
                                    statisticsTeamID: team.id, initialCategory: category, initialGameIDs: playerGameIDs, initialMode: modeFilter
                                )) {
                                    playerRow(row)
                                }
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("stats-player-\(row.player.name)")
                            }
                        }
                    }
                    if store.playerGameRecords.contains(where: { record in
                        record.yearID == seasonID && team.players.contains(where: { $0.id == record.playerID })
                    }) {
                        Text("旧版个人打击记录保留在球员详情中，因缺少完整比赛信息，不计入本页球队统计。")
                            .font(.footnote)
                            .foregroundStyle(BMTheme.secondaryText)
                    }
                } else {
                    emptyState(String(localized: "还没有球队"), detail: String(localized: "先在球队页面创建球队并添加球员。"), id: "stats-no-teams")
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
        .navigationTitle("统计")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                if let team {
                    ReportExportButton(title: String(localized: "导出 PDF"), identifier: "export-team-season-pdf", previewTitle: String(localized: "球队年度报告")) {
                        try TeamSeasonPDFReport(store: store, team: team, seasonID: seasonID, mode: modeFilter, gameIDs: effectiveGameIDs).write()
                    }
                }
            }
        }
        .sheet(isPresented: $showGameFilter) {
            GameFilterSheet(games: eligibleGames, initialSelection: playerGameIDs) { selection in
                guard let currentTeam = self.team(in: store.statisticsTeams) else { return }
                let currentSeason = self.seasonID(in: store.statisticsSeasons)
                let availableIDs = store.statisticsOverview(
                    for: currentTeam, seasonID: currentSeason, mode: modeFilter, selectedIDs: selectedGameIDs
                ).eligibleIDs
                let valid = selection.intersection(availableIDs)
                selectedGameIDs = valid.isEmpty ? [] : (valid == availableIDs ? nil : valid)
            }
        }
        .sheet(item: $analysis) { GameAnalysisView(source: $0) }
        .onChange(of: selectedTeamID) { _ in selectedGameIDs = nil }
        .onChange(of: selectedSeasonID) { _ in selectedGameIDs = nil }
        .onChange(of: modeFilter) { _ in selectedGameIDs = nil }
        .onChange(of: eligibleIDs) { ids in
            if let selection = selectedGameIDs { selectedGameIDs = selection.intersection(ids) }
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

    private func scopeSelection(team: Team, teams: [Team], seasonID: String, seasons: [Season],
                                selectedCount: Int, eligibleCount: Int) -> some View {
        BMCard {
            VStack(alignment: .leading, spacing: 12) {
                Picker("球队", selection: Binding(get: { team.id }, set: { selectedTeamID = $0 })) {
                    ForEach(teams) { team in Text(team.name + (store.teamSharing.teams.contains { $0.id == team.id } ? String(localized: " · 共享") : String(localized: " · 本机"))).tag(team.id) }
                }
                .accessibilityIdentifier("stats-team-picker")
                Divider()
                Picker("年度", selection: Binding(get: { seasonID }, set: { selectedSeasonID = $0 })) {
                    ForEach(seasons) { Text($0.name).tag($0.id) }
                }
                .accessibilityIdentifier("stats-season-picker")
                Text("按比赛日期自动归入年度，无需创建或划分赛季。").font(.caption).foregroundStyle(BMTheme.secondaryText)
                Divider()
                HStack {
                    Button { showGameFilter = true } label: {
                        Label("筛选比赛", systemImage: "line.3.horizontal.decrease.circle")
                    }.accessibilityIdentifier("stats-open-game-filter")
                    Spacer()
                    Text("已选 \(selectedCount) / \(eligibleCount) 场")
                        .font(.caption).accessibilityIdentifier("stats-game-scope")
                }
                if selectedGameIDs != nil {
                    Button("恢复全部比赛") { selectedGameIDs = nil }
                        .accessibilityIdentifier("stats-reset-games")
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
                    StatisticsValue(label: String(localized: "累计得分"), value: "\(summary.runs)")
                    StatisticsValue(label: String(localized: "累计失分"), value: "\(summary.runsAllowed)")
                    StatisticsValue(label: String(localized: "净胜分"), value: "\(summary.runs - summary.runsAllowed)")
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
                ForEach(category.metrics) { Text(AppLanguage.label($0.rawValue)).tag($0) }
            }
        } label: {
            Label(AppLanguage.label(metric.rawValue), systemImage: "arrow.up.arrow.down")
                .font(.subheadline)
                .fixedSize(horizontal: false, vertical: true)
                .frame(minHeight: 44, alignment: .leading)
        }
        .accessibilityLabel("排序指标，\(AppLanguage.label(metric.rawValue))")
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

    private func playerRow(_ row: PlayerSeasonStatistics) -> some View {
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 5) {
                Text(row.player.name).font(.headline)
                Text("\(row.player.numbersText) · \(row.gamesPlayed) 场\(row.isUnlinked ? String(localized: " · 未关联球员") : row.isCurrentRoster ? "" : String(localized: " · 历史球员"))")
                    .font(.caption).foregroundStyle(BMTheme.secondaryText)
                Text(category == .pitching && modeFilter == .coachPitch ? String(localized: "投手数据不适用") : rowDescription(row)).font(.caption).foregroundStyle(BMTheme.secondaryText)
            }
            Spacer(minLength: 4)
            VStack(alignment: .trailing, spacing: 5) {
                Text(category == .pitching && modeFilter == .coachPitch ? String(localized: "不适用") : metric.formattedValue(for: row)).font(.title3.bold().monospacedDigit())
                Text(AppLanguage.label(metric.rawValue)).font(.caption2)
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
        case .batting: String(localized: "\(row.batting.hits) 安打 · \(row.batting.atBats) 打数 · \(row.batting.runsBattedIn) 打点")
        case .pitching: String(localized: "\(row.pitching.inningsText) 局 · \(row.pitching.strikeouts) 三振 · \(row.pitching.earnedRuns) 自责分")
        case .fielding: String(localized: "\(row.fielding.putouts) 刺杀 · \(row.fielding.assists) 助杀 · \(row.fielding.errors) 失误")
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
            return [(String(localized: "打率 AVG"), b.atBats > 0 ? statText(b.average) : "—"),
                    (String(localized: "上垒率 OBP"), b.atBats + b.walks + b.hitByPitch + b.sacrifices > 0 ? statText(b.onBasePercentage) : "—"),
                    (String(localized: "长打率 SLG"), b.atBats > 0 ? statText(b.slugging) : "—"),
                    (String(localized: "攻击指数 OPS"), b.atBats > 0 ? statText(b.ops) : "—"),
                    (String(localized: "打席 PA"), "\(b.plateAppearances)"), (String(localized: "打数 AB"), "\(b.atBats)"),
                    (String(localized: "安打 H"), "\(b.hits)"), (String(localized: "打击总垒数 TB"), "\(b.totalBases)"), (String(localized: "本垒打 HR"), "\(b.homeRuns)"),
                    (String(localized: "打点 RBI"), "\(b.runsBattedIn)"), (String(localized: "保送 BB"), "\(b.walks)"),
                    (String(localized: "三振 SO"), "\(b.strikeouts)"), (String(localized: "盗垒 SB"), "\(b.stolenBases)")]
        case .pitching:
            return [(String(localized: "投球局数 IP"), p.inningsText), (String(localized: "防御率 ERA"), p.outsRecorded > 0 ? String(format: "%.2f", p.era) : "—"),
                    (String(localized: "每局被上垒率 WHIP"), p.outsRecorded > 0 ? String(format: "%.2f", p.whip) : "—"), (String(localized: "用球数 P"), "\(p.pitches)"),
                    (String(localized: "好球 S"), "\(p.strikes)"), (String(localized: "面对打者 BF"), "\(p.battersFaced)"),
                    (String(localized: "被安打 H"), "\(p.hits)"), (String(localized: "失分 R"), "\(p.runs)"), (String(localized: "自责分 ER"), "\(p.earnedRuns)"),
                    (String(localized: "保送 BB"), "\(p.walks)"), (String(localized: "三振 SO"), "\(p.strikeouts)"), (String(localized: "暴投 WP"), "\(p.wildPitches)")]
        case .fielding:
            return [(String(localized: "守备率 FPCT"), f.percentage.map(statText) ?? "—"),
                    (String(localized: "守备机会 TC"), "\(f.chances)"), (String(localized: "刺杀 PO"), "\(f.putouts)"),
                    (String(localized: "助杀 A"), "\(f.assists)"), (String(localized: "失误 E"), "\(f.errors)"), (String(localized: "参与双杀 DP"), "\(f.doublePlays)"),
                    (String(localized: "捕手阻杀 CCS"), f.catcherCaughtStealingText), (String(localized: "捕逸 PB"), f.passedBallsText)]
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
        if AppLanguage.isJapanese {
            Picker("比赛模式筛选", selection: $selection) {
                Text(verbatim: "全形式").tag(Optional<GameMode>.none)
                Text(verbatim: "野球").tag(Optional(GameMode.standard))
                Text(verbatim: "コーチ投球").tag(Optional(GameMode.coachPitch))
                Text(verbatim: "スロー").tag(Optional(GameMode.slowPitch))
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("statistics-mode-filter")
        } else {
            chinesePicker
        }
    }

    private var chinesePicker: some View {
        Picker("比赛模式筛选", selection: $selection) {
            Text("全部模式").tag(Optional<GameMode>.none)
            ForEach(GameMode.allCases) { Text(AppLanguage.label($0.title)).tag(Optional($0)) }
        }.pickerStyle(.segmented).accessibilityIdentifier("statistics-mode-filter")
    }
}
