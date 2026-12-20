import SwiftUI

extension SeasonBook {
    static var file: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--season-c-preview") { return base.appendingPathComponent("test-season-c.json") }
        #endif
        return base.appendingPathComponent("SeasonStats/groups-v1.json")
    }
}

struct SeasonScope {
    let snapshot: SeasonSnapshot
    let book: SeasonBook
    let input: SeasonRequest
    let catalog: SeasonResult
    let teamCups: [SeasonCup]
    let result: SeasonResult
    let team: Team?
    let summary: TeamSeasonStatistics
    var query: SeasonQuery { input.query }
    var report: SeasonReport {
        var criteria = query
        criteria.summaryOnly = true
        return SeasonReport(query: criteria, result: result)
    }
    var gameIDs: Set<UUID> { Set(summary.games.map(\.id)) }
    var annual: Bool { query.cup == nil && query.year != nil }

    init(snapshot: SeasonSnapshot, book: SeasonBook, query: SeasonQuery, previous: Self? = nil) throws {
        self.snapshot = snapshot
        self.book = book
        var request: SeasonRequest
        if let previous, previous.book == book, previous.snapshot == snapshot {
            request = previous.input
            catalog = previous.catalog
        } else {
            request = try snapshot.project(book, query: query).prepared()
            catalog = try request.evaluate(SeasonQuery(summaryOnly: true))
        }
        var scope = query
        if let id = scope.team, !catalog.teams.contains(where: { $0.id == id }) {
            if let alias = book.teamLinks[id], catalog.teams.contains(where: { $0.id == alias }) {
                scope.chooseTeam(alias)
            } else {
                scope.team = catalog.teams.first?.id
                scope.selected = nil
            }
        }
        if scope.team == nil { scope.team = catalog.teams.first?.id }
        if let previous, previous.input.index === request.index, previous.query.team == scope.team {
            teamCups = previous.teamCups
        } else {
            let ids = Set(scope.team.flatMap { request.index?.cupIds(team: $0) } ?? [])
            teamCups = catalog.cups.filter { ids.contains($0.id) }
        }
        // The team owns the statistical scope. Editing a group, revoking a
        // source or switching clubs must not strand the view on an invalid pair.
        if let cup = scope.cup, !teamCups.contains(where: { $0.id == cup }) {
            scope.cup = nil
            scope.selected = nil
        }
        request.query = scope
        input = request
        scope.summaryOnly = true
        result = try request.evaluate(scope)
        if let id = scope.team.flatMap(UUID.init(uuidString:)) {
            team = snapshot.rosters[id] ?? Team(id: id, name: result.name(scope.team), shortName: "", city: "", players: [])
        } else {
            team = nil
        }
        summary = try TeamSeasonStatistics(snapshot: snapshot, team: team, result: result, book: book)
    }
}

/// Own only the scope of this statistics screen. Filtering, exports and player
/// details all use the same authorized snapshot. Never show stale rows on revocation.
struct SeasonHub<Content: View>: View {
    @EnvironmentObject private var store: GameStore
    // The directory publishes credential expiry separately from roster edits.
    @ObservedObject private var access: TeamSharingStore
    @AppStorage("bm.statistics.season.revision") private var revision = 0
    @State private var book: SeasonBook?
    @State private var query: SeasonQuery
    @State private var output: SeasonScope?
    @State private var failed = false
    @State private var saveError = false
    @State private var stale = false
    @State private var retry = 0
    let invalidate: () -> Void
    let didSave: (SeasonBook, SeasonBook) -> Void
    let content: (SeasonScope, @escaping (SeasonBook, SeasonQuery) -> Void) -> Content

    init(initialTeamID: UUID?, initialCupID: String? = nil, access: TeamSharingStore, invalidate: @escaping () -> Void,
         didSave: @escaping (SeasonBook, SeasonBook) -> Void = { _, _ in },
         @ViewBuilder content: @escaping (SeasonScope, @escaping (SeasonBook, SeasonQuery) -> Void) -> Content) {
        var initial = SeasonQuery(team: initialTeamID?.uuidString.lowercased())
        if let initialCupID { initial.chooseCup(initialCupID) }
        else { initial.chooseYear(MatchYear.current) }
        _query = State(initialValue: initial)
        self.access = access
        self.invalidate = invalidate
        self.didSave = didSave
        self.content = content
    }

    private struct Work: Equatable {
        let snapshot: SeasonSnapshot
        let query: SeasonQuery
        let book: SeasonBook?
        let retry: Int
    }

    var body: some View {
        let work = Work(snapshot: SeasonSnapshot(store), query: query, book: book, retry: retry)
        Group {
            if failed {
                VStack(spacing: 16) {
                    Text("无法读取统计范围").font(.headline)
                    Text("请核对比赛来源或赛会关联。原比赛和逐球记录已保留。")
                    Button("重试") { retry += 1; load() }.buttonStyle(SecondaryButtonStyle())
                }.padding()
            } else if let output, output.book == work.book, work.snapshot.canKeepShowing(output.snapshot) {
                content(output) { next, filter in commit(next, filter, replacing: output) }
            } else {
                ProgressView("正在统计比赛")
            }
        }
        .onAppear { if book == nil { load() } }
        .onChange(of: revision) { _ in load() }
        .onChange(of: work) { _ in invalidate() }
        .task(id: work) {
            guard let book = work.book else { return }
            let previous = output
            let operation = Task.detached(priority: .userInitiated) {
                try Task.checkCancellation()
                return try SeasonScope(snapshot: work.snapshot, book: book, query: work.query, previous: previous)
            }
            do {
                let value = try await withTaskCancellationHandler(operation: { try await operation.value },
                    onCancel: { operation.cancel() })
                guard !Task.isCancelled else { return }
                output = value
                if query != value.query { query = value.query }
                failed = false
            } catch {
                guard !Task.isCancelled else { return }
                output = nil
                failed = true
            }
        }
        .alert("暂时无法保存赛会或关联。原记录未变。", isPresented: $saveError) { Button("好") {} }
        .alert("比赛、权限或赛会已变动。请核对最新范围后再操作。", isPresented: $stale) { Button("好") {} }
    }

    private func load() {
        do {
            let value = try store.loadSeasonBook()
            if book == nil, query.team == nil { query.team = store.currentTeam?.id.uuidString.lowercased() }
            if let active = query.cup, !value.cups.contains(where: { $0.id == active }),
               !store.sharedSeasonCups.contains(where: { $0.id == active }) { query.chooseCup(nil) }
            book = value
            failed = false
        } catch { failed = true }
    }

    private func commit(_ next: SeasonBook, _ filter: SeasonQuery, replacing expected: SeasonScope) {
        do {
            guard book == expected.book else { throw SeasonBook.Problem.stale }
            if next != expected.book {
                try store.saveSeasonBook(next, replacing: expected.book, snapshot: expected.snapshot)
                book = next
                revision &+= 1
                didSave(expected.book, next)
            }
            query = filter
        } catch SeasonBook.Problem.stale {
            load()
            stale = true
        } catch { saveError = true }
    }
}
