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

    private var team: String { input.query.team ?? "" }
    private var people: [SeasonClub] {
        var seen = Set<String>()
        let players = input.games.flatMap { $0.players ?? [] }.filter { item in
            (book.teamLinks[item.team] ?? item.team) == team && seen.insert(item.id).inserted
        }
        return players.map { SeasonClub(id: $0.id, name: "#\($0.number) \($0.name)") }
    }
    private var options: [SeasonClub] {
        let list = player ? people : input.teams
        return list.map { item in
            let same = list.contains { $0.name == item.name && $0.id != item.id }
            return SeasonClub(id: item.id, name: same ? "\(item.name) · \(item.id.prefix(5))" : item.name)
        }
    }
    private var links: [SeasonPlayerLink] {
        if player { return book.playerLinks.filter { $0.team == team } }
        return book.teamLinks.map { SeasonPlayerLink(team: "", from: $0.key, to: $0.value) }.sorted { $0.from < $1.from }
    }

    var body: some View {
        Form {
            Section {
                Picker("关联类型", selection: $player) {
                    Text("球队").tag(false)
                    Text("球员").tag(true)
                }.pickerStyle(.segmented)
                Text(player ? "仅在「\(catalog.name(team))」的比赛中归并统计。" : "关联只影响本机统计，球队资料和原比赛保持不变。")
                    .font(.subheadline).foregroundStyle(BMTheme.secondaryText)
                choice("原档案", value: $source)
                choice("归入档案", value: $target)
                Button("预览关联") { loading = true }
                    .disabled(source.isEmpty || target.isEmpty || source == target || loading)
            }
            if let review {
                Section("关联后 · 共 \(review.ids.count) 场") {
                    ForEach(review.matches) { match in SeasonMatchRow(result: review, match: match) }
                    Button(player ? "确认为同一球员" : "确认为同一球队") { apply(updated) }
                }
            }
            if invalid {
                Text("两份档案有重复出场或关联冲突，请核对后再试。").foregroundStyle(BMTheme.orange)
            }
            if !links.isEmpty {
                Section("已确认的关联") {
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
        .navigationTitle("关联球队和球员").navigationBarTitleDisplayMode(.inline).toolbar { SeasonDone() }
        .onChange(of: player) { _ in source = ""; target = ""; reset() }
        .onChange(of: source) { _ in reset() }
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

    private func choice(_ label: String, value: Binding<String>) -> some View {
        Picker(label, selection: value) {
            Text("请选择").tag("")
            ForEach(options.filter { item in !links.contains { $0.from == item.id } }) { item in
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
