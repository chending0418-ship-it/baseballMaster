import SwiftUI

struct SeasonBadge: View {
    let text: String
    var body: some View {
        Text(text).font(.title3.bold()).foregroundStyle(BMTheme.green)
            .minimumScaleFactor(0.65).frame(width: 42, height: 42)
            .background(BMTheme.greenSoft, in: RoundedRectangle(cornerRadius: BMTheme.smallRadius))
    }
}

struct SeasonControlRow: View {
    let icon, title, value: String
    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: icon).font(.body.weight(.medium)).frame(width: 24).foregroundStyle(BMTheme.green)
            Text(title).font(.body.weight(.medium)).foregroundStyle(BMTheme.navy)
            Spacer()
            Text(value).foregroundStyle(BMTheme.secondaryText).lineLimit(1)
            Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(BMTheme.secondaryText)
        }.frame(minHeight: 35).contentShape(Rectangle())
    }
}

struct SeasonStat: View {
    let value, label: String
    var color = BMTheme.navy
    var body: some View {
        VStack(spacing: 4) {
            Text(value).font(.system(size: 26, weight: .bold, design: .rounded)).monospacedDigit()
                .foregroundStyle(color).lineLimit(1).minimumScaleFactor(0.6)
            Text(label).font(.caption).foregroundStyle(BMTheme.secondaryText)
                .lineLimit(1).minimumScaleFactor(0.7)
        }.frame(maxWidth: .infinity)
    }
}

struct SeasonDone: ToolbarContent {
    @Environment(\.dismiss) private var dismiss
    var body: some ToolbarContent {
        ToolbarItem(placement: .cancellationAction) {
            Button("返回") { dismiss() }.accessibilityIdentifier("season-close")
        }
    }
}

struct SeasonTeamList: View {
    let result: SeasonResult
    let selected: String?
    let origins: [String: String]
    let choose: (String) -> Void
    @State private var search = ""
    var body: some View {
        List {
            ForEach(result.teams.filter { search.isEmpty || $0.name.localizedCaseInsensitiveContains(search) }) { club in
                Button {
                    choose(club.id)
                } label: {
                    HStack(spacing: 14) {
                        SeasonBadge(text: String(club.name.prefix(1)))
                        Text(club.name).font(.headline).foregroundStyle(BMTheme.navy)
                        Text(origins[club.id] ?? "历史").font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                        Spacer()
                        if club.id == selected { Image(systemName: "checkmark") }
                    }.padding(.vertical, 3)
                }
                .accessibilityIdentifier("season-club-\(club.name)")
                .listRowBackground(BMTheme.surface)
            }
        }.scrollContentBackground(.hidden).bmScreenBackground()
        .searchable(text: $search, prompt: "搜索球队")
        .navigationTitle("选择球队").navigationBarTitleDisplayMode(.inline).toolbar { SeasonDone() }
    }
}

struct SeasonValues: View {
    let figures: SeasonFigures
    @Binding var category: StatisticsCategory
    let games: Int
    @Environment(\.horizontalSizeClass) private var horizontal
    @State private var expanded = false

    var body: some View {
        VStack(spacing: 12) {
            Picker("统计项目", selection: $category) {
                ForEach(StatisticsCategory.allCases) { Text($0.rawValue).tag($0) }
            }.pickerStyle(.segmented)
            BMCard {
                VStack(spacing: 16) {
                    if figures.values(category.seasonKey).isEmpty {
                        Label("未记录\(category.rawValue)明细", systemImage: "doc.text.magnifyingglass")
                            .foregroundStyle(BMTheme.secondaryText).font(.subheadline)
                            .frame(maxWidth: .infinity).padding(.vertical, 8)
                    } else {
                        let all = horizontal == .regular || expanded
                        LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 3), spacing: 16) {
                            ForEach(Array(category.columns.prefix(all ? 9 : 6)), id: \.key) { column in
                                SeasonStat(value: figures.value(category.seasonKey, column.key), label: column.title,
                                           color: column.key == category.columns.first?.key ? BMTheme.green : BMTheme.navy)
                            }
                        }
                        HStack {
                            let coverage = figures.coverage?[category.seasonKey] ?? 0
                            Text("已记录 \(coverage) / \(games) 场")
                                .foregroundStyle(coverage < games ? BMTheme.orange : BMTheme.secondaryText)
                            Spacer()
                            if horizontal != .regular {
                                Button(expanded ? "收起" : "更多指标") { expanded.toggle() }
                            }
                        }.font(.footnote)
                    }
                }
            }
        }
    }
}

struct SeasonPlayerRows: View {
    let players: [SeasonFigures]
    let category: StatisticsCategory
    let select: (SeasonFigures) -> Void
    @State private var sort = 0

    var body: some View {
        let columns = Array(category.columns.prefix(3))
        let key = columns[sort].key
        let sorted = players.sorted {
            (Double($0.value(category.seasonKey, key)) ?? -1) > (Double($1.value(category.seasonKey, key)) ?? -1)
        }
        return BMCard {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text("球员表现").font(.headline).foregroundStyle(BMTheme.navy)
                    Spacer()
                    Menu {
                        ForEach(columns.indices, id: \.self) { index in
                            Button(columns[index].title) { sort = index }
                        }
                    } label: {
                        Label(columns[sort].title, systemImage: "arrow.down").font(.subheadline.weight(.medium))
                    }
                }
                HStack(spacing: 6) {
                    Text("球员").frame(maxWidth: .infinity, alignment: .leading)
                    ForEach(columns, id: \.key) { item in
                        Text(item.title.components(separatedBy: " ").first ?? "").frame(width: 49)
                    }
                    Spacer().frame(width: 10)
                }.font(.caption).foregroundStyle(BMTheme.secondaryText)
                ForEach(sorted, id: \.id) { player in
                    Divider()
                    Button { select(player) } label: {
                        HStack(spacing: 6) {
                            HStack(spacing: 8) {
                                Text(player.number ?? "—").font(.subheadline.bold()).foregroundStyle(BMTheme.green)
                                    .frame(width: 31, height: 31).background(BMTheme.greenSoft, in: Circle())
                                Text(player.name ?? "").font(.body.weight(.medium)).lineLimit(1).minimumScaleFactor(0.7)
                            }.frame(maxWidth: .infinity, alignment: .leading)
                            ForEach(columns, id: \.key) { item in
                                Text(player.value(category.seasonKey, item.key)).font(.subheadline.weight(.semibold))
                                    .monospacedDigit().foregroundStyle(item.key == key ? BMTheme.green : BMTheme.navy)
                                    .lineLimit(1).minimumScaleFactor(0.75).frame(width: 49)
                            }
                            Image(systemName: "chevron.right").font(.caption2.bold()).frame(width: 10)
                                .foregroundStyle(BMTheme.secondaryText)
                        }.frame(minHeight: 39).foregroundStyle(BMTheme.navy).contentShape(Rectangle())
                    }.accessibilityIdentifier("season-player-\(player.name ?? "")")
                }
            }
        }
    }
}

struct SeasonMatchRow: View {
    let result: SeasonResult
    let match: SeasonMatch
    var supplementary: String?
    var body: some View {
        VStack(alignment: .leading, spacing: 7) {
            HStack {
                Text(match.date ?? "日期待核").monospacedDigit()
                if match.observation { Text("观赛").foregroundStyle(BMTheme.green) }
                Spacer()
                if let supplementary { Text(supplementary) }
            }.font(.caption).foregroundStyle(BMTheme.secondaryText)
            HStack(spacing: 6) {
                Text(result.name(match.away)).frame(maxWidth: .infinity, alignment: .leading)
                Text(match.score).monospacedDigit().foregroundStyle(BMTheme.green)
                Text(result.name(match.home)).frame(maxWidth: .infinity, alignment: .trailing)
            }.font(.headline).foregroundStyle(BMTheme.navy)
        }.contentShape(Rectangle())
    }
}

struct SeasonMatchList: View {
    let report: SeasonReport
    var category = StatisticsCategory.batting
    var body: some View {
        BMCard {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text(report.player == nil ? "计入比赛" : "逐场表现").font(.headline).foregroundStyle(BMTheme.navy)
                    Spacer()
                    Text("客队在前").font(.footnote).foregroundStyle(BMTheme.secondaryText)
                }
                ForEach(report.matches) { match in
                    Divider()
                    SeasonMatchRow(result: report.result, match: match)
                    if let row = report.player?.lines?.first(where: { $0.source == match.source }) {
                        HStack {
                            ForEach(Array(category.columns.prefix(3)), id: \.key) { column in
                                let title = column.title.components(separatedBy: " ").first ?? ""
                                Text("\(title) \(row.value(category.seasonKey, column.key))")
                                    .frame(maxWidth: .infinity)
                            }
                        }.font(.footnote.weight(.medium)).foregroundStyle(BMTheme.green)
                            .padding(.vertical, 9).background(BMTheme.greenSoft, in: RoundedRectangle(cornerRadius: BMTheme.smallRadius))
                    }
                }
            }
        }
    }
}

struct SeasonPlayerDetail: View {
    let report: SeasonReport
    @State var category: StatisticsCategory
    @State private var selected: BatterContact?
    @Environment(\.horizontalSizeClass) private var horizontal
    private var player: SeasonFigures { report.player ?? report.result.totals }

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                BMCard {
                    HStack(spacing: 14) {
                        SeasonBadge(text: player.number ?? "—")
                        VStack(alignment: .leading, spacing: 4) {
                            Text(player.name ?? "球员").font(.title2.bold()).foregroundStyle(BMTheme.navy)
                            Text(report.result.title(report.query)).font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                        }
                        Spacer()
                        SeasonStat(value: "\(report.sources.count)", label: "出场").frame(width: 54)
                    }
                }
                if horizontal == .regular {
                    HStack(alignment: .top, spacing: 16) {
                        VStack(spacing: 16) { figures; SeasonMatchList(report: report, category: category) }
                        chart
                    }
                } else {
                    figures
                    chart
                    SeasonMatchList(report: report, category: category)
                }
                ReportExportButton(title: "导出球员 PDF", identifier: "season-player-pdf", previewTitle: report.title,
                                   generate: report.export).buttonStyle(SecondaryButtonStyle(color: BMTheme.green))
            }.padding(16).frame(maxWidth: 1140)
        }.bmScreenBackground()
        .navigationTitle("球员详情").navigationBarTitleDisplayMode(.inline).toolbar { SeasonDone() }
    }

    private var figures: some View { SeasonValues(figures: player, category: $category, games: report.sources.count) }

    private var chart: some View {
        let contacts = report.contacts
        return BMCard {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text("击球分布").font(.headline).foregroundStyle(BMTheme.navy)
                    Spacer()
                    Text("\(contacts.count) 个落点").font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                }
                if !contacts.isEmpty {
                    BattedBallField(observation: nil, marks: contacts, onMark: { selected = $0 })
                    Text(selected?.detail ?? "轻点落点查看对手与击球结果")
                        .font(.footnote).foregroundStyle(selected == nil ? BMTheme.secondaryText : BMTheme.green)
                } else {
                    Text("所选比赛未记录击球位置。").font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                }
            }
        }
    }
}

struct SeasonBreakdown: View {
    let report: SeasonReport
    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                BMCard {
                    VStack(alignment: .leading, spacing: 15) {
                        Text(report.title).font(.title3.bold()).foregroundStyle(BMTheme.navy)
                        ForEach(report.analysis, id: \.self) { text in
                            Divider()
                            Text(text).font(.body).foregroundStyle(BMTheme.navy)
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }
                SeasonMatchList(report: report)
            }.padding(18).frame(maxWidth: 760)
        }.bmScreenBackground().navigationTitle("比赛分析").navigationBarTitleDisplayMode(.inline).toolbar { SeasonDone() }
    }
}

struct SeasonPlayerLoader: View {
    private struct Selection: Equatable {
        let player: String
        let query: SeasonQuery
        let expected: SeasonResult
    }
    let snapshot: SeasonSnapshot
    let request: SeasonRequest
    let expected: SeasonResult
    let playerID: String
    let category: StatisticsCategory
    @State private var report: SeasonReport?
    @State private var error = false

    var body: some View {
        Group {
            if let report {
                SeasonPlayerDetail(report: report, category: category)
            } else if error {
                Text("比赛范围发生变化，请返回后重试。").toolbar { SeasonDone() }
            } else {
                ProgressView("正在读取球员详情")
            }
        }.task(id: Selection(player: playerID, query: request.query, expected: expected)) {
            report = nil
            error = false
            var query = request.query
            query.summaryOnly = nil
            query.detailPlayer = playerID
            let result = await Task.detached(priority: .userInitiated) { [request, query] in try? request.evaluate(query) }.value
            guard !Task.isCancelled else { return }
            guard let result, result.ids == expected.ids, let player = result.players.first(where: { $0.id == playerID }),
                  player.ids == expected.players.first(where: { $0.id == playerID })?.ids else {
                error = true
                return
            }
            let events = await Task.detached(priority: .userInitiated) { [snapshot, request] in
                snapshot.contactDetails(result: result, player: player, input: request)
            }.value
            guard !Task.isCancelled else { return }
            report = SeasonReport(query: request.query, result: result, player: player, contactDetails: events)
        }
    }
}
