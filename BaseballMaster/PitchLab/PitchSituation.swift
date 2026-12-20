import SwiftUI

/// Display values derived from the last accepted pitch. There is no live GameStore in this host.
struct PitchSituation {
    let away = "北岸"
    let home = "海鹰"
    let result: PitchResult
    var awayRuns: Int { result.awayRuns }
    var homeRuns: Int { result.homeRuns }
    var balls: Int { result.balls }
    var strikes: Int { result.strikes }
    var outs: Int { result.outs }
    var finished: Bool { result.final }
    var batting: String { result.top ? away : home }
    var defending: String { result.top ? home : away }
    var half: String { "\(result.inning) 局\(result.top ? "上" : "下")" }
    var runners: [Int: Int] {
        Dictionary(uniqueKeysWithValues: result.bases.enumerated().compactMap { i, batter in
            batter > 0 ? (i + 1, batter) : nil
        })
    }
    var bases: String {
        switch runners.count {
        case 0: return "垒上无人"
        case 3: return "满垒"
        default:
            let names = runners.keys.sorted().map { ["", "一", "二", "三"][$0] }.joined(separator: "、")
            return "\(names)垒有人"
        }
    }
}

struct PitchScore: View {
    let situation: PitchSituation
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        VStack(spacing: 12) {
            HStack(spacing: 8) {
                team(situation.away, away: true, runs: situation.awayRuns)
                VStack(spacing: 5) {
                    Text(situation.finished ? "终场" : situation.half).font(.headline).foregroundStyle(BMTheme.navy)
                    if !situation.finished {
                        Text("\(situation.batting)进攻").font(.caption.weight(.semibold)).foregroundStyle(BMTheme.green)
                    }
                }.fixedSize()
                team(situation.home, away: false, runs: situation.homeRuns)
            }
            if !situation.finished {
                Divider()
                let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 8)) : AnyLayout(HStackLayout(spacing: 6))
                layout {
                    count("坏球", situation.balls, limit: 3, color: BMTheme.green)
                    count("好球", situation.strikes, limit: 2, color: BMTheme.orange)
                    count("出局", situation.outs, limit: 2, color: BMTheme.red)
                }
            }
        }
        .padding(.horizontal, 14).padding(.vertical, 12)
        .background(BMTheme.surface, in: RoundedRectangle(cornerRadius: BMTheme.cardRadius, style: .continuous))
        .overlay { RoundedRectangle(cornerRadius: BMTheme.cardRadius).stroke(BMTheme.line.opacity(0.8)) }
    }

    private func team(_ name: String, away: Bool, runs: Int) -> some View {
        HStack(spacing: 8) {
            if away { badge(name) }
            VStack(alignment: away ? .leading : .trailing, spacing: 1) {
                Text(name).font(.subheadline.weight(.semibold)).foregroundStyle(BMTheme.secondaryText)
                Text("\(runs)").font(.system(size: 31, weight: .black, design: .rounded))
                    .monospacedDigit().foregroundStyle(BMTheme.navy)
                    .accessibilityIdentifier(away ? "pitch-away-score" : "pitch-home-score")
            }
            if !away { badge(name) }
        }.frame(maxWidth: .infinity, alignment: away ? .leading : .trailing)
    }

    private func badge(_ name: String) -> some View {
        Text(String(name.prefix(1))).font(.headline).foregroundStyle(.white)
            .frame(width: 36, height: 36).background(BMTheme.brandNavy, in: Circle())
            .accessibilityHidden(true)
    }

    private func count(_ text: String, _ n: Int, limit: Int, color: Color) -> some View {
        HStack(spacing: 5) {
            Text("\(text) \(n)").font(.subheadline.weight(.semibold)).foregroundStyle(BMTheme.navy)
            HStack(spacing: 3) {
                ForEach(0..<limit, id: \.self) { index in
                    Circle().fill(index < n ? color : BMTheme.line).frame(width: 8, height: 8)
                }
            }.accessibilityHidden(true)
        }.frame(maxWidth: .infinity)
    }
}

struct PitchDiamond: View {
    let situation: PitchSituation
    let height: CGFloat

    var body: some View {
        VStack(spacing: 0) {
            GeometryReader { proxy in
                let geometry = BaseballFieldLayout.geometry(in: proxy.size)
                let positions = [geometry.first, geometry.second, geometry.third]
                ZStack {
                    BaseballFieldBackground()
                    ForEach(1...3, id: \.self) { base in
                        if let runner = situation.runners[base] {
                            let point = positions[base - 1]
                            marker(runner).position(point)
                            Text(["", "一垒", "二垒", "三垒"][base])
                                .font(.system(size: 13, weight: .bold))
                                .foregroundStyle(.white).lineLimit(1).minimumScaleFactor(0.7)
                                .padding(.horizontal, 8).padding(.vertical, 4)
                                .background(Color.black.opacity(0.4), in: RoundedRectangle(cornerRadius: BMTheme.smallRadius))
                                .frame(maxWidth: 86)
                                .position(x: min(proxy.size.width - 42, max(42, point.x + (base == 2 ? 0 : base == 1 ? 59 : -59))),
                                          y: base == 2 ? point.y - 37 : point.y)
                                .accessibilityLabel("\(["", "一垒", "二垒", "三垒"][base]) 第 \(runner) 棒")
                        }
                    }
                    Text("投手").font(.caption.bold()).foregroundStyle(.white)
                        .padding(.horizontal, 7).frame(height: 26)
                        .background(BMTheme.brandNavy, in: RoundedRectangle(cornerRadius: BMTheme.smallRadius))
                        .overlay { RoundedRectangle(cornerRadius: BMTheme.smallRadius).stroke(.white.opacity(0.5)) }
                        .position(geometry.center).accessibilityHidden(true)
                    Text("本垒").font(.caption.weight(.semibold)).foregroundStyle(.white)
                        .position(x: geometry.home.x, y: geometry.home.y + 25)
                }
                .overlay(alignment: .topLeading) { corner("\(situation.defending)守备") }
                .overlay(alignment: .topTrailing) { corner(situation.bases) }
            }.frame(height: height)
            HStack(spacing: 12) {
                matchup("打者", "第 \(situation.result.batter) 棒")
                Divider()
                matchup("本次已记", "\(situation.result.pitches) 球")
            }.padding(.vertical, 11).fixedSize(horizontal: false, vertical: true)
        }
        .background(BMTheme.surface, in: RoundedRectangle(cornerRadius: BMTheme.cardRadius, style: .continuous))
        .overlay { RoundedRectangle(cornerRadius: BMTheme.cardRadius).stroke(BMTheme.line.opacity(0.75)) }
    }

    private func corner(_ label: String) -> some View {
        Text(label).font(.caption.weight(.bold)).foregroundStyle(.white)
            .padding(.horizontal, 9).padding(.vertical, 5)
            .background(.black.opacity(0.25), in: RoundedRectangle(cornerRadius: BMTheme.smallRadius))
            .padding(10)
    }

    private func marker(_ runner: Int) -> some View {
        ZStack {
            RoundedRectangle(cornerRadius: 3)
                .fill(Color(red: 0.98, green: 0.74, blue: 0.16))
                .overlay { RoundedRectangle(cornerRadius: 3).stroke(.white, lineWidth: 2) }
                .frame(width: 31, height: 31).rotationEffect(.degrees(45))
            Text("\(runner)棒")
                .font(.system(size: 11, weight: .black, design: .rounded)).foregroundStyle(.black)
        }.accessibilityHidden(true)
    }

    private func matchup(_ role: String, _ detail: String) -> some View {
        HStack(spacing: 8) {
            Text(role).font(.subheadline.weight(.semibold)).foregroundStyle(BMTheme.secondaryText)
            Text(detail).font(.body.bold()).foregroundStyle(BMTheme.navy).minimumScaleFactor(0.8)
        }.frame(maxWidth: .infinity)
    }
}
