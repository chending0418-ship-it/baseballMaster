import Foundation
import SwiftUI

struct GameAnalysisInput: Codable {
    enum Scope: String, Codable {
        case single, season, filtered

        var title: String {
            switch self {
            case .single: String(localized: "比赛分析")
            case .season: String(localized: "全年比赛分析")
            case .filtered: String(localized: "筛选比赛分析")
            }
        }

        var situationsTitle: String { AppLanguage.label(self == .single ? "关键局面" : "比赛走势") }

        var mvpTitle: String {
            switch self {
            case .single: String(localized: "本场 MVP")
            case .season: String(localized: "年度 MVP")
            case .filtered: String(localized: "所选比赛 MVP")
            }
        }
    }

    struct PlayerLine: Codable {
        let id: String
        let side: Int
        let games: Int
        let batting: [Int]
        let pitching: [Int]?
        let fielding: [Int]

        init(id: String, side: Int, games: Int, batting: BattingLine, pitching: PitchingLine?, fielding: FieldingLine) {
            self.id = id; self.side = side; self.games = games
            self.batting = [batting.plateAppearances, batting.atBats, batting.hits, batting.totalBases, batting.runs,
                            batting.runsBattedIn, batting.walks, batting.hitByPitch, batting.strikeouts,
                            batting.stolenBases, batting.caughtStealing]
            self.pitching = pitching.map {
                [$0.outsRecorded, $0.battersFaced, $0.hits, $0.runs, $0.earnedRuns, $0.walks, $0.strikeouts, $0.pitches, $0.strikes]
            }
            self.fielding = [fielding.putouts, fielding.assists, fielding.errors, fielding.doublePlays]
        }
    }

    struct Situation: Codable {
        let inning: Int
        let top: Bool
        let kind: String
        let batter: String?
        let fielder: String?
        let before: [Int]?
        let after: [Int]?
        let beforeScore: [Int]?
        let afterScore: [Int]?
        let pending: Bool

        private static let notations = Set([
            "1B", "2B", "3B", "HR", "GO", "FO", "LO", "FF", "IF", "E", "FC", "TAG", "SH", "SF", "DP", "TP",
            "BB", "IBB", "HBP", "K", "K-BUNT", "SB", "CS", "WP", "PB", "E-ADV", "BALK", "HALF-END", "END"
        ])

        init(event: ScoringEventRecord, people: [UUID: String]) {
            inning = event.inning; top = event.isTop; pending = event.needsReview
            let notation = event.resolvedOutcome?.notation ?? event.notation
            let normalized = (notation == "ꓘ" || notation == "K-F") ? "K" : notation
            kind = normalized.flatMap { Self.notations.contains($0) ? $0 : nil } ?? event.category.rawValue
            batter = event.plateAppearanceBatterID.flatMap { people[$0] }
            let secondary = event.secondaryPlayerID.flatMap { people[$0] }
            fielder = kind == "E-ADV" ? secondary : nil
            before = event.beforeSituation.map(Self.state)
            after = event.afterSituation.map(Self.state)
            beforeScore = event.beforeSituation.map(Self.score)
            afterScore = event.afterSituation.map(Self.score)
        }

        private static func state(_ state: GameSituationSnapshot) -> [Int] {
            let bases = state.baseRunners.reduce(0) { $0 | (1 << ($1.base.rawValue - 1)) }
            return [state.inning, state.isTop ? 1 : 0, state.outs, bases, state.balls, state.strikes]
        }

        private static func score(_ state: GameSituationSnapshot) -> [Int] {
            [state.awayRunsByInning.reduce(0, +), state.homeRunsByInning.reduce(0, +)]
        }

        var importance: Int {
            guard !pending else { return -1 }
            guard let beforeScore, let afterScore else { return kind == "HR" ? 7 : 0 }
            let beforeLead = beforeScore[0] - beforeScore[1]
            let afterLead = afterScore[0] - afterScore[1]
            let runs = (afterScore[0] - beforeScore[0]) + (afterScore[1] - beforeScore[1])
            // Scoreless outs with runners in scoring position also matter in a close game.
            let threat = before.map { $0[3] & 6 != 0 } == true && abs(beforeLead) <= 2
            let retired = ["K", "K-BUNT", "GO", "FO", "LO", "FF", "IF", "DP", "TP", "CS", "TAG"].contains(kind)
            let stop = threat && retired && runs == 0 ? 6 : 0
            return stop + (beforeLead.signum() == afterLead.signum() ? 0 : 12) + max(0, runs) * 5
                + (kind == "HR" ? 7 : 0) + (kind == "DP" || kind == "TP" ? 5 : 0)
        }
    }

    struct Game: Codable {
        let mode: GameMode
        let ownHome: Bool?
        let away: [Int]
        let home: [Int]
        let totals: [Int]
        let incomplete: Bool
        let events: [Situation]

        init(_ game: StoredGame, people: [UUID: String], eventLimit: Int) {
            let state = game.state
            mode = game.rules.gameMode
            ownHome = game.isObservation || game.ourTeamID == nil ? nil : game.isHome
            let count = max(state.inning, 1)
            away = Array(state.awayRunsByInning.prefix(count))
            home = Array(state.homeRunsByInning.prefix(count))
            totals = [state.awayScore, state.awayHits, state.awayErrors, state.homeScore, state.homeHits, state.homeErrors]
            let records = state.scoringEvents ?? []
            incomplete = records.isEmpty || state.statisticsIncomplete == true || records.contains(where: \.needsReview)
            let notable = records.enumerated().filter {
                let event = $0.element
                return !event.isPregameLineupAdjustment && event.category != .clock && event.category != .pitch
            }.map { (index: $0.offset, event: Situation(event: $0.element, people: people)) }
            events = notable.sorted {
                $0.event.importance == $1.event.importance ? $0.index < $1.index : $0.event.importance > $1.event.importance
            }.prefix(eventLimit).sorted { $0.index < $1.index }.map(\.event)
        }
    }

    let scope: Scope
    let games: [Game]
    let players: [PlayerLine]
    var reportLanguage: String? = nil
}

enum GameAnalysisKey: Hashable {
    case personal(UUID)
    case draft(UUID)
    case shared(team: UUID, game: UUID)

    var path: String {
        switch self {
        case .personal(let id): "game-analysis/private/" + id.uuidString.lowercased()
        case .draft(let id): "game-analysis/draft/" + id.uuidString.lowercased()
        case let .shared(team, game): "game-analysis/matches/\(team.uuidString.lowercased())/\(game.uuidString.lowercased())"
        }
    }
}

struct PostgameSnapshot: Codable {
    let input: GameAnalysisInput
    let names: [String: String]
    let teamNames: [String]
    let subtitle: String
}

struct GameAnalysisSource: Identifiable {
    let id = UUID()
    let reportKey: GameAnalysisKey?
    let input: GameAnalysisInput
    let title: String
    let subtitle: String
    let metrics: [(String, String)]
    let names: [String: String]
    let teamNames: [String]
    let battingComparison: [[String]]
    static let battingHeaders = ["球队", "安打 / 打数", "总垒数", "四坏＋触身", "三振"].map(AppLanguage.label)

    init(single game: StoredGame, reportKey: GameAnalysisKey? = nil) {
        let state = game.state
        var lineups: [(Player, Int)] = []
        for (side, team) in [state.awayTeam, state.homeTeam].enumerated() {
            let home = side == 1
            let order = home ? state.homeBattingOrderIDs : state.awayBattingOrderIDs
            let exited = home ? state.homeExitedPlayerIDs : state.awayExitedPlayerIDs
            let fielders = home ? state.homeFieldingPlayerIDs : state.awayFieldingPlayerIDs
            let starting = (game.isObservation ? !home : home == game.isHome) ? game.lineup : (game.secondaryLineup ?? [])
            var participants = Set(starting.map(\.playerID) + order + (exited ?? []) + (fielders ?? []))
            participants.formUnion(state.batting.keys)
            participants.formUnion(state.pitching.keys)
            participants.formUnion(state.fielding.keys)
            lineups += team.players.filter { participants.contains($0.id) }.map { ($0, side) }
        }

        var aliases: [UUID: String] = [:], labels: [String: String] = [:]
        var players: [GameAnalysisInput.PlayerLine] = []
        for (player, side) in lineups where aliases[player.id] == nil {
            let alias = "P\(players.count + 1)"
            aliases[player.id] = alias
            labels[alias] = (side == 0 ? "客队 " : "主队 ") + player.compactName
            players.append(.init(id: alias, side: side, games: 1,
                                 batting: state.batting[player.id] ?? BattingLine(),
                                 pitching: game.rules.gameMode == .coachPitch ? nil : state.pitching[player.id],
                                 fielding: state.fielding[player.id] ?? FieldingLine()))
        }
        let input = GameAnalysisInput(scope: .single, games: [.init(game, people: aliases, eventLimit: 18)], players: players, reportLanguage: game.recordingLanguage == "ja" ? "ja" : nil)
        let snapshot = PostgameSnapshot(input: input, names: labels, teamNames: [state.awayTeam.shortName, state.homeTeam.shortName],
                                        subtitle: game.dateText + " · 已结束")
        let shared = game.sharedTeamID.flatMap { team in game.sharedGameID.map { GameAnalysisKey.shared(team: team, game: $0) } }
        self.init(snapshot: snapshot, key: reportKey ?? shared ?? .personal(game.id))
    }

    var snapshot: PostgameSnapshot { .init(input: input, names: names, teamNames: teamNames, subtitle: subtitle) }

    init(snapshot: PostgameSnapshot, key: GameAnalysisKey) {
        input = snapshot.input
        names = snapshot.names
        teamNames = snapshot.teamNames
        subtitle = snapshot.subtitle
        reportKey = key
        let totals = snapshot.input.games[0].totals
        title = "\(snapshot.teamNames[0]) \(totals[0])–\(totals[3]) \(snapshot.teamNames[1])".withAnalysisSpacing
        metrics = [("比分（客 / 主）", "\(totals[0]) / \(totals[3])"), ("安打 H（客 / 主）", "\(totals[1]) / \(totals[4])"),
                   ("失误 E（客 / 主）", "\(totals[2]) / \(totals[5])")]
        battingComparison = snapshot.teamNames.enumerated().compactMap { side, team in
            let rows = snapshot.input.players.filter { $0.side == side }.map(\.batting)
            func total(_ column: Int) -> Int { rows.reduce(0) { $0 + $1[column] } }
            guard total(0) > 0 else { return nil }
            return [team, "\(total(2)) / \(total(1))", String(total(3)), String(total(6) + total(7)), String(total(8))]
        }
    }

    init(summary: TeamSeasonStatistics, teamName: String, year: String, filtered: Bool) {
        reportKey = nil
        let rows = summary.players.filter { $0.gamesPlayed > 0 }.sorted { $0.player.id.uuidString < $1.player.id.uuidString }
        var aliases: [UUID: String] = [:], labels: [String: String] = [:]
        let players = rows.enumerated().map { index, row -> GameAnalysisInput.PlayerLine in
            let alias = "P\(index + 1)"
            aliases[row.player.id] = alias
            labels[alias] = row.player.compactName
            let pitching = row.pitching == PitchingLine() ? nil : row.pitching
            return .init(id: alias, side: 2, games: row.gamesPlayed, batting: row.batting, pitching: pitching, fielding: row.fielding)
        }
        let games = summary.games.reversed().map { game -> GameAnalysisInput.Game in
            var people: [UUID: String] = [:]
            for id in game.statisticsParticipantIDs { people[id] = aliases[game.statisticsIdentity(for: id)] }
            return .init(game, people: people, eventLimit: 3)
        }
        input = GameAnalysisInput(scope: filtered ? .filtered : .season, games: games, players: players, reportLanguage: AppLanguage.isJapanese ? "ja" : nil)
        title = teamName.withAnalysisSpacing
        subtitle = AppLanguage.isJapanese ? "\(year)年・\(filtered ? "選択した" : "年間の")終了試合 \(games.count)試合" : "\(year) 年 · \(filtered ? "所选" : "全年") \(games.count) 场已结束比赛"
        metrics = [
            ("比赛", "\(games.count)"),
            ("胜 / 负 / 平", "\(summary.wins) / \(summary.losses) / \(summary.ties)"),
            ("得分", "\(summary.runs)"),
            ("失分", "\(summary.runsAllowed)")
        ]
        names = labels
        teamNames = []
        battingComparison = []
    }

    var displaySubtitle: String {
        let suffix = " · 已结束"
        if AppLanguage.isJapanese, input.scope == .single, subtitle.hasSuffix(suffix) {
            return String(subtitle.dropLast(suffix.count)) + " · 試合終了"
        }
        return subtitle
    }

    func displayName(_ alias: String) -> String? {
        guard let label = names[alias] else { return nil }
        guard AppLanguage.isJapanese, input.scope == .single else { return label }
        for (prefix, side) in [("客队 ", "先攻 "), ("主队 ", "後攻 ")] where label.hasPrefix(prefix) {
            let rest = String(label.dropFirst(prefix.count))
            let noNumber = "暂无背号 "
            return side + (rest.hasPrefix(noNumber) ? "背番号未登録 " + rest.dropFirst(noNumber.count) : rest)
        }
        return label
    }

    func display(_ text: String) -> String {
        let aliases = /P[1-9][0-9]{0,2}(?![0-9])/
        var output = text
        for match in text.matches(of: aliases).reversed() {
            output.replaceSubrange(match.range, with: displayName(String(match.output)) ?? AppLanguage.label("球员"))
        }
        return output.withAnalysisSpacing
    }
}

private extension String {
    var withAnalysisSpacing: String {
        let boundary = #"(?<=\p{Han})(?=[\p{Latin}0-9]|#[0-9])|(?<=[\p{Latin}0-9])(?=\p{Han})"#
        return replacingOccurrences(of: boundary, with: " ", options: .regularExpression)
    }
}

struct GameAnalysisReport: Decodable {
    struct Evaluation: Decodable, Identifiable {
        let id: String
        let evaluation: String
    }
    struct MVP: Decodable {
        let id: String
        let reason: String
    }

    let overview: String
    let reviewFocus: String?
    let situations: [String]
    let players: [Evaluation]
    let mvp: MVP?
}

private enum GameAnalysisFailure: LocalizedError {
    case provider, timeout

    var errorDescription: String? {
        switch self {
        case .provider: String(localized: "这次分析未生成，请稍后重试。")
        case .timeout: String(localized: "生成时间较长，请稍后重试。")
        }
    }
}

extension TeamServiceClient {
    func postgameReport(_ source: GameAnalysisSource, key: GameAnalysisKey, create: Bool) async throws -> GameAnalysisPDFReport? {
        struct Status: Decodable {
            enum State: String, Decodable { case missing, pending, ready, failed }
            let state: State
            let report: GameAnalysisReport?
            let snapshot: PostgameSnapshot?
            let generatedAt: Double?
        }
        _ = try await enroll(deviceName: "iOS")
        var status: Status
        if create {
            if case .shared = key {
                status = try await request("POST", path: key.path, body: [String: String]())
            } else {
                status = try await request("POST", path: key.path, body: source.snapshot)
            }
        } else {
            status = try await request("GET", path: key.path, body: Optional<String>.none)
        }
        let deadline = Date().addingTimeInterval(120)
        while status.state == .pending && Date() < deadline {
            try await Task.sleep(nanoseconds: 2_000_000_000)
            status = try await request("GET", path: key.path, body: Optional<String>.none)
        }
        if status.state == .missing { return nil }
        guard status.state != .pending else { throw GameAnalysisFailure.timeout }
        guard status.state == .ready, let report = status.report, let snapshot = status.snapshot, let time = status.generatedAt,
              snapshot.input.scope == .single, snapshot.input.games.count == 1, snapshot.input.games[0].totals.count == 6,
              snapshot.teamNames.count == 2, snapshot.input.players.allSatisfy({ $0.batting.count == 11 }),
              Set(report.players.map(\.id)).count == report.players.count else { throw GameAnalysisFailure.provider }
        return GameAnalysisPDFReport(source: GameAnalysisSource(snapshot: snapshot, key: key), report: report,
                                     generatedAt: Date(timeIntervalSince1970: time / 1000))
    }

    func generateGameAnalysis(_ input: GameAnalysisInput, id: UUID) async throws -> GameAnalysisReport {
        struct Start: Encodable { let requestID: UUID; let input: GameAnalysisInput }
        struct Status: Decodable {
            enum State: String, Decodable { case pending, ready, failed }
            let state: State
            let report: GameAnalysisReport?
        }

        _ = try await enroll(deviceName: "iPhone")
        var status: Status = try await request("POST", path: "game-analysis", body: Start(requestID: id, input: input))
        let deadline = Date().addingTimeInterval(120)
        while status.state == .pending, Date() < deadline {
            try await Task.sleep(nanoseconds: 2_000_000_000)
            status = try await request("GET", path: "game-analysis/\(id.uuidString.lowercased())", body: Optional<String>.none)
        }
        guard let report = status.report, status.state == .ready else {
            throw status.state == .failed ? GameAnalysisFailure.provider : GameAnalysisFailure.timeout
        }
        return report
    }
}

@MainActor
struct GameAnalysisPDFReport {
    let source: GameAnalysisSource
    let report: GameAnalysisReport

    private var mvp: (title: String, detail: String) {
        if let mvp = report.mvp, let name = source.displayName(mvp.id) {
            return (source.input.scope.mvpTitle + " · " + name.withAnalysisSpacing, source.display(mvp.reason))
        }
        return (source.input.scope.mvpTitle, String(localized: "现有记录不足以评选。"))
    }

    private var playerGroups: [(name: String, rows: [[String]])] {
        let evaluations = Dictionary(uniqueKeysWithValues: report.players.map { ($0.id, $0.evaluation) })
        let grouped = Dictionary(grouping: source.input.players, by: \.side)
        let headings = source.teamNames.isEmpty
            ? [(side: 2, name: String(localized: "本队球员"))]
            : source.teamNames.enumerated().map { (side: $0.offset, name: $0.element) }
        return headings.compactMap { heading in
            let rows = (grouped[heading.side] ?? []).compactMap { player -> [String]? in
                guard let name = source.displayName(player.id), let evaluation = evaluations[player.id] else { return nil }
                return [name.withAnalysisSpacing, source.display(evaluation)]
            }
            return rows.isEmpty ? nil : (heading.name.withAnalysisSpacing, rows)
        }
    }

    var generatedAt = Date()

    private var disclosure: String {
        let author = (AppLanguage.isJapanese && source.input.reportLanguage != "ja" ? "AIによる分析（中国語原文） · " : "") + (source.reportKey == nil ? String(localized: "AI 生成 · 请结合比赛记录核对")
            : String(localized: "AI 生成于 ") + ReportPDFCanvas.dateText(generatedAt, includesTime: true) + String(localized: " · 依据当时的比赛记录"))
        return source.input.games.contains(where: \.incomplete)
            ? author + String(localized: "。部分比赛过程或统计记录不全。")
            : author
    }

    func document() -> GameAnalysisDocument {
        let data = ReportPDFCanvas.render(kind: source.input.scope.title, title: source.title,
                                         subtitle: source.displaySubtitle, generatedAt: generatedAt, pageSize: ReportPDFCanvas.portraitPageSize,
                                         style: .scorekeeper) { canvas in
            canvas.metrics(source.metrics.map { (AppLanguage.label($0.0), $0.1) })
            canvas.paragraph(disclosure, size: 10, muted: true)
            canvas.highlight(title: mvp.title, detail: mvp.detail)
            canvas.section(title: String(localized: "比赛综述"), paragraphs: [source.display(report.overview)])
            canvas.section(title: source.input.scope.situationsTitle, paragraphs: report.situations.map(source.display))
            if let focus = report.reviewFocus { canvas.section(title: String(localized: "复盘重点"), paragraphs: [source.display(focus)]) }
            if !source.battingComparison.isEmpty {
                canvas.table(title: String(localized: "已记录打席对照"), headers: GameAnalysisSource.battingHeaders,
                             rows: source.battingComparison, weights: [1.4, 1.2, 1, 1.2, 0.8], leftAlignedColumns: [0])
            }
            for group in playerGroups {
                canvas.table(title: String(localized: "球员评价 · ") + group.name, headers: [String(localized: "球员"), String(localized: "评价")], rows: group.rows,
                             weights: [1, 2.5], compact: true, leftAlignedColumns: [0, 1])
            }
        }
        return GameAnalysisDocument(name: source.title + " · " + source.input.scope.title, pdf: data, plainText: plainText)
    }

    var plainText: String {
        var lines = [source.input.scope.title, source.title, source.displaySubtitle, disclosure, "", mvp.title, mvp.detail,
                     "", String(localized: "比赛综述"), source.display(report.overview)]
        if !report.situations.isEmpty {
            lines += ["", source.input.scope.situationsTitle]
            lines += report.situations.map { "• " + source.display($0) }
        }
        if let focus = report.reviewFocus { lines += ["", String(localized: "复盘重点"), source.display(focus)] }
        if !source.battingComparison.isEmpty {
            lines += ["", String(localized: "已记录打席对照"), GameAnalysisSource.battingHeaders.joined(separator: "｜")]
            lines += source.battingComparison.map { $0.joined(separator: "｜") }
        }
        for group in playerGroups {
            lines += ["", String(localized: "球员评价 · ") + group.name]
            for row in group.rows { lines += ["", row[0], row[1]] }
        }
        return lines.joined(separator: "\n")
    }
}

struct GameAnalysisDocument {
    let name: String
    let pdf: Data
    let plainText: String
}

struct GameAnalysisView: View {
    private struct Document {
        let url: URL
        let plainText: String
    }

    @Environment(\.dismiss) private var dismiss
    let source: GameAnalysisSource
    @State private var document: Document?
    @State private var generation: Task<Void, Never>?
    @State private var error: String?
    @State private var requestID = UUID()
    @State private var checkingSaved = true

    var body: some View {
        Group {
            if let document {
                ReportPDFPreview(url: document.url, title: source.input.scope.title, plainText: document.plainText)
            } else {
                NavigationStack {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 16) {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(source.title).font(.headline)
                                Text(source.displaySubtitle).font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                                if AppLanguage.isJapanese && source.input.reportLanguage != "ja" {
                                    Text(verbatim: "この試合のレポートは中国語の原文で表示します。")
                                        .font(.footnote).foregroundStyle(BMTheme.secondaryText)
                                }
                            }
                            if checkingSaved {
                                ProgressView("正在打开报告…")
                            } else if generation != nil {
                                ProgressView("正在分析比赛…")
                            } else {
                                Text(disclosure)
                                    .foregroundStyle(BMTheme.secondaryText)

                                if let error { Text(error).foregroundStyle(BMTheme.orange) }
                                Button(error == nil ? "生成比赛分析" : "重试") { generate() }
                                    .buttonStyle(PrimaryButtonStyle())
                                    .accessibilityIdentifier("generate-game-analysis")
                            }
                        }
                        .frame(maxWidth: 600, alignment: .leading)
                        .padding(BMTheme.horizontalPadding)
                        .frame(maxWidth: .infinity)
                    }
                    .bmScreenBackground()
                    .navigationTitle(source.input.scope.title)
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } }
                    }
                }
            }
        }
        .task {
            defer { checkingSaved = false }
            guard let key = source.reportKey else { return }
            do {
                if let saved = try await Self.analysisClient().postgameReport(source, key: key, create: false) {
                    try Task.checkCancellation()
                    try open(saved.document())
                }
            } catch { if !Task.isCancelled { self.error = error.localizedDescription } }
        }
        .onDisappear { generation?.cancel() }
    }

    private var disclosure: String {
        let provider = String(localized: "生成时，第三方 AI 服务 V-API 只接收比赛统计、关键局面和球员代号。")
        switch source.reportKey {
        case .shared: return String(localized: "球队服务器保存本场报告，有权查看比赛的球队成员可阅读同一份报告。") + provider
        case .personal, .draft: return String(localized: "服务器会为本设备保存报告及展示用的队名和球员姓名。") + provider
        case nil: return provider + String(localized: "球员姓名留在本机。")
        }
    }

    private func generate() {
        guard generation == nil else { return }
        error = nil
        generation = Task { @MainActor in
            defer { generation = nil }
            do {
                let client = try Self.analysisClient()
                let report: GameAnalysisPDFReport
                if let key = source.reportKey {
                    guard let saved = try await client.postgameReport(source, key: key, create: true) else { throw GameAnalysisFailure.provider }
                    report = saved
                } else {
                    let result = try await client.generateGameAnalysis(source.input, id: requestID)
                    report = GameAnalysisPDFReport(source: source, report: result)
                }
                try Task.checkCancellation()
                try open(report.document())
            } catch {
                if !Task.isCancelled {
                    if let failure = error as? GameAnalysisFailure, case .provider = failure { requestID = UUID() }
                    self.error = error.localizedDescription
                }
            }
        }
    }

    private func open(_ ready: GameAnalysisDocument) throws {
        document = Document(url: try ReportExportFile.write(ready.pdf, name: ready.name), plainText: ready.plainText)
    }

    private static func analysisClient() throws -> TeamServiceClient {
        #if DEBUG
        if let value = ProcessInfo.processInfo.environment["BM_GAME_ANALYSIS_LOCAL_TEST"], let id = UUID(uuidString: value) {
            return try TeamServiceClient(baseURL: URL(string: "http://127.0.0.1:18843/api/v3")!,
                                         vault: TeamDeviceKeychain(account: "game-analysis-ui-" + id.uuidString))
        }
        #endif
        let configuration = TeamSharingStore.connectionConfiguration()
        return try TeamServiceClient(baseURL: configuration.baseURL, vault: configuration.vault)
    }
}
