import SwiftUI
import UIKit

struct BoxScoreView: View {
    var analysisKey: GameAnalysisKey? = nil
    @EnvironmentObject private var store: GameStore
    @State private var selectedSection = 0
    @State private var showEndReasonSheet = false
    @State private var showPostgameUpload = false
    @State private var pendingFinishedGameID: UUID?
    @State private var confirmLegacyReopen = false
    @State private var showShareSheet = false
    @State private var showLiveBroadcast = false
    @State private var showHistoryCorrection = false
    @State private var dateEditingGame: StoredGame?
    @State private var shareURLs: [URL] = []
    @State private var exportErrorMessage: String?
    @State private var analysis: GameAnalysisSource?
    private let sections = [String(localized: "打击"), String(localized: "投手"), String(localized: "守备"), String(localized: "记录")]

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                ScoreboardCard(game: store.game)
                if let stored = store.activeStoredGame {
                    Text("比赛时间：\(stored.dateText)")
                        .font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                        .accessibilityIdentifier("result-game-date")
                }
                if let stored = store.activeStoredGame, stored.sharedGameID == nil, !store.readOnlyPresentation {
                    BMCard { LocalMatchShareView(game: stored) }
                }
                LineScoreTable(game: store.game)
                if let stored = store.activeStoredGame, stored.status == .completed, stored.state.isFinal {
                    Button {
                        let key = analysisKey ?? store.sharedMatches.postgameAnalysisKey(for: stored)
                        analysis = GameAnalysisSource(single: stored, reportKey: key)
                    } label: {
                        Label("比赛分析", systemImage: "text.document")
                    }
                    .buttonStyle(SecondaryButtonStyle())
                    .accessibilityIdentifier("open-game-analysis")
                }
                if store.canEditCurrentMatch { Button { showHistoryCorrection = true } label: { Label("纠正记录", systemImage: "clock.arrow.circlepath") }
                    .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("open-history-correction") }
                if store.game.statisticsIncomplete == true {
                    Text("过程或责任待确认 · 统计可能不完整").font(.subheadline.bold()).foregroundStyle(BMTheme.orange)
                }

                Picker("数据分类", selection: $selectedSection) {
                    ForEach(sections.indices, id: \.self) { index in
                        Text(sections[index]).tag(index)
                    }
                }
                .pickerStyle(.segmented)

                Group {
                    switch selectedSection {
                    case 0: battingTable
                    case 1:
                        if store.isCoachPitch { Text("教练投手模式：投手数据不适用") } else { pitchingTable }
                    case 2: fieldingTable
                    default: playLog
                    }
                }

                exportActions

                if store.game.isFinal && store.canEditCurrentMatch {
                    Button("恢复为进行中") {
                        if store.game.canResumePrecisely == true { _ = store.reopenGame() }
                        else { confirmLegacyReopen = true }
                    }.buttonStyle(SecondaryButtonStyle())
                    .accessibilityIdentifier("reopen-game")
                }
                if !store.game.isFinal && store.canEditCurrentMatch {
                    Button {
                        pendingFinishedGameID = store.activeStoredGame?.id
                        showEndReasonSheet = true
                    } label: {
                        Label("结束并保存比赛结果", systemImage: "checkmark.seal.fill")
                    }
                    .buttonStyle(PrimaryButtonStyle(color: BMTheme.brandNavy))
                    .accessibilityIdentifier("open-finish-game")
                }
            }
            .padding(BMTheme.horizontalPadding)
        }
        .bmScreenBackground()
        .navigationTitle("比赛结果")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                if !store.readOnlyPresentation, let id = store.activeGameID { MatchSharingToolbar(coordinator: store.sharedMatches, localID: id) }
            }
            ToolbarItem(placement: .topBarTrailing) {
                if let stored = store.activeStoredGame, stored.status == .completed, store.canEditCurrentMatch {
                    Menu {
                        Button("修改比赛时间") { dateEditingGame = stored }
                            .accessibilityIdentifier("edit-game-date")
                    } label: { Image(systemName: "ellipsis.circle") }
                    .accessibilityLabel("比赛更多操作")
                    .accessibilityIdentifier("game-result-more")
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                if store.liveBroadcasts.isEnabled, let game = store.activeStoredGame, !store.sharedMatches.isShared(game.id), !store.readOnlyPresentation {
                    Button { showLiveBroadcast = true } label: { Image(systemName: "antenna.radiowaves.left.and.right") }
                        .accessibilityLabel("文字直播与分享")
                        .accessibilityIdentifier("open-live-broadcast")
                }
            }
        }
        .sheet(isPresented: $showHistoryCorrection) { HistoryCorrectionView().environmentObject(store) }
        .sheet(item: $analysis) { GameAnalysisView(source: $0) }
        .sheet(item: $dateEditingGame) { stored in
            GameDateEditor(game: stored).environmentObject(store)
        }
        .sheet(isPresented: $showLiveBroadcast) {
            if store.liveBroadcasts.isEnabled, let id = store.activeStoredGame?.id { LiveBroadcastSheet(store: store, gameID: id) }
        }
        .alert("核对旧比赛恢复局面", isPresented: $confirmLegacyReopen) {
            Button("已核对，恢复继续") { _ = store.reopenGame(confirmedLegacySituation: true) }
            Button("取消", role: .cancel) {}
        } message: {
            Text("第 \(store.game.inning) 局\(store.game.isTop ? String(localized: "上") : String(localized: "下"))，\(store.game.outs) 出局，打者 \(store.currentBatter.compactName)，垒上 \(store.game.baseRunners.count) 人。旧版本未保存完整的结束阶段，请核对后恢复；需要调整时使用现场局面修正。")
        }
        .sheet(isPresented: $showPostgameUpload) { PostgameUploadPrompt() }
        .sheet(isPresented: $showEndReasonSheet, onDismiss: {
            defer { pendingFinishedGameID = nil }
            guard let id = pendingFinishedGameID, let saved = store.activeStoredGame,
                  saved.id == id, saved.sharedGameID == nil, saved.status == .completed,
                  saved.state.isFinal, store.storageErrorMessage == nil,
                  store.claimAutomaticPostgamePrompt(gameID: id) else { return }
            showPostgameUpload = true
        }) {
            GameEndReasonSheet()
                .environmentObject(store)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $showShareSheet) {
            ActivityShareSheet(items: shareURLs)
        }
        .alert("导出失败", isPresented: Binding(
            get: { exportErrorMessage != nil },
            set: { if !$0 { exportErrorMessage = nil } }
        )) {
            Button("知道了", role: .cancel) { exportErrorMessage = nil }
        } message: {
            Text(exportErrorMessage ?? "")
        }
    }

    private var battingTable: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach([store.game.awayTeam, store.game.homeTeam]) { team in
                SectionHeader(title: String(localized: "\(team.shortName)打击"), subtitle: String(localized: "本场正式数据"))
                if store.isSlowPitch {
                    Text(store.game.lineupSummary(for: team.id)).font(.caption).foregroundStyle(BMTheme.secondaryText)
                }
                ScrollView(.horizontal, showsIndicators: false) {
                    VStack(spacing: 0) {
                        tableHeader([String(localized: "球员"), "PA", "AB", "R", "H", "TB", "RBI", "BB", "SO", "AVG"])
                        ForEach(battingPlayers(for: team)) { player in
                            let line = store.battingLine(for: player)
                            tableRow([
                                "#\(player.numberText) \(player.name)",
                                "\(line.plateAppearances)", "\(line.atBats)", "\(line.runs)", "\(line.hits)", "\(line.totalBases)",
                                "\(line.runsBattedIn)", "\(line.walks)", "\(line.strikeouts)", statText(line.average)
                            ], emphasized: 0)
                        }
                    }
                    .background(BMTheme.surface)
                    .clipShape(RoundedRectangle(cornerRadius: 14))
                }
            }
        }
    }

    private var pitchingTable: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach([store.game.awayTeam, store.game.homeTeam]) { team in
                SectionHeader(title: String(localized: "\(team.shortName)投手"), subtitle: String(localized: "本场数据 · ERA 按 7 局计算"))
                if store.game.pitchingOutsReviewRequired == true {
                    Text("旧比赛历史不完整，投手局数保留原始值，需核对实际出局记录。")
                        .font(.footnote).foregroundStyle(BMTheme.orange)
                }
                ScrollView(.horizontal, showsIndicators: false) {
                    VStack(spacing: 0) {
                        tableHeader([String(localized: "投手"), "IP", "BF", "H", "R", "ER", "BB", "SO", "P-S", "ERA"])
                        ForEach(pitchersToDisplay(for: team)) { player in
                            let line = store.pitchingLine(for: player)
                            tableRow([
                                "#\(player.numberText) \(player.name)", line.inningsText, "\(line.battersFaced)", "\(line.hits)",
                                "\(line.runs)", "\(line.earnedRuns)", "\(line.walks)", "\(line.strikeouts)",
                                "\(line.pitches)-\(line.strikes)", String(format: "%.2f", line.era)
                            ], emphasized: 0)
                        }
                    }
                    .background(BMTheme.surface)
                    .clipShape(RoundedRectangle(cornerRadius: 14))
                }
            }
        }
    }

    private var fieldingTable: some View {
        let fielding = store.game.reportFielding
        return VStack(alignment: .leading, spacing: 10) {
            ForEach([store.game.awayTeam, store.game.homeTeam]) { team in
                SectionHeader(title: String(localized: "\(team.shortName)守备"), subtitle: String(localized: "刺杀、助杀、失误、双杀 · CCS 捕手阻杀 · PB 捕逸"))
                ScrollView(.horizontal, showsIndicators: false) {
                    VStack(spacing: 0) {
                        tableHeader([String(localized: "球员"), String(localized: "守位"), "PO", "A", "E", "DP", "CCS", "PB"])
                        ForEach(fieldingPlayers(for: team, lines: fielding)) { player in
                            let line = fielding[player.id, default: FieldingLine()]
                            tableRow([
                                "#\(player.numberText) \(player.name)", player.primaryPosition.shortName,
                                "\(line.putouts)", "\(line.assists)", "\(line.errors)", "\(line.doublePlays)",
                                line.catcherCaughtStealingText, line.passedBallsText
                            ], emphasized: 0)
                        }
                    }
                    .background(BMTheme.surface)
                    .clipShape(RoundedRectangle(cornerRadius: 14))
                }
            }
        }
    }

    private var playLog: some View {
        VStack(alignment: .leading, spacing: 10) {
            let narration = DisplayPlayText(store.game)
            let appearances = store.plateAppearanceRecords()
            SectionHeader(title: String(localized: "中文比赛记录"), subtitle: String(localized: "按打席 · \(appearances.count) 条"))

            if !store.pendingReviewEvents.isEmpty && store.canEditCurrentMatch {
                BMCard {
                    VStack(alignment: .leading, spacing: 10) {
                        Label("还有 \(store.pendingReviewEvents.count) 条待确认记录", systemImage: "exclamationmark.triangle.fill")
                            .font(.system(size: 14, weight: .bold))
                            .foregroundStyle(BMTheme.orange)
                        ForEach(store.pendingReviewEvents) { event in
                            NavigationLink {
                                PendingEventReviewView(event: event)
                                    .environmentObject(store)
                            } label: {
                                HStack {
                                    Text(narration.text(event))
                                        .font(.system(size: 12, weight: .semibold))
                                        .foregroundStyle(BMTheme.navy)
                                        .lineLimit(2)
                                    Spacer()
                                    Text("补录")
                                        .font(.system(size: 12, weight: .bold))
                                        .foregroundStyle(BMTheme.green)
                                    Image(systemName: "chevron.right")
                                        .font(.system(size: 10, weight: .bold))
                                        .foregroundStyle(BMTheme.secondaryText)
                                }
                            }
                            .accessibilityIdentifier("result-review-\(event.id.uuidString)")
                        }
                    }
                }
            }

            if appearances.isEmpty {
                BMCard {
                    Text("还没有完成或正在进行的打席记录")
                        .foregroundStyle(BMTheme.secondaryText)
                        .frame(maxWidth: .infinity, minHeight: 80)
                }
            } else {
                ForEach(appearances.reversed()) { appearance in
                    HStack(alignment: .top, spacing: 12) {
                        Text(AppLanguage.isJapanese ? appearance.displayInning : appearance.inningLabel.replacingOccurrences(of: "第", with: "").replacingOccurrences(of: "局", with: ""))
                            .font(.system(size: 12, weight: .black))
                            .foregroundStyle(appearance.needsReview ? BMTheme.orange : BMTheme.green)
                            .frame(width: 36, height: 30)
                            .background(appearance.needsReview ? BMTheme.orangeSoft : BMTheme.greenSoft)
                            .clipShape(RoundedRectangle(cornerRadius: 8))
                        VStack(alignment: .leading, spacing: 4) {
                            Text("\(appearance.displaySequence) · #\(appearance.batter.numberText) \(appearance.batter.name)")
                                .font(.system(size: 14, weight: .bold))
                                .foregroundStyle(BMTheme.navy)
                            Text(appearance.events.map(narration.text).joined(separator: AppLanguage.isJapanese ? "／" : "；"))
                                .font(.system(size: 14, weight: .medium))
                                .foregroundStyle(BMTheme.navy)
                                .fixedSize(horizontal: false, vertical: true)
                            if appearance.needsReview {
                                Label("待确认，可在本页补录", systemImage: "exclamationmark.circle.fill")
                                    .font(.system(size: 11, weight: .bold))
                                    .foregroundStyle(BMTheme.orange)
                            } else if !appearance.isComplete {
                                Label("当前打席进行中", systemImage: "clock.fill")
                                    .font(.system(size: 11, weight: .bold))
                                    .foregroundStyle(BMTheme.secondaryText)
                            }
                            ReportExportButton(title: String(localized: "导出本打席 · 详细版"), identifier: "export-appearance-\(appearance.accessibilityKey)", previewTitle: String(localized: "打席速报")) {
                                try playByPlayReport.write(appearanceID: appearance.id)
                            }
                            .font(.subheadline)
                            .padding(.vertical, 6)
                            ReportExportButton(title: String(localized: "导出本打席 · 文字简版"), identifier: "export-appearance-text-\(appearance.accessibilityKey)", previewTitle: String(localized: "单打席文字简版")) {
                                try playByPlayReport.write(appearanceID: appearance.id, style: .textOnly)
                            }
                            .font(.subheadline)
                            .padding(.vertical, 6)
                        }
                        Spacer()
                    }
                    .padding(13)
                    .background(BMTheme.surface)
                    .clipShape(RoundedRectangle(cornerRadius: 13))
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("plate-appearance-\(appearance.accessibilityKey)")
                }
            }

            let gameEvents = store.nonPlateAppearanceGameEvents()
            if !gameEvents.isEmpty {
                SectionHeader(title: String(localized: "比赛进程"), subtitle: String(localized: "计时、换人、TB 与修正"))
                ForEach(gameEvents.reversed()) { event in
                    HStack(alignment: .top, spacing: 10) {
                        Image(systemName: "text.bubble.fill")
                            .foregroundStyle(event.needsReview ? BMTheme.orange : BMTheme.secondaryText)
                        Text(narration.text(event))
                            .font(.system(size: 13, weight: .medium))
                            .foregroundStyle(BMTheme.navy)
                        Spacer()
                    }
                    .padding(12)
                    .background(BMTheme.surface)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                }
            }
        }
    }

    private func battingPlayers(for team: Team) -> [Player] {
        let order = team.id == store.game.awayTeam.id ? store.game.awayBattingOrderIDs : store.game.homeBattingOrderIDs
        let ordered = order.compactMap { id in team.players.first(where: { $0.id == id }) }
        let recorded = team.players.filter { store.battingLine(for: $0).plateAppearances > 0 }
        return Array((ordered + recorded).reduce(into: [Player]()) { result, player in
            if !result.contains(where: { $0.id == player.id }) { result.append(player) }
        })
    }

    private func pitchersToDisplay(for team: Team) -> [Player] {
        let recorded = team.players.filter {
            store.pitchingLine(for: $0).pitches > 0 || store.pitchingLine(for: $0).battersFaced > 0
        }
        return recorded.isEmpty ? team.players.filter { $0.primaryPosition == .pitcher } : recorded
    }

    private func fieldingPlayers(for team: Team, lines: [UUID: FieldingLine]) -> [Player] {
        let recorded = team.players.filter { lines[$0.id, default: FieldingLine()] != FieldingLine() }
        if !recorded.isEmpty { return recorded }
        let ids = team.id == store.game.awayTeam.id
            ? (store.game.awayFieldingPlayerIDs ?? store.game.awayBattingOrderIDs)
            : (store.game.homeFieldingPlayerIDs ?? store.game.homeBattingOrderIDs)
        return ids.compactMap { id in team.players.first(where: { $0.id == id }) }
    }

    private var exportActions: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: String(localized: "导出与分享"), subtitle: String(localized: "使用 iOS 系统分享，可发送到微信等已安装 App"))
            BMCard {
                VStack(spacing: 10) {
                    Button {
                        prepareShare(.completeRecord)
                    } label: {
                        Label("分享完整比赛记录", systemImage: "doc.text.fill")
                    }
                    .buttonStyle(SecondaryButtonStyle(color: BMTheme.green))
                    .accessibilityIdentifier("share-complete-game-record")

                    ReportExportButton(title: String(localized: "预览与分享 Box Score"), identifier: "share-box-score", previewTitle: String(localized: "比赛战报")) {
                        try gameExporter.writeBoxScorePDF()
                    }
                    .buttonStyle(SecondaryButtonStyle(color: BMTheme.green))

                    ReportExportButton(title: String(localized: "逐打席速报 · 详细版"), identifier: "share-play-by-play", previewTitle: String(localized: "逐打席速报")) {
                        try playByPlayReport.write()
                    }
                    .buttonStyle(SecondaryButtonStyle(color: BMTheme.green))

                    ReportExportButton(title: String(localized: "逐打席速报 · 文字简版"), identifier: "share-play-by-play-text", previewTitle: String(localized: "逐打席文字简版")) {
                        try playByPlayReport.write(style: .textOnly)
                    }
                    .buttonStyle(SecondaryButtonStyle(color: BMTheme.green))

                    Button {
                        prepareShare(.all)
                    } label: {
                        Label("全部导出并分享", systemImage: "square.and.arrow.up.fill")
                    }
                    .buttonStyle(PrimaryButtonStyle())
                    .accessibilityIdentifier("share-all-game-files")
                }
            }
        }
    }

    private var gameExporter: GameExportService {
        GameExportService(game: store.game, rules: store.activeRules,
                          plateAppearances: store.plateAppearanceRecords(),
                          gameEvents: store.nonPlateAppearanceGameEvents(), playedAt: store.activeGameRecordedAt,
                          timeZone: store.activeStoredGame?.playedTimeZone ?? .current)
    }

    private var playByPlayReport: PlayByPlayPDFReport {
        PlayByPlayPDFReport(game: store.game, appearances: store.plateAppearanceRecords(), playedAt: store.activeGameRecordedAt,
                           timeZone: store.activeStoredGame?.playedTimeZone ?? .current, gameMode: store.activeRules?.gameMode ?? .standard)
    }

    private func prepareShare(_ selection: GameExportSelection) {
        do {
            let exporter = gameExporter
            switch selection {
            case .completeRecord:
                shareURLs = [try exporter.writeCompleteRecord()]
            case .boxScore:
                shareURLs = [try exporter.writeBoxScorePDF()]
            case .all:
                shareURLs = [try exporter.writeCompleteRecord(), try exporter.writeBoxScorePDF(), try playByPlayReport.write(),
                             try playByPlayReport.write(style: .textOnly)]
            }
            showShareSheet = true
        } catch {
            exportErrorMessage = error.localizedDescription
        }
    }

    private func tableHeader(_ values: [String]) -> some View {
        HStack(spacing: 0) {
            ForEach(values.indices, id: \.self) { index in
                Text(values[index])
                    .font(.system(size: 11, weight: .black))
                    .foregroundStyle(BMTheme.secondaryText)
                    .frame(width: index == 0 ? 112 : 54, alignment: index == 0 ? .leading : .center)
                    .padding(.horizontal, index == 0 ? 10 : 0)
            }
        }
        .frame(height: 38)
        .background(BMTheme.background)
    }

    private func tableRow(_ values: [String], emphasized: Int) -> some View {
        HStack(spacing: 0) {
            ForEach(values.indices, id: \.self) { index in
                Text(values[index])
                    .font(.system(size: index == emphasized ? 13 : 12, weight: index == emphasized ? .bold : .medium))
                    .foregroundStyle(index == emphasized ? BMTheme.navy : BMTheme.secondaryText)
                    .frame(width: index == 0 ? 112 : 54, alignment: index == 0 ? .leading : .center)
                    .padding(.horizontal, index == 0 ? 10 : 0)
                    .lineLimit(1)
            }
        }
        .frame(height: 46)
        .overlay(alignment: .bottom) {
            Rectangle().fill(BMTheme.line.opacity(0.65)).frame(height: 1)
        }
    }
}

struct PostgameUploadPrompt: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var store: GameStore
    var body: some View {
        NavigationStack {
            ScrollView {
                if let saved = store.activeStoredGame, saved.sharedGameID == nil,
                   saved.status == .completed, saved.state.isFinal {
                    VStack(alignment: .leading, spacing: 18) {
                        Text("比赛已结束，完整记录已保存在本机。").font(.headline)
                        LocalMatchShareView(game: saved)
                    }.padding()
                }
            }.navigationTitle("赛后记录去向")
                .toolbar {
                    Button(store.activeStoredGame.map { !store.sharedMatches.pendingPostgameUploads(sourceID: $0.id).isEmpty } == true
                           ? "完成" : "暂不上传，保留本机") { dismiss() }
                        .accessibilityIdentifier("keep-final-local")
                }
        }
    }
}

struct GameEndReasonSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var store: GameStore
    @State private var selectedReason: GameEndReason?
    @State private var showConfirmation = false

    private let reasons: [GameEndReason] = [
        .regulation, .timeLimit, .mercyRule, .forfeit,
        .weather, .suspended, .scorerDecision
    ]

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text("时间、球数和投手局数限制只负责提醒，必须由记录员根据裁判或赛事规程选择结束原因。")
                        .font(.system(size: 13))
                        .foregroundStyle(BMTheme.secondaryText)
                        .padding(12)
                        .background(BMTheme.orangeSoft)
                        .clipShape(RoundedRectangle(cornerRadius: 12))

                    ForEach(reasons) { reason in
                        Button {
                            selectedReason = reason
                            showConfirmation = true
                        } label: {
                            HStack(spacing: 12) {
                                Image(systemName: reason == .suspended ? "pause.circle.fill" : "checkmark.seal.fill")
                                    .foregroundStyle(reason == .suspended ? BMTheme.orange : BMTheme.green)
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(AppLanguage.label(reason.rawValue))
                                        .font(.system(size: 16, weight: .bold))
                                    Text(reason == .suspended ? "保存当前局面，比赛仍保留在正在进行中" : "冻结计时并保存为已结束比赛")
                                        .font(.system(size: 11))
                                        .foregroundStyle(BMTheme.secondaryText)
                                }
                                Spacer()
                                Image(systemName: "chevron.right")
                                    .foregroundStyle(BMTheme.secondaryText)
                            }
                            .foregroundStyle(BMTheme.navy)
                            .padding(.horizontal, 14)
                            .frame(minHeight: 62)
                            .background(BMTheme.surface)
                            .clipShape(RoundedRectangle(cornerRadius: 13))
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("finish-reason-\(reason.rawValue)")
                    }
                }
                .padding(18)
            }
            .bmScreenBackground()
            .confirmationDialog(selectedReason == .suspended ? String(localized: "确认中断比赛？") : String(localized: "确认结束比赛？"), isPresented: $showConfirmation, titleVisibility: .visible) {
                Button("确认保存") {
                    if let selectedReason { store.finishGame(reason: selectedReason) }
                    if store.storageErrorMessage == nil { dismiss() }
                }
                Button("取消", role: .cancel) { selectedReason = nil }
            }
            .navigationTitle("结束或中断比赛")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
            }
        }
    }
}

struct LineScoreTable: View {
    let game: GameState

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            VStack(spacing: 0) {
                lineScoreRow(label: "", innings: Array(1...game.homeRunsByInning.count).map(String.init), totals: ["R", "H", "E"], header: true)
                lineScoreRow(label: game.awayTeam.shortName, innings: game.awayRunsByInning.map(String.init), totals: ["\(game.awayScore)", "\(game.awayHits)", "\(game.awayErrors)"])
                lineScoreRow(label: game.homeTeam.shortName, innings: game.homeRunsByInning.map(String.init), totals: ["\(game.homeScore)", "\(game.homeHits)", "\(game.homeErrors)"])
            }
            .background(BMTheme.surface)
            .clipShape(RoundedRectangle(cornerRadius: 14))
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("逐局比分，\(game.awayTeam.shortName) \(game.awayScore)分，\(game.homeTeam.shortName) \(game.homeScore)分")
    }

    private func lineScoreRow(label: String, innings: [String], totals: [String], header: Bool = false) -> some View {
        HStack(spacing: 0) {
            Text(label)
                .font(.system(size: 12, weight: .bold))
                .foregroundStyle(BMTheme.navy)
                .frame(width: 62, alignment: .leading)
                .padding(.leading, 12)
            ForEach(innings.indices, id: \.self) { index in
                Text(innings[index])
                    .font(.system(size: 12, weight: header ? .bold : .medium, design: .rounded))
                    .foregroundStyle(header ? BMTheme.secondaryText : BMTheme.navy)
                    .frame(width: 32)
            }
            Rectangle().fill(BMTheme.line).frame(width: 1, height: 24).padding(.horizontal, 5)
            ForEach(totals.indices, id: \.self) { index in
                Text(totals[index])
                    .font(.system(size: 12, weight: .black, design: .rounded))
                    .foregroundStyle(index == 0 && !header ? BMTheme.green : BMTheme.navy)
                    .frame(width: 32)
            }
        }
        .frame(height: header ? 34 : 42)
        .background(header ? BMTheme.background : BMTheme.surface)
        .overlay(alignment: .bottom) {
            if !header { Rectangle().fill(BMTheme.line.opacity(0.5)).frame(height: 1) }
        }
    }
}

struct GameDateEditor: View {
    @EnvironmentObject private var store: GameStore
    @Environment(\.dismiss) private var dismiss
    let game: StoredGame
    @State private var date: Date
    @State private var error: String?

    init(game: StoredGame) {
        self.game = game
        _date = State(initialValue: game.effectivePlayedAt)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("实际比赛时间") {
                    DatePicker("日期与时间", selection: $date, in: ...Date(),
                               displayedComponents: [.date, .hourAndMinute])
                        .environment(\.timeZone, game.playedTimeZone)
                        .accessibilityIdentifier("completed-game-date")
                    Text("原时间：\(game.dateText)")
                    Text("比赛时区：\(game.playedTimeZone.localizedName(for: .standard, locale: AppLanguage.locale) ?? game.playedTimeZone.identifier)")
                        .font(.footnote)
                }
                Section {
                    Text("更正后会更新历史排序、统计中的比赛日期和新导出的报告，比分、记分过程与比赛时长保持原样。")
                }
                if let error { Section { Text(error).foregroundStyle(.red) } }
            }
            .navigationTitle("修改比赛时间")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        if store.updateCompletedGameDate(id: game.id, playedAt: date,
                            timeZoneID: game.playedTimeZone.identifier, expectedRevision: game.revision ?? 0) {
                            dismiss()
                        } else { error = store.actionErrorMessage }
                    }.accessibilityIdentifier("save-completed-game-date")
                }
            }
        }
    }
}

enum GameExportSelection {
    case completeRecord
    case boxScore
    case all
}

struct ActivityShareSheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}

@MainActor
struct GameExportService {
    let game: GameState
    let rules: GameRules?
    let plateAppearances: [PlateAppearanceRecord]
    let gameEvents: [ScoringEventRecord]
    var playedAt: Date? = nil
    var timeZone: TimeZone = .current

    func completeRecordText() -> String {
        let narration = DisplayPlayText(game)
        var lines: [String] = []
        lines.append(String(localized: "BaseballMaster 完整比赛记录"))
        if let playedAt { lines.append(String(localized: "比赛时间：\(ReportPDFCanvas.dateText(playedAt, includesTime: true, timeZone: timeZone))")) }
        if game.statisticsIncomplete == true { lines.append(String(localized: "过程或责任待确认 · 统计可能不完整")) }
        if let count = game.correctionRevisions?.count, count > 0 { lines.append(String(localized: "历史更正：\(count) 次，当前数据为已保存修订")) }
        lines.append("\(game.awayTeam.name) vs \(game.homeTeam.name)")
        lines.append(String(localized: "比分：\(game.awayTeam.shortName) \(game.awayScore) - \(game.homeScore) \(game.homeTeam.shortName)"))
        lines.append(String(localized: "状态：\(game.isFinal ? (game.endReason?.rawValue ?? String(localized: "比赛结束")) : String(localized: "记录中"))"))
        if let rules {
            var ruleParts = rules.isSlowPitch ? [rules.displaySummary] : [String(localized: "规定 \(rules.scheduledInnings) 局"), String(localized: "\(rules.fieldersCount) 人守备")]
            if let minutes = rules.timeLimitMinutes { ruleParts.append(String(localized: "限时 \(minutes) 分钟")) }
            if let pitches = rules.pitchLimit { ruleParts.append(String(localized: "单投手 \(pitches) 球")) }
            if let innings = rules.pitcherInningsLimit { ruleParts.append(String(localized: "单投手 \(innings) 局")) }
            if rules.designatedHitterEnabled {
                ruleParts.append(rules.twoWayPlayerEnabled ? String(localized: "大谷条款") : String(localized: "指定打击 DH"))
            }
            lines.append(String(localized: "规则：") + ruleParts.joined(separator: "，"))
        }
        lines.append("")
        lines.append(String(localized: "【逐局比分】"))
        lines.append(lineScoreHeader())
        lines.append(lineScoreRow(team: game.awayTeam, innings: game.awayRunsByInning, hits: game.awayHits, errors: game.awayErrors))
        lines.append(lineScoreRow(team: game.homeTeam, innings: game.homeRunsByInning, hits: game.homeHits, errors: game.homeErrors))

        for team in [game.awayTeam, game.homeTeam] {
            lines.append("")
            if rules?.isSlowPitch == true {
                lines.append(String(localized: "【\(team.shortName)完整打序与守备】"))
                lines.append(game.lineupSummary(for: team.id))
            }
            lines.append(String(localized: "【\(team.shortName)打击】"))
            lines.append(String(localized: "球员\tPA\tAB\tR\tH\t2B\t3B\tHR\tTB\tRBI\tBB\tSO\tAVG"))
            for player in battingPlayers(for: team) {
                let value = game.batting[player.id, default: BattingLine()]
                lines.append("#\(player.numberText) \(player.name)\t\(value.plateAppearances)\t\(value.atBats)\t\(value.runs)\t\(value.hits)\t\(value.doubles)\t\(value.triples)\t\(value.homeRuns)\t\(value.totalBases)\t\(value.runsBattedIn)\t\(value.walks)\t\(value.strikeouts)\t\(statText(value.average))")
            }

            lines.append("")
            lines.append(String(localized: "【\(team.shortName)投手】"))
            if rules?.gameMode == .coachPitch { lines.append(String(localized: "教练投手模式：不适用")) }
            lines.append(String(localized: "投手\tIP\tBF\tH\tR\tER\tBB\tSO\tP-S\tERA"))
            for player in (rules?.gameMode == .coachPitch ? [] : pitchingPlayers(for: team)) {
                let value = game.pitching[player.id, default: PitchingLine()]
                lines.append("#\(player.numberText) \(player.name)\t\(value.inningsText)\t\(value.battersFaced)\t\(value.hits)\t\(value.runs)\t\(value.earnedRuns)\t\(value.walks)\t\(value.strikeouts)\t\(value.pitches)-\(value.strikes)\t\(String(format: "%.2f", value.era))")
            }

            lines.append("")
            lines.append(String(localized: "【\(team.shortName)守备】"))
            lines.append(String(localized: "球员\t守位\tPO\tA\tE\tDP\tCCS\tPB"))
            let fielding = game.reportFielding
            for player in fieldingPlayers(for: team, lines: fielding) {
                let value = fielding[player.id, default: FieldingLine()]
                lines.append("#\(player.numberText) \(player.name)\t\(AppLanguage.label(player.primaryPosition.shortName))\t\(value.putouts)\t\(value.assists)\t\(value.errors)\t\(value.doublePlays)\t\(value.catcherCaughtStealingText)\t\(value.passedBallsText)")
            }
        }

        lines.append("")
        lines.append(String(localized: "【按打席中文比赛记录】"))
        if plateAppearances.isEmpty {
            lines.append(String(localized: "暂无打席记录"))
        } else {
            for appearance in plateAppearances {
                let marker = appearance.needsReview ? String(localized: "【待确认】") : appearance.isComplete ? "" : String(localized: "【进行中】")
                let record = AppLanguage.isJapanese ? "\(appearance.displayInning)・\(appearance.displaySequence)　#\(appearance.batter.numberText) \(appearance.batter.name)：\(appearance.events.map(narration.text).joined(separator: "／"))" : appearance.chineseRecord
                lines.append("\(record)\(marker)")
            }
        }

        lines.append("")
        lines.append(String(localized: "【比赛进程】"))
        for event in gameEvents where !event.isPregameLineupAdjustment {
            lines.append(String(localized: "第\(event.inning)局\(event.isTop ? String(localized: "上") : String(localized: "下"))：\(narration.text(event))\(event.needsReview ? String(localized: "【待确认】") : "")"))
        }

        lines.append("")
        lines.append(String(localized: "【结构化事件附录】"))
        let events = (game.scoringEvents ?? []).filter { !$0.isPregameLineupAdjustment }
        for (index, event) in events.enumerated() {
            let notation = event.notation.map { " [\($0)]" } ?? ""
            let ballStatus = event.ballStatus.map { " · \($0.rawValue)" } ?? ""
            let movements = event.runnerMovements.isEmpty
                ? ""
                : " · " + event.runnerMovements.map { "\($0.origin)→\($0.destination)" }.joined(separator: "，")
            lines.append("\(index + 1). \(AppLanguage.label(event.category.title))\(notation)\(ballStatus)：\(narration.text(event))\(movements)")
        }
        return lines.joined(separator: "\n") + "\n"
    }

    func writeCompleteRecord() throws -> URL {
        let url = try exportURL(suffix: String(localized: "完整比赛记录"), extension: "txt")
        guard let data = completeRecordText().data(using: .utf8) else {
            throw CocoaError(.fileWriteInapplicableStringEncoding)
        }
        try data.write(to: url, options: .atomic)
        return url
    }

    func boxScorePDFData() -> Data {
        GameBoxScorePDFReport(game: game, rules: rules, playedAt: playedAt, timeZone: timeZone).pdfData()
    }

    func writeBoxScorePDF() throws -> URL {
        let url = try exportURL(suffix: "BoxScore", extension: "pdf")
        try boxScorePDFData().write(to: url, options: .atomic)
        return url
    }

    private func lineScoreHeader() -> String {
        ([String(localized: "球队")] + Array(1...game.homeRunsByInning.count).map(String.init) + ["R", "H", "E"]).joined(separator: "\t")
    }

    private func lineScoreRow(team: Team, innings: [Int], hits: Int, errors: Int) -> String {
        ([team.shortName] + innings.map(String.init) + ["\(innings.reduce(0, +))", "\(hits)", "\(errors)"]).joined(separator: "\t")
    }

    private func battingPlayers(for team: Team) -> [Player] {
        let order = team.id == game.awayTeam.id ? game.awayBattingOrderIDs : game.homeBattingOrderIDs
        let ordered = order.compactMap { id in team.players.first(where: { $0.id == id }) }
        let recorded = team.players.filter { game.batting[$0.id, default: BattingLine()].plateAppearances > 0 }
        return uniquePlayers(ordered + recorded)
    }

    private func pitchingPlayers(for team: Team) -> [Player] {
        let recorded = team.players.filter {
            let line = game.pitching[$0.id, default: PitchingLine()]
            return line.pitches > 0 || line.battersFaced > 0
        }
        return recorded.isEmpty ? team.players.filter { $0.primaryPosition == .pitcher } : recorded
    }

    private func fieldingPlayers(for team: Team, lines: [UUID: FieldingLine]) -> [Player] {
        let recorded = team.players.filter { lines[$0.id, default: FieldingLine()] != FieldingLine() }
        if !recorded.isEmpty { return recorded }
        let ids = team.id == game.awayTeam.id
            ? (game.awayFieldingPlayerIDs ?? game.awayBattingOrderIDs)
            : (game.homeFieldingPlayerIDs ?? game.homeBattingOrderIDs)
        return ids.compactMap { id in team.players.first(where: { $0.id == id }) }
    }

    private func uniquePlayers(_ players: [Player]) -> [Player] {
        players.reduce(into: []) { result, player in
            if !result.contains(where: { $0.id == player.id }) { result.append(player) }
        }
    }

    private func exportURL(suffix: String, extension fileExtension: String) throws -> URL {
        try ReportExportFile.url(name: "\(game.awayTeam.shortName)-vs-\(game.homeTeam.shortName)-\(suffix)", extension: fileExtension)
    }
}

struct PlayerDetailView: View {
    @EnvironmentObject private var store: GameStore
    let player: Player
    let statisticsTeamID: UUID?

    @State private var category: StatisticsCategory
    @State private var preparedSelection = false
    @State private var selectedSeasonID: String
    @State private var inheritedGameIDs: Set<UUID>?
    @State private var selectedGameIDs = Set<UUID>()
    @State private var selectedContact: BatterContact?
    @State private var showGameFilter = false
    @State private var modeFilter: GameMode?

    init(
        player: Player, initialSeasonID: String = "", statisticsTeamID: UUID? = nil,
        initialCategory: StatisticsCategory = .batting, initialGameIDs: Set<UUID>? = nil, initialMode: GameMode? = nil
    ) {
        self.player = player
        _inheritedGameIDs = State(initialValue: initialGameIDs)
        _modeFilter = State(initialValue: initialMode)
        self.statisticsTeamID = statisticsTeamID
        _selectedSeasonID = State(initialValue: initialSeasonID)
        _category = State(initialValue: initialCategory)
    }

    private var seasonGames: [PlayerGameRecord] { seasonGames(using: officialGamesByID) }

    private var officialGamesByID: [UUID: StoredGame] {
        Dictionary(store.officialStatisticsGames.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
    }

    private func seasonGames(using official: [UUID: StoredGame]) -> [PlayerGameRecord] {
        store.gameRecords(for: player, seasonID: selectedSeasonID, teamID: statisticsTeamID).filter { record in
            (inheritedGameIDs?.contains(record.id) ?? true) &&
                (modeFilter == nil || (official[record.id]?.rules.gameMode ?? .standard) == modeFilter)
        }
    }

    var body: some View {
        let official = officialGamesByID
        let seasonGames = seasonGames(using: official)
        let selectedGames = seasonGames.filter { selectedGameIDs.contains($0.id) }
        let selectedLine = store.battingLine(for: selectedGames)
        let selectedStatistics = store.playerStatistics(for: player, seasonID: selectedSeasonID,
            teamID: statisticsTeamID, gameIDs: Set(selectedGames.map(\.id)))

        ScrollView {
            VStack(spacing: 18) {
                VStack(spacing: 10) {
                    Text(player.numberText)
                        .font(.system(size: 34, weight: .black, design: .rounded))
                        .foregroundStyle(.white)
                        .frame(width: 78, height: 78)
                        .background(BMTheme.brandNavy)
                        .clipShape(Circle())
                    Text(player.name)
                        .font(.system(size: 25, weight: .black))
                        .foregroundStyle(BMTheme.navy)
                    if !player.englishName.isEmpty && !player.chineseName.isEmpty {
                        Text(player.englishName)
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundStyle(BMTheme.secondaryText)
                    }
                    Text(player.numbersText)
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(BMTheme.secondaryText)
                }
                .frame(maxWidth: .infinity)

                BMCard {
                    VStack(spacing: 14) {
                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                Text("统计年度")
                                    .font(.system(size: 12, weight: .bold))
                                    .foregroundStyle(BMTheme.secondaryText)
                                Picker("统计年度", selection: $selectedSeasonID) {
                                    ForEach(store.statisticsSeasons) { season in
                                        Text(season.name).tag(season.id)
                                    }
                                }
                                .pickerStyle(.menu)
                                .tint(BMTheme.navy)
                                .accessibilityIdentifier("player-season-picker")
                            }
                            Spacer()
                            Button {
                                showGameFilter = true
                            } label: {
                                Label("筛选比赛", systemImage: "line.3.horizontal.decrease.circle")
                                    .font(.system(size: 14, weight: .bold))
                            }
                            .foregroundStyle(BMTheme.green)
                            .accessibilityIdentifier("open-game-filter")
                        }

                        Divider()

                        HStack {
                            Text("已选 \(selectedGames.count) / \(seasonGames.count) 场比赛")
                                .font(.system(size: 13, weight: .medium))
                                .foregroundStyle(BMTheme.secondaryText)
                            Spacer()
                            if selectedGameIDs.count != seasonGames.count {
                                Button("选择全部") {
                                    selectedGameIDs = Set(seasonGames.map(\.id))
                                }
                                .font(.system(size: 13, weight: .bold))
                                .foregroundStyle(BMTheme.green)
                            }
                        }
                    }
                }

                GameModeFilter(selection: $modeFilter)
                    .onChange(of: modeFilter) { _ in selectedGameIDs = Set(self.seasonGames.map(\.id)) }
                if let statisticsTeamID, store.teamSharing.teams.contains(where: { $0.id == statisticsTeamID }) {
                    SharedStatisticsSyncNotice(coordinator: store.sharedMatches, teamID: statisticsTeamID)
                }
                Picker("球员统计分类", selection: $category) {
                    ForEach(StatisticsCategory.allCases) { Text(AppLanguage.label($0.rawValue)).tag($0) }
                }
                .pickerStyle(.segmented)
                .accessibilityIdentifier("player-statistics-category")

                if category == .batting {
                    HStack(spacing: 8) {
                        StatPill(label: "AVG", value: selectedLine.atBats > 0 ? statText(selectedLine.average) : "—", color: BMTheme.green)
                        StatPill(label: "OBP", value: selectedLine.atBats + selectedLine.walks + selectedLine.hitByPitch + selectedLine.sacrifices > 0 ? statText(selectedLine.onBasePercentage) : "—")
                        StatPill(label: "SLG", value: selectedLine.atBats > 0 ? statText(selectedLine.slugging) : "—")
                        StatPill(label: "OPS", value: StatisticsMetric.ops.formattedValue(for: selectedStatistics), color: BMTheme.orange)
                    }

                    BMCard {
                        VStack(alignment: .leading, spacing: 15) {
                            SectionHeader(title: String(localized: "筛选范围统计"), subtitle: String(localized: "\(selectedGames.count) 场"))
                            LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 4), spacing: 16) {
                                detailStat("PA", selectedLine.plateAppearances)
                                detailStat("AB", selectedLine.atBats)
                                detailStat("H", selectedLine.hits)
                                detailStat("R", selectedLine.runs)
                                detailStat("2B", selectedLine.doubles)
                                detailStat("3B", selectedLine.triples)
                                detailStat("HR", selectedLine.homeRuns)
                                detailStat("RBI", selectedLine.runsBattedIn)
                                detailStat("BB", selectedLine.walks)
                                detailStat("SO", selectedLine.strikeouts)
                                detailStat("SB", selectedLine.stolenBases)
                                detailStat(String(localized: "打击总垒数 TB"), selectedLine.totalBases)
                            }
                        }
                    }

                    playerContactChart(games: selectedGames)

                    VStack(alignment: .leading, spacing: 10) {
                        SectionHeader(title: String(localized: "表现总结"), subtitle: selectedSeasonName)
                        performanceSummary(title: String(localized: "近 3 场"), records: Array(selectedGames.prefix(3)))
                        performanceSummary(title: String(localized: "近 10 场"), records: Array(selectedGames.prefix(10)))
                        performanceSummary(title: inheritedGameIDs == nil && selectedGames.count == seasonGames.count ? String(localized: "本年度") : String(localized: "当前筛选"), records: selectedGames)
                    }

                } else if modeFilter == .coachPitch && category == .pitching {
                    Text("教练投手模式：投手数据不适用")
                } else {
                    StatisticsMetricsGrid(category: category, row: selectedStatistics)
                    Text("投手与守备数据来自所选已结束比赛；旧版个人记录仅含打击数据。")
                        .font(.footnote)
                        .foregroundStyle(BMTheme.secondaryText)
                }

                VStack(alignment: .leading, spacing: 10) {
                    SectionHeader(title: String(localized: "比赛明细"), subtitle: String(localized: "按时间倒序"))
                    if seasonGames.isEmpty {
                        BMCard {
                            Text("这个年度还没有比赛数据")
                                .font(.system(size: 14))
                                .foregroundStyle(BMTheme.secondaryText)
                                .frame(maxWidth: .infinity, minHeight: 72)
                        }
                    } else {
                        LazyVStack(spacing: 10) {
                            ForEach(seasonGames) { record in
                                gameRecordRow(record, stored: official[record.id])
                            }
                        }
                    }
                }
            }
            .padding(BMTheme.horizontalPadding)
        }
        .bmScreenBackground()
        .navigationTitle("球员数据")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                ReportExportButton(title: String(localized: "导出 PDF"), identifier: "export-player-pdf", previewTitle: String(localized: "球员个人报告")) {
                    try PlayerStatisticsPDFReport(store: store, player: player, seasonID: selectedSeasonID,
                                                  teamID: statisticsTeamID, gameIDs: selectedGameIDs, scopeGameIDs: Set(seasonGames.map(\.id))).write()
                }
            }
        }
        .onChange(of: selectedGameIDs) { _ in selectedContact = nil }
        .onChange(of: selectedSeasonID) { _ in selectedContact = nil }
        .onChange(of: modeFilter) { _ in selectedContact = nil }
        .onAppear(perform: prepareInitialSelection)
        .onChange(of: selectedSeasonID) { _ in
            inheritedGameIDs = nil
            selectedGameIDs = Set(self.seasonGames.map(\.id))
        }
        .sheet(isPresented: $showGameFilter) {
            GameFilterSheet(games: seasonGames, initialSelection: selectedGameIDs,
                            timeZones: Dictionary(uniqueKeysWithValues: store.games.map { ($0.id, $0.playedTimeZone) })) { selection in
                selectedGameIDs = selection
            }
        }
    }

    private func playerContactChart(games selectedGames: [PlayerGameRecord]) -> some View {
        let performance = store.statisticsBatterContacts(for: player, seasonID: selectedSeasonID,
            teamID: statisticsTeamID, gameIDs: Set(selectedGames.map(\.id)))
        return BMCard {
            VStack(alignment: .leading, spacing: 12) {
                SectionHeader(title: String(localized: "击球落点"), subtitle: String(localized: "当前筛选 · \(selectedGames.count) 场"))
                BattedBallField(marks: performance.contacts, onMark: { selectedContact = $0 })
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("player-contact-field")
                HStack {
                    Label("安打", systemImage: "circle.fill").foregroundStyle(BMTheme.green)
                    Label("出局", systemImage: "circle.fill").foregroundStyle(BMTheme.red)
                    Label("其他", systemImage: "circle.fill").foregroundStyle(BMTheme.orange)
                }.font(.caption)
                Text("有去向 \(performance.contacts.count) 球 · 缺少去向 \(performance.missingLocations) 球")
                    .font(.subheadline).accessibilityIdentifier("player-contact-coverage")
                Text("实线圈表示点选位置，虚线圈只表示区域。连线不代表真实轨迹；旧记录缺少资料时保持未知，保送与三振不画线。")
                    .font(.caption).foregroundStyle(BMTheme.secondaryText)
                if let selectedContact {
                    Text(selectedContact.detail).font(.callout)
                        .accessibilityIdentifier("player-selected-contact-detail")
                }
                if performance.contacts.isEmpty {
                    Text("当前筛选没有有位置的击球记录")
                        .foregroundStyle(BMTheme.secondaryText)
                        .accessibilityIdentifier("player-contact-empty")
                } else {
                    DisclosureGroup("逐球查看（含重叠位置）") {
                        ForEach(performance.contacts) { contact in
                            Button(AppLanguage.label(contact.detail)) { selectedContact = contact }
                                .font(.caption).padding(.vertical, 6)
                                .accessibilityIdentifier("player-contact-row-" + contact.id)
                        }
                    }
                }
            }
        }
    }

    private func detailStat(_ label: String, _ value: Int) -> some View {
        VStack(spacing: 4) {
            Text("\(value)")
                .font(.system(size: 19, weight: .black, design: .rounded))
                .foregroundStyle(BMTheme.navy)
            Text(label)
                .font(.system(size: 11, weight: .bold))
                .foregroundStyle(BMTheme.secondaryText)
        }
    }

    private var selectedSeasonName: String {
        store.statisticsSeasons.first(where: { $0.id == selectedSeasonID })?.name ?? ""
    }

    private func prepareInitialSelection() {
        guard !preparedSelection else { return }
        preparedSelection = true
        if !store.statisticsSeasons.contains(where: { $0.id == selectedSeasonID }) {
            selectedSeasonID = MatchYear.current
        }
        selectedGameIDs = Set(seasonGames.map(\.id))
    }

    private func performanceSummary(title: String, records: [PlayerGameRecord]) -> some View {
        let line = store.battingLine(for: records)
        return HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text(title)
                    .font(.system(size: 16, weight: .bold))
                    .foregroundStyle(BMTheme.navy)
                Text("\(records.count) 场 · \(line.hits)-\(line.atBats) · \(line.runsBattedIn) 打点")
                    .font(.system(size: 12))
                    .foregroundStyle(BMTheme.secondaryText)
            }
            Spacer()
            summaryMetric("AVG", line.atBats > 0 ? statText(line.average) : "—", color: BMTheme.green)
            summaryMetric("OPS", line.atBats > 0 ? statText(line.ops) : "—", color: BMTheme.orange)
        }
        .padding(14)
        .background(BMTheme.surface)
        .clipShape(RoundedRectangle(cornerRadius: 14))
    }

    private func summaryMetric(_ label: String, _ value: String, color: Color) -> some View {
        VStack(spacing: 2) {
            Text(value)
                .font(.system(size: 17, weight: .black, design: .rounded))
                .foregroundStyle(color)
            Text(label)
                .font(.system(size: 10, weight: .bold))
                .foregroundStyle(BMTheme.secondaryText)
        }
        .frame(width: 47)
    }

    private func gameRecordSummary(_ record: PlayerGameRecord, stored: StoredGame?) -> String {
        switch category {
        case .batting: return "\(record.batting.hits)-\(record.batting.atBats)"
        case .pitching:
            if stored?.rules.gameMode == .coachPitch { return String(localized: "投手数据不适用") }
            guard let line = stored?.recordedPitching(for: player.id) else { return String(localized: "无投手记录") }
            return String(localized: "\(line.inningsText) 局 · \(line.strikeouts) 三振")
        case .fielding:
            guard let line = stored?.recordedFielding(for: player.id) else { return String(localized: "无守备记录") }
            return String(localized: "\(line.putouts) 刺杀 · \(line.assists) 助杀 · \(line.errors) 失误")
        }
    }

    private func gameRecordRow(_ record: PlayerGameRecord, stored: StoredGame?) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 3) {
                Text("对 \(record.opponent)")
                    .font(.system(size: 15, weight: .bold))
                    .foregroundStyle(BMTheme.navy)
                Text("\(gameDateText(record.date, timeZone: stored?.playedTimeZone ?? .current)) · \(record.result)")
                    .font(.system(size: 12))
                    .foregroundStyle(BMTheme.secondaryText)
            }
            Spacer()
            VStack(alignment: .trailing, spacing: 3) {
                Text(gameRecordSummary(record, stored: stored))
                    .font(.system(size: 15, weight: .bold, design: .rounded))
                    .foregroundStyle(BMTheme.navy)
                Text(category == .batting ? "AVG \(record.batting.atBats > 0 ? statText(record.batting.average) : "—")" : category.rawValue)
                    .font(.system(size: 11, weight: .bold))
                    .foregroundStyle(BMTheme.green)
            }
        }
        .padding(14)
        .background(BMTheme.surface)
        .clipShape(RoundedRectangle(cornerRadius: 14))
    }
}

struct StatisticsGameChoice: Identifiable {
    let id: UUID
    let opponent: String
    let date: Date
    let result: String
    let value: String
    var timeZone: TimeZone = .current
}

struct GameFilterSheet: View {
    @Environment(\.dismiss) private var dismiss
    let games: [StatisticsGameChoice]
    let onApply: (Set<UUID>) -> Void
    @State private var selection: Set<UUID>

    init(
        games: [PlayerGameRecord],
        initialSelection: Set<UUID>,
        timeZones: [UUID: TimeZone] = [:],
        onApply: @escaping (Set<UUID>) -> Void
    ) {
        self.games = games.map { StatisticsGameChoice(id: $0.id, opponent: $0.opponent, date: $0.date, result: $0.result, value: "\($0.batting.hits)-\($0.batting.atBats)", timeZone: timeZones[$0.id] ?? .current) }
        self.onApply = onApply
        _selection = State(initialValue: initialSelection)
    }

    init(games: [StoredGame], initialSelection: Set<UUID>, onApply: @escaping (Set<UUID>) -> Void) {
        self.games = games.map { game in
            StatisticsGameChoice(id: game.id, opponent: game.opponent.name,
                date: game.effectivePlayedAt,
                result: "\(game.ourScore):\(game.opponentScore) · \(game.rules.gameMode.title)",
                value: game.ourScore == game.opponentScore ? String(localized: "平") : (game.ourScore > game.opponentScore ? String(localized: "胜") : String(localized: "负")),
                timeZone: game.playedTimeZone)
        }
        self.onApply = onApply
        _selection = State(initialValue: initialSelection)
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    HStack(spacing: 10) {
                        Button("全选") {
                            selection = Set(games.map(\.id))
                        }
                        .buttonStyle(.bordered)

                        Button("清空") {
                            selection.removeAll()
                        }
                        .buttonStyle(.bordered)
                        .tint(BMTheme.red)

                        Spacer()
                        Text("已选 \(selection.count) 场")
                            .font(.system(size: 13, weight: .bold))
                            .foregroundStyle(BMTheme.secondaryText)
                    }
                }

                Section("选择参与统计的比赛") {
                    if games.isEmpty {
                        Text("当前年度没有比赛数据")
                            .foregroundStyle(BMTheme.secondaryText)
                    } else {
                        ForEach(games) { game in
                            Button {
                                if selection.contains(game.id) {
                                    selection.remove(game.id)
                                } else {
                                    selection.insert(game.id)
                                }
                            } label: {
                                HStack(spacing: 12) {
                                    Image(systemName: selection.contains(game.id) ? "checkmark.circle.fill" : "circle")
                                        .foregroundStyle(selection.contains(game.id) ? BMTheme.green : BMTheme.secondaryText)
                                        .contentTransition(.identity)
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text("对 \(game.opponent)")
                                            .font(.system(size: 15, weight: .bold))
                                            .foregroundStyle(BMTheme.navy)
                                        Text("\(gameDateText(game.date, timeZone: game.timeZone)) · \(game.result)")
                                            .font(.system(size: 12))
                                            .foregroundStyle(BMTheme.secondaryText)
                                    }
                                    Spacer()
                                    Text(game.value)
                                        .font(.system(size: 14, weight: .black, design: .rounded))
                                        .foregroundStyle(BMTheme.navy)
                                }
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("stats-select-game-\(game.id)")
                            .accessibilityValue(selection.contains(game.id) ? String(localized: "已选择") : String(localized: "未选择"))
                        }
                    }
                }
            }
            .navigationTitle("筛选比赛")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("应用") {
                        onApply(selection)
                        dismiss()
                    }
                    .fontWeight(.bold)
                    .accessibilityIdentifier("stats-apply-game-filter")
                }
            }
        }
    }
}

private func gameDateText(_ date: Date, timeZone: TimeZone = .current) -> String {
    Date.VerbatimFormatStyle(
        format: "\(month: .defaultDigits)月\(day: .defaultDigits)日",
        locale: AppLanguage.locale,
        timeZone: timeZone,
        calendar: Calendar(identifier: .gregorian)
    ).format(date)
}

#Preview("比赛结果") {
    NavigationStack { BoxScoreView() }
        .environmentObject(GameStore())
}

#Preview("球队统计") {
    NavigationStack { StatsOverviewView() }
        .environmentObject(GameStore())
}

#Preview("球员详情") {
    let store = GameStore()
    NavigationStack { PlayerDetailView(player: store.currentTeam!.players[0]) }
        .environmentObject(store)
}
