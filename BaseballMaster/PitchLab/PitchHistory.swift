import SwiftUI

struct PitchRunners: View {
    let situation: PitchSituation

    var body: some View {
        BMCard {
            VStack(alignment: .leading, spacing: 14) {
                Text("垒上跑者").font(.headline).foregroundStyle(BMTheme.navy)
                ForEach(1...3, id: \.self) { base in
                    Divider()
                    HStack {
                        Text(["", "一垒", "二垒", "三垒"][base]).foregroundStyle(BMTheme.secondaryText)
                        Spacer()
                        if let slot = situation.runners[base] {
                            Text("第 \(slot) 棒").font(.body.bold()).foregroundStyle(BMTheme.navy)
                        } else { Text("无人").foregroundStyle(BMTheme.secondaryText) }
                    }
                }
            }
        }
    }
}

struct PitchTallies: View {
    let result: PitchResult

    var body: some View {
        BMCard {
            VStack(alignment: .leading, spacing: 14) {
                Text("本次记分统计").font(.headline).foregroundStyle(BMTheme.navy)
                HStack(spacing: 0) {
                    value("用球", result.pitches)
                    value("保送", result.walks)
                    value("打点", result.rbi)
                    value("暴投", result.wildPitches)
                    value("捕逸", result.passedBalls)
                }
            }
        }
    }

    private func value(_ title: String, _ n: Int) -> some View {
        VStack(spacing: 4) {
            Text("\(n)").font(.system(size: 23, weight: .bold, design: .rounded)).foregroundStyle(BMTheme.navy)
            Text(title).font(.footnote).foregroundStyle(BMTheme.secondaryText)
        }.frame(maxWidth: .infinity)
    }
}

struct PitchHistory: View {
    let game: PitchSession

    var body: some View {
        BMCard {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text("记分记录").font(.headline).foregroundStyle(BMTheme.navy)
                    Spacer()
                    Text("最近在前").font(.footnote).foregroundStyle(BMTheme.secondaryText)
                }
                ForEach(Array(game.result.events.enumerated().reversed()), id: \.offset) { index, event in
                    Divider()
                    HStack(spacing: 12) {
                        Text("\(index + 1)").font(.subheadline.bold()).foregroundStyle(BMTheme.green)
                            .frame(width: 29, height: 29).background(BMTheme.greenSoft, in: Circle())
                        Text(title(event, index: index)).font(.body.weight(.medium)).foregroundStyle(BMTheme.navy)
                        Spacer()
                        if event.runs > 0 {
                            Text("得 \(event.runs) 分").font(.subheadline.bold()).foregroundStyle(BMTheme.green)
                        }
                    }
                }
                Divider()
                HStack {
                    Text("起始局面").font(.subheadline.weight(.medium)).foregroundStyle(BMTheme.secondaryText)
                    Spacer()
                    Text(game.example.title).font(.subheadline.weight(.medium)).foregroundStyle(BMTheme.navy)
                }
                let start = game.example.initial
                Text("\(start.inning) 局\(start.top ? "上" : "下") · 北岸 \(start.awayRuns) : \(start.homeRuns) 海鹰")
                    .font(.subheadline).foregroundStyle(BMTheme.secondaryText)
            }.frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private func title(_ event: PitchEvent, index: Int) -> String {
        if event.action == "ball", event.runs > 0 { return "普通保送" }
        if event.action == "confirm", game.result.final { return "确认终场" }
        if event.action == "timingTag" { return "安打后触杀" }
        return PitchCommand(rawValue: event.action)?.title ?? "记录 \(index + 1)"
    }
}
