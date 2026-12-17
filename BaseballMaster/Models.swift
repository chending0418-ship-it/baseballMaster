import Foundation

enum FieldPosition: Int, CaseIterable, Identifiable, Codable, Hashable {
    case pitcher = 1
    case catcher
    case firstBase
    case secondBase
    case thirdBase
    case shortstop
    case leftField
    case centerField
    case rightField
    case free = 10

    var id: Int { rawValue }

    var shortName: String {
        switch self {
        case .pitcher: "投"
        case .catcher: "捕"
        case .firstBase: "一垒"
        case .secondBase: "二垒"
        case .thirdBase: "三垒"
        case .shortstop: "游击"
        case .leftField: "左外"
        case .centerField: "中外"
        case .rightField: "右外"
        case .free: "Free"
        }
    }

    var fullName: String {
        switch self {
        case .pitcher: "投手"
        case .catcher: "捕手"
        case .firstBase: "一垒手"
        case .secondBase: "二垒手"
        case .thirdBase: "三垒手"
        case .shortstop: "游击手"
        case .leftField: "左外野手"
        case .centerField: "中外野手"
        case .rightField: "右外野手"
        case .free: "自由人"
        }
    }
}

struct Player: Identifiable, Hashable, Codable {
    let id: UUID
    var chineseName: String
    var englishName: String
    var numbers: [Int]
    /// Original labels distinguish 0 from 00; absent in pre-1.1 payloads.
    var jerseyNumbers: [String]? = nil

    // The live scoring state stores the current defensive assignment on the
    // player. It is intentionally not exposed as roster/profile information.
    var primaryPosition: FieldPosition

    init(
        id: UUID = UUID(),
        chineseName: String,
        englishName: String,
        numbers: [Int],
        primaryPosition: FieldPosition = .pitcher
    ) {
        self.id = id
        self.chineseName = chineseName
        self.englishName = englishName
        self.numbers = numbers
        self.primaryPosition = primaryPosition
    }

    init(id: UUID = UUID(), name: String, number: Int, primaryPosition: FieldPosition) {
        self.init(
            id: id,
            chineseName: name,
            englishName: "",
            numbers: [number],
            primaryPosition: primaryPosition
        )
    }

    var name: String {
        if !chineseName.isEmpty { return chineseName }
        if !englishName.isEmpty { return englishName }
        return "#\(numberText)"
    }

    var number: Int {
        numbers.first ?? 0
    }

    var numberTexts: [String] { jerseyNumbers ?? numbers.map(String.init) }
    var numberText: String { numberTexts.first ?? "—" }
    var numbersText: String {
        numberTexts.isEmpty ? "暂无背号" : numberTexts.map { "#\($0)" }.joined(separator: " / ")
    }

    var lineupSelectionText: String {
        guard !chineseName.isEmpty || !englishName.isEmpty else { return numbersText }
        return "\(name) · \(numbersText)"
    }

    static func validNumberTexts(_ texts: [String]) -> Bool {
        !texts.isEmpty && Set(texts).count == texts.count && texts.allSatisfy { text in
            if text == "00" { return true }
            guard let value = Int(text), (0...99).contains(value) else { return false }
            return String(value) == text
        }
    }

    static func rosterOrder(_ lhs: Player, _ rhs: Player) -> Bool {
        if lhs.number != rhs.number { return lhs.number < rhs.number }
        if lhs.numberText != rhs.numberText { return lhs.numberText < rhs.numberText }
        return lhs.id.uuidString < rhs.id.uuidString
    }

    var compactName: String { "\(numbersText) \(name)" }
}

struct Team: Identifiable, Hashable, Codable {
    let id: UUID
    var name: String
    var shortName: String
    var city: String
    var players: [Player]
    var isDemo: Bool? = nil

    var sortedPlayers: [Player] { players.sorted(by: Player.rosterOrder) }

    init(id: UUID = UUID(), name: String, shortName: String, city: String, players: [Player]) {
        self.id = id
        self.name = name
        self.shortName = shortName
        self.city = city
        self.players = players
    }
}

struct BattingLine: Equatable, Codable {
    var plateAppearances = 0
    var atBats = 0
    var runs = 0
    var hits = 0
    var doubles = 0
    var triples = 0
    var homeRuns = 0
    var runsBattedIn = 0
    var walks = 0
    var hitByPitch = 0
    var strikeouts = 0
    var stolenBases = 0
    var caughtStealing = 0
    var sacrifices = 0

    var singles: Int { max(0, hits - doubles - triples - homeRuns) }
    var totalBases: Int { singles + doubles * 2 + triples * 3 + homeRuns * 4 }
    var average: Double { atBats == 0 ? 0 : Double(hits) / Double(atBats) }
    var onBasePercentage: Double {
        let denominator = atBats + walks + hitByPitch + sacrifices
        return denominator == 0 ? 0 : Double(hits + walks + hitByPitch) / Double(denominator)
    }
    var slugging: Double { atBats == 0 ? 0 : Double(totalBases) / Double(atBats) }
    var ops: Double { onBasePercentage + slugging }

    mutating func add(_ other: BattingLine) {
        plateAppearances += other.plateAppearances
        atBats += other.atBats
        runs += other.runs
        hits += other.hits
        doubles += other.doubles
        triples += other.triples
        homeRuns += other.homeRuns
        runsBattedIn += other.runsBattedIn
        walks += other.walks
        hitByPitch += other.hitByPitch
        strikeouts += other.strikeouts
        stolenBases += other.stolenBases
        caughtStealing += other.caughtStealing
        sacrifices += other.sacrifices
    }

    static func aggregate<S: Sequence>(_ lines: S) -> BattingLine where S.Element == BattingLine {
        lines.reduce(into: BattingLine()) { result, line in
            result.add(line)
        }
    }
}

struct Season: Identifiable, Hashable, Codable {
    let id: String
    var name: String
}

struct PlayerGameRecord: Identifiable, Equatable, Codable {
    /// Identity choices confirmed on this device for future backup imports.
    var backupLinks: [BackupIdentityLink]? = nil
    let id: UUID
    let playerID: UUID
    let seasonID: String
    var date: Date
    var opponent: String
    var result: String
    var batting: BattingLine

    init(
        id: UUID = UUID(),
        playerID: UUID,
        seasonID: String,
        date: Date,
        opponent: String,
        result: String,
        batting: BattingLine
    ) {
        self.id = id
        self.playerID = playerID
        self.seasonID = seasonID
        self.date = date
        self.opponent = opponent
        self.result = result
        self.batting = batting
    }
}

enum StoredGameStatus: Int, Codable {
    case ongoing = 0
    case completed = 1
    case scheduled = 2
}

enum GameClockDisplayMode: String, CaseIterable, Codable {
    case elapsed
    case remaining

    var title: String {
        switch self {
        case .elapsed: "已进行"
        case .remaining: "剩余"
        }
    }
}

enum GameEndReason: String, CaseIterable, Identifiable, Codable {
    case regulation = "规定局数完成"
    case walkOff = "再见分结束"
    case timeLimit = "时间限制结束"
    case mercyRule = "提前结束规则"
    case forfeit = "弃权结束"
    case weather = "天气或场地原因"
    case suspended = "比赛中断"
    case scorerDecision = "记录员结束记录"

    var id: String { rawValue }

    var isCompletedResult: Bool { self != .suspended }
}

enum GameMode: String, CaseIterable, Identifiable, Codable {
    case standard, coachPitch, slowPitch
    var id: String { rawValue }
    var title: String {
        switch self {
        case .standard: "普通比赛"
        case .coachPitch: "教练投手"
        case .slowPitch: "成人慢垒"
        }
    }
}

enum GameDecision: String, Codable {
    case runLimit, regulationHalf, walkOff
    var title: String {
        switch self {
        case .runLimit: "已达到半局得分上限"
        case .regulationHalf: "本半局已结束，是否结束比赛？"
        case .walkOff: "主队取得领先，是否结束比赛？"
        }
    }
}

enum TwoStrikeFoulPolicy: String, CaseIterable, Identifiable, Codable {
    case outImmediately, oneExtraFoul
    var id: String { rawValue }
    var title: String { self == .outImmediately ? "两好后界外直接出局" : "再允许一次界外，第二次出局" }
}

enum CompetitionFormat: String, CaseIterable, Identifiable, Codable {
    case innings, timed
    var id: String { rawValue }
    var title: String { self == .timed ? "按时间比赛" : "按局数比赛" }
}

struct IllegalPitchRecord: Equatable, Codable {
    var wasThrown: Bool
    var penaltyApplied: Bool
    var finalResult: String
}

struct GameRules: Equatable, Codable {
    var scheduledInnings: Int
    var fieldersCount: Int
    var timeLimitMinutes: Int?
    var timeWarningMinutes: Int?
    var pitchLimit: Int?
    var pitchWarningRemaining: Int?
    var pitcherInningsLimit: Int?
    /// Reserved rule switches for leagues that use a designated hitter or the
    /// two-way-player ("Ohtani") exception. They do not change ordinary games.
    var usesDesignatedHitter: Bool?
    var allowsTwoWayPlayer: Bool?
    var mode: GameMode? = nil
    var halfInningRunLimit: Int? = nil
    var coachPitchLimit: Int? = nil
    var initialBalls: Int? = nil
    var initialStrikes: Int? = nil
    var twoStrikeFoulPolicy: TwoStrikeFoulPolicy? = nil
    var competitionFormat: CompetitionFormat? = nil
    var inningsLimit: Int? = nil
    var rulesVersion: Int? = nil
    var recordingMethod: RecordingMethod? = nil
    var effectiveRecordingMethod: RecordingMethod { recordingMethod ?? .traditional }

    var isSlowPitch: Bool { gameMode == .slowPitch }
    var startingBalls: Int { initialBalls ?? (isSlowPitch ? 1 : 0) }
    var startingStrikes: Int { initialStrikes ?? (isSlowPitch ? 1 : 0) }
    var isTimeGame: Bool { (competitionFormat ?? (isSlowPitch ? .timed : .innings)) == .timed }
    var regulationInnings: Int? { isTimeGame ? inningsLimit : scheduledInnings }
    var positions: [FieldPosition] { isSlowPitch ? FieldPosition.allCases : FieldPosition.allCases.filter { $0 != .free } }
    var supportsBunting: Bool { !isSlowPitch }
    var supportsStealing: Bool { gameMode == .standard }
    var supportsDroppedThirdStrike: Bool { gameMode == .standard }
    var startingValidationMessage: String? {
        guard (0...3).contains(startingBalls), (0...2).contains(startingStrikes) else { return "初始球数须为 0–3 坏球、0–2 好球。" }
        if isSlowPitch {
            guard fieldersCount == 10 else { return "成人慢垒须安排 10 人守备。" }
            guard twoStrikeFoulPolicy != nil else { return "开赛前请选择两好后的界外规则。" }
        }
        if isTimeGame, (timeLimitMinutes ?? 0) <= 0 { return "时间赛开赛前须填写有效比赛时长。" }
        if let inningsLimit, inningsLimit < 1 { return "局数上限须至少为 1 局。" }
        return nil
    }
    var lockedForGame: GameRules {
        var copy = self
        if isSlowPitch {
            copy.initialBalls = startingBalls; copy.initialStrikes = startingStrikes
            copy.competitionFormat = isTimeGame ? .timed : .innings
            copy.rulesVersion = rulesVersion ?? 2
        }
        return copy
    }
    var summary: String {
        let format = isTimeGame ? "时间赛 \(timeLimitMinutes.map { "\($0) 分钟" } ?? "时长待设置")" : "\(scheduledInnings) 局"
        let cap = isTimeGame ? inningsLimit.map { " · 局数上限 \($0)" } ?? "" : ""
        let initial = isSlowPitch ? " · 初始 \(startingStrikes) 好 \(startingBalls) 坏 · \(twoStrikeFoulPolicy?.title ?? "界外规则待选择")" : ""
        return "\(gameMode.title) · \(format)\(cap) · \(fieldersCount) 人守备\(initial)"
    }

    var gameMode: GameMode { mode ?? .standard }

    init(
        scheduledInnings: Int = 6,
        fieldersCount: Int = 9,
        timeLimitMinutes: Int? = nil,
        timeWarningMinutes: Int? = nil,
        pitchLimit: Int? = nil,
        pitchWarningRemaining: Int? = nil,
        pitcherInningsLimit: Int? = nil,
        usesDesignatedHitter: Bool? = nil,
        allowsTwoWayPlayer: Bool? = nil
    ) {
        self.scheduledInnings = scheduledInnings
        self.fieldersCount = fieldersCount
        self.timeLimitMinutes = timeLimitMinutes
        self.timeWarningMinutes = timeWarningMinutes
        self.pitchLimit = pitchLimit
        self.pitchWarningRemaining = pitchWarningRemaining
        self.pitcherInningsLimit = pitcherInningsLimit
        self.usesDesignatedHitter = usesDesignatedHitter
        self.allowsTwoWayPlayer = allowsTwoWayPlayer
    }

    var designatedHitterEnabled: Bool { gameMode == .standard && usesDesignatedHitter == true }
    var twoWayPlayerEnabled: Bool { designatedHitterEnabled && allowsTwoWayPlayer == true }
}

struct LineupAssignment: Identifiable, Equatable, Codable {
    var playerID: UUID
    var battingOrder: Int
    var position: FieldPosition?
    /// Actual batter for the non-batting pitcher’s slot, absent in legacy files.
    var designatedHitterID: UUID? = nil

    var id: UUID { playerID }
}

struct GameDateRevision: Equatable, Codable {
    var changedAt: Date
    var previousDate: Date
    var playedAt: Date
    var previousTimeZoneID: String?
    var timeZoneID: String
}

struct StoredGame: Identifiable, Equatable, Codable {
    /// Identity choices confirmed on this device for future backup imports.
    var backupLinks: [BackupIdentityLink]? = nil
    var id: UUID
    let createdAt: Date
    var updatedAt: Date
    var scheduledAt: Date?
    var startedAt: Date?
    /// User-entered match time; never used to drive the scoring clock.
    var playedAt: Date? = nil
    var playedTimeZoneID: String? = nil
    var dateRevisions: [GameDateRevision]? = nil
    let seasonID: String
    let ourTeamID: UUID?
    let opponentTeamID: UUID?
    var isHome: Bool
    let isSpectator: Bool?
    var rules: GameRules
    var lineup: [LineupAssignment]
    var secondaryLineup: [LineupAssignment]?
    var status: StoredGameStatus
    var state: GameState
    /// Stored outside undoable game state; publishing revisions never decrease.
    var openingPitchRecorded: Bool? = nil
    var revision: Int? = nil
    var publicationState: String? = nil
    var pendingPublicationRevisions: [Int]? = nil
    /// A restored shared copy remains read-only until current device ownership is verified.
    var sharedTeamID: UUID? = nil
    var sharedGameID: UUID? = nil
    /// Explicit historical identity links; the match snapshot and event references stay intact.
    var sharedPlayerLinks: [MatchPlayerLink]? = nil
    var historySourceID: UUID? = nil
    var minimumWriterFormat: Int? = nil
    /// A suggestion only; uploading always requires a separate post-game confirmation.
    var postgameUploadTeamID: UUID? = nil
    var postgameTargetConfigured: Bool? = nil
    var lastScheduleProposal: UUID? = nil
    var scheduleReceivedEpoch: Int? = nil
    var scheduleVenue: String? = nil
    var schedulePublication: LocalSchedulePublication? = nil

    init(
        id: UUID = UUID(),
        createdAt: Date = Date(),
        updatedAt: Date = Date(),
        scheduledAt: Date? = nil,
        startedAt: Date? = Date(),
        playedAt: Date? = nil,
        playedTimeZoneID: String? = nil,
        seasonID: String,
        ourTeamID: UUID?,
        opponentTeamID: UUID?,
        isHome: Bool,
        isSpectator: Bool = false,
        rules: GameRules,
        lineup: [LineupAssignment],
        secondaryLineup: [LineupAssignment]? = nil,
        status: StoredGameStatus = .ongoing,
        state: GameState
    ) {
        self.id = id
        self.createdAt = createdAt
        self.updatedAt = updatedAt
        self.scheduledAt = scheduledAt
        self.startedAt = startedAt
        self.playedAt = playedAt
        self.playedTimeZoneID = playedTimeZoneID ?? TimeZone.current.identifier
        self.seasonID = seasonID
        self.ourTeamID = ourTeamID
        self.opponentTeamID = opponentTeamID
        self.isHome = isHome
        self.isSpectator = isSpectator
        self.rules = rules
        self.lineup = lineup
        self.secondaryLineup = secondaryLineup
        self.status = status
        self.state = state
        self.openingPitchRecorded = false
    }

    var ourScore: Int { isHome ? state.homeScore : state.awayScore }
    var opponentScore: Int { isHome ? state.awayScore : state.homeScore }
    var opponent: Team { isHome ? state.awayTeam : state.homeTeam }
    var ourTeam: Team { isHome ? state.homeTeam : state.awayTeam }
    var isObservation: Bool { isSpectator == true }
    var effectiveScheduledAt: Date { scheduledAt ?? createdAt }
    var effectivePlayedAt: Date { playedAt ?? startedAt ?? scheduledAt ?? createdAt }
    var displayDate: Date { status == .scheduled ? effectiveScheduledAt : effectivePlayedAt }
    var playedTimeZone: TimeZone { playedTimeZoneID.flatMap(TimeZone.init(identifier:)) ?? .current }
    var dateText: String {
        Date.VerbatimFormatStyle(
            format: "\(year: .padded(4))-\(month: .twoDigits)-\(day: .twoDigits) \(hour: .twoDigits(clock: .twentyFourHour, hourCycle: .zeroBased)):\(minute: .twoDigits)",
            locale: Locale(identifier: "zh_CN"),
            timeZone: playedTimeZone,
            calendar: Calendar(identifier: .gregorian)
        ).format(displayDate)
    }
}

struct PitchingLine: Equatable, Codable {
    var outsRecorded = 0
    var battersFaced = 0
    var hits = 0
    var runs = 0
    var earnedRuns = 0
    var walks = 0
    var hitByPitch = 0
    var strikeouts = 0
    var wildPitches = 0
    var pitches = 0
    var strikes = 0

    var inningsText: String { "\(outsRecorded / 3).\(outsRecorded % 3)" }
    var innings: Double { Double(outsRecorded) / 3.0 }
    var era: Double { innings == 0 ? 0 : Double(earnedRuns) * 7.0 / innings }
    var whip: Double { innings == 0 ? 0 : Double(walks + hits) / innings }
}

/// Competition limits count explicit mound confirmations or an actual pitch in
/// an inning. Carrying the lineup into the next half is not a confirmation.
/// This projection is independent of statistical IP.
struct PitcherInningUsage {
    var inningsByPitcher: [UUID: Set<Int>] = [:]
    var hasIncompleteHistory = false

    func innings(for playerID: UUID) -> Set<Int> { inningsByPitcher[playerID] ?? [] }
}

extension GameState {
    var pitcherInningUsage: PitcherInningUsage {
        guard rulesSnapshot?.gameMode != .coachPitch else { return PitcherInningUsage() }
        var usage = PitcherInningUsage()
        var started = false
        var hasOpeningConfirmation = false
        var previousHalf: Int?
        func observe(_ situation: GameSituationSnapshot?) {
            guard let situation else { usage.hasIncompleteHistory = true; return }
            if (situation.isTop ? situation.activeHomePitcherID : situation.activeAwayPitcherID) == nil {
                usage.hasIncompleteHistory = true
            }
            let half = (situation.inning - 1) * 2 + (situation.isTop ? 0 : 1)
            if previousHalf == nil && half != 0 { usage.hasIncompleteHistory = true }
            if let previousHalf, half < previousHalf || half > previousHalf + 1 {
                usage.hasIncompleteHistory = true
            }
            previousHalf = half
        }
        func include(_ situation: GameSituationSnapshot?) {
            guard let situation,
                  let pitcherID = situation.isTop ? situation.activeHomePitcherID : situation.activeAwayPitcherID else {
                usage.hasIncompleteHistory = true
                return
            }
            usage.inningsByPitcher[pitcherID, default: []].insert(situation.inning)
        }
        for event in scoringEvents ?? [] {
            guard !event.isPregameLineupAdjustment else { continue }
            if event.notation == "PLAY" {
                started = true
                hasOpeningConfirmation = true
            }
            switch event.category {
            case .pitch, .battedBall, .runner, .out, .violation, .tiebreak: started = true
            default:
                if event.notation == "HALF-END" || event.notation == "RESUME" { started = true }
            }
            guard started else { continue }
            // Observe the whole timeline for gaps, but do not turn an automatic
            // half transition or the current lineup into a mound appearance.
            observe(event.beforeSituation)
            observe(event.afterSituation)
            if event.notation == "PLAY" {
                include(event.afterSituation)
            } else if event.category == .substitution,
                      let before = event.beforeSituation, let after = event.afterSituation,
                      before.inning == after.inning, before.isTop == after.isTop {
                let previous = before.isTop ? before.activeHomePitcherID : before.activeAwayPitcherID
                let incoming = after.isTop ? after.activeHomePitcherID : after.activeAwayPitcherID
                if previous != incoming { include(after) }
            } else {
                // IBB and the derived BB/K records are not additional pitches.
                // Illegal metadata distinguishes a thrown pitch from a penalty
                // ball that was never thrown. Runner outs also do not qualify.
                let actuallyPitched = event.illegalPitch?.wasThrown
                    ?? (event.category == .pitch
                        || (event.category == .battedBall && !["IBB", "BB"].contains(event.notation ?? ""))
                        || (event.category == .out && (event.notation?.hasPrefix("K ") == true || event.notation == "K-BUNT"))
                        || (event.category == .runner && ["WP", "PB", "WP/PB?"].contains(event.notation ?? "")))
                if actuallyPitched { include(event.beforeSituation) }
                // Legacy IP-B does not say whether the ball was physically
                // thrown. Do not infer a new inning from its statistical pitch.
                if event.category == .violation, event.notation == "IP-B", event.illegalPitch == nil,
                   let before = event.beforeSituation,
                   let pitcher = before.isTop ? before.activeHomePitcherID : before.activeAwayPitcherID,
                   !usage.innings(for: pitcher).contains(before.inning) {
                    usage.hasIncompleteHistory = true
                }
            }
        }
        let hasLiveState = clockRunningSince != nil || clockElapsedSeconds != nil
            || inning > 1 || !isTop || outs > 0 || !baseRunners.isEmpty
            || homeScore > 0 || awayScore > 0
            || pitching.values.contains { $0 != PitchingLine() }
            || batting.values.contains { $0 != BattingLine() }
        if started || hasLiveState {
            observe(situationSnapshot)
            if !hasOpeningConfirmation { usage.hasIncompleteHistory = true }
        }
        return usage
    }
}

struct FieldingLine: Equatable, Codable {
    var putouts = 0
    var assists = 0
    var errors = 0
    var doublePlays = 0
    // Filled from attributed runner events by GameState.reportFielding.
    var catcherCaughtStealing: Int? = nil
    var passedBalls: Int? = nil
}

enum Base: Int, CaseIterable, Hashable, Codable {
    case first = 1
    case second
    case third

    var title: String {
        switch self {
        case .first: "一垒"
        case .second: "二垒"
        case .third: "三垒"
        }
    }
}

enum PitchAction: String, CaseIterable, Identifiable, Codable {
    case ball = "坏球"
    case calledStrike = "看振"
    case swingingStrike = "挥空"
    case foul = "界外"

    var id: String { rawValue }

    // Raw values are part of saved history commands; keep display wording separate.
    var title: String {
        switch self {
        case .calledStrike: "好球 - 看"
        case .swingingStrike: "好球 - 挥空"
        default: rawValue
        }
    }
}

enum PlayOutcome: String, CaseIterable, Identifiable, Codable {
    case single = "一垒安打"
    case double = "二垒安打"
    case triple = "三垒安打"
    case homeRun = "本垒打"
    case groundOut = "滚地出局"
    case flyOut = "飞球出局"
    case lineOut = "平飞接杀"
    case foulFlyOut = "界外飞球接杀"
    case infieldFly = "内野高飞必死"
    case error = "对方失误"
    case fieldersChoice = "野手选择"
    case runnerTagOut = "触杀其他跑者"
    case sacrificeBunt = "牺牲触击"
    case sacrificeFly = "牺牲高飞"
    case doublePlay = "双杀"
    case triplePlay = "三杀"
    case pendingOut = "待确认出局"
    case pending = "待确认上垒"
    case other = "其他"

    var id: String { rawValue }

    var notation: String {
        switch self {
        case .single: "1B"
        case .double: "2B"
        case .triple: "3B"
        case .homeRun: "HR"
        case .groundOut: "GO"
        case .flyOut: "FO"
        case .lineOut: "LO"
        case .foulFlyOut: "FF"
        case .infieldFly: "IF"
        case .error: "E"
        case .fieldersChoice: "FC"
        case .runnerTagOut: "TAG"
        case .sacrificeBunt: "SH"
        case .sacrificeFly: "SF"
        case .doublePlay: "DP"
        case .triplePlay: "TP"
        case .pendingOut: "待确认"
        case .pending: "待确认"
        case .other: "待补"
        }
    }

    var isHit: Bool { [.single, .double, .triple, .homeRun].contains(self) }
    var recordedOuts: Int {
        switch self {
        case .doublePlay: 2
        case .triplePlay: 3
        case .groundOut, .flyOut, .lineOut, .foulFlyOut, .infieldFly,
             .sacrificeBunt, .sacrificeFly, .pendingOut: 1
        default: 0
        }
    }
    var requiresDefense: Bool {
        [.groundOut, .flyOut, .lineOut, .foulFlyOut, .infieldFly,
         .error, .fieldersChoice, .runnerTagOut, .doublePlay, .triplePlay].contains(self)
    }
}

enum RunnerEventGroup: String, CaseIterable, Identifiable {
    case advance = "主动进垒"
    case looseBall = "投球或漏球"
    case out = "跑者出局"

    var id: String { rawValue }
}

enum RunnerErrorResponsibility: Equatable, Hashable, Codable {
    case pending
    case fielder(UUID)
}

enum RunnerEventKind: String, CaseIterable, Identifiable, Codable {
    case stolenBase = "偷垒成功"
    case doubleSteal = "双重盗垒"
    case delayedSteal = "延迟盗垒"
    case relayAdvance = "守备转传时额外进垒"
    case defensiveErrorAdvance = "守备失误造成额外进垒"
    case caughtStealing = "跑垒出局"
    case pickoff = "牵制出局"
    case tagOut = "触杀出局"
    case forceOut = "封杀出局"
    case appealOut = "申诉出局"
    case leftEarly = "离垒过早"
    case missedBase = "漏踩垒位"
    case outOfBasePath = "跑出限制道"
    case passedRunner = "超越前位跑者"
    case runnerInterference = "跑者妨碍守备"
    case runnerHitByBall = "跑垒员被击球击中"
    case coachAssistance = "教练员帮助跑者"
    case wildPitch = "球太偏，跑者进垒"
    case passedBall = "捕手漏球，跑者进垒"
    case uncertainLooseBall = "球漏过去，分不清原因"
    case balk = "投手犯规，跑者进垒"

    var id: String { rawValue }

    var title: String {
        switch self {
        case .caughtStealing: "盗垒出局"
        case .passedBall: "捕逸（捕手漏球）"
        default: rawValue
        }
    }

    var shortTitle: String {
        switch self {
        case .stolenBase: "偷垒"
        case .doubleSteal: "双重盗垒"
        case .delayedSteal: "延迟盗垒"
        case .relayAdvance: "转传进垒"
        case .defensiveErrorAdvance: "失误进垒"
        case .caughtStealing: "盗垒出局"
        case .pickoff: "牵制出局"
        case .tagOut: "触杀"
        case .forceOut: "封杀"
        case .appealOut: "申诉"
        case .leftEarly: "离垒过早"
        case .missedBase: "漏踩垒"
        case .outOfBasePath: "限制道"
        case .passedRunner: "超越跑者"
        case .runnerInterference: "妨碍守备"
        case .runnerHitByBall: "跑者中球"
        case .coachAssistance: "帮助跑者"
        case .wildPitch: "球太偏"
        case .passedBall: "捕逸 PB"
        case .uncertainLooseBall: "分不清"
        case .balk: "投手犯规"
        }
    }

    var group: RunnerEventGroup {
        switch self {
        case .stolenBase, .doubleSteal, .delayedSteal, .relayAdvance, .defensiveErrorAdvance:
            .advance
        case .wildPitch, .passedBall, .uncertainLooseBall, .balk:
            .looseBall
        case .caughtStealing, .pickoff, .tagOut, .forceOut, .appealOut,
             .leftEarly, .missedBase, .outOfBasePath, .passedRunner,
             .runnerInterference, .runnerHitByBall, .coachAssistance:
            .out
        }
    }

    var notation: String {
        switch self {
        case .stolenBase: "SB"
        case .doubleSteal: "DS"
        case .delayedSteal: "DSB"
        case .relayAdvance: "ADV"
        case .defensiveErrorAdvance: "E-ADV"
        case .caughtStealing: "CS"
        case .pickoff: "PO"
        case .tagOut: "TAG"
        case .forceOut: "FO"
        case .appealOut: "AP"
        case .leftEarly: "AP-EARLY"
        case .missedBase: "AP-MISS"
        case .outOfBasePath: "OBP"
        case .passedRunner: "PASS"
        case .runnerInterference: "R-INT"
        case .runnerHitByBall: "R-HIT"
        case .coachAssistance: "COACH"
        case .wildPitch: "WP"
        case .passedBall: "PB"
        case .uncertainLooseBall: "WP/PB?"
        case .balk: "BK"
        }
    }

    var ballStatus: BallStatus {
        switch self {
        case .runnerInterference, .runnerHitByBall, .coachAssistance,
             .leftEarly, .missedBase, .appealOut:
            .dead
        case .balk:
            .delayedDead
        default:
            .live
        }
    }
}

enum ViolationCategory: String, CaseIterable, Identifiable, Codable {
    case pitcher = "投手"
    case batter = "打者"
    case catcher = "捕手"
    case defense = "防守"
    case offense = "进攻"

    var id: String { rawValue }
}

enum BallStatus: String, CaseIterable, Identifiable, Codable {
    case live = "活球"
    case dead = "死球"
    case delayedDead = "延迟死球"
    case umpireDecision = "按裁判宣判"

    var id: String { rawValue }
}

enum ViolationResolution: Equatable {
    case ballOrAdvance
    case batterOut
    case batterFirst
    case resolveRunners
    case recordForReview
}

enum PreviousPlayDisposition: String, CaseIterable, Identifiable, Codable {
    case notApplicable = "不涉及上一比赛结果"
    case keep = "保留上一比赛结果"
    case cancel = "取消上一比赛结果"

    var id: String { rawValue }
}

enum PlateAppearanceDisposition: String, CaseIterable, Identifiable, Codable {
    case continueAtBat = "继续当前打席"
    case batterOut = "打者出局"
    case batterFirst = "打者上一垒"

    var id: String { rawValue }
}

enum AdjudicationBattingCredit: String, CaseIterable, Identifiable, Codable {
    case none = "不另记打击结果"
    case single = "一垒安打"
    case double = "二垒安打"
    case triple = "三垒安打"
    case homeRun = "本垒打"
    case reachedOnError = "守备失误上垒"
    case fieldersChoice = "野手选择"
    case sacrifice = "牺牲打"

    var id: String { rawValue }

    var outcome: PlayOutcome? {
        switch self {
        case .none: nil
        case .single: .single
        case .double: .double
        case .triple: .triple
        case .homeRun: .homeRun
        case .reachedOnError: .error
        case .fieldersChoice: .fieldersChoice
        case .sacrifice: .sacrificeFly
        }
    }

    var isHit: Bool {
        [.single, .double, .triple, .homeRun].contains(self)
    }
}

/// The scorer's final implementation of an umpire ruling. The individual
/// violation supplies a fast default, while this value allows the scorer to
/// reproduce the actual award when a ruling affects several runners or
/// supersedes the immediately preceding play.
struct ViolationAdjudication: Equatable, Codable {
    var ballStatus: BallStatus
    var previousPlayDisposition: PreviousPlayDisposition
    var plateAppearanceDisposition: PlateAppearanceDisposition
    var runnerDecisions: [RunnerDecision]
    var countsAsAtBat: Bool
    var isFinalRuling: Bool
    var battingCredit: AdjudicationBattingCredit = .none
    var runsBattedIn: Int = 0
    var earnedRuns: Int = 0
    var fieldingErrorPlayerID: UUID? = nil
}

enum ViolationKind: String, CaseIterable, Identifiable, Codable {
    case balk = "投手犯规"
    case quickPitch = "快速投球"
    case illegalPitch = "违规投球"
    case foreignSubstance = "球体处理违规"
    case batterOutOfBox = "踏出打击区击球"
    case batterInterference = "打者干扰"
    case illegalBat = "违规球棒"
    case battingOutOfTurn = "打击次序错误"
    case catcherInterference = "捕手干扰打击"
    case plateObstruction = "本垒阻挡或冲撞"
    case obstruction = "阻挡跑垒"
    case fakeTag = "假触杀"
    case detachedEquipment = "脱离装备触球"
    case runnerInterference = "跑者干扰"
    case runningLaneInterference = "跑垒限制道干扰"
    case coachInterference = "教练员干扰"
    case passingRunner = "超越前位跑者"

    var id: String { rawValue }

    var category: ViolationCategory {
        switch self {
        case .balk, .quickPitch, .illegalPitch, .foreignSubstance: .pitcher
        case .batterOutOfBox, .batterInterference, .illegalBat, .battingOutOfTurn: .batter
        case .catcherInterference, .plateObstruction: .catcher
        case .obstruction, .fakeTag, .detachedEquipment: .defense
        case .runnerInterference, .runningLaneInterference, .coachInterference, .passingRunner: .offense
        }
    }

    var detail: String {
        switch self {
        case .balk: "有跑者时通常判跑者推进一垒"
        case .quickPitch: "按有无跑者记录投手犯规或坏球"
        case .illegalPitch: "按裁判宣判记录推进或坏球"
        case .foreignSubstance: "先记判罚，人员处置可随后调整"
        case .batterOutOfBox: "通常判打者出局、死球"
        case .batterInterference: "通常判打者出局，跑者返回"
        case .illegalBat: "通常判打者出局"
        case .battingOutOfTurn: "结果取决于何时申诉，保存后修正打序"
        case .catcherInterference: "通常判打者上一垒并强迫推进"
        case .plateObstruction: "按裁判最终判定确认跑者位置"
        case .obstruction: "确认受影响跑者最终获判位置"
        case .fakeTag: "确认裁判给予的跑者位置"
        case .detachedEquipment: "确认裁判给予的跑者位置"
        case .runnerInterference: "选择被判出局或返回的跑者"
        case .runningLaneInterference: "通常判打者跑者出局"
        case .coachInterference: "选择裁判宣判出局的跑者"
        case .passingRunner: "选择超越前位跑者而出局的跑者"
        }
    }

    var resolution: ViolationResolution {
        switch self {
        case .balk, .quickPitch, .illegalPitch: .ballOrAdvance
        case .batterOutOfBox, .batterInterference, .illegalBat, .runningLaneInterference: .batterOut
        case .catcherInterference: .batterFirst
        case .plateObstruction, .obstruction, .fakeTag, .detachedEquipment,
             .runnerInterference, .coachInterference, .passingRunner: .resolveRunners
        case .foreignSubstance, .battingOutOfTurn: .recordForReview
        }
    }

    var ballStatus: BallStatus {
        switch self {
        case .balk, .catcherInterference, .plateObstruction, .obstruction,
             .fakeTag, .detachedEquipment:
            .delayedDead
        case .batterOutOfBox, .batterInterference, .illegalBat,
             .battingOutOfTurn, .runnerInterference, .runningLaneInterference,
             .coachInterference:
            .dead
        case .passingRunner:
            .live
        case .quickPitch, .illegalPitch, .foreignSubstance:
            .umpireDecision
        }
    }
}

struct DefensivePlay: Identifiable, Hashable, Codable {
    let id: String
    let title: String
    let notation: String
    let routePositions: [FieldPosition]
    let assistPositions: [FieldPosition]
    let putoutPositions: [FieldPosition]
    let errorPosition: FieldPosition?

    var putoutPosition: FieldPosition? { putoutPositions.last }

    init(
        id: String,
        title: String,
        notation: String,
        assistPositions: [FieldPosition],
        putoutPosition: FieldPosition?,
        errorPosition: FieldPosition?,
        routePositions: [FieldPosition]? = nil,
        putoutPositions: [FieldPosition]? = nil
    ) {
        self.id = id
        self.title = title
        self.notation = notation
        self.assistPositions = assistPositions
        self.putoutPositions = putoutPositions ?? putoutPosition.map { [$0] } ?? []
        self.errorPosition = errorPosition
        self.routePositions = routePositions ?? assistPositions + (putoutPosition.map { [$0] } ?? [])
    }

    static let quickPlays: [DefensivePlay] = [
        DefensivePlay(id: "6-3", title: "游击传一垒", notation: "6-3", assistPositions: [.shortstop], putoutPosition: .firstBase, errorPosition: nil),
        DefensivePlay(id: "4-3", title: "二垒传一垒", notation: "4-3", assistPositions: [.secondBase], putoutPosition: .firstBase, errorPosition: nil),
        DefensivePlay(id: "5-3", title: "三垒传一垒", notation: "5-3", assistPositions: [.thirdBase], putoutPosition: .firstBase, errorPosition: nil),
        DefensivePlay(id: "F7", title: "左外野接杀", notation: "F7", assistPositions: [], putoutPosition: .leftField, errorPosition: nil),
        DefensivePlay(id: "F8", title: "中外野接杀", notation: "F8", assistPositions: [], putoutPosition: .centerField, errorPosition: nil),
        DefensivePlay(id: "F9", title: "右外野接杀", notation: "F9", assistPositions: [], putoutPosition: .rightField, errorPosition: nil),
        DefensivePlay(id: "6-4-3", title: "游击发起双杀", notation: "6-4-3", assistPositions: [.shortstop, .secondBase], putoutPosition: .firstBase, errorPosition: nil, putoutPositions: [.secondBase, .firstBase]),
        DefensivePlay(id: "5-4-3-TP", title: "三垒发起三杀", notation: "5-4-3 TP", assistPositions: [.thirdBase, .secondBase], putoutPosition: .firstBase, errorPosition: nil, putoutPositions: [.thirdBase, .secondBase, .firstBase]),
        DefensivePlay(id: "OTHER", title: "其他处理", notation: "自定义", assistPositions: [], putoutPosition: nil, errorPosition: nil)
    ]

    static func error(at position: FieldPosition) -> DefensivePlay {
        DefensivePlay(
            id: "E\(position.rawValue)",
            title: "\(position.fullName)失误",
            notation: "E\(position.rawValue)",
            assistPositions: [],
            putoutPosition: nil,
            errorPosition: position
        )
    }

    static func caught(by position: FieldPosition) -> DefensivePlay {
        DefensivePlay(
            id: "F\(position.rawValue)",
            title: "\(position.fullName)接杀",
            notation: "F\(position.rawValue)",
            assistPositions: [],
            putoutPosition: position,
            errorPosition: nil
        )
    }

    static func custom(route: [FieldPosition], outcome: PlayOutcome) -> DefensivePlay {
        let outCount = min(outcome.recordedOuts, route.count)
        let putouts = outCount > 0 ? Array(route.suffix(outCount)) : []
        let assists = route.count > 1 ? Array(route.dropLast()) : []
        let notation = route.map { String($0.rawValue) }.joined(separator: "-")
            + (outcome == .triplePlay ? " TP" : outcome == .doublePlay ? " DP" : "")
        return DefensivePlay(
            id: "CUSTOM-\(notation)",
            title: "守备路线 \(notation)",
            notation: notation,
            assistPositions: assists,
            putoutPosition: putouts.last,
            errorPosition: nil,
            routePositions: route,
            putoutPositions: putouts
        )
    }
}

enum RunnerOrigin: Hashable, Codable {
    case batter
    case base(Base)

    var title: String {
        switch self {
        case .batter: "打者"
        case .base(let base): "\(base.title)跑者"
        }
    }
}

enum RunnerDestination: Hashable, Codable {
    case hold
    case base(Base)
    case score
    case out

    var title: String {
        switch self {
        case .hold: "停留"
        case .base(let base): "到\(base.title)"
        case .score: "得分"
        case .out: "出局"
        }
    }
}

enum StealTarget: Int, CaseIterable, Hashable, Codable {
    case second = 2, third, home

    var title: String {
        switch self {
        case .second: "二垒"
        case .third: "三垒"
        case .home: "本垒"
        }
    }
}

enum RunnerDefenseCredit: Hashable, Codable {
    case noCatcherAssist
    case caughtStealing(catcherID: UUID, receiverID: UUID, target: StealTarget)
    case passedBall(catcherID: UUID)
}

struct RunnerDecision: Identifiable, Hashable, Codable {
    let id: UUID
    let player: Player
    let origin: RunnerOrigin
    var destination: RunnerDestination
    var defense: RunnerDefenseCredit?
    // Missing on legacy or all-or-none timing decisions.
    var scoredBeforeThirdOut: Bool? = nil
    var caughtDuringDoubleSteal: Bool? = nil

    var advances: Bool {
        guard case .base(let origin) = origin else { return false }
        switch destination {
        case .score: return true
        case .base(let target): return target.rawValue > origin.rawValue
        case .hold, .out: return false
        }
    }

    static func assigningPassedBall(to decisions: [RunnerDecision], catcherID: UUID?) -> [RunnerDecision] {
        var result = decisions.map { decision in
            var copy = decision
            copy.defense = nil
            return copy
        }
        if let catcherID, let index = result.firstIndex(where: \.advances) {
            result[index].defense = .passedBall(catcherID: catcherID)
        }
        return result
    }

    var stealTargets: [StealTarget] {
        guard case .base(let base) = origin else { return [] }
        return StealTarget.allCases.filter { $0.rawValue > base.rawValue }
    }

    init(player: Player, origin: RunnerOrigin, destination: RunnerDestination, defense: RunnerDefenseCredit? = nil) {
        self.id = player.id
        self.player = player
        self.origin = origin
        self.destination = destination
        self.defense = defense
    }
}

struct PlayLogEntry: Identifiable, Equatable, Codable {
    var id: UUID
    let inning: Int
    let isTop: Bool
    var text: String
    var timestamp: Date
    var isIncomplete: Bool
    var reviewNote: String?

    init(
        id: UUID = UUID(),
        inning: Int,
        isTop: Bool,
        text: String,
        timestamp: Date = Date(),
        isIncomplete: Bool = false,
        reviewNote: String? = nil
    ) {
        self.id = id
        self.inning = inning
        self.isTop = isTop
        self.text = text
        self.timestamp = timestamp
        self.isIncomplete = isIncomplete
        self.reviewNote = reviewNote
    }

    var inningLabel: String { "\(isTop ? "上" : "下")\(inning)" }
}

enum ScoringEventCategory: String, CaseIterable, Identifiable, Codable {
    case game
    case clock
    case pitch
    case battedBall
    case runner
    case out
    case substitution
    case violation
    case tiebreak
    case correction

    var id: String { rawValue }

    var title: String {
        switch self {
        case .game: "比赛"
        case .clock: "计时"
        case .pitch: "投球"
        case .battedBall: "击球"
        case .runner: "跑垒"
        case .out: "出局"
        case .substitution: "换人"
        case .violation: "判罚"
        case .tiebreak: "延长／TB"
        case .correction: "修正"
        }
    }
}

struct RecordedRunnerMovement: Equatable, Codable {
    let playerID: UUID
    let origin: String
    let destination: String
    var defense: RunnerDefenseCredit? = nil
}

struct RecordedBaseOccupancy: Equatable, Codable {
    let base: Base
    let playerID: UUID
}

struct GameSituationSnapshot: Equatable, Codable {
    let inning: Int
    let isTop: Bool
    let balls: Int
    let strikes: Int
    let outs: Int
    let homeRunsByInning: [Int]
    let awayRunsByInning: [Int]
    let homeBatterIndex: Int
    let awayBatterIndex: Int
    let baseRunners: [RecordedBaseOccupancy]
    let activeHomePitcherID: UUID?
    let activeAwayPitcherID: UUID?
    // Present after a live lineup edit, so index-based historical situations keep their original order.
    var homeBattingOrderIDs: [UUID]? = nil
    var awayBattingOrderIDs: [UUID]? = nil
    var runnerPitcherIDs: [UUID: UUID]? = nil
    var unearnedRunnerIDs: [UUID]? = nil
    var extraFoulUsed: Bool? = nil
}

/// Machine-readable companion to the Chinese play log. This is stored inside
/// the existing Core Data game payload so later stat corrections do not need to
/// parse display text.
struct ScoringEventRecord: Identifiable, Equatable, Codable {
    var id: UUID
    var logEntryID: UUID?
    let inning: Int
    let isTop: Bool
    var timestamp: Date
    var category: ScoringEventCategory
    var title: String
    var notation: String?
    var primaryPlayerID: UUID?
    var secondaryPlayerID: UUID?
    /// Stable owner of the at-bat containing this event. This is independent
    /// from the primary/secondary participants because a runner or fielder can
    /// be the principal actor while another player's plate appearance is live.
    var plateAppearanceBatterID: UUID?
    var plateAppearanceID: UUID? = nil
    var effectiveScorerIDs: [UUID]? = nil
    let runnerMovements: [RecordedRunnerMovement]
    var needsReview: Bool
    var ballStatus: BallStatus?
    var resolvedOutcome: PlayOutcome?
    /// Number of runs in this event scored by a TB automatic runner. Keeping it
    /// with the event lets a later review preserve earned-run responsibility.
    var automaticRunnerRuns: Int?
    var reviewNote: String?
    var reviewedAt: Date?
    var beforeSituation: GameSituationSnapshot?
    var afterSituation: GameSituationSnapshot?
    var illegalPitch: IllegalPitchRecord? = nil
    var battedBall: BattedBallObservation? = nil
    var defensiveRoute: String? = nil
    var followUps: [PlayAction]? = nil
    var runnerPitch: PitchAction? = nil
    var playRuling: PlayRuling? = nil

    /// Pregame setup belongs to the initial lineup, not the recorded game action.
    var isPregameLineupAdjustment: Bool { notation == "PREGAME-LINEUP" }

    init(
        id: UUID = UUID(),
        logEntryID: UUID? = nil,
        inning: Int,
        isTop: Bool,
        timestamp: Date = Date(),
        category: ScoringEventCategory,
        title: String,
        notation: String? = nil,
        primaryPlayerID: UUID? = nil,
        secondaryPlayerID: UUID? = nil,
        plateAppearanceBatterID: UUID? = nil,
        runnerMovements: [RecordedRunnerMovement] = [],
        needsReview: Bool = false,
        ballStatus: BallStatus? = nil,
        resolvedOutcome: PlayOutcome? = nil,
        automaticRunnerRuns: Int? = nil,
        reviewNote: String? = nil,
        reviewedAt: Date? = nil,
        beforeSituation: GameSituationSnapshot? = nil,
        afterSituation: GameSituationSnapshot? = nil
    ) {
        self.id = id
        self.logEntryID = logEntryID
        self.inning = inning
        self.isTop = isTop
        self.timestamp = timestamp
        self.category = category
        self.title = title
        self.notation = notation
        self.primaryPlayerID = primaryPlayerID
        self.secondaryPlayerID = secondaryPlayerID
        self.plateAppearanceBatterID = plateAppearanceBatterID
        self.runnerMovements = runnerMovements
        self.needsReview = needsReview
        self.ballStatus = ballStatus
        self.resolvedOutcome = resolvedOutcome
        self.automaticRunnerRuns = automaticRunnerRuns
        self.reviewNote = reviewNote
        self.reviewedAt = reviewedAt
        self.beforeSituation = beforeSituation
        self.afterSituation = afterSituation
    }
}

struct PlateAppearanceRecord: Identifiable, Equatable {
    let id: UUID
    /// Display number within this team's recorded appearances; not a global ID or batting statistic.
    let sequence: Int
    let inning: Int
    let isTop: Bool
    let batter: Player
    let events: [ScoringEventRecord]
    let isComplete: Bool

    init(id: UUID, sequence: Int, inning: Int, isTop: Bool, batter: Player,
         events: [ScoringEventRecord], isComplete: Bool) {
        self.id = id
        self.sequence = sequence
        self.inning = inning
        self.isTop = isTop
        self.batter = batter
        // Also handles saved setup events that were assigned a PA by older code.
        self.events = events.filter { !$0.isPregameLineupAdjustment }
        self.isComplete = isComplete
    }

    var needsReview: Bool { events.contains(where: \.needsReview) }
    var teamLabel: String { isTop ? "客队" : "主队" }
    var sequenceLabel: String { "\(teamLabel)第 \(sequence) 打席" }
    var accessibilityKey: String { "\(isTop ? "away" : "home")-\(sequence)" }
    var inningLabel: String { "第\(inning)局\(isTop ? "上" : "下")" }
    var resultText: String { events.last?.title ?? "打席进行中" }
    var chineseRecord: String {
        let details = events.map(\.title).joined(separator: "；")
        return "\(inningLabel)，\(sequenceLabel)，#\(batter.numberText) \(batter.name)：\(details)"
    }
}

struct PlateAppearanceIdentity: Identifiable, Equatable, Codable {
    var id: UUID
    let inning: Int
    let isTop: Bool
    var batterIDs: [UUID]
    var completed: Bool
    var interrupted: Bool
    var previousSegmentID: UUID?
}

struct GameState: Equatable, Codable {
    var homeTeam: Team
    var awayTeam: Team
    var scheduledInnings: Int
    var rulesSnapshot: GameRules? = nil
    var extraFoulUsed: Bool? = nil
    var pitchingOutsAccountingVersion: Int? = nil
    var pitchingOutsReviewRequired: Bool? = nil
    var pitchingOutsBeforeRepair: [UUID: Int]? = nil
    var inning = 1
    var isTop = true
    var balls = 0
    var strikes = 0
    var outs = 0
    var homeRunsByInning: [Int]
    var awayRunsByInning: [Int]
    var homeHits = 0
    var awayHits = 0
    var homeErrors = 0
    var awayErrors = 0
    var homeBatterIndex = 0
    var awayBatterIndex = 0
    var baseRunners: [Base: Player] = [:]
    var batting: [UUID: BattingLine] = [:]
    var pitching: [UUID: PitchingLine] = [:]
    var fielding: [UUID: FieldingLine] = [:]
    var playLog: [PlayLogEntry] = []
    var isFinal = false
    var activeHomePitcherID: UUID?
    var activeAwayPitcherID: UUID?
    var homeBattingOrderIDs: [UUID]
    var awayBattingOrderIDs: [UUID]
    /// Optional fields keep game payloads written by earlier app versions
    /// decodable while the formal scorekeeping model evolves.
    var scoringEvents: [ScoringEventRecord]? = nil
    var homeExitedPlayerIDs: [UUID]? = nil
    var awayExitedPlayerIDs: [UUID]? = nil
    var tiebreakPlacementKeys: [String]? = nil
    var automaticRunnerIDs: [UUID]? = nil
    /// Current defensive participants are stored independently from the
    /// batting order so DH games can keep the pitcher out of the batting order.
    var homeFieldingPlayerIDs: [UUID]? = nil
    var awayFieldingPlayerIDs: [UUID]? = nil
    var homeDesignatedHitterID: UUID? = nil
    var awayDesignatedHitterID: UUID? = nil
    /// Configured when the scorer enables TB during live scoring. One element
    /// means one automatic runner; the default remains a runner on second.
    var tiebreakRunnerBases: [Base]? = nil
    /// Set only when the scorer enables the competition's tiebreak procedure
    /// during live scoring; it is deliberately not a pregame setting.
    var tiebreakStartInning: Int? = nil
    var extraInningConfirmed: Bool? = nil
    /// The clock is stored with the game payload. While running, elapsed time is
    /// the accumulated value plus the interval since `clockRunningSince`.
    var clockRunningSince: Date? = nil
    var clockElapsedSeconds: TimeInterval? = nil
    var clockDisplayMode: GameClockDisplayMode? = nil
    var endedAt: Date? = nil
    var endReason: GameEndReason? = nil
    var plateAppearances: [PlateAppearanceIdentity]? = nil
    var currentPlateAppearanceID: UUID? = nil
    var awayInterruptedAppearanceID: UUID? = nil
    var homeInterruptedAppearanceID: UUID? = nil
    var plateAppearancePitchCount: Int? = nil
    var pendingDecision: GameDecision? = nil
    var dismissedRunLimitHalf: String? = nil
    var dismissedWalkOffHalf: String? = nil
    var halfEndedAwaitingDecision: Bool? = nil
    var canResumePrecisely: Bool? = nil
    var recordsLineupSnapshots: Bool? = nil
    var historyJournal: HistoryJournal? = nil
    var earnedRunHalf: EarnedRunHalf? = nil
    var correctionRevisions: [GameCorrectionRevision]? = nil
    var statisticsIncomplete: Bool? = nil
    var runnerPitcherIDs: [UUID: UUID]? = nil
    var unearnedRunnerIDs: [UUID]? = nil
    var walkResponsiblePitcherID: UUID? = nil
    var strikeoutResponsibleBatterID: UUID? = nil

    init(
        homeTeam: Team,
        awayTeam: Team,
        scheduledInnings: Int = 6,
        homeBattingOrderIDs: [UUID]? = nil,
        awayBattingOrderIDs: [UUID]? = nil,
        rules: GameRules? = nil
    ) {
        self.homeTeam = homeTeam
        self.awayTeam = awayTeam
        self.scheduledInnings = scheduledInnings
        self.rulesSnapshot = rules
        self.pitchingOutsAccountingVersion = 2
        self.balls = rules?.startingBalls ?? 0
        self.strikes = rules?.startingStrikes ?? 0
        self.extraFoulUsed = rules?.isSlowPitch == true ? false : nil
        self.clockDisplayMode = rules?.isTimeGame == true ? .remaining : nil
        self.homeRunsByInning = Array(repeating: 0, count: rules?.isTimeGame == true ? 1 : scheduledInnings)
        self.awayRunsByInning = Array(repeating: 0, count: rules?.isTimeGame == true ? 1 : scheduledInnings)
        self.activeHomePitcherID = homeTeam.players.first {
            $0.primaryPosition == .pitcher && (homeBattingOrderIDs?.contains($0.id) ?? true)
        }?.id
        self.activeAwayPitcherID = awayTeam.players.first {
            $0.primaryPosition == .pitcher && (awayBattingOrderIDs?.contains($0.id) ?? true)
        }?.id
        self.homeBattingOrderIDs = homeBattingOrderIDs ?? homeTeam.players.map(\.id)
        self.awayBattingOrderIDs = awayBattingOrderIDs ?? awayTeam.players.map(\.id)
    }

    var scoreInningCount: Int {
        let scored = max((homeRunsByInning.lastIndex(where: { $0 > 0 }) ?? -1) + 1,
                         (awayRunsByInning.lastIndex(where: { $0 > 0 }) ?? -1) + 1)
        if rulesSnapshot?.isTimeGame == true { return max(1, inning, scored) }
        return max(1, inning, homeRunsByInning.count, awayRunsByInning.count)
    }
    func startingAssignments(for teamID: UUID, rules: GameRules) -> [LineupAssignment] {
        let home = teamID == homeTeam.id
        let team = home ? homeTeam : awayTeam
        let order = home ? homeBattingOrderIDs : awayBattingOrderIDs
        let defense = Set((home ? homeFieldingPlayerIDs : awayFieldingPlayerIDs) ?? order)
        let dh = home ? homeDesignatedHitterID : awayDesignatedHitterID
        let pitcher = home ? activeHomePitcherID : activeAwayPitcherID
        return order.enumerated().map { slot, id in
            let separateDH = rules.separateDesignatedHitter && id == dh
            let selectedID = separateDH ? (pitcher ?? id) : id
            return LineupAssignment(playerID: selectedID, battingOrder: slot + 1,
                                    position: defense.contains(selectedID) ? team.players.first { $0.id == selectedID }?.primaryPosition : nil,
                                    designatedHitterID: separateDH ? id : nil)
        }
    }

    var homeScore: Int { homeRunsByInning.reduce(0, +) }
    var awayScore: Int { awayRunsByInning.reduce(0, +) }
    var battingTeam: Team { isTop ? awayTeam : homeTeam }
    var fieldingTeam: Team { isTop ? homeTeam : awayTeam }
    var battingOrderIDs: [UUID] { isTop ? awayBattingOrderIDs : homeBattingOrderIDs }
    var fieldingPlayerIDs: [UUID] {
        if isTop { return homeFieldingPlayerIDs ?? homeBattingOrderIDs }
        return awayFieldingPlayerIDs ?? awayBattingOrderIDs
    }
    var battingOrderPlayers: [Player] {
        let players = battingOrderIDs.compactMap { id in
            battingTeam.players.first(where: { $0.id == id })
        }
        return players.isEmpty ? battingTeam.players : players
    }
    var currentBattingOrder: Int {
        let index = isTop ? awayBatterIndex : homeBatterIndex
        return index % max(1, battingOrderIDs.count) + 1
    }
    var currentBatter: Player {
        let lineup = battingOrderPlayers
        let index = isTop ? awayBatterIndex : homeBatterIndex
        return lineup[index % max(lineup.count, 1)]
    }
    var currentPitcher: Player {
        let activeID = isTop ? activeHomePitcherID : activeAwayPitcherID
        return fieldingTeam.players.first(where: { $0.id == activeID })
            ?? fieldingTeam.players.first(where: { fieldingPlayerIDs.contains($0.id) && $0.primaryPosition == .pitcher })
            ?? fieldingTeam.players[0]
    }
    func lineupSummary(for teamID: UUID) -> String {
        let home = teamID == homeTeam.id
        let team = home ? homeTeam : awayTeam
        let order = home ? homeBattingOrderIDs : awayBattingOrderIDs
        let defense = Set((home ? homeFieldingPlayerIDs : awayFieldingPlayerIDs) ?? order)
        return order.enumerated().compactMap { slot, id -> String? in
            guard let player = team.players.first(where: { $0.id == id }) else { return nil }
            let role = defense.contains(id) ? player.primaryPosition.shortName : "暂不守备"
            return "\(slot + 1)棒 \(player.compactName)（\(role)）"
        }.joined(separator: "；")
    }

    var halfLabel: String { "\(isTop ? "上" : "下")半局" }
    var situationSnapshot: GameSituationSnapshot {
        GameSituationSnapshot(
            inning: inning,
            isTop: isTop,
            balls: balls,
            strikes: strikes,
            outs: outs,
            homeRunsByInning: homeRunsByInning,
            awayRunsByInning: awayRunsByInning,
            homeBatterIndex: homeBatterIndex,
            awayBatterIndex: awayBatterIndex,
            baseRunners: baseRunners.map { RecordedBaseOccupancy(base: $0.key, playerID: $0.value.id) }
                .sorted { $0.base.rawValue < $1.base.rawValue },
            activeHomePitcherID: activeHomePitcherID,
            activeAwayPitcherID: activeAwayPitcherID,
            homeBattingOrderIDs: recordsLineupSnapshots == true ? homeBattingOrderIDs : nil,
            awayBattingOrderIDs: recordsLineupSnapshots == true ? awayBattingOrderIDs : nil,
            runnerPitcherIDs: runnerPitcherIDs,
            unearnedRunnerIDs: unearnedRunnerIDs,
            extraFoulUsed: extraFoulUsed
        )
    }
}

/// An unsaved, match-only lineup. Stable player IDs and batter anchors survive edits.
struct LiveLineupDraft {
    let source: GameState
    let isHomeTeam: Bool
    let allowsTwoWayPlayer: Bool
    let allowsPregameOrderChanges: Bool
    let isPregame: Bool
    var players: [Player]
    var battingOrderIDs: [UUID]
    var fieldingIDs: [UUID]
    var designatedHitterID: UUID?
    var pitcherID: UUID?
    var batterAnchorID: UUID?
    var runners: [Base: Player]
    var automaticRunnerIDs: [UUID]?
    var changes: [String] = []

    init(game: GameState, isHomeTeam: Bool, allowsTwoWayPlayer: Bool, isPregame: Bool = false) {
        source = game
        self.isHomeTeam = isHomeTeam
        self.allowsTwoWayPlayer = allowsTwoWayPlayer
        self.isPregame = isPregame
        self.allowsPregameOrderChanges = isPregame && game.rulesSnapshot?.isSlowPitch == true
        players = (isHomeTeam ? game.homeTeam : game.awayTeam).players
        battingOrderIDs = isHomeTeam ? game.homeBattingOrderIDs : game.awayBattingOrderIDs
        fieldingIDs = (isHomeTeam ? game.homeFieldingPlayerIDs : game.awayFieldingPlayerIDs) ?? battingOrderIDs
        designatedHitterID = isHomeTeam ? game.homeDesignatedHitterID : game.awayDesignatedHitterID
        pitcherID = isHomeTeam ? game.activeHomePitcherID : game.activeAwayPitcherID
        let index = isHomeTeam ? game.homeBatterIndex : game.awayBatterIndex
        batterAnchorID = battingOrderIDs.isEmpty ? nil : battingOrderIDs[index % battingOrderIDs.count]
        runners = game.baseRunners
        automaticRunnerIDs = game.automaticRunnerIDs
    }

    var team: Team { isHomeTeam ? source.homeTeam : source.awayTeam }
    func player(_ id: UUID) -> Player? { players.first { $0.id == id } }
    var bench: [Player] {
        let occupied = Set(battingOrderIDs + fieldingIDs + runners.values.map(\.id))
        return players.sorted(by: Player.rosterOrder).filter { !occupied.contains($0.id) }
    }
    func replacementCandidates(for outgoingID: UUID) -> [Player] {
        var candidates = bench
        if allowsTwoWayPlayer, outgoingID == pitcherID, let dh = designatedHitterID, dh != outgoingID,
           !fieldingIDs.contains(dh), let player = player(dh) { candidates.append(player) }
        return candidates
    }
    var hasChanges: Bool { !changes.isEmpty }
    var validationMessage: String? {
        let rosterIDs = Set(players.map(\.id))
        let originalOrder = isHomeTeam ? source.homeBattingOrderIDs : source.awayBattingOrderIDs
        let originalDefense = (isHomeTeam ? source.homeFieldingPlayerIDs : source.awayFieldingPlayerIDs) ?? originalOrder
        guard rosterIDs.count == players.count, Set(team.players.map(\.id)).isSubset(of: rosterIDs),
              (allowsPregameOrderChanges ? battingOrderIDs.count >= 10 : battingOrderIDs.count == originalOrder.count), !battingOrderIDs.isEmpty,
              Set(battingOrderIDs).count == battingOrderIDs.count,
              Set(battingOrderIDs).isSubset(of: rosterIDs),
              fieldingIDs.count == originalDefense.count, Set(fieldingIDs).count == fieldingIDs.count,
              Set(fieldingIDs).isSubset(of: rosterIDs) else { return "阵容人数或球员身份不一致，请重新选择。" }
        let fielders = fieldingIDs.compactMap(player)
        let allowedPositions = source.rulesSnapshot?.positions ?? FieldPosition.allCases.filter { $0 != .free }
        guard Set(fielders.map(\.primaryPosition)).isSubset(of: Set(allowedPositions)) else { return "本场模式不支持所选守位。" }
        guard Set(fielders.map(\.primaryPosition)).count == fielders.count else { return "同一个守位不能同时安排两名球员。" }
        guard let pitcherID, fielders.first(where: { $0.primaryPosition == .pitcher })?.id == pitcherID else {
            return "请在守位菜单中确认本场投手；已记录的投手统计不会自动转移。"
        }
        guard fielders.count < 2 || fielders.contains(where: { $0.primaryPosition == .catcher }) else { return "场上阵容需要一名捕手。" }
        if let dh = designatedHitterID {
            let previousPitcher = isHomeTeam ? source.activeHomePitcherID : source.activeAwayPitcherID
            let previousDH = isHomeTeam ? source.homeDesignatedHitterID : source.awayDesignatedHitterID
            if !isPregame, !allowsTwoWayPlayer, dh == previousPitcher || pitcherID == previousDH {
                return "比赛已开始，不能再互换先发投手和 DH。"
            }
            let expectedBatters = Set(fieldingIDs).subtracting([pitcherID]).union([dh])
            guard Set(battingOrderIDs) == expectedBatters,
                  !fieldingIDs.contains(dh) || (allowsTwoWayPlayer && dh == pitcherID) else {
                return "DH 与守备身份不一致，请保留原规则下的阵容关系。"
            }
        } else if (isHomeTeam ? source.homeDesignatedHitterID : source.awayDesignatedHitterID) != nil,
                  isPregame || Set(battingOrderIDs) != Set(fieldingIDs) {
            return "取消 DH 后投手必须进入打序，请核对双方身份。"
        }
        guard let batterAnchorID, battingOrderIDs.contains(batterAnchorID) else { return "请保留当前或下一位打者的身份。" }
        if source.isTop != isHomeTeam {
            guard Set(runners.values.map(\.id)).count == runners.count,
                  runners.values.allSatisfy({ battingOrderIDs.contains($0.id) }),
                  !runners.values.contains(where: { $0.id == batterAnchorID }) else { return "打者与垒上跑者发生重复，请检查换人。" }
        }
        return nil
    }

    mutating func addBenchPlayer(_ player: Player) -> Bool {
        guard players.count < 200, !players.contains(where: { $0.id == player.id }),
              !(isHomeTeam ? source.awayTeam : source.homeTeam).players.contains(where: { $0.id == player.id }) else { return false }
        players.append(player)
        changes.append("加入本场替补：" + player.compactName)
        return true
    }

    mutating func addExtraHitter(_ id: UUID) {
        guard allowsPregameOrderChanges, player(id) != nil, !battingOrderIDs.contains(id) else { return }
        battingOrderIDs.append(id)
        changes.append("增加打者：\(player(id)?.name ?? "")")
    }
    mutating func removeExtraHitter(_ id: UUID) {
        guard allowsPregameOrderChanges, battingOrderIDs.count > 10, !fieldingIDs.contains(id) else { return }
        battingOrderIDs.removeAll { $0 == id }
        if batterAnchorID == id { batterAnchorID = battingOrderIDs.first }
        changes.append("移出打序：\(player(id)?.name ?? "")")
    }

    mutating func moveBatter(from sourceIndex: Int, to targetIndex: Int) {
        guard battingOrderIDs.indices.contains(sourceIndex), battingOrderIDs.indices.contains(targetIndex), sourceIndex != targetIndex else { return }
        let id = battingOrderIDs.remove(at: sourceIndex)
        battingOrderIDs.insert(id, at: targetIndex)
        if !changes.contains("调整棒次（当前打者不变）") { changes.append("调整棒次（当前打者不变）") }
    }

    mutating func moveBatters(from offsets: IndexSet, to destination: Int) {
        guard !offsets.isEmpty, offsets.allSatisfy({ battingOrderIDs.indices.contains($0) }),
              (0...battingOrderIDs.count).contains(destination) else { return }
        let original = battingOrderIDs
        let moved = offsets.sorted().map { original[$0] }
        for index in offsets.sorted().reversed() { battingOrderIDs.remove(at: index) }
        let target = destination - offsets.filter { $0 < destination }.count
        battingOrderIDs.insert(contentsOf: moved, at: target)
        if battingOrderIDs != original, !changes.contains("调整棒次（当前打者不变）") {
            changes.append("调整棒次（当前打者不变）")
        }
    }

    mutating func rotateIntoFielding(playerID: UUID, replacing outgoingID: UUID) {
        guard source.rulesSnapshot?.isSlowPitch == true,
              battingOrderIDs.contains(playerID), !fieldingIDs.contains(playerID),
              let incomingIndex = players.firstIndex(where: { $0.id == playerID }),
              let outgoing = player(outgoingID), fieldingIDs.contains(outgoingID) else { return }
        players[incomingIndex].primaryPosition = outgoing.primaryPosition
        fieldingIDs = fieldingIDs.map { $0 == outgoingID ? playerID : $0 }
        if pitcherID == outgoingID { pitcherID = playerID }
        changes.append("\(players[incomingIndex].name)进入守备，\(outgoing.name)暂不守备；棒次保持")
    }

    mutating func changePosition(playerID: UUID, to position: FieldPosition) {
        let allowed = source.rulesSnapshot?.positions ?? FieldPosition.allCases.filter { $0 != .free }
        guard allowed.contains(position), fieldingIDs.contains(playerID), let index = players.firstIndex(where: { $0.id == playerID }) else { return }
        let previous = players[index].primaryPosition
        let oldPitcher = pitcherID
        if let other = players.firstIndex(where: { fieldingIDs.contains($0.id) && $0.id != playerID && $0.primaryPosition == position }) {
            players[other].primaryPosition = previous
        }
        players[index].primaryPosition = position
        pitcherID = players.first { fieldingIDs.contains($0.id) && $0.primaryPosition == .pitcher }?.id
        if let dh = designatedHitterID, let oldPitcher, let pitcherID, oldPitcher != pitcherID {
            if isPregame {
                if dh == oldPitcher {
                    designatedHitterID = pitcherID
                } else {
                    battingOrderIDs = battingOrderIDs.map { $0 == pitcherID ? oldPitcher : $0 }
                    batterAnchorID = battingOrderIDs.first
                }
            } else {
                if dh != oldPitcher {
                    battingOrderIDs = battingOrderIDs.map { $0 == dh ? oldPitcher : $0 }
                    if batterAnchorID == dh { batterAnchorID = oldPitcher }
                }
                designatedHitterID = nil
                changes.append("原投手改守，取消 DH，投手进入打序")
            }
        }
        changes.append("#\(players[index].numberText) \(players[index].name) 改守\(position.fullName)")
    }

    @discardableResult
    mutating func updateProfile(playerID: UUID, chineseName: String, englishName: String, numberTexts: [String]) -> Bool {
        guard Player.validNumberTexts(numberTexts), let index = players.firstIndex(where: { $0.id == playerID }) else { return false }
        let previous = players[index]
        players[index].chineseName = chineseName.trimmingCharacters(in: .whitespacesAndNewlines)
        players[index].englishName = englishName.trimmingCharacters(in: .whitespacesAndNewlines)
        players[index].numbers = numberTexts.compactMap(Int.init)
        players[index].jerseyNumbers = numberTexts
        let updated = players[index]
        for base in Base.allCases where runners[base]?.id == playerID { runners[base] = updated }
        if previous != updated { changes.append("资料更正：\(previous.numbersText) \(previous.name) → \(updated.numbersText) \(updated.name)（已有文字保留原文）") }
        return true
    }

    @discardableResult
    mutating func replace(_ outgoingID: UUID, with incomingID: UUID, pitchingOnly: Bool = false, battingOnly: Bool = false) -> Bool {
        guard let outgoing = player(outgoingID), replacementCandidates(for: outgoingID).contains(where: { $0.id == incomingID }),
              battingOrderIDs.contains(outgoingID) || fieldingIDs.contains(outgoingID),
              let index = players.firstIndex(where: { $0.id == incomingID }) else { return false }
        let twoWay = allowsTwoWayPlayer && outgoingID == designatedHitterID && outgoingID == pitcherID
        guard !battingOnly || (!isPregame && twoWay && !pitchingOnly) else { return false }
        let keepsDH = pitchingOnly && twoWay
        if !battingOnly && fieldingIDs.contains(outgoingID) {
            players[index].primaryPosition = outgoing.primaryPosition
            fieldingIDs = fieldingIDs.map { $0 == outgoingID ? incomingID : $0 }
        }
        if !keepsDH {
            battingOrderIDs = battingOrderIDs.map { $0 == outgoingID ? incomingID : $0 }
            if batterAnchorID == outgoingID { batterAnchorID = incomingID }
            if designatedHitterID == outgoingID { designatedHitterID = incomingID }
            for base in Base.allCases where runners[base]?.id == outgoingID { runners[base] = players[index] }
            automaticRunnerIDs = automaticRunnerIDs?.map { $0 == outgoingID ? incomingID : $0 }
        }
        if !battingOnly && pitcherID == outgoingID { pitcherID = incomingID }
        let incoming = players[index]
        let detail = battingOnly ? "担任 DH，原投手继续投球" : (keepsDH ? "登板，原投手继续 DH" : "，接替本场棒次与守位")
        changes.append("#\(incoming.numberText) \(incoming.name) 替换 #\(outgoing.numberText) \(outgoing.name)" + detail)
        return true
    }
}

/// Calendar years are derived from the match date, never from the legacy season label.
enum MatchYear {
    static func id(for date: Date, timeZone: TimeZone = .current) -> String {
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = timeZone
        return String(calendar.component(.year, from: date))
    }
    static var current: String { id(for: Date()) }
}
extension StoredGame {
    var yearID: String { MatchYear.id(for: displayDate, timeZone: playedTimeZoneID.flatMap(TimeZone.init(identifier:)) ?? TimeZone(secondsFromGMT: 0)!) }
}
extension PlayerGameRecord {
    var yearID: String { MatchYear.id(for: date) }
}
