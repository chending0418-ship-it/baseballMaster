import SwiftUI

struct TeamMark: View {
    let team: Team
    var size: CGFloat = 48

    var body: some View {
        ZStack {
            Circle()
                .fill(BMTheme.brandNavy)
            Text(String(team.shortName.prefix(1)))
                .font(.system(size: size * 0.42, weight: .black, design: .rounded))
                .foregroundStyle(.white)
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

struct ScoreboardCard: View {
    let game: GameState

    var body: some View {
        BMCard {
            VStack(spacing: 12) {
                HStack {
                    inningBadge
                    Spacer()
                    Text(game.isFinal ? "比赛结束" : "正在记录")
                        .font(.system(size: 12, weight: .bold))
                        .foregroundStyle(game.isFinal ? BMTheme.secondaryText : BMTheme.green)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .background((game.isFinal ? BMTheme.line : BMTheme.greenSoft).opacity(0.9))
                        .clipShape(Capsule())
                }

                HStack(spacing: 12) {
                    teamScore(team: game.awayTeam, score: game.awayScore)
                    Text(":")
                        .font(.system(size: 28, weight: .bold, design: .rounded))
                        .foregroundStyle(BMTheme.secondaryText)
                    teamScore(team: game.homeTeam, score: game.homeScore)
                }
            }
        }
    }

    private var inningBadge: some View {
        HStack(spacing: 6) {
            Image(systemName: game.isTop ? "arrowtriangle.up.fill" : "arrowtriangle.down.fill")
                .font(.system(size: 9))
            Text(AppLanguage.isJapanese ? "\(game.inning)回\(game.isTop ? "表" : "裏")" : "\(game.inning)局 \(game.halfLabel)")
                .font(.system(size: 13, weight: .bold))
        }
        .foregroundStyle(BMTheme.navy)
    }

    private func teamScore(team: Team, score: Int) -> some View {
        HStack(spacing: 9) {
            TeamMark(team: team, size: 38)
            VStack(alignment: .leading, spacing: 2) {
                Text(team.shortName)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(BMTheme.secondaryText)
                Text("\(score)")
                    .font(.system(size: 34, weight: .black, design: .rounded))
                    .foregroundStyle(BMTheme.navy)
            }
        }
        .frame(maxWidth: .infinity)
    }
}

struct CountStrip: View {
    let balls: Int
    let strikes: Int
    let outs: Int

    var body: some View {
        HStack(spacing: 20) {
            countGroup(label: String(localized: "坏球 B"), count: balls, maximum: 3, color: BMTheme.green)
            countGroup(label: String(localized: "好球 S"), count: strikes, maximum: 2, color: BMTheme.orange)
            countGroup(label: String(localized: "出局 O"), count: outs, maximum: 2, color: BMTheme.red)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 12)
        .background(BMTheme.surface)
        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(BMTheme.line.opacity(0.7), lineWidth: 1)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(balls)坏球，\(strikes)好球，\(outs)出局")
    }

    private func countGroup(label: String, count: Int, maximum: Int, color: Color) -> some View {
        VStack(spacing: 7) {
            Text(label)
                .font(.system(size: 11, weight: .bold))
                .foregroundStyle(BMTheme.secondaryText)
            HStack(spacing: 5) {
                ForEach(0..<maximum, id: \.self) { index in
                    Circle()
                        .fill(index < count ? color : BMTheme.line)
                        .frame(width: 11, height: 11)
                }
            }
        }
    }
}

/// Shared geometry from the scorekeeping home field. Contact coordinates remain in
/// their original normalized space; only their presentation is adapted below.
enum BaseballFieldLayout {
    struct Geometry {
        let home: CGPoint
        let first: CGPoint
        let second: CGPoint
        let third: CGPoint
        let center: CGPoint
        let leftFence: CGPoint
        let rightFence: CGPoint
        let outfieldRadius: CGFloat
        let baseHalfDiagonal: CGFloat
    }

    static func geometry(in size: CGSize) -> Geometry {
        let sideInset = min(24, max(14, size.width * 0.04))
        let bottomReserve = CGFloat(48)
        let home = CGPoint(x: size.width / 2, y: size.height - bottomReserve)

        // A baseball field is a 90-degree circular sector: the two foul lines
        // leave home plate at 45 degrees and the fence is an arc centered on home.
        let rootTwo = CGFloat(2).squareRoot()
        // The portrait card is taller than a square field diagram. A small,
        // symmetric overscan keeps the true quarter-circle large and lets the
        // card crop only its two far corners instead of leaving a blank header.
        // Practice guidance and the reset toolbar shorten this card. Keep the
        // center fielder's entire marker below the top edge at every height.
        let widthRadius = (size.width / 2 - sideInset) * rootTwo * 1.30
        let heightRadius = (home.y - 40) / 0.62
        let outfieldRadius = max(1, min(widthRadius, heightRadius))
        let fenceOffset = outfieldRadius / rootTwo
        let leftFence = CGPoint(x: home.x - fenceOffset, y: home.y - fenceOffset)
        let rightFence = CGPoint(x: home.x + fenceOffset, y: home.y - fenceOffset)

        // Home, first, second and third are the four vertices of one exact square.
        // Leave room between occupied bases and the pitcher’s name/number label.
        let availableBaseDepth = max(132, home.y - max(34, size.height * 0.40))
        let baseHalfDiagonal = min(size.width * 0.18, availableBaseDepth / 2, max(1, (home.y - 74) / 2))
        let first = CGPoint(x: home.x + baseHalfDiagonal, y: home.y - baseHalfDiagonal)
        let second = CGPoint(x: home.x, y: home.y - baseHalfDiagonal * 2)
        let third = CGPoint(x: home.x - baseHalfDiagonal, y: home.y - baseHalfDiagonal)
        let center = CGPoint(x: home.x, y: home.y - baseHalfDiagonal)

        return Geometry(
            home: home,
            first: first,
            second: second,
            third: third,
            center: center,
            leftFence: leftFence,
            rightFence: rightFence,
            outfieldRadius: outfieldRadius,
            baseHalfDiagonal: baseHalfDiagonal
        )
    }

    static func fielderPosition(_ position: FieldPosition, in size: CGSize) -> CGPoint {
        let field = geometry(in: size)
        let d = field.baseHalfDiagonal
        switch position {
        case .pitcher:
            return field.center
        case .catcher:
            return CGPoint(x: field.home.x, y: min(size.height - 18, field.home.y + 30))
        case .firstBase:
            return CGPoint(x: min(size.width - 38, field.first.x + 66), y: field.first.y + 35)
        case .secondBase:
            return CGPoint(x: field.center.x + max(66, d * 1.1), y: field.center.y - d * 0.72)
        case .thirdBase:
            return CGPoint(x: max(38, field.third.x - 66), y: field.third.y + 35)
        case .shortstop:
            return CGPoint(x: field.center.x - max(66, d * 1.1), y: field.center.y - d * 0.72)
        case .leftField:
            return CGPoint(x: size.width * 0.19, y: max(51, field.home.y - field.outfieldRadius * 0.58))
        case .centerField:
            return CGPoint(x: size.width * 0.5, y: max(29, field.home.y - field.outfieldRadius * 0.65))
        case .rightField:
            return CGPoint(x: size.width * 0.81, y: max(51, field.home.y - field.outfieldRadius * 0.58))
        case .free:
            let centerFieldY = max(29, field.home.y - field.outfieldRadius * 0.65)
            return CGPoint(x: size.width * 0.5, y: (centerFieldY + field.second.y) / 2)
        }
    }

    /// Piecewise mapping pins the legacy diagram’s bases and all four canvas edges.
    /// Keeping the inverse here makes new taps compatible with stored observations.
    static func contactPoint(_ legacy: CGPoint, in size: CGSize) -> CGPoint {
        let field = geometry(in: size)
        return CGPoint(
            x: interpolate(legacy.x, from: [0, 0.25, 0.5, 0.75, 1], to: [0, field.third.x, field.home.x, field.first.x, size.width]),
            y: interpolate(legacy.y, from: [0, 0.36, 0.63, 0.90, 1], to: [0, field.second.y, field.center.y, field.home.y, size.height])
        )
    }

    static func contactCoordinate(at point: CGPoint, in size: CGSize) -> CGPoint {
        let field = geometry(in: size)
        return CGPoint(
            x: interpolate(point.x, from: [0, field.third.x, field.home.x, field.first.x, size.width], to: [0, 0.25, 0.5, 0.75, 1]),
            y: interpolate(point.y, from: [0, field.second.y, field.center.y, field.home.y, size.height], to: [0, 0.36, 0.63, 0.90, 1])
        )
    }

    private static func interpolate(_ value: CGFloat, from source: [CGFloat], to target: [CGFloat]) -> CGFloat {
        let clamped = min(source.last!, max(source[0], value))
        let index = (0..<(source.count - 1)).first { clamped <= source[$0 + 1] } ?? source.count - 2
        let fraction = (clamped - source[index]) / max(0.000001, source[index + 1] - source[index])
        return target[index] + fraction * (target[index + 1] - target[index])
    }
}

/// The same field artwork for scoring, recording contact, and reviewing performance.
struct BaseballFieldBackground: View {
    var showsBases = true
    var body: some View {
        GeometryReader { proxy in
            let size = proxy.size
            let field = fieldGeometry(in: size)
            ZStack {
                BMTheme.field.opacity(0.86)
                outfield(in: size).fill(BMTheme.field)
                outfield(in: size).stroke(BMTheme.dirt.opacity(0.9), lineWidth: 8)
                foulLines(in: size).stroke(.white.opacity(0.82), style: StrokeStyle(lineWidth: 1.5, dash: [4, 3]))
                infieldDirt(in: size).fill(BMTheme.dirt)
                innerGrass(in: size).fill(BMTheme.field.opacity(0.92))
                basePath(in: size).stroke(.white.opacity(0.72), lineWidth: 2)
                mound(in: size)
                if showsBases {
                    ForEach(0..<3) { index in
                        RoundedRectangle(cornerRadius: 3).fill(.white)
                            .frame(width: 16, height: 16).rotationEffect(.degrees(45))
                            .shadow(color: .black.opacity(0.14), radius: 2, y: 1)
                            .position([field.first, field.second, field.third][index])
                    }
                }
                HomePlateShape().fill(.white).frame(width: 18, height: 18)
                    .position(field.home).shadow(color: .black.opacity(0.12), radius: 2, y: 1)
            }.clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        }.allowsHitTesting(false).accessibilityHidden(true)
    }
    private func fieldGeometry(in size: CGSize) -> BaseballFieldLayout.Geometry { BaseballFieldLayout.geometry(in: size) }
    private func outfield(in size: CGSize) -> Path {
        let field = fieldGeometry(in: size)
        return Path { path in
            path.move(to: field.home)
            path.addLine(to: field.leftFence)
            path.addArc(
                center: field.home,
                radius: field.outfieldRadius,
                startAngle: .degrees(225),
                endAngle: .degrees(315),
                clockwise: false
            )
            path.closeSubpath()
        }
    }

    private func foulLines(in size: CGSize) -> Path {
        let field = fieldGeometry(in: size)
        return Path { path in
            path.move(to: field.home)
            path.addLine(to: field.leftFence)
            path.move(to: field.home)
            path.addLine(to: field.rightFence)
        }
    }

    private func infieldDirt(in size: CGSize) -> Path {
        let field = fieldGeometry(in: size)
        let radius = field.baseHalfDiagonal * 1.25
        return Path { path in
            path.move(to: CGPoint(x: field.center.x, y: field.center.y + radius))
            path.addLine(to: CGPoint(x: field.center.x + radius, y: field.center.y))
            path.addLine(to: CGPoint(x: field.center.x, y: field.center.y - radius))
            path.addLine(to: CGPoint(x: field.center.x - radius, y: field.center.y))
            path.closeSubpath()
        }
    }

    private func innerGrass(in size: CGSize) -> Path {
        let field = fieldGeometry(in: size)
        let radius = field.baseHalfDiagonal * 0.58
        return Path { path in
            path.move(to: CGPoint(x: field.center.x, y: field.center.y + radius))
            path.addLine(to: CGPoint(x: field.center.x + radius, y: field.center.y))
            path.addLine(to: CGPoint(x: field.center.x, y: field.center.y - radius))
            path.addLine(to: CGPoint(x: field.center.x - radius, y: field.center.y))
            path.closeSubpath()
        }
    }

    private func basePath(in size: CGSize) -> Path {
        let field = fieldGeometry(in: size)
        return Path { path in
            path.move(to: field.home)
            path.addLine(to: field.first)
            path.addLine(to: field.second)
            path.addLine(to: field.third)
            path.closeSubpath()
        }
    }

    private func mound(in size: CGSize) -> some View {
        let field = fieldGeometry(in: size)
        return ZStack {
            Circle()
                .fill(BMTheme.dirt)
                .frame(width: 34, height: 20)
            Capsule()
                .fill(.white.opacity(0.9))
                .frame(width: 14, height: 3)
        }
        .position(field.center)
    }

}

struct BaseballDiamondView: View {
    let game: GameState
    var fixedHeight: CGFloat? = 260

    var body: some View {
        GeometryReader { proxy in
            let size = proxy.size
            let activeIDs = Set(game.fieldingPlayerIDs)
            ZStack {
                BaseballFieldBackground(showsBases: false)

                ForEach(game.rulesSnapshot?.positions ?? FieldPosition.allCases.filter { $0 != .free }) { position in
                    if let player = position == .pitcher
                        ? Optional(game.currentPitcher)
                        : game.fieldingTeam.players.first(where: {
                            activeIDs.contains($0.id) && $0.primaryPosition == position
                        }) {
                        fielderMarker(player: player, position: position)
                            .position(fieldPosition(position, in: size))
                    }
                }

                baseMarker(.first)
                    .position(basePosition(.first, in: size))
                baseMarker(.second)
                    .position(basePosition(.second, in: size))
                baseMarker(.third)
                    .position(basePosition(.third, in: size))


            }
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(alignment: .topLeading) {
                Text("\(game.fieldingTeam.shortName)守备")
                    .font(.system(size: 11, weight: .bold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 9)
                    .padding(.vertical, 5)
                    .background(.black.opacity(0.22))
                    .clipShape(Capsule())
                    .padding(10)
            }
            .overlay(alignment: .topTrailing) {
                Text(game.baseRunners.isEmpty ? "垒上无人" : "垒上 \(game.baseRunners.count) 人")
                    .font(.system(size: 11, weight: .bold))
                    .foregroundStyle(game.baseRunners.isEmpty ? .white : BMTheme.brandNavy)
                    .padding(.horizontal, 9)
                    .padding(.vertical, 5)
                    .background(game.baseRunners.isEmpty ? .black.opacity(0.22) : .white.opacity(0.9))
                    .clipShape(Capsule())
                    .padding(10)
            }
        }
        .frame(height: game.rulesSnapshot?.isSlowPitch == true ? max(fixedHeight ?? 330, 330) : fixedHeight)
        // The artwork overscans its clipped canvas; focus must follow the canvas.
        .contentShape(.interaction, RoundedRectangle(cornerRadius: 16))
        .accessibilityElement(children: .contain)
        .accessibilityLabel("完整棒球场，\(game.fieldingTeam.shortName)守备，垒上\(game.baseRunners.count)人")
        .accessibilityIdentifier("scorekeeping-field")
    }

    private func baseMarker(_ base: Base) -> some View {
        let runner = game.baseRunners[base]
        return ZStack {
            RoundedRectangle(cornerRadius: 3)
                .fill(runner == nil ? .white : Color(red: 0.98, green: 0.74, blue: 0.16))
                .overlay { RoundedRectangle(cornerRadius: 3).stroke(runner == nil ? Color.clear : Color.white, lineWidth: 2) }
                .frame(width: runner == nil ? 16 : 31, height: runner == nil ? 16 : 31)
                .rotationEffect(.degrees(45))
                .shadow(color: .black.opacity(0.14), radius: 2, y: 1)
            if let runner {
                Text("#\(runner.numberText)")
                    .font(.system(size: 10, weight: .black, design: .rounded))
                    .foregroundStyle(Color.black)
            }
        }
        .accessibilityIdentifier("base-\(base.rawValue)-\(runner == nil ? "empty" : "occupied")")
        .accessibilityLabel(runner.map { "\(AppLanguage.label(base.title))有\($0.name)" } ?? "\(AppLanguage.label(base.title))无人")
    }

    private func fielderMarker(player: Player, position: FieldPosition) -> some View {
        let isPitcher = position == .pitcher
        return VStack(spacing: 1) {
            Text(player.name)
                .font(.system(size: 11, weight: .semibold))
                .lineLimit(1).minimumScaleFactor(0.75)
            Text("#\(player.numberText)")
                .font(.system(size: 9, weight: .medium, design: .rounded))
                .opacity(0.75)
        }
        .foregroundStyle(isPitcher ? .white : BMTheme.brandNavy)
        .frame(width: 64, height: 32)
        .background(isPitcher ? BMTheme.brandNavy : Color.white.opacity(0.96), in: RoundedRectangle(cornerRadius: 9))
        .overlay {
            RoundedRectangle(cornerRadius: 9).stroke(.white.opacity(isPitcher ? 0.6 : 0.3), lineWidth: 1)
        }
        .shadow(color: .black.opacity(0.12), radius: 2, y: 1)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(player.name)，\(player.numberText)号")
        .accessibilityIdentifier("fielder-\(position.rawValue)")
    }

    private func basePosition(_ base: Base, in size: CGSize) -> CGPoint {
        let field = fieldGeometry(in: size)
        switch base {
        case .first: return field.first
        case .second: return field.second
        case .third: return field.third
        }
    }

    private func fieldPosition(_ position: FieldPosition, in size: CGSize) -> CGPoint {
        BaseballFieldLayout.fielderPosition(position, in: size)
    }
    private func fieldGeometry(in size: CGSize) -> BaseballFieldLayout.Geometry {
        BaseballFieldLayout.geometry(in: size)
    }

}

private struct HomePlateShape: Shape {
    func path(in rect: CGRect) -> Path {
        Path { path in
            path.move(to: CGPoint(x: rect.minX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.midY))
            path.addLine(to: CGPoint(x: rect.midX, y: rect.maxY))
            path.addLine(to: CGPoint(x: rect.minX, y: rect.midY))
            path.closeSubpath()
        }
    }
}

struct PlayerRow: View {
    let player: Player
    var order: Int? = nil
    var trailingText: String? = nil

    var body: some View {
        HStack(spacing: 12) {
            if let order {
                Text("\(order)")
                    .font(.system(size: 15, weight: .black, design: .rounded))
                    .foregroundStyle(.white)
                    .frame(width: 32, height: 32)
                    .background(BMTheme.green)
                    .clipShape(Circle())
            } else {
                Text(player.numberText)
                    .font(.system(size: 16, weight: .black, design: .rounded))
                    .foregroundStyle(BMTheme.navy)
                    .frame(width: 38, height: 38)
                    .background(BMTheme.greenSoft)
                    .clipShape(Circle())
            }

            VStack(alignment: .leading, spacing: 3) {
                Text(player.name)
                    .font(.system(size: 16, weight: .bold))
                    .foregroundStyle(BMTheme.navy)
                Text(playerSubtitle)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(BMTheme.secondaryText)
            }
            Spacer()
            if let trailingText {
                Text(trailingText)
                    .font(.system(size: 13, weight: .bold))
                    .foregroundStyle(BMTheme.green)
            }
        }
        .contentShape(Rectangle())
    }

    private var playerSubtitle: String {
        if player.englishName.isEmpty || player.chineseName.isEmpty {
            return player.numbersText
        }
        return "\(player.englishName) · \(player.numbersText)"
    }
}

struct StatPill: View {
    let label: String
    let value: String
    var color: Color = BMTheme.navy

    var body: some View {
        VStack(spacing: 4) {
            Text(value)
                .font(.system(size: 20, weight: .black, design: .rounded))
                .foregroundStyle(color)
            Text(label)
                .font(.system(size: 11, weight: .semibold))
                .foregroundStyle(BMTheme.secondaryText)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 12)
        .background(BMTheme.surface)
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }
}

func statText(_ value: Double) -> String {
    let formatted = String(format: "%.3f", value)
    return value < 1 ? String(formatted.dropFirst()) : formatted
}

/// A live score strip that fills a workbench and scrolls only for extra innings.
struct WorkbenchLineScore: View {
    let game: GameState
    var compact = false
    @ScaledMetric(relativeTo: .caption) private var teamWidth: CGFloat = 88
    @ScaledMetric(relativeTo: .caption) private var totalWidth: CGFloat = 36
    @ScaledMetric(relativeTo: .caption2) private var headerScale: CGFloat = 1
    @ScaledMetric(relativeTo: .caption) private var rowScale: CGFloat = 1

    private var headerHeight: CGFloat { (compact ? 18 : 28) * headerScale }
    private var rowHeight: CGFloat { (compact ? 20 : 36) * rowScale }

    var body: some View {
        GeometryReader { proxy in
            let innings = max(1, game.scoreInningCount)
            // Extra room belongs to the team label, never to a single inning.
            let cellWidth = 32 * rowScale
            let nameWidth = max(teamWidth, proxy.size.width - 20 - totalWidth * 3 - cellWidth * CGFloat(innings))
            ScrollView(.horizontal, showsIndicators: true) {
                VStack(spacing: 0) {
                    HStack(spacing: 0) {
                        Text("分局比分").frame(width: nameWidth, alignment: .leading)
                        ForEach(1...innings, id: \.self) { inning in
                            Text("\(inning)").frame(width: cellWidth)
                                .foregroundStyle(inning == game.inning ? BMTheme.green : BMTheme.secondaryText)
                        }
                        ForEach(["R", "H", "E"], id: \.self) { Text($0).frame(width: totalWidth) }
                    }
                    .font(.caption2.bold()).foregroundStyle(BMTheme.secondaryText)
                    .frame(height: headerHeight)
                    workbenchScoreRow(home: false, innings: innings, cellWidth: cellWidth, nameWidth: nameWidth)
                    Divider().overlay(BMTheme.line.opacity(0.5))
                    workbenchScoreRow(home: true, innings: innings, cellWidth: cellWidth, nameWidth: nameWidth)
                }
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
        }
        .frame(height: headerHeight + rowHeight * 2 + 17)
        .background(BMTheme.surface)
        .clipShape(RoundedRectangle(cornerRadius: 14))
        .overlay { RoundedRectangle(cornerRadius: 14).stroke(BMTheme.line.opacity(0.75), lineWidth: 1) }
        .accessibilityIdentifier("workbench-line-score")
    }

    private func workbenchScoreRow(home: Bool, innings: Int, cellWidth: CGFloat, nameWidth: CGFloat) -> some View {
        let runs = home ? game.homeRunsByInning : game.awayRunsByInning
        let team = home ? game.homeTeam : game.awayTeam
        return HStack(spacing: 0) {
            Text(team.shortName).lineLimit(1)
                .frame(width: nameWidth, alignment: .leading)
            ForEach(1...innings, id: \.self) { inning in
                let started = inning < game.inning || (inning == game.inning && (!home || !game.isTop))
                Text(started ? String(runs.indices.contains(inning - 1) ? runs[inning - 1] : 0) : "—")
                    .foregroundStyle(started ? BMTheme.navy : BMTheme.secondaryText)
                    .frame(width: cellWidth, height: rowHeight)
                    .background {
                        RoundedRectangle(cornerRadius: 5)
                            .fill(inning == game.inning && (home != game.isTop) && !game.isFinal ? BMTheme.greenSoft : .clear)
                            .padding(.horizontal, 3).padding(.vertical, 2)
                    }
            }
            Text("\(home ? game.homeScore : game.awayScore)")
                .foregroundStyle(BMTheme.green).frame(width: totalWidth)
            Text("\(home ? game.homeHits : game.awayHits)").frame(width: totalWidth)
            Text("\(home ? game.homeErrors : game.awayErrors)").frame(width: totalWidth)
        }
        .font(.caption.bold()).monospacedDigit().foregroundStyle(BMTheme.navy)
        .frame(height: rowHeight)
        .accessibilityElement(children: .combine)
    }
}
