import SwiftUI

struct PitchPanelStack: View {
    @EnvironmentObject private var desk: PitchDesk
    let game: PitchSession

    @ViewBuilder var body: some View {
        switch desk.panel {
        case .walk, .changeWalk:
            FourthBallPanel(game: game, changing: desk.panel == .changeWalk)
        case .reviewChange:
            if let proposal = desk.proposal { PitchChangePanel(from: game, to: proposal) }
        case .thirdOut: PitchTimingPanel(game: game)
        case .contact: PitchContactPanel()
        case .reopen:
            BMCard {
                VStack(alignment: .leading, spacing: 14) {
                    PitchHeading("重新开启比赛？")
                    Text("保留已记比分和逐球记录，恢复现场记分。")
                        .foregroundStyle(BMTheme.secondaryText)
                    Button("确认重新开启") { desk.submit(.record(.reopen)) }
                        .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("pitch-confirm-reopen")
                }
            }
        case nil:
            if game.result.final { PitchEnding(game: game) }
            else if !game.result.pending.isEmpty { PitchPending(game: game) }
            else {
                PitchControls(game: game)
                PitchFeedback(game: game)
            }
        }
    }
}

struct PitchHeading: View {
    let title: String
    @EnvironmentObject private var desk: PitchDesk
    init(_ title: String) { self.title = title }

    var body: some View {
        HStack(alignment: .center) {
            Text(title).font(.title3.bold()).foregroundStyle(BMTheme.navy)
            Spacer(minLength: 6)
            Button("取消") { desk.cancel() }.fixedSize()
                .frame(minWidth: 44, minHeight: 44)
                .accessibilityIdentifier("pitch-cancel")
        }
    }
}

private struct PitchControls: View {
    let game: PitchSession
    @EnvironmentObject private var desk: PitchDesk
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("记录投球").font(.headline).foregroundStyle(BMTheme.navy)
                Spacer()
                if game.canRedo {
                    Button { desk.submit(.redo) } label: {
                        Label("重做", systemImage: "arrow.uturn.forward").font(.subheadline.bold())
                    }.frame(minHeight: 44).accessibilityIdentifier("pitch-redo")
                }
            }
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 7),
                                    count: typeSize.isAccessibilitySize ? 2 : 4), spacing: 8) {
                button(.ball, color: BMTheme.brandGreen)
                button(.calledStrike, color: BMTheme.brandOrange)
                button(.swingingStrike, color: BMTheme.brandOrange)
                button(.foul, color: BMTheme.brandNavy)
            }
            HStack(spacing: 9) {
                Button { desk.panel = .contact } label: {
                    Label("击球进场", systemImage: "baseball.fill")
                }.accessibilityIdentifier("pitch-contact")
                Button("触身球") { desk.pitch(.hitByPitch) }.accessibilityIdentifier("pitch-hitByPitch")
            }.buttonStyle(SecondaryButtonStyle(color: BMTheme.green))
            if game.hasTimingChoice {
                Button { desk.panel = .thirdOut } label: {
                    Label("第三出局 · 判定得分", systemImage: "figure.run")
                }.buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("pitch-third-out")
            } else if game.isWalkoffOpportunity {
                Button { desk.pitch(.single) } label: {
                    Label("一垒安打", systemImage: "baseball.diamond.bases")
                }.buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("pitch-quick-single")
            }
        }
    }

    private func button(_ command: PitchCommand, color: Color) -> some View {
        Button { desk.pitch(command) } label: {
            Text(command.title).font(.headline).lineLimit(1).minimumScaleFactor(0.85)
                .frame(maxWidth: .infinity, minHeight: 58)
                .background(color, in: RoundedRectangle(cornerRadius: 10)).foregroundStyle(.white)
        }
        .accessibilityLabel(command == .calledStrike ? "好球，未挥棒" : command.title)
        .accessibilityIdentifier("pitch-\(command.rawValue)")
    }
}

private struct PitchFeedback: View {
    let game: PitchSession
    @EnvironmentObject private var desk: PitchDesk

    var body: some View {
        if game.canUndo {
            BMCard {
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Text(desk.notice ?? "上一球").font(.subheadline.weight(.medium)).foregroundStyle(BMTheme.secondaryText)
                        Text(game.lastTitle).font(.headline).foregroundStyle(BMTheme.navy)
                        Spacer()
                        if game.result.lastRuns > 0 {
                            Text("得 \(game.result.lastRuns) 分").font(.headline).foregroundStyle(BMTheme.green)
                                .accessibilityIdentifier("pitch-last-runs")
                        }
                    }
                    Text(game.explanation).font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                        .fixedSize(horizontal: false, vertical: true)
                    HStack(spacing: 9) {
                        if game.canCorrectWalk {
                            Button { desk.panel = .changeWalk } label: {
                                Label("改判", systemImage: "pencil")
                            }.accessibilityIdentifier("pitch-correct")
                        }
                        Button { desk.submit(.undo) } label: {
                            Label(game.undoTitle, systemImage: "arrow.uturn.backward")
                        }.accessibilityIdentifier("pitch-undo")
                    }.buttonStyle(SecondaryButtonStyle())
                }
            }
        } else {
            Label(desk.notice ?? game.prompt, systemImage: "info.circle")
                .font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.top, 2)
        }
    }
}

private struct PitchContactPanel: View {
    @EnvironmentObject private var desk: PitchDesk
    private let actions: [PitchCommand] = [.single, .double, .triple, .homeRun, .groundOut, .flyOut]

    var body: some View {
        BMCard {
            VStack(spacing: 12) {
                PitchHeading("击球结果")
                LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 10) {
                    ForEach(actions, id: \.self) { action in
                        Button(action.title) { desk.pitch(action) }
                            .buttonStyle(SecondaryButtonStyle(color: [.groundOut, .flyOut].contains(action) ? BMTheme.red : BMTheme.green))
                            .accessibilityIdentifier("pitch-\(action.rawValue)")
                    }
                }
            }
        }
    }
}

private struct PitchPending: View {
    let game: PitchSession
    @EnvironmentObject private var desk: PitchDesk

    var body: some View {
        let finish = game.result.pending == "finish"
        let extra = game.result.pending == "extra"
        let atHome = game.result.homeRuns > game.result.awayRuns
        let walkOff = finish && atHome && !game.result.top && game.last == .single
        return BMCard {
            VStack(alignment: .leading, spacing: 14) {
                Label(walkOff ? "再见安打" : finish ? "本场已分胜负" : extra ? "常规局战平" : "本半局结束",
                      systemImage: finish ? "flag.checkered" : "arrow.left.arrow.right")
                    .font(.title3.bold()).foregroundStyle(BMTheme.green)
                if walkOff {
                    Text("海鹰打出一垒安打，三垒跑者回本垒，主队领先。请确认是否终场。")
                        .foregroundStyle(BMTheme.navy)
                } else {
                    Text("\(game.lastTitle) · 本次得 \(game.result.lastRuns) 分").foregroundStyle(BMTheme.navy)
                }
                Button(finish ? "确认终场" : extra ? "进入加赛" : "交换攻守") { desk.submit(.record(.confirm)) }
                    .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("pitch-confirm")
                if game.canUndo {
                    Button("撤回上一球") { desk.submit(.undo) }
                        .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("pitch-undo")
                }
            }
        }
    }
}

private struct PitchEnding: View {
    let game: PitchSession
    @EnvironmentObject private var desk: PitchDesk

    var body: some View {
        BMCard {
            VStack(spacing: 15) {
                Label("比赛结束", systemImage: "flag.checkered").font(.title2.bold()).foregroundStyle(BMTheme.green)
                let winner = game.result.awayRuns > game.result.homeRuns ? "北岸" : "海鹰"
                Text(game.result.awayRuns == game.result.homeRuns ? "两队战平" : "\(winner)获胜")
                    .font(.headline).foregroundStyle(BMTheme.navy)
                Text("\(game.situation.half) · 已确认终场")
                    .font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                Button("重新开启比赛") { desk.panel = .reopen }.buttonStyle(SecondaryButtonStyle())
                    .accessibilityIdentifier("pitch-reopen")
            }.frame(maxWidth: .infinity)
        }
    }
}
