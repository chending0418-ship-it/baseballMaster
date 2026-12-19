import SwiftUI

enum PitchPanel: Equatable {
    case walk, changeWalk, reviewChange, contact, thirdOut, reopen
}

@MainActor final class PitchDesk: ObservableObject {
    @Published private(set) var game: PitchSession?
    @Published private(set) var proposal: PitchSession?
    @Published private(set) var busy = false
    @Published private(set) var notice: String?
    @Published var panel: PitchPanel?
    @Published var issue: String?
    private var sessions = [PitchExample: PitchSession]()

    func open(_ example: PitchExample, reset: Bool = false) {
        guard !busy else { return }
        let saved = reset ? nil : sessions[example]
        run {
            if let saved { return saved }
            return try PitchSession(example)
        }
    }

    func pitch(_ action: PitchCommand) {
        if action == .ball, game?.result.fourthBallChoice == true {
            panel = .walk
        } else {
            submit(.record(action))
        }
    }

    func chooseWalk(_ action: PitchCommand) {
        if panel == .changeWalk, let game {
            run(proposing: true) { try game.applying(.correct(action)) }
        } else {
            submit(.record(action))
        }
    }

    func confirmChange() {
        guard let proposal, !busy else { return }
        accept(proposal, message: "已改判")
    }

    func cancel() {
        guard !busy else { return }
        proposal = nil
        panel = nil
    }

    func submit(_ operation: PitchOperation) {
        guard let game else { return }
        let message: String?
        switch operation {
        case .undo: message = game.current.correction ? "已撤销改判" : "已撤回上一球"
        case .redo: message = "已重做"
        case .record(.reopen, _): message = "已重新开启比赛"
        default: message = nil
        }
        run(message: message) { try game.applying(operation) }
    }

    private func accept(_ next: PitchSession, message: String?) {
        sessions[next.example] = next
        game = next
        panel = nil
        proposal = nil
        notice = message
    }

    private func run(proposing: Bool = false, message: String? = nil, _ calculate: @escaping @Sendable () throws -> PitchSession) {
        guard !busy else { return }
        busy = true
        Task {
            defer { busy = false }
            do {
                let output = try await Task.detached(priority: .userInitiated, operation: calculate).value
                if proposing {
                    proposal = output
                    panel = .reviewChange
                } else {
                    accept(output, message: message)
                }
            } catch let error as PitchBridge.Failure {
                issue = error.message
            } catch {
                issue = "无法读取这次判定。上一球已保留，请重试。"
            }
        }
    }
}

extension PitchSession {
    var last: PitchCommand? { current.steps.last?.action }
    var situation: PitchSituation { PitchSituation(result: result) }
    var hasTimingChoice: Bool { result.outs == 2 && result.loaded }
    var isWalkoffOpportunity: Bool {
        !result.top && result.inning >= example.initial.innings && result.awayRuns == result.homeRuns && result.bases[2] > 0
    }
    var canPlay: Bool { !result.final && result.pending.isEmpty }

    var lastTitle: String {
        if current.lastWasWalk && last == .ball { return "普通保送" }
        return last?.title ?? "准备记分"
    }

    var explanation: String {
        switch last {
        case .fourthBallWP: return "三垒被迫得分，二垒趁暴投得分。"
        case .fourthBallPB: return "三垒被迫得分，二垒趁捕逸得分。"
        case .ball where current.lastWasWalk: return "三垒被迫得分，其余跑者各进一垒。"
        case .timingTag where result.lastRuns > 0: return "触杀前的得分计入，已交换攻守。"
        case .timingTag: return "触杀先于跑者回本垒，已交换攻守。"
        case .timingForce: return "第三出局为封杀，本次得分不计。"
        case .confirm: return result.final ? "已确认终场。" : "已按判定更新局面。"
        case .reopen: return "可以继续记分或复核终场判定。"
        default: return "\(situation.half) · \(situation.bases)"
        }
    }

    var prompt: String {
        if result.fourthBallChoice { return "已三坏，再记坏球时需确认跑者进垒。" }
        if isWalkoffOpportunity { return "三垒跑者得分，主队就将领先。" }
        return "\(situation.batting)进攻 · 第 \(result.batter) 棒"
    }
}

struct PitchLabRoot: View {
    @StateObject private var desk = PitchDesk()
    @State private var reset = false
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        NavigationStack {
            Group {
                if let game = desk.game {
                    workspace(game)
                } else if desk.busy {
                    ProgressView("正在准备局面")
                } else {
                    Button("重新读取局面") { desk.open(.loaded) }.buttonStyle(SecondaryButtonStyle()).padding()
                }
            }
            .bmScreenBackground()
            .navigationTitle("现场记分")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Menu {
                        ForEach(PitchExample.allCases) { example in
                            Button {
                                desk.open(example)
                            } label: {
                                if example == desk.game?.example { Label(example.title, systemImage: "checkmark") }
                                else { Text(example.title) }
                            }.accessibilityIdentifier("pitch-switch-\(example.id)")
                        }
                    } label: {
                        HStack(spacing: 5) {
                            Text("切换局面")
                            Image(systemName: "chevron.down").font(.caption2.bold())
                        }
                    }
                    .disabled(desk.busy || desk.panel != nil)
                    .accessibilityIdentifier("pitch-examples")
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    if desk.game?.canUndo == true || desk.game?.canRedo == true {
                        Button("重置") { reset = true }.disabled(desk.panel != nil || desk.busy)
                            .accessibilityIdentifier("pitch-reset")
                    }
                }
            }
            .alert("重置当前局面？", isPresented: $reset) {
                Button("重置", role: .destructive) { if let game = desk.game { desk.open(game.example, reset: true) } }
                Button("取消", role: .cancel) {}
            } message: { Text("将清除这个局面的本次记分。其他局面不受影响。") }
            .alert("未记入本次操作", isPresented: Binding(get: { desk.issue != nil }, set: { if !$0 { desk.issue = nil } })) {
                Button("好") { desk.issue = nil }
            } message: { Text(desk.issue ?? "") }
        }
        .tint(BMTheme.green)
        .environmentObject(desk)
        .onAppear { if desk.game == nil { desk.open(.loaded) } }
    }

    private func workspace(_ game: PitchSession) -> some View {
        GeometryReader { proxy in
            let wide = proxy.size.width >= 740 && !typeSize.isAccessibilitySize
            let deciding = desk.panel != nil || !game.canPlay
            ScrollViewReader { reader in
                ScrollView {
                    Group {
                        if wide {
                            HStack(alignment: .top, spacing: 16) {
                                VStack(spacing: 14) {
                                    PitchScore(situation: game.situation)
                                    if !game.result.final {
                                        PitchDiamond(situation: game.situation, height: min(360, max(275, proxy.size.height * 0.31)))
                                        PitchRunners(situation: game.situation)
                                    }
                                    PitchTallies(result: game.result)
                                }.frame(maxWidth: .infinity)
                                VStack(spacing: 14) {
                                    PitchPanelStack(game: game)
                                    PitchHistory(game: game)
                                }.frame(maxWidth: .infinity)
                            }.frame(maxWidth: 1180)
                        } else {
                            VStack(spacing: 11) {
                                PitchScore(situation: game.situation)
                                if !game.result.final && proxy.size.height > 610 && !typeSize.isAccessibilitySize {
                                    PitchDiamond(situation: game.situation, height: deciding ? 203 : min(265, max(215, proxy.size.height * 0.30)))
                                } else if !game.result.final {
                                    PitchRunners(situation: game.situation)
                                }
                                PitchPanelStack(game: game)
                                if desk.panel == nil {
                                    if game.result.final || game.current.steps.isEmpty { PitchTallies(result: game.result) }
                                    if !game.current.steps.isEmpty { PitchHistory(game: game) }
                                }
                            }.frame(maxWidth: 590)
                        }
                    }
                    .padding(.horizontal, wide ? 18 : 12).padding(.vertical, 12)
                    .frame(maxWidth: .infinity).id("pitch-top")
                }
                .onChange(of: desk.panel) { _ in reader.scrollTo("pitch-top", anchor: .top) }
                .onChange(of: game.example) { _ in reader.scrollTo("pitch-top", anchor: .top) }
                .onChange(of: game.result.final) { _ in reader.scrollTo("pitch-top", anchor: .top) }
            }
            .disabled(desk.busy)
        }
    }
}
