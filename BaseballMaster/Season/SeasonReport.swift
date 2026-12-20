import SwiftUI

extension StatisticsCategory {
    var seasonKey: String {
        switch self {
        case .batting: return "batting"
        case .pitching: return "pitching"
        case .fielding: return "fielding"
        }
    }

    var columns: [(key: String, title: String)] {
        switch self {
        case .batting:
            return [("average", "打率 AVG"), ("hits", "安打 H"), ("runsBattedIn", "打点 RBI"),
                    ("atBats", "打数 AB"), ("homeRuns", "本垒打 HR"), ("ops", "攻击指数 OPS"),
                    ("onBasePercentage", "上垒率 OBP"), ("slugging", "长打率 SLG"), ("stolenBases", "盗垒 SB")]
        case .pitching:
            return [("innings", "投球局 IP"), ("pitches", "用球数 P"), ("strikeouts", "三振 SO"),
                    ("battersFaced", "面对打者 BF"), ("hits", "被安打 H"), ("walks", "保送 BB"),
                    ("earnedRuns", "自责分 ER"), ("wildPitches", "暴投 WP"), ("strikes", "好球 S")]
        case .fielding:
            return [("fieldingPercentage", "守备率 FPCT"), ("putouts", "刺杀 PO"), ("assists", "助杀 A"),
                    ("errors", "失误 E"), ("doublePlays", "双杀 DP"), ("catcherCaughtStealing", "捕手阻杀 CCS"),
                    ("passedBalls", "捕逸 PB")]
        }
    }
}

struct SeasonReport {
    let query: SeasonQuery
    let result: SeasonResult
    var player: SeasonFigures?
    var contactDetails: [SeasonContactKey: ScoringEventRecord] = [:]

    var sources: [String] { player?.ids ?? result.ids }
    var matches: [SeasonMatch] {
        let subset = Set(sources)
        return result.counted.filter { subset.contains($0.source) }
    }

    var title: String {
        if let player { return "\(player.name ?? "球员") · \(result.title(query)) · 出场 \(sources.count) 场" }
        return result.title(query)
    }

    var note: String? {
        if result.ids.isEmpty { return "当前范围没有可计入的完赛。" }
        if result.players.isEmpty { return "仅记录比分。未记录球员出场和打击、投球、守备明细。" }
        var parts = [String]()
        if result.incomplete > 0 { parts.append("\(result.incomplete) 场明细不完整，统计仅含已记录项目。") }
        if result.pending > 0 { parts.append("\(result.pending) 条记录待复核。") }
        return parts.isEmpty ? nil : parts.joined(separator: " ")
    }

    func opponent(_ match: SeasonMatch) -> String {
        result.name(match.home == query.team ? match.away : match.home)
    }

    var contacts: [BatterContact] {
        let bySource = Dictionary(grouping: matches, by: \.source)
        return (player?.points ?? []).enumerated().compactMap { i, point in
            guard let source = point.source, let match = bySource[source]?.first else { return nil }
            let event = contactDetails[SeasonContactKey(source: source, x: point.x, y: point.y, label: point.label)]
            let observation = event?.battedBall ?? BattedBallObservation(precision: .point, x: point.x, y: point.y)
            return BatterContact(id: "\(source)-\(i)", observation: observation,
                outcome: event?.resolvedOutcome, detail: "\(match.date ?? "日期待核") · 对 \(opponent(match)) · \(point.label)")
        }
    }

    var analysis: [String] {
        var rows = [String]()
        if player == nil && !matches.isEmpty {
            let difference = result.runs - result.allowed
            let delta = difference == 0 ? "得失分相同" : (difference > 0 ? "净胜 \(difference) 分" : "净负 \(-difference) 分")
            rows.append("\(result.record)，累计得 \(result.runs) 分，失 \(result.allowed) 分，\(delta)。")
        }
        let values = player ?? result.totals
        if let atBats = values.batting["atBats"], let hits = values.batting["hits"] {
            rows.append("打击记录覆盖 \(values.coverage?["batting"] ?? 0) 场，\(atBats) 打数、\(hits) 安打" +
                        (values.average.map { "，打率 \($0)" } ?? "") + "。")
        }
        if let innings = values.innings, let strikeouts = values.pitching["strikeouts"] {
            rows.append("投球记录覆盖 \(values.coverage?["pitching"] ?? 0) 场，投 \(innings) 局，送出 \(strikeouts) 次三振。")
        }
        if let errors = values.fielding["errors"] {
            rows.append("守备记录覆盖 \(values.coverage?["fielding"] ?? 0) 场，失误 \(errors) 次。")
        }
        if let note { rows.append(note) }
        return rows
    }

    @MainActor func pdf() -> Data {
        ReportPDFCanvas.render(kind: player == nil ? "球队统计" : "球员统计", title: title, subtitle: "已完赛 · 未记录的项目以 — 表示") { canvas in
            for line in analysis { canvas.paragraph(line) }
            canvas.table(title: "计入比赛", headers: ["当地日期", "客队", "比分", "主队", "记录方式"], rows: matches.map {
                [$0.date ?? "日期待核", result.name($0.away), $0.score, result.name($0.home), $0.observation ? "观赛" : "记分"]
            })
            for category in StatisticsCategory.allCases {
                let figures = player ?? result.totals
                guard !figures.values(category.seasonKey).isEmpty else { continue }
                let header = ["项目"] + category.columns.map(\.title)
                let rows = [figures] + (player?.lines ?? result.players)
                canvas.table(title: category.rawValue, headers: header, rows: rows.enumerated().map { index, value in
                    let game = matches.first { $0.source == value.source }
                    let label = index == 0 ? "合计" : (game?.date ?? value.name ?? "—")
                    return [label] + category.columns.map { value.value(category.seasonKey, $0.key) }
                }, compact: true)
            }
        }
    }

    @MainActor func export() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("球队统计-\(UUID().uuidString).pdf")
        try pdf().write(to: url, options: [.atomic, .completeFileProtection])
        return url
    }
}
