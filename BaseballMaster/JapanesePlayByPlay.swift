import Foundation

/// Renders the public timeline from recorded facts. Names, free-form notes and reviewed
/// descriptions are recorder input and must not be translated or parsed as baseball terms.
struct JapanesePlayByPlay {
    private let game: GameState
    private let players: [UUID: Player]
    private let operations: [UUID: HistoryOperation]

    init(game: GameState) {
        self.game = game
        players = Dictionary((game.awayTeam.players + game.homeTeam.players).map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var indexed: [UUID: HistoryOperation] = [:]
        for operation in game.historyJournal?.operations ?? [] {
            for id in operation.eventIDs { indexed[id] = operation }
        }
        operations = indexed
    }

    static func position(_ position: FieldPosition) -> String {
        ["投手", "捕手", "一塁手", "二塁手", "三塁手", "遊撃手", "左翼手", "中堅手", "右翼手", "フリー"][position.rawValue - 1]
    }

    static func category(for event: ScoringEventRecord) -> String {
        if runnerPlay(for: event) != nil { return "走塁" }
        return switch event.category {
        case .game: "試合経過"
        case .clock: "試合時間"
        case .pitch: "投球"
        case .battedBall: "打撃"
        case .runner: "走塁"
        case .out: "アウト"
        case .substitution: "選手交代"
        case .violation: "審判の判定"
        case .tiebreak: "延長・タイブレーク"
        case .correction: "記録訂正"
        }
    }

    static func notation(_ value: String) -> String {
        switch value {
        case "待确认": "確認中"
        case "待补": "記録待ち"
        default: value
        }
    }

    private static func reason(_ reason: GameEndReason) -> String {
        switch reason {
        case .regulation: "規定回終了"
        case .walkOff: "サヨナラで試合終了"
        case .timeLimit: "時間制限により終了"
        case .mercyRule: "コールドゲーム"
        case .forfeit: "没収試合"
        case .weather: "天候・グラウンド状態により終了"
        case .suspended: "試合中断"
        case .scorerDecision: "記録員が記録を終了"
        }
    }

    var notice: String {
        if game.isFinal { return game.endReason.map(Self.reason) ?? "試合終了" }
        switch game.pendingDecision {
        case .runLimit: return "この回の得点上限に到達"
        case .regulationHalf: return "試合終了の確認待ち"
        case .walkOff: return "後攻チームが勝ち越し。試合終了の確認待ち"
        case nil: return ""
        }
    }

    private static let outcomes: [PlayOutcome: String] = [
        .single: "シングルヒット", .double: "二塁打", .triple: "三塁打", .homeRun: "本塁打",
        .groundOut: "ゴロアウト", .flyOut: "フライアウト", .lineOut: "ライナーアウト",
        .foulFlyOut: "ファウルフライアウト", .infieldFly: "インフィールドフライ", .error: "失策",
        .fieldersChoice: "野手選択", .runnerTagOut: "走者がタッチアウト", .sacrificeBunt: "犠打",
        .sacrificeFly: "犠飛", .doublePlay: "併殺", .triplePlay: "三重殺",
        .pendingOut: "アウト（内容確認中）", .pending: "出塁（内容確認中）", .other: "打撃結果の記録待ち"
    ]
    private static let scoring: [String: String] = [
        "B": "ボール", "C": "見逃しストライク", "S": "空振り", "F": "ファウル",
        "BB": "四球", "IBB": "故意四球", "HBP": "死球", "HBP-CONTINUE": "投球が打者に当たり、打撃継続",
        "K": "空振り三振", "ꓘ": "見逃し三振", "K-F": "ファウルによる三振",
        "K-BUNT": "スリーバント失敗", "K WP/PB": "第3ストライクを捕球できず",
        "PITCH-LIMIT": "規定球数に達し打者アウト（三振は記録せず）",
        "PLAY": "プレーボール", "PAUSE": "計時を一時停止", "RESUME": "計時再開",
        "HALF-END": "攻守交代", "CAP-CONTINUE": "得点上限に達したため、以降の得点は加算せず続行",
        "CONTINUE": "試合続行", "REOPEN": "試合を再開（計時は停止中）", "SUSP": "試合中断",
        "EX": "延長戦へ", "TB": "タイブレーク開始", "TB?": "タイブレークの走者を確認中",
        "IP-B": "反則投球でボール", "BALK": "ボーク", "ILLEGAL-NP": "審判の判定はノーピッチ",
        "INT/ILLEGAL": "審判の判定で打者アウト", "CI": "打撃妨害で打者は一塁へ",
        "COR": "試合状況を訂正。プレーの詳細は確認中", "REVIEW": "記録を確認・訂正",
        "REPLAY": "訂正後の試合経過を再検証", "PREGAME-LINEUP": "先発メンバー確定", "LINEUP": "出場メンバー変更"
    ]
    private static let running: [String: String] = [
        "SB": "盗塁成功", "DS": "重盗", "DSB": "ディレードスチール", "ADV": "送球間の進塁",
        "E-ADV": "失策による進塁", "CS": "盗塁刺", "PO": "牽制アウト", "TAG": "タッチアウト",
        "FO": "フォースアウト", "AP": "アピールアウト", "AP-EARLY": "早過ぎた離塁",
        "AP-MISS": "塁の踏み忘れ", "OBP": "走路逸脱", "PASS": "前位走者の追い越し",
        "R-INT": "走者による守備妨害", "R-HIT": "打球が走者に接触", "COACH": "コーチによる走塁の援助",
        "WP": "暴投", "PB": "捕逸", "WP/PB?": "暴投・捕逸の判定待ち", "BK": "ボーク"
    ]
    private static func runnerPlay(for event: ScoringEventRecord) -> String? {
        guard event.category == .runner || (event.category == .out && event.resolvedOutcome == nil),
              let symbol = event.notation, let play = running[symbol] else { return nil }
        if symbol == "CS", !event.runnerMovements.contains(where: { $0.destination == "出局" }) {
            return "盗塁を試みる"
        }
        return play
    }

    private static let destinations = ["到一垒":"一塁へ", "到二垒":"二塁へ", "到三垒":"三塁へ",
                                       "停留":"そのまま", "得分":"生還", "回本垒（不计分）":"本塁到達（得点なし）", "出局":"アウト"]
    private func name(_ id: UUID?, fallback: String = "選手") -> String {
        id.flatMap { players[$0]?.name } ?? fallback
    }

    func log(_ log: PlayLogEntry) -> String {
        let pairing = "\(game.awayTeam.shortName) 対 \(game.homeTeam.shortName)"
        if log.text.hasPrefix("比赛已安排：") || log.text.hasPrefix("观赛已安排：") { return "試合予定：\(pairing)" }
        if log.text.hasPrefix("已进入现场记分") || log.text.hasPrefix("已进入观赛记分") || log.text.hasPrefix("比赛建立：") {
            return "試合開始前：\(pairing)"
        }
        return log.text
    }

    func text(for event: ScoringEventRecord) -> String {
        if event.reviewedAt != nil { return event.title }
        let op = operations[event.id]
        if case .note(let memo) = op?.command { return memo }
        let symbol = event.notation ?? ""
        let description: String
        let runnerPlay = Self.runnerPlay(for: event)
        if let play = runnerPlay {
            description = play
        } else if symbol == "INT/ILLEGAL", case .violation(let kind, _) = op?.command, let violation = Self.violations[kind] {
            description = "\(violation)で打者アウト"
        } else if let play = Self.scoring[symbol] {
            description = play
        } else if symbol == "END" {
            if case .finish(let reason, _) = op?.command { description = Self.reason(reason) }
            else { description = game.endReason.map(Self.reason) ?? "試合終了" }
        } else if let result = event.resolvedOutcome, let play = Self.outcomes[result] {
            description = play
        } else if let op {
            description = commandText(op.command, event: event) ?? event.title
        } else {
            description = event.title
        }

        var parts: [String] = []
        let isBatting = runnerPlay == nil && [.pitch, .battedBall, .out].contains(event.category)
        let batter = event.plateAppearanceBatterID ?? (event.category == .pitch ? event.secondaryPlayerID : event.primaryPlayerID)
        if isBatting, let batter, let player = players[batter], description != event.title {
            parts.append("\(player.name)：\(description)")
        } else { parts.append(description) }
        if event.category == .pitch, ["B", "C", "S", "F"].contains(symbol), let count = event.afterSituation {
            parts[0] += "（\(count.balls)ボール\(count.strikes)ストライク）"
        }
        if let before = event.beforeSituation, let after = event.afterSituation {
            let oldScore = (event.isTop ? before.awayRunsByInning : before.homeRunsByInning).reduce(0, +)
            let newScore = (event.isTop ? after.awayRunsByInning : after.homeRunsByInning).reduce(0, +)
            if newScore > oldScore { parts.append("\(newScore - oldScore)得点") }
        }

        if let ball = event.battedBall ?? op?.battedBall, event.category == .battedBall {
            let region = ball.region.flatMap { Self.battedBallRegions[$0] }
            if let kind = Self.battedBallKinds[ball.type] {
                parts.append(region.map { "\($0)への\(kind)" } ?? kind)
            } else {
                parts.append(region.map { "\($0)への打球（種類不明）" } ?? "打球の種類は不明")
            }
        }
        if let route = defensiveRoute(event, op) { parts.append(route) }
        for movement in event.runnerMovements {
            let origin = ["一垒跑者":"一塁走者", "二垒跑者":"二塁走者", "三垒跑者":"三塁走者", "打者":"打者"][movement.origin] ?? "走者"
            let who = name(movement.playerID, fallback: origin)
            if let destination = Self.destinations[movement.destination] {
                if case .caughtStealing = movement.defense, movement.destination != "出局" {
                    parts.append("\(who)：捕球の失策で\(destination)")
                } else {
                    parts.append("\(who)：\(destination)")
                }
            }
        }
        if event.needsReview { parts.append("記録確認中") }
        return parts.joined(separator: "。")
    }

    private static let battedBallKinds: [BattedBallType: String] = [.ground:"ゴロ",.hardGround:"強いゴロ",.line:"ライナー",.fly:"フライ",.popup:"内野フライ",.bunt:"バント"]

    private static let battedBallRegions: [BattedBallRegion: String] = [.infieldLeft:"内野の三塁側",.infieldMiddle:"内野中央",.infieldRight:"内野の一塁側",.left:"レフト方向",.center:"センター方向",.right:"ライト方向",.foulLeft:"三塁側ファウルゾーン",.foulRight:"一塁側ファウルゾーン"]

    private func commandText(_ command: HistoryCommand, event: ScoringEventRecord) -> String? {
        let old = name(event.secondaryPlayerID), new = name(event.primaryPlayerID)
        switch command {
        case .pitcher: return "投手交代：\(old)から\(new)へ"
        case .batter: return "代打：\(old)に代わって\(new)"
        case .pinchRunner: return "代走：\(old)に代わって\(new)"
        case .fielder: return "守備交代：\(old)に代わって\(new)"
        case .position(let id, let pos): return "\(name(id))が\(Self.position(pos))へ"
        case let .doubleSwitch(a,b,p,c,d,q):
            return "選手交代：\(name(a))に代わり\(name(b))が\(Self.position(p))、\(name(c))に代わり\(name(d))が\(Self.position(q))"
        case .lineup: return "出場メンバー変更"
        case .placeTB(let id, let base): return "タイブレーク走者：\(name(id))" + (base.map { "（\($0.rawValue)塁）" } ?? "")
        case .swapOpeningSides: return "先攻・後攻を入れ替え。先攻は\(game.awayTeam.name)、後攻は\(game.homeTeam.name)"
        case .violation(let kind, _), .adjudication(let kind, _):
            return Self.violations[kind] ?? "審判の判定"
        case .illegalPitch: return "反則投球"
        case .play(let result, _, _, _): return Self.outcomes[result]
        case .additionalErrors: return "失策の記録を追加"
        case .situation: return "試合状況を訂正"
        case .review(let review): return review.title
        default: return nil
        }
    }

    private static let violations: [ViolationKind: String] = [
        .balk:"ボーク",.quickPitch:"クイックピッチ",.illegalPitch:"反則投球",.foreignSubstance:"ボールへの不正行為",
        .batterOutOfBox:"打席外での打撃",.batterInterference:"打者による守備妨害",.illegalBat:"不正バット",.battingOutOfTurn:"打順誤り",
        .catcherInterference:"打撃妨害",.plateObstruction:"本塁での走塁妨害・衝突",.obstruction:"走塁妨害",.fakeTag:"偽装タッグ",
        .detachedEquipment:"身体から離れた用具による触球",.runnerInterference:"走者による守備妨害",.runningLaneInterference:"スリーフットレーンでの守備妨害",
        .coachInterference:"コーチの妨害",.passingRunner:"前位走者の追い越し"
    ]

    private func defensiveRoute(_ event: ScoringEventRecord, _ operation: HistoryOperation?) -> String? {
        let observed = event.battedBall?.fielding
        var route = observed?.route ?? []
        if route.isEmpty, let operation {
            let play: DefensivePlay? = switch operation.command {
            case .play(_, let play, _, _), .illegalPitch(_, _, _, let play, _, _, _): play
            default: nil
            }
            if let play { route = play.routePositions.isEmpty ? play.errorPosition.map { [$0] } ?? [] : play.routePositions }
        }
        guard !route.isEmpty else { return nil }
        let names = route.map { position in
            let recorded = observed?.participants?.first { $0.position == position }?.name
            let ids = event.isTop ? operation?.context.homeFielders : operation?.context.awayFielders
            let id = ids?.first { operation?.context.positions[$0] == position }
            let participant = recorded ?? id.flatMap { players[$0]?.name }
            return Self.position(position) + (participant.map { "・\($0)" } ?? "")
        }
        return "守備：" + names.joined(separator:" → ")
    }
}
