import Foundation
import SwiftUI

// Use the filtered analysis disclosure and existing explicit generation action.
// Never send match names, player identities or identifiers in the analysis input.
private enum SeasonAnalysisFailure: Error { case unavailable, changed }

extension SeasonReport {
    func analysisSource(snapshot: SeasonSnapshot, book: SeasonBook) throws -> GameAnalysisSource {
        guard player == nil, let team = query.team, !sources.isEmpty, sources.count <= 1000,
              result.incomplete == 0, !result.players.isEmpty else { throw SeasonAnalysisFailure.unavailable }
        let request = snapshot.project(book, query: query)
        // A permission, assignment or correction may have invalidated the open report.
        let fresh = try request.evaluate()
        guard fresh.ids == sources, fresh.counted.map(\.id) == matches.map(\.id),
              fresh.runs == result.runs, fresh.allowed == result.allowed else { throw SeasonAnalysisFailure.changed }
        let games = Dictionary(grouping: snapshot.games, by: { $0.id.uuidString.lowercased() })
        var aliases = [String: String]()
        var names = [String: String]()
        var athletes = [GameAnalysisInput.PlayerLine]()
        func decode<T: Decodable>(_ type: T.Type, _ line: [String: Int]) throws -> T {
            try JSONDecoder().decode(type, from: JSONEncoder().encode(line))
        }
        for row in fresh.players {
            guard let id = row.id, let count = row.games, count > 0 else { throw SeasonAnalysisFailure.changed }
            let alias = "P\(athletes.count + 1)"
            let pitching = row.pitching.isEmpty ? nil : try decode(PitchingLine.self, row.pitching)
            // The old transport cannot represent an unknown batting or fielding
            // count. Do not manufacture zeroes for unrecorded categories.
            guard !row.batting.isEmpty, !row.fielding.isEmpty else { throw SeasonAnalysisFailure.unavailable }
            athletes.append(.init(id: alias, side: 2, games: count, batting: try decode(BattingLine.self, row.batting),
                                   pitching: pitching, fielding: try decode(FieldingLine.self, row.fielding)))
            aliases[id] = alias
            names[alias] = row.name
        }

        let selected = try fresh.counted.reversed().map { match -> GameAnalysisInput.Game in
            guard let values = games[match.id], values.count == 1, let game = values.first,
                  game.status == .completed, match.home == team || match.away == team
            else { throw SeasonAnalysisFailure.changed }
            let atHome = match.home == team
            let side = atHome ? game.state.homeTeam : game.state.awayTeam
            var people = [UUID: String]()
            for member in side.players {
                let key = atHome == game.isHome ? game.statisticsIdentity(for: member.id) : member.id
                let raw = key.uuidString.lowercased()
                let linked = book.playerLinks.first { $0.team == team && $0.from == raw }?.to ?? raw
                people[member.id] = aliases[linked]
            }
            // Keep the saved observation and scoring side immutable. This local
            // analysis value supplies only the selected participant's perspective.
            let view = StoredGame(id: game.id, createdAt: game.createdAt, updatedAt: game.updatedAt,
                                  startedAt: game.startedAt, playedAt: game.playedAt,
                                  playedTimeZoneID: game.playedTimeZoneID, seasonID: game.seasonID,
                                  ourTeamID: side.id, opponentTeamID: nil, isHome: atHome,
                                  rules: game.rules, lineup: [], status: game.status, state: game.state)
            return GameAnalysisInput.Game(view, people: people, eventLimit: 3)
        }
        return GameAnalysisSource(season: fresh, query: query, games: selected, players: athletes, labels: names)
    }
}

private extension GameAnalysisSource {
    init(season: SeasonResult, query: SeasonQuery, games: [GameAnalysisInput.Game],
         players: [GameAnalysisInput.PlayerLine], labels: [String: String]) {
        reportKey = nil
        input = GameAnalysisInput(scope: .filtered, games: games, players: players)
        title = season.name(query.team)
        subtitle = season.title(query)
        metrics = [
            ("比赛", "\(games.count)"), ("胜 / 负 / 平", "\(season.wins) / \(season.losses) / \(season.ties)"),
            ("得分", "\(season.runs)"), ("失分", "\(season.allowed)")
        ]
        names = labels
        teamNames = []
        battingComparison = []
    }
}

struct SeasonAnalysisButton: View {
    let report: SeasonReport
    let snapshot: SeasonSnapshot
    let book: SeasonBook
    @State private var source: GameAnalysisSource?
    @State private var loading = false
    @State private var unavailable = false

    var body: some View {
        Button("分析报告") { loading = true }
            .disabled(loading || report.result.incomplete > 0 || report.sources.isEmpty)
            .accessibilityIdentifier("season-analysis-report")
            .task(id: loading) {
                guard loading else { return }
                let operation = Task.detached(priority: .userInitiated) { [report, snapshot, book] in
                    try report.analysisSource(snapshot: snapshot, book: book)
                }
                let value = try? await operation.value
                guard !Task.isCancelled else { return }
                loading = false
                source = value
                unavailable = value == nil
            }
            .alert("暂时无法生成分析报告", isPresented: $unavailable) {
                Button("好") {}
            } message: {
                Text("请核对比赛范围和球员明细，或缩小筛选范围。已记录的统计仍可查看。")
            }
            .sheet(item: $source) { GameAnalysisView(source: $0) }
    }
}
