import SwiftUI

struct SeasonLinkScreen: View {
    let input: SeasonRequest
    let catalog: SeasonResult
    let book: SeasonBook
    let save: (SeasonBook, SeasonQuery) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var player = false
    @State private var source = ""
    @State private var target = ""
    @State private var review: SeasonResult?
    @State private var invalid = false
    @State private var loading = false

    @State private var chosenTeam: String?
    private var team: String { chosenTeam ?? input.query.team ?? "" }
    private var people: [SeasonClub] {
        var seen = Set<String>()
        let players = input.games.flatMap { $0.players ?? [] }.filter { item in
            (book.teamLinks[item.team] ?? item.team) == team && seen.insert(item.id).inserted
        }
        return players.map { SeasonClub(id: $0.id, name: "#\($0.number) \($0.name)") }
    }
    private var options: [SeasonClub] {
        let list = player ? people : input.teams
        let names = Dictionary(grouping: list, by: \.name)
        return list.map { item in
            let same = (names[item.name]?.count ?? 0) > 1
            return SeasonClub(id: item.id, name: same ? "\(item.name) · \(item.id.prefix(5))" : item.name)
        }
    }
    private var links: [SeasonPlayerLink] {
        if player { return book.playerLinks.filter { $0.team == team } }
        return book.teamLinks.map { SeasonPlayerLink(team: "", from: $0.key, to: $0.value) }.sorted { $0.from < $1.from }
    }

    var body: some View {
        let linked = Set(links.map(\.from))
        let available = options.filter { !linked.contains($0.id) }
        Form {
            Section {
                Picker("合并统计的对象", selection: $player) {
                    Text("球队").tag(false)
                    Text("球员").tag(true)
                }.pickerStyle(.segmented)
                if player && catalog.teams.count > 1 {
                    Picker("球队", selection: Binding(get: { team }, set: {
                        chosenTeam = $0
                        source = ""; target = ""; reset()
                    })) {
                        ForEach(catalog.teams) { item in Text(item.name).tag(item.id) }
                    }.accessibilityIdentifier("merge-stats-team")
                }
                Text(player ? "同一名球员有两份记录？" : "同一支球队有两份记录？")
                    .font(.headline)
                Text(player ? "例如，球员换了背号后又建了一份资料。选出「\(catalog.name(team))」里这名球员的两份记录，就能一起看个人数据。" :
                     "例如，球队改名后，新旧队名下都有比赛。把旧队名下的比赛计入新队名，就能一起看战绩。")
                    .font(.subheadline)
                Text("先预览，确认后才在本机生效。原比赛和名单不变，随时可以解除。")
                    .font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                if available.count < 2 {
                    Text(player ? "当前球队没有其他可选球员。" : "没有其他可选球队。")
                        .foregroundStyle(BMTheme.secondaryText)
                } else {
                    choice(player ? "原球员记录" : "原球队记录", value: $source, items: available)
                    choice(player ? "计入球员" : "计入球队", value: $target, items: available.filter { $0.id != source })
                    Button("预览合并统计") { loading = true }
                        .disabled(source.isEmpty || target.isEmpty || source == target || loading)
                }
            }
            if let review {
                Section("预览 · 计入\(name(target)) · 共 \(review.ids.count) 场") {
                    ForEach(review.matches) { match in SeasonMatchRow(result: review, match: match) }
                    Button(player ? "确认为同一球员" : "确认为同一球队") { apply(updated) }
                }
            }
            if invalid {
                Text("两份档案有重复出场或关联冲突，请核对后再试。").foregroundStyle(BMTheme.orange)
            }
            if !links.isEmpty {
                Section("已合并统计") {
                    ForEach(links, id: \.from) { link in
                        HStack {
                            Text("\(name(link.from)) → \(name(link.to))")
                            Spacer()
                            Button("解除") {
                                var change = book
                                if player { change.playerLinks.removeAll { $0 == link } }
                                else { change.teamLinks[link.from] = nil }
                                apply(change)
                            }
                        }
                    }
                }
            }
        }.scrollContentBackground(.hidden).bmScreenBackground()
        .navigationTitle("合并统计").navigationBarTitleDisplayMode(.inline).toolbar { SeasonDone() }
        .onChange(of: player) { _ in source = ""; target = ""; reset() }
        .onChange(of: source) { if $0 == target { target = "" }; reset() }
        .onChange(of: target) { _ in reset() }
        .task(id: loading) {
            guard loading else { return }
            let change = updated
            var test = input
            test.playerLinks = change.playerLinks
            test.teamLinks = change.teamLinks
            test.query = SeasonQuery(team: player ? team : target, summaryOnly: true)
            let result = await Task.detached(priority: .userInitiated) { [test] in try? test.evaluate() }.value
            guard !Task.isCancelled else { return }
            review = result
            invalid = result == nil
            loading = false
        }
    }

    private func choice(_ label: String, value: Binding<String>, items: [SeasonClub]) -> some View {
        Picker(label, selection: value) {
            Text("请选择").tag("")
            ForEach(items) { item in
                Text(item.name).tag(item.id)
            }
        }
    }
    private func name(_ key: String) -> String { options.first { $0.id == key }?.name ?? "暂不可见" }
    private func reset() { loading = false; review = nil; invalid = false }
    private var updated: SeasonBook {
        var change = book
        if player { change.playerLinks.append(SeasonPlayerLink(team: team, from: source, to: target)) }
        else { change.teamLinks[source] = target }
        return change
    }
    private func apply(_ change: SeasonBook) {
        var next = input.query
        if let current = next.team, let canonical = change.teamLinks[current] { next.chooseTeam(canonical) }
        save(change, next)
    }
}
