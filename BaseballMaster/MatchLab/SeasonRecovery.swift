import Foundation

/// An optional sidecar for a confirmed team mapping and cup membership.
/// Never changes a game or assigns ownership based on a team name.
struct SeasonRecovery: Codable, Equatable {
    struct Link: Codable, Equatable {
        let source: String
        let local: String?
    }
    struct Competition: Codable, Equatable {
        let id, title: String
        let teamIds, gameIds: [String]
    }
    let version: Int
    let teams: [Link]
    let cups: [Competition]

    enum Issue: Error, Equatable {
        case unsupported, invalid, missing, conflict, stale
    }
    struct Preview {
        fileprivate let incoming: SeasonRecovery
        fileprivate let original: SeasonBook
        fileprivate let visibleGames: Set<String>
        fileprivate let visibleTeams: Set<String>
        let unresolved: Set<String>
        let conflicts: Set<String>
        let unavailableGames: Set<String>

        var ready: Bool { unresolved.isEmpty && conflicts.isEmpty && unavailableGames.isEmpty }

        func commit(to url: URL, games: Set<String>, teams: Set<String>,
                    confirmed: [String: String] = [:]) throws -> SeasonBook {
            var book = try SeasonBook.load(from: url)
            guard book == original, games == visibleGames, teams == visibleTeams else { throw Issue.stale }
            guard conflicts.isEmpty else { throw Issue.conflict }
            guard unavailableGames.isEmpty, Set(confirmed.keys) == unresolved else { throw Issue.missing }
            for link in incoming.teams {
                guard let local = confirmed[link.source] ?? link.local, teams.contains(local) else { throw Issue.missing }
                guard book.teamLinks[link.source].map({ $0 == local }) ?? true else { throw Issue.conflict }
                book.teamLinks[link.source] = local
            }
            for entry in incoming.cups {
                let existing = book.cups.first { $0.id == entry.id }
                let all = Set(existing?.members ?? []).union(entry.gameIds)
                try book.save(SeasonCup(id: entry.id, name: entry.title, members: all.sorted()),
                              visible: games, transfer: false)
            }
            if book != original { try book.persist(to: url) }
            return book
        }
    }

    func preview(book: SeasonBook, games: Set<String>, locals: Set<String>) throws -> Preview {
        guard version == 1 else { throw Issue.unsupported }
        func valid(_ ids: [String]) -> Bool {
            Set(ids).count == ids.count && ids.allSatisfy { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        }
        guard valid(teams.map(\.source)), valid(cups.map(\.id)), valid(cups.flatMap(\.gameIds)),
              cups.allSatisfy({ !$0.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && valid($0.teamIds) }) else {
            throw Issue.invalid
        }
        var unresolved = Set<String>(), conflicts = Set<String>()
        for link in teams {
            if let old = book.teamLinks[link.source], let incoming = link.local, old != incoming {
                conflicts.insert(link.source)
            } else if link.local.map(locals.contains) != true {
                unresolved.insert(link.source)
            }
        }
        for value in cups {
            let cup = SeasonCup(id: value.id, name: value.title, members: value.gameIds)
            if let old = book.cups.first(where: { $0.id == value.id }), old.name != value.title {
                conflicts.insert(value.id)
            }
            conflicts.formUnion(book.conflicts(cup).flatMap(\.members))
        }
        return Preview(incoming: self, original: book, visibleGames: games, visibleTeams: locals,
                       unresolved: unresolved, conflicts: conflicts, unavailableGames: Set(cups.flatMap(\.gameIds)).subtracting(games))
    }
}
