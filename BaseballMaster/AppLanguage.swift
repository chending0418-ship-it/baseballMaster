import Foundation

enum AppLanguage {
    static var isJapanese: Bool { Bundle.main.preferredLocalizations.first == "ja" }
    static var locale: Locale { Locale(identifier: isJapanese ? "ja_JP" : "zh_CN") }

    static func inning(_ number: Int, isTop: Bool) -> String {
        isJapanese ? "\(number)回\(isTop ? "表" : "裏")" : "第\(number)局\(isTop ? "上" : "下")"
    }

    /// Use only with app-defined labels. Player names, notes and team names are shown verbatim.
    static func label(_ source: String) -> String {
        Bundle.main.localizedString(forKey: source, value: source, table: nil)
    }
}

/// A display projection. The original event text stays in the game and its backups.
struct DisplayPlayText {
    private let japanese: JapanesePlayByPlay?
    private let eventsByLog: [UUID: ScoringEventRecord]

    init(_ game: GameState) {
        japanese = AppLanguage.isJapanese ? JapanesePlayByPlay(game: game) : nil
        eventsByLog = japanese == nil ? [:] : Dictionary((game.scoringEvents ?? []).compactMap { event in
            event.logEntryID.map { ($0, event) }
        }, uniquingKeysWith: { first, _ in first })
    }

    func text(_ event: ScoringEventRecord) -> String {
        japanese?.text(for: event) ?? event.title
    }

    func text(_ entry: PlayLogEntry) -> String {
        if let event = eventsByLog[entry.id] { return text(event) }
        return japanese?.log(entry) ?? entry.text
    }

    func result(_ appearance: PlateAppearanceRecord) -> String {
        appearance.events.last.map(text) ?? String(localized: "打席进行中")
    }
}

extension PlateAppearanceRecord {
    var displayInning: String { AppLanguage.isJapanese ? "\(inning)回\(isTop ? "表" : "裏")" : inningLabel }
    var displaySequence: String {
        AppLanguage.isJapanese ? "\(isTop ? "ビジター" : "ホーム")・第\(sequence)打席" : sequenceLabel
    }
}

extension GameRules {
    var displaySummary: String {
        guard AppLanguage.isJapanese else { return summary }
        let format = isTimeGame ? (timeLimitMinutes.map { "時間制・\($0)分" } ?? "時間未設定") : "\(scheduledInnings)回制"
        var parts = [AppLanguage.label(gameMode.title), format]
        if isTimeGame, let inningsLimit { parts.append("最大\(inningsLimit)回") }
        parts.append("守備\(fieldersCount)人")
        if isSlowPitch {
            parts.append("開始カウント \(startingBalls)ボール・\(startingStrikes)ストライク")
            parts.append(twoStrikeFoulPolicy.map { AppLanguage.label($0.title) } ?? "ファウルの扱いは未設定")
        }
        return parts.joined(separator: " · ")
    }
}

extension BattedBallObservation {
    var displaySummary: String {
        let location = precision == .point ? "点选去向" : region?.title ?? "位置未知"
        return AppLanguage.label(type.title) + " · " + AppLanguage.label(location)
    }
}

extension BattedBallFielding {
    func displayName(_ position: FieldPosition) -> String {
        guard AppLanguage.isJapanese else { return name(position) }
        let player = participants?.first { $0.position == position }?.name ?? "（氏名未記録）"
        return JapanesePlayByPlay.position(position) + " " + player
    }

    var displayDescription: String {
        guard AppLanguage.isJapanese else { return description }
        if status == .noFielding { return "柵越え・守備機会なし" }
        let positions = route.map { String($0.rawValue) }.joined(separator: "−")
        let names = route.map(displayName).joined(separator: " → ")
        if route.isEmpty { return status == .pending ? "守備の記録待ち" : "" }
        let suffix = status == .pending ? "（以降は記録待ち）" : route.count == 1 ? "（送球なし）" : ""
        return "守備：\(positions)　\(names)\(suffix)"
    }
}
