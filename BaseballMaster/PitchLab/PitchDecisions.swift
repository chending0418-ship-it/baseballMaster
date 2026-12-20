import SwiftUI

struct FourthBallPanel: View {
    let game: PitchSession
    let changing: Bool
    @EnvironmentObject private var desk: PitchDesk
    private let choices: [PitchCommand] = [.ball, .fourthBallWP, .fourthBallPB]

    var body: some View {
        BMCard {
            VStack(alignment: .leading, spacing: 9) {
                PitchHeading(changing ? "改判第四坏球" : "第四坏球，跑者怎么进垒？")
                Text(changing ? "原判为\(game.lastTitle)，选择新判定后可先核对比分。" : "三垒跑者被迫得分。二垒跑者是否也回到本垒？")
                    .font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                    .fixedSize(horizontal: false, vertical: true)
                ForEach(choices.filter { !changing || game.last != $0 }, id: \.self) { command in
                    Button { desk.chooseWalk(command) } label: { row(command) }
                        .accessibilityIdentifier("pitch-walk-\(command.rawValue)")
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private func row(_ command: PitchCommand) -> some View {
        let title = command == .ball ? "普通保送" : command == .fourthBallWP ? "暴投" : "捕逸"
        let detail = command == .ball ? "只按强迫进垒，二垒跑者到三垒" :
            command == .fourthBallWP ? "投球难以接住，二垒跑者也得分" : "可接的球未接住，二垒跑者也得分"
        return HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.headline).foregroundStyle(BMTheme.navy)
                Text(detail).font(.footnote).foregroundStyle(BMTheme.secondaryText)
                    .multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 2)
            Text(command == .ball ? "1 分" : "2 分").font(.body.bold()).foregroundStyle(BMTheme.green).fixedSize()
            Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(BMTheme.green)
        }
        .padding(.horizontal, 12).padding(.vertical, 9).frame(minHeight: 58)
        .overlay { RoundedRectangle(cornerRadius: 10).stroke(BMTheme.green.opacity(0.35)) }
        .contentShape(Rectangle())
    }
}

struct PitchChangePanel: View {
    let from: PitchSession
    let to: PitchSession
    @EnvironmentObject private var desk: PitchDesk

    var body: some View {
        BMCard {
            VStack(alignment: .leading, spacing: 12) {
                PitchHeading("核对改判")
                summary("原判", from, color: BMTheme.secondaryText)
                Divider()
                summary("改为", to, color: BMTheme.green)
                Text(to.explanation).font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                Button("确认改判") { desk.confirmChange() }
                    .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("pitch-confirm-correction")
                Button("重新选择") { desk.panel = .changeWalk }.frame(maxWidth: .infinity, minHeight: 44)
                    .accessibilityIdentifier("pitch-choose-again")
            }
        }
    }

    private func summary(_ label: String, _ value: PitchSession, color: Color) -> some View {
        HStack(spacing: 9) {
            Text(label).font(.subheadline.weight(.medium)).foregroundStyle(color)
            VStack(alignment: .leading, spacing: 4) {
                Text(value.lastTitle).font(.headline).foregroundStyle(BMTheme.navy)
                Text("得 \(value.result.lastRuns) 分 · \(value.situation.bases)").font(.footnote).foregroundStyle(BMTheme.secondaryText)
            }
            Spacer()
            Text("\(value.result.awayRuns) : \(value.result.homeRuns)")
                .font(.system(size: 24, weight: .bold, design: .rounded)).foregroundStyle(color).monospacedDigit()
        }
    }
}

struct PitchTimingPanel: View {
    let game: PitchSession
    @EnvironmentObject private var desk: PitchDesk
    @State private var force = false
    @State private var answers = [Int: Bool]()

    private var invalidOrder: Bool { answers[3] == false && answers[2] == true }
    private var ready: Bool { !invalidOrder && answers.count == 2 }

    var body: some View {
        BMCard {
            VStack(alignment: .leading, spacing: 10) {
                PitchHeading("第三出局怎样发生？")
                Picker("出局方式", selection: $force) {
                    Text("三垒触杀").tag(false)
                    Text("二垒封杀").tag(true)
                }.pickerStyle(.segmented)
                if force {
                    Text("一垒跑者在二垒被封杀，构成第三出局。本次得分不计。")
                        .font(.body).foregroundStyle(BMTheme.navy).fixedSize(horizontal: false, vertical: true)
                    Button("确认封杀并交换攻守") { desk.submit(.record(.timingForce)) }
                        .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("pitch-confirm-force")
                } else {
                    Text("打者安打上垒。一垒跑者过二垒后，冲三垒被触杀。谁在触杀前回到本垒？")
                        .font(.subheadline).foregroundStyle(BMTheme.navy).fixedSize(horizontal: false, vertical: true)
                    runner(3, title: "原三垒")
                    runner(2, title: "原二垒")
                    if invalidOrder {
                        Text("二垒跑者不能先于三垒跑者得分，请核对顺序。")
                            .font(.footnote.weight(.medium)).foregroundStyle(BMTheme.orange)
                    }
                    Button(ready ? "确认得分并交换攻守" : "请逐位确认跑者先后") {
                        let scored = [3, 2].filter { answers[$0] == true }
                        desk.submit(.record(.timingTag, before: scored))
                    }
                    .buttonStyle(PrimaryButtonStyle(color: ready ? BMTheme.brandGreen : BMTheme.secondaryText))
                    .disabled(!ready)
                    .accessibilityIdentifier("pitch-confirm-tag")
                }
            }
        }
    }

    private func runner(_ base: Int, title: String) -> some View {
        HStack(spacing: 9) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.headline).foregroundStyle(BMTheme.navy)
                Text("第 \(game.result.bases[base - 1]) 棒").font(.caption).foregroundStyle(BMTheme.secondaryText)
            }.frame(minWidth: 57, alignment: .leading)
            answer(base, first: true)
            answer(base, first: false)
        }
    }

    private func answer(_ base: Int, first: Bool) -> some View {
        let selected = answers[base] == first
        return Button {
            answers[base] = first
        } label: {
            HStack(spacing: 5) {
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                Text(first ? "先到本垒" : "未先到")
            }
            .font(.subheadline.weight(.semibold)).foregroundStyle(selected ? BMTheme.green : BMTheme.navy)
            .frame(maxWidth: .infinity, minHeight: 48)
            .background(selected ? BMTheme.greenSoft : BMTheme.surface, in: RoundedRectangle(cornerRadius: 10))
            .overlay { RoundedRectangle(cornerRadius: 10).stroke(selected ? BMTheme.green : BMTheme.line) }
        }
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier("pitch-before-\(base)-\(first ? "yes" : "no")")
    }
}
