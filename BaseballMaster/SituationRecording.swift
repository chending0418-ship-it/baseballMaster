import SwiftUI

struct BattedBallFielding: Equatable, Codable {
    enum Status: String, Codable { case recorded, pending, noFielding }
    struct Participant: Equatable, Codable {
        var position: FieldPosition
        var playerID: UUID
        var name: String
        var number: String
    }
    var status: Status?
    var route: [FieldPosition] = []
    var errorPosition: FieldPosition?
    var participants: [Participant]? = nil
    var isValid: Bool {
        route.count <= 50 && (status != .recorded || !route.isEmpty)
            && (status != .noFielding || (route.isEmpty && errorPosition == nil))
    }
    mutating func touch(_ position: FieldPosition) {
        guard route.last != position, route.count < 50 else { return }
        route.append(position); status = .recorded
    }
    mutating func capture(in state: GameState) {
        participants = state.fieldingTeam.players.filter { state.fieldingPlayerIDs.contains($0.id) }.map {
            Participant(position: $0.primaryPosition, playerID: $0.id, name: $0.name, number: $0.numberText)
        }
    }
    func name(_ position: FieldPosition) -> String {
        position.fullName + (participants?.first { $0.position == position }?.name ?? "（姓名未记录）")
    }
    var description: String {
        if status == .noFielding { return "越过围墙，无人处理" }
        let numbers = route.map { String($0.rawValue) }.joined(separator: "-")
        let names = route.map(name).joined(separator: "-")
        let suffix = status == .pending ? (route.isEmpty ? "守备待补" : "，后续待补") : route.count == 1 ? "（未传球）" : ""
        return (route.isEmpty ? "" : "防守路线 \(numbers)，\(names)") + suffix
    }
}

enum BattedBallRunnerCause: String, Codable, CaseIterable, Identifiable {
    case hit, relay, error, award, tag, appeal, pending
    var id: String { rawValue }
    var title: String {
        switch self {
        case .hit: "随本次击球"
        case .relay: "趁传进垒"
        case .error: "失误进垒"
        case .award: "裁判判给"
        case .tag: "进垒被触杀"
        case .appeal: "申诉出局"
        case .pending: "待确认"
        }
    }
    var asksForFielding: Bool { [.relay, .error, .tag].contains(self) }
}
struct BattedBallRunnerDetail: Equatable, Codable, Identifiable {
    var playerID: UUID
    var cause: BattedBallRunnerCause = .hit
    var fielding: BattedBallFielding?
    var id: UUID { playerID }
}

enum SituationFieldMode: String, CaseIterable, Identifiable {
    case landing = "落点", defense = "守备／传球", error = "失误责任"
    var id: String { rawValue }
}

struct SituationFieldView: View {
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    let game: GameState
    var observation: BattedBallObservation?
    @Binding var fielding: BattedBallFielding
    var mode: SituationFieldMode
    var onPoint: ((CGPoint) -> Void)?
    private let fieldZoom: CGFloat = 1.12
    private let extraSideMargin: CGFloat = 10
    private var positions: [FieldPosition] { game.rulesSnapshot?.positions ?? FieldPosition.allCases.filter { $0 != .free } }
    var body: some View {
        GeometryReader { proxy in
            ZStack {
                BaseballFieldBackground()
                    .scaleEffect(fieldZoom)
                    .frame(width: proxy.size.width, height: proxy.size.height)
                    .padding(.horizontal, extraSideMargin)
                    .clipShape(RoundedRectangle(cornerRadius: 15))
                    .padding(.horizontal, -extraSideMargin)
                if mode == .landing, let onPoint {
                    Color.clear.frame(width: proxy.size.width + 2 * extraSideMargin, height: proxy.size.height).contentShape(Rectangle()).gesture(SpatialTapGesture().onEnded { value in
                        let local = CGPoint(x: value.location.x - extraSideMargin, y: value.location.y)
                        let point = fieldPoint(local, in: proxy.size, scale: 1 / fieldZoom)
                        onPoint(BaseballFieldLayout.contactCoordinate(at: point, in: proxy.size))
                    }).accessibilityLabel("在球场点选击球落点").accessibilityIdentifier("contact-field")
                        .frame(width: proxy.size.width, height: proxy.size.height)
                }
                Path { path in
                    for (a, b) in zip(fielding.route, fielding.route.dropFirst()) {
                        let start = scaled(a, proxy.size), end = scaled(b, proxy.size)
                        let dx = end.x - start.x, dy = end.y - start.y, length = hypot(dx, dy)
                        guard length > 1 else { continue }
                        let ux = dx / length, uy = dy / length, inset = min(27, length / 3)
                        let tip = CGPoint(x: end.x - ux * inset, y: end.y - uy * inset)
                        path.move(to: CGPoint(x: start.x + ux * inset, y: start.y + uy * inset)); path.addLine(to: tip)
                        path.move(to: CGPoint(x: tip.x - ux * 8 - uy * 4, y: tip.y - uy * 8 + ux * 4)); path.addLine(to: tip)
                        path.addLine(to: CGPoint(x: tip.x - ux * 8 + uy * 4, y: tip.y - uy * 8 - ux * 4))
                    }
                }.stroke(Color(red: 1, green: 0.89, blue: 0.60), style: StrokeStyle(lineWidth: 2.5, lineCap: .round)).allowsHitTesting(false)
                if mode != .landing {
                    ForEach(positions) { position in
                        let player = game.fieldingTeam.players.first { game.fieldingPlayerIDs.contains($0.id) && $0.primaryPosition == position }
                        let selected = mode == .error ? fielding.errorPosition == position : fielding.route.contains(position)
                        Button {
                            if mode == .error { fielding.errorPosition = position }
                            else { fielding.touch(position) }
                        } label: {
                            VStack(spacing: 1) {
                                Text(player?.name ?? "未记录").font(.system(size: 10, weight: .bold)).lineLimit(1).minimumScaleFactor(0.7)
                                Text("#\(player?.numberText ?? "—")").font(.system(size: 9, weight: .bold))
                            }.foregroundStyle(selected ? Color(red: 0.30, green: 0.23, blue: 0.07) : Color(red: 0.13, green: 0.26, blue: 0.21))
                                .frame(width: 60, height: 44)
                                .background(selected ? Color(red: 1, green: 0.86, blue: 0.49) : Color(red: 1, green: 0.99, blue: 0.94), in: RoundedRectangle(cornerRadius: 12))
                                .overlay(RoundedRectangle(cornerRadius: 12).stroke(.white.opacity(0.7), lineWidth: 1))
                                .shadow(color: .black.opacity(0.16), radius: 3, y: 2)
                                .overlay(alignment: .topTrailing) {
                                    if fielding.errorPosition == position { Text("E").font(.caption2.bold()).foregroundStyle(BMTheme.red) }
                                }
                        }.buttonStyle(.plain).disabled(player == nil).position(scaled(position, proxy.size))
                            .accessibilityIdentifier("situation-fielder-\(position.rawValue)")
                            .accessibilityLabel((mode == .error ? "失误责任人，" : "处理球，") + position.fullName + (player?.name ?? "姓名未记录"))
                    }
                }
                VStack {
                    Spacer()
                    HStack {
                        Text(mode == .landing ? "点选落点" : mode == .error ? "点选失误责任人" : fielding.route.isEmpty ? "点第一位处理球的人" : "继续点传球对象")
                            .font(.system(size: 10, weight: .medium))
                            .foregroundStyle(Color(red: 104/255, green: 79/255, blue: 44/255))
                            .padding(6).background(Color(red: 249/255, green: 239/255, blue: 218/255).opacity(0.92), in: RoundedRectangle(cornerRadius: 6))
                        Spacer()
                    }
                }.padding(9).allowsHitTesting(false)
                if let point = observation?.illustration {
                    Circle().fill(Color(red: 1, green: 0.82, blue: 0.29))
                        .overlay(Circle().stroke(.white, lineWidth: 3))
                        .frame(width: 17, height: 17)
                        .background(Circle().fill(Color.yellow.opacity(0.3)).padding(-6))
                        .position(fieldPoint(BaseballFieldLayout.contactPoint(point, in: proxy.size), in: proxy.size, scale: fieldZoom))
                        .allowsHitTesting(false)
                }
            }.clipShape(RoundedRectangle(cornerRadius: 15).inset(by: -extraSideMargin))
        }
        .frame(height: horizontalSizeClass == .regular
               ? (game.rulesSnapshot?.isSlowPitch == true ? 400 : 360)
               : (game.rulesSnapshot?.isSlowPitch == true ? 330 : 260))
        .frame(maxWidth: 640)
        .frame(maxWidth: .infinity)
    }
    // Store contact on the original diamond so scoring, replay and exports use the same coordinates.
    private func fieldPoint(_ point: CGPoint, in size: CGSize, scale: CGFloat) -> CGPoint {
        CGPoint(x: size.width / 2 + (point.x - size.width / 2) * scale,
                y: size.height / 2 + (point.y - size.height / 2) * scale)
    }

    private func scaled(_ position: FieldPosition, _ size: CGSize) -> CGPoint {
        var point = BaseballFieldLayout.fielderPosition(position, in: size)
        switch position {
        case .firstBase: point.x -= 16
        case .thirdBase: point.x += 16
        case .catcher: point.y = min(point.y, size.height - 26)
        default: break
        }
        return point
    }
}

/// Native implementation of recording/demoReview V4. One field collects contact and touches.
struct SituationPlayFlowSheet: View {
    @EnvironmentObject private var store: GameStore
    @Environment(\.dismiss) private var dismiss
    let illegalPitch: Bool
    var initial: SituationExistingPlay? = nil
    var onSave: ((PlayOutcome, DefensivePlay?, [RunnerDecision], Bool?, BattedBallObservation) -> Bool)? = nil
    var onAmend: ((PlayOutcome, DefensivePlay?, [RunnerDecision], Bool?, BattedBallObservation, [PlayAction], PlayRuling?) -> Bool)? = nil
    var embedded = false
    var onClose: (() -> Void)? = nil
    var voiceReview = false
    @State private var initialized = false
    @State private var sourceGame: GameState?
    @State private var sourceGameID: UUID?
    @State private var sourcePracticeID: UUID?
    private enum Stage: Hashable { case entry, catalog, process, processResult, contact, review, timing }
    @State private var stage: Stage = .entry
    @State private var catalogReturnStage: Stage = .entry
    @State private var resultReturnStage: Stage = .entry
    @State private var outcome = PlayOutcome.single
    @State private var observation = BattedBallObservation()
    @State private var selectedType: BattedBallType?
    @State private var fielding = BattedBallFielding()
    @State private var fieldMode = SituationFieldMode.landing
    @State private var decisions: [RunnerDecision] = []
    @State private var followUps: [PlayAction] = []
    @State private var playRuling: PlayRuling?
    @State private var runnerDetails: [BattedBallRunnerDetail] = []
    @State private var selectedRunner: UUID?
    @State private var showsRunnerPreview = false
    @State private var extraRunner: UUID?
    @State private var contactReturnToReview = false
    @State private var search = ""
    @State private var issue: String?
    @State private var timing: Bool?

    private var common: [PlayOutcome] { [.single, .double, .flyOut, .groundOut, .error, .doublePlay] }
    private var requiresReview: Bool {
        store.hasRunners || [.error, .fieldersChoice, .runnerTagOut, .infieldFly, .pending, .pendingOut, .other].contains(outcome)
    }
    private var permitsFollowUps: Bool {
        !illegalPitch && !voiceReview && [.single, .double, .triple].contains(outcome)
            && playRuling?.battingDecision?.replacesDefense != true
            && !runnerDetails.contains { $0.cause == .error || $0.fielding?.errorPosition != nil }
    }
    private var finalDecisions: [RunnerDecision] { PlayAction.finalDecisions(decisions, followUps: followUps) }
    private var reviewDefense: DefensivePlay? {
        var contact = observation
        contact.fielding = fielding
        contact.runnerDetails = runnerDetails
        return situationDefensivePlay(outcome: outcome, observation: contact, decisions: decisions)
    }
    private var awarded: [RunnerDecision] {
        playRuling?.awarded(finalDecisions) ?? finalDecisions
    }
    private var followUpIssue: String? {
        PlayAction.validationError(followUps, initial: decisions, outs: store.game.outs,
                                   fielders: store.activeFielders, outcome: outcome)
    }
    private var fieldIssue: String? {
        if selectedType == nil { return "请选择球型" }
        if outcome == .sacrificeBunt && selectedType != .bunt { return "牺牲触击请将球型选为触击。" }
        if outcome == .sacrificeFly && !(selectedType.map { [BattedBallType.fly, .line, .popup].contains($0) } ?? false) { return "牺牲高飞请核对高飞、平飞或内野小飞球型。" }
        if !observation.hasLocation { return "请在球场点选落点，或选择大致区域" }
        if fielding.status == nil { return "请点第一位处理球的守备员，再按传球顺序继续点选" }
        if !fielding.isValid { return "请核对守备路线" }
        if fielding.status == .noFielding && outcome != .homeRun { return "只有越过围墙的本垒打可选择无人处理" }
        if outcome == .error && fielding.errorPosition == nil && fielding.status != .pending { return "请在同一球场点选失误责任人" }
        return nil
    }
    var body: some View {
        Group {
            if embedded {
                VStack(spacing: 0) {
                    HStack(spacing: 12) {
                        if stage != .entry && !(voiceReview && stage == .contact) { Button("返回") { goBack() } }
                        Text(title).font(.headline)
                        Spacer(minLength: 0)
                        if stage == .entry {
                            Button("全部击球") { catalogReturnStage = .entry; stage = .catalog }
                                .accessibilityIdentifier("all-batted-outcomes")
                        }
                        Button(action: close) { Image(systemName: "xmark") }
                            .frame(width: 44, height: 44)
                            .accessibilityLabel("取消本球").accessibilityIdentifier("cancel-situation-play")
                    }
                    .padding(.horizontal, 16)
                    Divider()
                    flowContent
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("docked-situation-editor")
            } else {
                NavigationStack {
                    flowContent
                        .gameActionErrorAlert(store)
                        .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) {
                                if stage != .entry && !(voiceReview && stage == .contact) { Button("返回") { goBack() } }
                            }
                            ToolbarItem(placement: .confirmationAction) {
                                if stage == .entry {
                                    Button("全部击球") { catalogReturnStage = .entry; stage = .catalog }
                                        .accessibilityIdentifier("all-batted-outcomes")
                                }
                                Button(action: close) { Image(systemName: "xmark") }
                                    .accessibilityLabel("取消本球").accessibilityIdentifier("cancel-situation-play")
                            }
                        }
                }
            }
        }
    }

    private func close() {
        if let onClose { onClose() } else { dismiss() }
    }

    private var flowContent: some View {
        Group {
            if embedded {
                // The workbench owns scrolling. Let the complete recording flow
                // expand naturally instead of clipping its field in another viewport.
                VStack(spacing: 0) {
                    flowSections
                    footer
                }
            } else {
                ScrollView { flowSections }
                    .id(stage)
                    .safeAreaInset(edge: .bottom) { footer }
            }
        }.bmScreenBackground()
            .onAppear {
                guard !initialized else { return }; initialized = true
                sourceGame = store.game
                sourceGameID = store.activeGameID
                sourcePracticeID = store.transientCorrectionID
                if let initial {
                    outcome = initial.outcome; observation = initial.observation
                    selectedType = voiceReview && initial.observation.type == .unknown ? nil : initial.observation.type
                    fielding = initial.observation.fielding ?? (voiceReview ? BattedBallFielding() : BattedBallFielding(status: .pending))
                    decisions = initial.decisions
                    followUps = initial.followUps
                    playRuling = initial.playRuling
                    runnerDetails = decisions.map { decision in
                        initial.observation.runnerDetails?.first { $0.playerID == decision.id }
                            ?? BattedBallRunnerDetail(playerID: decision.id)
                    }
                    selectedRunner = decisions.first { $0.origin == .batter }?.id ?? decisions.first?.id
                    timing = initial.timing
                    stage = voiceReview ? .contact : .review
                }
            }
            .sheet(item: Binding(get: { extraRunner.map(RunnerRouteSelection.init) }, set: { extraRunner = $0?.id })) { selection in
                extraRouteSheet(selection.id)
            }
    }

    private var flowSections: some View {
        VStack(alignment: .leading, spacing: 14) {
                if [.entry, .catalog, .process, .processResult].contains(stage) { context }
                switch stage {
                case .entry: entry
                case .catalog: catalog
                case .process: typeGrid(isProcess: true)
                case .processResult:
                    outcomeGrid(processOutcomes.filter { $0 != .other })
                    Button("其他结果／全部结果") { catalogReturnStage = .processResult; stage = .catalog }.buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("process-all-outcomes")
                    Button("结果待确认") { choose(.other) }.buttonStyle(SecondaryButtonStyle())
                case .contact:
                    if voiceReview && !observation.hasLocation {
                        Label("转写未包含落点，请点选球场或选择大致区域。", systemImage: "location.circle")
                            .font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                            .accessibilityIdentifier("voice-landing-required")
                    }
                    contact
                case .review: review
                case .timing: timingOptions
                }
                if let issue { Text(issue).font(.callout).foregroundStyle(BMTheme.red).accessibilityIdentifier("situation-issue") }
        }.padding(16)
    }
    private var title: String {
        switch stage {
        case .entry: "记录击球"
        case .catalog: "全部击球"
        case .process: "是什么球？"
        case .processResult: "\(selectedType?.title ?? "击球") · 结果"
        case .contact: outcome.rawValue
        case .review: "核对本球"
        case .timing: "第三出局，核对得分"
        }
    }
    private var context: some View {
        Text("第 \(store.game.inning) 局\(store.game.isTop ? "上" : "下") · \(store.game.outs) 出局 · 打者 \(store.currentBatter.compactName)")
            .font(.caption).foregroundStyle(BMTheme.secondaryText)
    }
    private var entry: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("球型、落点、守备 · 在同一个球场记录").font(.subheadline.bold())
            outcomeGrid(common)
            Button { stage = .process } label: { Label("按击球过程记录", systemImage: "arrow.right") }
                .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("situation-by-process")
            Button("结果待确认") { choose(.other) }.buttonStyle(SecondaryButtonStyle())
            Text("点落点，再点守备员；有跑者时统一核对。")
                .font(.caption).foregroundStyle(BMTheme.secondaryText)
        }
    }
    private var catalog: some View {
        VStack(spacing: 14) {
            TextField("搜索：牺牲、野手选择、待确认…", text: $search).textFieldStyle(.roundedBorder)
            ForEach(Array(catalogGroups.enumerated()), id: \.offset) { _, group in
                let values = group.1.filter { search.isEmpty || $0.rawValue.contains(search) }
                if !values.isEmpty { Text(group.0).font(.headline).frame(maxWidth: .infinity, alignment: .leading); outcomeGrid(values) }
            }
            if !search.isEmpty && !PlayOutcome.allCases.contains(where: { $0.rawValue.contains(search) }) { Text("没有匹配结果，请试试失误或接杀。") }
        }
    }
    private var catalogGroups: [(String, [PlayOutcome])] {
        [("安打", [.single, .double, .triple, .homeRun]),
         ("接杀与出局", [.groundOut, .flyOut, .lineOut, .foulFlyOut, .infieldFly]),
         ("战术与多人出局", [.sacrificeBunt, .sacrificeFly, .doublePlay, .triplePlay]),
         ("其他结果", [.error, .fieldersChoice, .runnerTagOut]),
         ("待确认", [.pendingOut, .pending, .other])]
    }
    private var processOutcomes: [PlayOutcome] {
        switch selectedType {
        case .ground, .hardGround: [.single, .groundOut, .error, .fieldersChoice, .doublePlay, .other]
        case .bunt: [.sacrificeBunt, .single, .groundOut, .error, .fieldersChoice, .other]
        case .line: [.single, .lineOut, .double, .error, .other]
        default: [.single, .flyOut, .double, .sacrificeFly, .foulFlyOut, .error, .other]
        }
    }
    private func outcomeGrid(_ values: [PlayOutcome]) -> some View {
        LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 10) {
            ForEach(values) { result in
                VStack(alignment: .leading, spacing: 4) {
                    Button(result == .flyOut ? "高飞接杀" : result == .error ? "守备失误" : result == .other ? "结果待确认" : result.rawValue) { choose(result) }
                        .buttonStyle(SecondaryButtonStyle(color: result.isHit ? BMTheme.green : BMTheme.navy))
                        .disabled(!available(result)).accessibilityIdentifier("quick-outcome-\(result.notation)")
                        .accessibilityHint(unavailableReason(result) ?? "")
                    if let reason = unavailableReason(result) {
                        Text(reason).font(.caption).foregroundStyle(BMTheme.secondaryText)
                            .accessibilityIdentifier("outcome-unavailable-\(result.notation)")
                    }
                }
            }
        }
    }
    private func available(_ result: PlayOutcome) -> Bool { unavailableReason(result) == nil }
    private func unavailableReason(_ result: PlayOutcome) -> String? {
        switch result {
        case .doublePlay:
            return store.game.outs >= 2 ? "已有两出局，不能记录双杀。" : !store.hasRunners ? "双杀需要垒上有跑者。" : nil
        case .triplePlay:
            return store.game.outs != 0 ? "三杀需要零出局。" : store.game.baseRunners.count < 2 ? "三杀需要至少两名跑者。" : nil
        case .sacrificeBunt:
            if store.isSlowPitch { return "慢垒不允许触击。" }
            return store.game.outs >= 2 ? "牺牲触击需要少于两出局。" : !store.hasRunners ? "牺牲触击需要垒上有跑者。" : nil
        case .sacrificeFly:
            return store.game.outs >= 2 ? "牺牲高飞需要少于两出局。" : store.game.baseRunners[.third] == nil && store.game.baseRunners[.second] == nil ? "牺牲高飞需要二垒或三垒有跑者。" : nil
        case .infieldFly:
            return store.game.outs >= 2 ? "内野高飞必死需要少于两出局。" : store.game.baseRunners[.first] == nil || store.game.baseRunners[.second] == nil ? "需一、二垒均有跑者。" : nil
        default: return nil
        }
    }
    private func typeGrid(isProcess: Bool = false) -> some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 7), count: 3), spacing: 7) {
            ForEach(BattedBallType.allCases) { type in
                Button(type.title) {
                    selectedType = type; observation.type = type
                    if isProcess { stage = .processResult }
                }.buttonStyle(SecondaryButtonStyle(color: selectedType == type ? BMTheme.orange : BMTheme.green))
                    .disabled(type == .bunt && store.isSlowPitch).accessibilityIdentifier("contact-type-\(type.rawValue)")
                    .accessibilityValue(selectedType == type ? "已选择" : "未选择")
            }
        }
    }
    private var contact: some View {
        VStack(alignment: .leading, spacing: 10) {
            typeGrid()
            Picker("球场记录内容", selection: $fieldMode) {
                ForEach(SituationFieldMode.allCases.filter { $0 != .error || outcome == .error }) { Text($0.rawValue).tag($0) }
            }.pickerStyle(.segmented).accessibilityIdentifier("situation-field-mode")
            SituationFieldView(game: store.game, observation: observation, fielding: $fielding, mode: fieldMode) { point in
                observation.selectPoint(point); fieldMode = .defense
            }
            routeStrip
            Text((fieldMode == .landing ? "点选落点" : fieldMode == .error ? "点选失误责任人" : fielding.route.isEmpty ? "点第一位处理球的人" : "继续点传球对象") + " · " + observation.summary)
                .font(.caption).accessibilityIdentifier("contact-summary")
            if fielding.status == .recorded { Text(fielding.route.map { String($0.rawValue) }.joined(separator: " → ") + (fielding.route.count == 1 ? " · 处理后未传球" : ""))
                .font(.caption.bold()).accessibilityIdentifier("situation-route") }
            if fielding.status == .pending { Text(fielding.route.isEmpty ? "守备待补" : "已记部分路线，后续待补").font(.caption).foregroundStyle(BMTheme.orange) }
            if let position = fielding.errorPosition { Text("失误责任：" + position.fullName + (fielder(position)?.name ?? "姓名未记录")).font(.caption).foregroundStyle(BMTheme.red) }
            DisclosureGroup("区域选择／其他处理") {
                LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 7) {
                    ForEach(BattedBallRegion.allCases) { region in
                        Button(region.title) { observation.selectRegion(region); fieldMode = .defense }
                            .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("contact-region-\(region.rawValue)")
                    }
                }
                if outcome == .homeRun {
                    Button("越过围墙，无人处理") { fielding.route = []; fielding.status = .noFielding }
                        .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("situation-no-fielding")
                }
                Button("没看清守备，明确标记待补") { fielding.status = .pending }
                    .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("situation-fielding-pending")
                Button("清空守备路线，重新记录") { fielding.route = []; fielding.status = nil }
                    .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("situation-clear-route")
            }.font(.caption)
        }
    }
    private var routeStrip: some View {
        HStack {
            if fielding.route.isEmpty {
                if [.groundOut, .doublePlay].contains(outcome) {
                    ForEach(outcome == .groundOut ? [[6,3],[4,3],[5,3]] : [[6,4,3],[4,6,3],[5,4,3]], id: \.self) { numbers in
                        Button(numbers.map(String.init).joined(separator: "-")) {
                            fielding.route = numbers.compactMap(FieldPosition.init(rawValue:)); fielding.status = .recorded; fieldMode = .defense
                        }.font(.caption.bold()).accessibilityIdentifier("situation-route-" + numbers.map(String.init).joined(separator: "-"))
                    }
                } else { Text("按实际传接顺序点选守备员").font(.caption) }
            } else {
                ScrollView(.horizontal) {
                    Text(fielding.route.enumerated().map { "\($0.offset + 1). \(fielder($0.element)?.name ?? $0.element.shortName)" }.joined(separator: " → "))
                        .font(.caption.bold()).fixedSize()
                }
            }
            Spacer(minLength: 0)
            Button { _ = fielding.route.popLast(); if fielding.route.isEmpty { fielding.status = nil } } label: { Image(systemName: "arrow.uturn.backward") }
                .frame(width: 44, height: 44).disabled(fielding.route.isEmpty).accessibilityLabel("撤回最后一位守备员").accessibilityIdentifier("situation-undo-route")
        }
    }
    @ViewBuilder private var footer: some View {
        if stage == .contact {
            VStack(spacing: 6) {
                if let fieldIssue { Text(fieldIssue).font(.caption).foregroundStyle(BMTheme.secondaryText) }
                if permitsFollowUps && !requiresReview && !contactReturnToReview && initial == nil {
                    HStack {
                        Button("因失误继续进垒") { beginContinuation(.fieldingError) }
                            .accessibilityIdentifier("add-follow-up")
                        Spacer(minLength: 8)
                        Button("借传进垒或抢垒出局") { beginContinuation(.relay) }
                            .accessibilityIdentifier("add-relay")
                    }
                    .font(.subheadline.weight(.semibold))
                    .frame(minHeight: 44)
                    .disabled(fieldIssue != nil)
                }
                if !requiresReview && !contactReturnToReview && initial == nil && !illegalPitch && !voiceReview
                    && !store.isCoachPitch && !store.isSlowPitch {
                    Button("核对传接或判罚") {
                        fielding.capture(in: store.game)
                        stage = .review
                    }.disabled(fieldIssue != nil).accessibilityIdentifier("situation-review-ruling")
                }
                Button(contactReturnToReview ? "完成修改" : requiresReview ? "下一步 · 核对跑者" : "完成本球") { finishContact() }
                    .buttonStyle(PrimaryButtonStyle()).disabled(fieldIssue != nil).accessibilityIdentifier("finish-situation-field")
            }.padding(12).background(BMTheme.surface)
        } else if stage == .review {
            VStack(spacing: 6) {
                Text(previewText).font(.caption.bold())
                if let followUpIssue { Text(followUpIssue).font(.footnote).foregroundStyle(BMTheme.orange) }
                let hasCollision = followUpIssue != nil || !RunnerBaseLayout(decisions: finalDecisions).conflictingBases.isEmpty
                Button(initial == nil ? "确认本球" : "保存本球修改") { submit() }
                    .buttonStyle(PrimaryButtonStyle())
                    .disabled(hasCollision)
                    .opacity(hasCollision ? 0.45 : 1)
                    .accessibilityIdentifier("confirm-situation-play")
            }.padding(12).background(BMTheme.surface)
        }
    }
    private var review: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .firstTextBaseline) {
                Text("\(outcome.rawValue) · \(observation.type.title)").font(.subheadline.weight(.semibold))
                Spacer(minLength: 8)
                Button("修改球场记录") {
                    contactReturnToReview = true
                    fieldMode = .defense
                    stage = .contact
                }
                .font(.subheadline)
                .frame(minHeight: 44)
                .accessibilityIdentifier("edit-situation-field")
            }
            RunnerBoardModePicker(showsPreview: $showsRunnerPreview)
            RunnerBoardOverview(decisions: showsRunnerPreview ? awarded : finalDecisions, selectedRunnerID: $selectedRunner,
                                showsPreview: showsRunnerPreview)

            if !showsRunnerPreview, followUps.isEmpty, let selectedRunner,
               let index = decisions.firstIndex(where: { $0.id == selectedRunner }) {
                runnerEditor(index)
                    .id(selectedRunner)
            }

            if permitsFollowUps {
                FollowUpEditor(decisions: $decisions, followUps: $followUps, fielders: store.activeFielders,
                               outcome: outcome, suggestedFielder: fielding.route.last, selectedRunner: selectedRunner)
                    .onChange(of: followUps) { _ in timing = nil; issue = nil }
            }
            if !illegalPitch && !voiceReview {
                BattingRulingEditor(game: store.game, outcome: outcome, decisions: $decisions, playRuling: $playRuling,
                                    followUps: followUps, defense: reviewDefense)
                    .onChange(of: playRuling) { _ in timing = nil; issue = nil }
            }
            Text(fielding.description).font(.caption).accessibilityIdentifier("situation-defense-description")
            if let position = fielding.errorPosition { Text("失误责任：" + fielding.name(position)).font(.caption).foregroundStyle(BMTheme.red).accessibilityIdentifier("situation-error-responsibility") }
            Text("落点：\(observation.summary)").font(.caption).foregroundStyle(BMTheme.secondaryText)
        }
    }

    private func runnerEditor(_ index: Int) -> some View {
        let decision = decisions[index]
        return BMCard {
            VStack(alignment: .leading, spacing: 12) {
                RunnerEditorHeading(decision: decision)
                    .accessibilityIdentifier("runner-focused-player")
                RunnerDestinationGrid(decision: decision, destinations: store.availableDestinations(for: decision),
                                      identifierPrefix: "situation-destination-\(index)-") { destination in
                    guard decisions[index].destination != destination else { return }
                    decisions[index].destination = destination
                    timing = nil
                    issue = nil
                    if !decisions[index].hasActualMovement {
                        runnerDetails[index].cause = .hit
                        runnerDetails[index].fielding = nil
                    }
                    if destination == .out && runnerDetails[index].cause == .hit { runnerDetails[index].cause = .tag }
                    if destination != .out && [.tag, .appeal].contains(runnerDetails[index].cause) {
                        runnerDetails[index].cause = .hit
                    }
                }
                Picker("变化原因", selection: $runnerDetails[index].cause) {
                    ForEach(BattedBallRunnerCause.allCases.filter { decision.destination == .out ? [.hit, .tag, .appeal, .pending].contains($0) : ![.tag, .appeal].contains($0) }) { Text($0.title).tag($0) }
                }.accessibilityIdentifier("situation-cause-\(index)")
                if runnerDetails[index].cause.asksForFielding {
                    Button("补充跑垒处理" + (runnerDetails[index].fielding?.route.isEmpty == false ? " · 已记录" : "")) { extraRunner = decision.id }
                        .font(.caption.bold()).accessibilityIdentifier("situation-extra-route-\(index)")
                }
            }
        }
    }
    private var previewText: String {
        let decisions = awarded
        let outs = decisions.filter { $0.destination == .out }.count
        let batterThirdOut = playRuling?.thirdDecision == nil && followUps.isEmpty && store.game.outs == 2
            && decisions.contains { $0.origin == .batter && $0.destination == .out }
        let canceled = timing == false || batterThirdOut || playRuling?.thirdDecision?.cancelsAll == true
            || BattingRuling.batterRetirementEndsHalf(game: store.game, outcome: outcome, decisions: decisions)
        var runs = canceled ? 0 : decisions.filter {
            $0.destination == .score && (timing == nil || $0.scoredBeforeThirdOut != false)
                && $0.originNumber > (playRuling?.appealOrigin ?? -1)
        }.count
        if outcome.isHit, let needed = BattingRuling.winningRunNumber(game: store.game),
           outcome != .homeRun || (playRuling?.walkOffBases ?? 4) != 4 { runs = min(runs, needed) }
        let bases: [Base] = decisions.compactMap { decision in
            if case .base(let base) = decision.destination { return base }
            if decision.destination == .hold, case .base(let base) = decision.origin { return base }
            return nil
        }
        let baseText = store.game.outs + outs >= 3 || bases.isEmpty ? "垒上无人" : bases.sorted { $0.rawValue < $1.rawValue }.map(\.title).joined(separator: "、") + "有人"
        return "记录后：\(store.game.awayScore + (store.game.isTop ? runs : 0)) : \(store.game.homeScore + (store.game.isTop ? 0 : runs)) · \(min(3, store.game.outs + outs)) 出局 · " + baseText
    }
    // The editing board starts with the batter. Confirm timing from the
    // lead runner, without reordering the board or its associated details.
    private var timingOrder: [RunnerDecision] {
        finalDecisions.sorted { $0.originNumber > $1.originNumber }
    }
    private func confirmTiming(_ counts: Bool, first: Int? = nil) {
        decisions = RunnerDecision.timed(decisions, final: timingOrder, first: first)
        timing = counts
        stage = .review
    }

    private var timingOptions: some View {
        VStack(spacing: 12) {
            Text("本球同时有第三出局和回本垒，请按实际出局性质与先后核对。")
            Button("第三出局为封杀／打者到一垒前出局 · 不计分") { confirmTiming(false) }.buttonStyle(SecondaryButtonStyle())
            Button("其他触杀，得分在先 · 计分") { confirmTiming(true) }.buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("situation-run-before-out")
            PartialRunChoices(final: timingOrder) { confirmTiming(true, first: $0) }
            Button("第三出局在先 · 不计分") { confirmTiming(false) }.buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("situation-out-before-run")
        }
    }
    private func extraRouteSheet(_ id: UUID) -> some View {
        let index = runnerDetails.firstIndex { $0.playerID == id }!
        let binding = Binding(get: { runnerDetails[index].fielding ?? BattedBallFielding() }, set: { runnerDetails[index].fielding = $0 })
        return NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text(decisions[index].player.compactName + " · " + runnerDetails[index].cause.title).font(.headline)
                    if !fielding.route.isEmpty {
                        Button("沿用本球路线：" + fielding.route.map { String($0.rawValue) }.joined(separator: "-")) { runnerDetails[index].fielding = fielding; extraRunner = nil }
                            .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("situation-reuse-route")
                    }
                    SituationFieldView(game: store.game, fielding: binding, mode: .defense)
                    Text(binding.wrappedValue.route.map { String($0.rawValue) }.joined(separator: " → ")).font(.headline)
                    Button("撤回最后一人") { var value = binding.wrappedValue; _ = value.route.popLast(); value.status = value.route.isEmpty ? nil : .recorded; binding.wrappedValue = value }
                    if runnerDetails[index].cause == .error {
                        Picker("失误责任人", selection: Binding(get: { binding.wrappedValue.errorPosition }, set: { binding.wrappedValue.errorPosition = $0 })) {
                            Text("待补").tag(nil as FieldPosition?)
                            ForEach(store.availableFieldPositions) { Text($0.fullName + (fielder($0)?.name ?? "")).tag(Optional($0)) }
                        }
                    }
                    Button("没看清处理，标记待补") { binding.wrappedValue.status = .pending; extraRunner = nil }
                    Text("本次跑垒处理独立保存，不改变原本的安打结果。")
                        .font(.caption).foregroundStyle(BMTheme.secondaryText)
                }.padding(16)
            }.navigationTitle("补充跑垒处理").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("返回") { extraRunner = nil } }
                    ToolbarItem(placement: .confirmationAction) { Button("完成路线") { extraRunner = nil }.disabled(binding.wrappedValue.route.isEmpty) }
                }
        }
    }
    private func fielder(_ position: FieldPosition) -> Player? {
        store.game.fieldingTeam.players.first { store.game.fieldingPlayerIDs.contains($0.id) && $0.primaryPosition == position }
    }
    private func choose(_ result: PlayOutcome) {
        guard available(result) else { issue = unavailableReason(result); return }
        resultReturnStage = stage
        if result == .sacrificeBunt { selectedType = .bunt }
        if result == .sacrificeFly { selectedType = .fly }
        outcome = result; fielding = BattedBallFielding(); observation = BattedBallObservation(type: selectedType ?? .unknown)
        if selectedType == nil {
            selectedType = result == .groundOut ? .ground : [.flyOut, .sacrificeFly].contains(result) ? .fly : result == .lineOut ? .line : result == .sacrificeBunt ? .bunt : nil
            observation.type = selectedType ?? .unknown
        }
        followUps = []
        playRuling = nil
        let suggested = store.suggestedRunnerDecisions(for: result)
        decisions = suggested.sorted { a, b in
            func order(_ item: RunnerDecision) -> Int { if case .base(let base) = item.origin { return base.rawValue }; return 0 }
            return order(a) < order(b)
        }
        runnerDetails = decisions.map { BattedBallRunnerDetail(playerID: $0.player.id) }
        selectedRunner = decisions.first { $0.origin == .batter }?.id ?? decisions.first?.id
        showsRunnerPreview = false
        timing = nil; fieldMode = .landing; stage = .contact; issue = nil; contactReturnToReview = false
    }
    private func beginContinuation(_ kind: ActionKind) {
        guard fieldIssue == nil, let batter = decisions.first(where: { $0.origin == .batter }) else { return }
        let from = batter.arrivalNumber
        let route = kind == .relay ? Array(fielding.route.suffix(1)).map(\.rawValue) : []
        followUps = [PlayAction(kind: kind, legs: [AdvanceLeg(origin: 0, from: from, to: from + 1)], route: route)]
        fielding.capture(in: store.game)
        stage = .review
    }
    private func finishContact() {
        guard fieldIssue == nil else { issue = fieldIssue; return }
        fielding.capture(in: store.game)
        if initial != nil || contactReturnToReview || requiresReview { stage = .review; contactReturnToReview = false }
        else { submit() }
    }
    private func submit() {
        guard sourceGame == store.game, sourceGameID == store.activeGameID,
              sourcePracticeID == store.transientCorrectionID else {
            store.actionErrorMessage = "比赛局面已变化，本球草稿未写入。请按当前局面重新记录。"
            close()
            return
        }
        guard fieldIssue == nil else { issue = fieldIssue; stage = .contact; return }
        let outs = decisions.filter { $0.destination == .out }.count
        if outcome == .doublePlay && outs != 2 || outcome == .triplePlay && outs != 3 { issue = "请明确本次\(outcome.rawValue)的实际出局者"; stage = .review; return }
        let fallback = followUps.isEmpty ? store.situationNeedsTimingDecision(outcome, decisions: decisions)
            : store.followUpNeedsTiming(finalDecisions)
        let needsTiming = store.battingNeedsTiming(outcome, decisions: finalDecisions, playRuling: playRuling, fallback: fallback)
        if needsTiming && timing == nil { stage = .timing; return }
        for index in runnerDetails.indices {
            if runnerDetails[index].cause.asksForFielding, decisions[index].destination != .hold,
               runnerDetails[index].fielding?.status == nil {
                issue = "请补充\(decisions[index].player.name)的跑垒处理，或明确标记待补"
                stage = .review
                showsRunnerPreview = false
                selectedRunner = decisions[index].id
                return
            }
            runnerDetails[index].fielding?.capture(in: store.game)
        }
        fielding.capture(in: store.game); observation.fielding = fielding; observation.runnerDetails = runnerDetails
        let defense = situationDefensivePlay(outcome: outcome, observation: observation, decisions: decisions)
        if let onAmend {
            if onAmend(outcome, defense, decisions, timing, observation, followUps, playRuling) { close() }
            else { issue = "修改未保存，请核对比赛是否已变化。" }
            return
        }
        if let onSave {
            if onSave(outcome, defense, decisions, timing, observation) { close() }
            else { issue = "修改未保存，请核对比赛是否已变化。" }
            return
        }
        let result = illegalPitch
            ? store.recordIllegalPitch(nil, wasThrown: true, outcome: outcome, defensivePlay: defense, decisions: decisions, timingRunCounts: timing, observation: observation)
            : store.applyPlay(outcome, defensivePlay: defense, decisions: decisions, timingRunCounts: timing, observation: observation, followUps: followUps, playRuling: playRuling)
        if result { close() }
    }
    private func goBack() {
        issue = nil
        switch stage {
        case .entry: break
        case .catalog: stage = catalogReturnStage
        case .process: stage = .entry
        case .processResult: stage = .process
        case .contact: stage = contactReturnToReview ? .review : resultReturnStage
        case .review: contactReturnToReview = false; stage = voiceReview ? .contact : .entry
        case .timing: stage = .review
        }
    }
}

private struct RunnerRouteSelection: Identifiable { var id: UUID }

/// Official scorekeeping still receives explicit resolved results and actual runner decisions.
func situationDefensivePlay(outcome: PlayOutcome, observation: BattedBallObservation, decisions: [RunnerDecision]) -> DefensivePlay? {
    guard let fielding = observation.fielding, fielding.status != .noFielding else { return nil }
    let route = fielding.route
    var putouts: [FieldPosition] = [], assists: [FieldPosition] = []
    if fielding.status == .recorded {
        let extraOuts = (observation.runnerDetails ?? []).filter { detail in decisions.contains { $0.id == detail.playerID && $0.destination == .out } && detail.fielding?.status == .recorded }
        let mainOuts = max(0, decisions.filter { $0.destination == .out }.count - extraOuts.count)
        if mainOuts > 0, !route.isEmpty {
            if [.flyOut, .lineOut, .foulFlyOut, .sacrificeFly, .infieldFly].contains(outcome) { putouts = [route[0]] }
            else { putouts = Array(route.suffix(mainOuts)); assists = route.count > 1 ? Array(Set(route.dropLast())).sorted { $0.rawValue < $1.rawValue } : [] }
        }
        for detail in extraOuts {
            if let extraRoute = detail.fielding?.route, let last = extraRoute.last {
                putouts.append(last); assists += extraRoute.dropLast()
            }
        }
    }
    return DefensivePlay(id: "SITUATION", title: "本球守备", notation: outcome.isHit || route.isEmpty ? outcome.notation : route.map { String($0.rawValue) }.joined(separator: "-"),
        assistPositions: Array(Set(assists)).sorted { $0.rawValue < $1.rawValue }, putoutPosition: putouts.last,
        errorPosition: fielding.errorPosition, routePositions: route, putoutPositions: putouts)
}

@MainActor
extension GameStore {
    func situationNeedsTimingDecision(_ outcome: PlayOutcome, decisions: [RunnerDecision]) -> Bool {
        let outs = decisions.filter { $0.destination == .out }.count
        let runs = decisions.filter { $0.destination == .score }.count
        let batterOut = decisions.contains { $0.origin == .batter && $0.destination == .out }
        return game.outs + outs >= 3 && runs > 0 && !(game.outs == 2 && batterOut)
    }

    func situationObservationError(_ observation: BattedBallObservation?, outcome: PlayOutcome, decisions: [RunnerDecision], playRuling: PlayRuling? = nil) -> String? {
        guard let observation, let fielding = observation.fielding else { return nil }
        if !observation.hasLocation { return "请记录本球落点或大致区域。" }
        if fielding.status == nil || !fielding.isValid { return "请记录处理球的人，或明确标记守备待补。" }
        if fielding.status == .noFielding && outcome != .homeRun { return "只有越过围墙的本垒打可记录无人处理。" }
        let active = Set(activeFielders.map(\.primaryPosition))
        if !Set(fielding.route).isSubset(of: active) || fielding.errorPosition.map({ !active.contains($0) }) == true { return "守备路线与当前场上人员不一致。" }
        if outcome == .error && fielding.status != .pending && fielding.errorPosition == nil { return "请指定失误责任人。" }
        let outs = decisions.filter { $0.destination == .out }.count
        if outcome == .doublePlay && outs != 2 || outcome == .triplePlay && outs != 3 { return "请核对本球实际出局人数。" }
        if [.groundOut, .flyOut, .lineOut, .foulFlyOut, .infieldFly, .sacrificeBunt, .sacrificeFly, .pendingOut].contains(outcome),
           playRuling?.battingDecision != .sacrificeError,
           !decisions.contains(where: { $0.origin == .batter && $0.destination == .out }) { return "该结果要求打者出局，请核对实际结果。" }
        if let details = observation.runnerDetails {
            guard Set(details.map(\.playerID)).count == details.count, Set(details.map(\.playerID)) == Set(decisions.map(\.id)) else { return "跑者处理与本球人员不一致。" }
            for detail in details {
                guard let decision = decisions.first(where: { $0.id == detail.playerID }) else { return "跑者资料缺失。" }
                if detail.cause.asksForFielding && decision.hasActualMovement {
                    guard let extra = detail.fielding, extra.status != nil, extra.isValid,
                          Set(extra.route).isSubset(of: active), extra.status != .noFielding else { return "请补充实际跑垒处理，或标记待补。" }
                    if detail.cause == .error && extra.errorPosition == nil && extra.status != .pending { return "请核对跑垒处理中的失误责任人。" }
                }
            }
        }
        return nil
    }
}

struct SituationExistingPlay {
    var outcome: PlayOutcome
    var observation: BattedBallObservation
    var decisions: [RunnerDecision]
    var timing: Bool?
    var followUps: [PlayAction] = []
    var playRuling: PlayRuling? = nil
    var illegalPitch = false
}
struct BattedBallEventSelection: Identifiable { var id: UUID }

struct SituationAmendmentSheet: View {
    let original: GameStore
    let draft: HistoryCorrectionDraft?
    let operationID: UUID?
    let initial: SituationExistingPlay?
    @StateObject private var worker: GameStore
    @Environment(\.dismiss) private var dismiss
    init(store: GameStore, eventID: UUID) {
        original = store
        let correction = try? store.makeCorrectionDraft()
        let operation = correction?.journal.operations.first { $0.eventIDs.contains(eventID) }
        let before = correction.flatMap { store.previewCorrection($0).statesBefore[operation?.id ?? UUID()] }
        draft = correction; operationID = operation?.id
        var existing: SituationExistingPlay?
        if let operation {
            switch operation.command {
            case .play(let outcome, _, let decisions, let timing):
                existing = SituationExistingPlay(outcome: outcome, observation: operation.battedBall ?? BattedBallObservation(), decisions: decisions, timing: timing, followUps: operation.followUps ?? [], playRuling: operation.playRuling)
            case .illegalPitch(_, _, let outcome, _, let decisions, let timing, _):
                if let outcome { existing = SituationExistingPlay(outcome: outcome, observation: operation.battedBall ?? BattedBallObservation(), decisions: decisions ?? [], timing: timing, illegalPitch: true) }
            default: break
            }
        }
        initial = existing
        if let before, let stored = store.correctionStoredGame { _worker = StateObject(wrappedValue: store.historyWorker(stored, state: before)) }
        else { _worker = StateObject(wrappedValue: GameStore(persistenceURL: nil)) }
    }
    var body: some View {
        if let initial, draft != nil {
            SituationPlayFlowSheet(illegalPitch: initial.illegalPitch, initial: initial, onAmend: save).environmentObject(worker)
        } else {
            NavigationStack {
                Text("这条旧记录需要从“纠正记录”中核对后补充。没有修改原比赛。")
                    .padding().navigationTitle("补充这球")
                    .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
            }
        }
    }
    private func save(_ outcome: PlayOutcome, _ defense: DefensivePlay?, _ decisions: [RunnerDecision], _ timing: Bool?,
                      _ observation: BattedBallObservation, _ followUps: [PlayAction], _ playRuling: PlayRuling?) -> Bool {
        guard var draft, let index = draft.journal.operations.firstIndex(where: { $0.id == operationID }) else { return false }
        if case .illegalPitch(_, let thrown, _, _, _, _, let penalty) = draft.journal.operations[index].command {
            draft.journal.operations[index].command = .illegalPitch(nil, thrown, outcome, defense, decisions, timing, penalty)
        } else { draft.journal.operations[index].command = .play(outcome, defense, decisions, timing) }
        draft.journal.operations[index].battedBall = observation
        draft.journal.operations[index].followUps = followUps.isEmpty ? nil : followUps
        draft.journal.operations[index].playRuling = playRuling
        draft.journal.operations[index].edited = true; draft.journal.operations[index].correctedAt = Date()
        draft.reason = "补充刚才这球"
        let saved = original.saveCorrection(draft)
        if !saved { worker.actionErrorMessage = original.actionErrorMessage }
        return saved
    }
}

@MainActor
extension GameStore {
    /// A practice correction replays an in-memory document and never creates a formal match.
    var correctionStoredGame: StoredGame? {
        if let activeStoredGame { return activeStoredGame }
        guard supportsTransientCorrection, game.historyJournal != nil else { return nil }
        var value = StoredGame(id: transientCorrectionID, seasonID: MatchYear.current, ourTeamID: nil, opponentTeamID: nil,
            isHome: false, rules: game.rulesSnapshot ?? GameRules(scheduledInnings: 1), lineup: [],
            status: game.isFinal ? .completed : .ongoing, state: game)
        value.revision = ((try? game.historyData())?.hashValue ?? 0) & Int.max
        return value
    }
}

#if DEBUG
struct SituationCompoundFixture: View {
    @State private var session: GameStore?

    var body: some View {
        if let session {
            NavigationStack { ScorekeepingView() }.environmentObject(session)
        } else {
            ProgressView().task { @MainActor in
                await Task.yield()
                guard !Task.isCancelled, session == nil else { return }
                let store = GameStore(persistenceURL: nil)
                var rules = GameRules()
                rules.recordingMethod = .situation
                let lineup = store.currentTeam!.players.prefix(9).enumerated().map {
                    LineupAssignment(playerID: $0.element.id, battingOrder: $0.offset + 1, position: FieldPosition.allCases[$0.offset])
                }
                store.startNewGame(opponent: store.opponentTeams[0], isHome: false, rules: rules, lineup: lineup)
                store.applyPlay(.double)
                if ProcessInfo.processInfo.arguments.contains("--pitch-ruling-loaded") {
                    for _ in 0..<2 { store.recordIntentionalWalk() }
                    for _ in 0..<3 { store.recordPitch(.ball) }
                }
                session = store
            }
        }
    }
}
#endif

extension RunnerDecision {
    var hasActualMovement: Bool {
        if destination == .hold { return false }
        if case .base(let base) = self.origin, destination == .base(base) { return false }
        return true
    }
}
