import Foundation

/// Android preserves the immutable Apple import and the updated v7 file.
/// The Android projection alone cannot reconstruct all Apple event identities.
enum AndroidSourceReturn {
    private struct SourceMarker: Decodable { let appleSourceID: String? }

    @MainActor
    static func recover(_ device: AndroidBackupReader.Device, base: BackupMergeSource) throws -> BackupMergeSource {
        let decoder = JSONDecoder()
        let links = device.appleSources ?? []
        let sources = device.appleBackups ?? []
        let invalid = LocalDataError.invalid("Android 备份与原始 Apple 资料不一致，请重新导出。")
        let games = Dictionary(uniqueKeysWithValues: device.games.map { ($0.id.lowercased(), $0) })
        var owners = [String: String]()
        for entry in links {
            let id = entry.gameID.lowercased()
            guard games[id] != nil, owners.updateValue(entry.backupID, forKey: id) == nil else { throw invalid }
        }
        for (id, game) in games {
            let marker = try decoder.decode(SourceMarker.self, from: Data(game.payload.utf8))
            guard marker.appleSourceID == owners[id] else { throw invalid }
        }
        guard !sources.isEmpty || !links.isEmpty else { return base }
        let drafts = Set(device.drafts.map { $0.gameID.lowercased() })
        guard Set(sources.map(\.id)).count == sources.count,
              Set(owners.values).isSubset(of: Set(sources.map(\.id))),
              drafts.isDisjoint(with: owners.keys) else { throw invalid }
        let snapshot = base.snapshot
        var returned = [StoredGame]()
        var seasons = snapshot.seasons
        var returnedSeasons = [String: Season]()
        var records = [PlayerGameRecord]()
        var byRecordID = [UUID: PlayerGameRecord]()
        let deviceOwners = Dictionary(uniqueKeysWithValues: snapshot.teams.flatMap { team in
            team.players.map { ($0.id, team.id) }
        })
        var recovered = Set<String>()
        for source in sources {
            guard LocalBackup.digest(source.original) == source.id else { throw invalid }
            let initial = try decoder.decode(LocalBackup.self, from: source.original).playableSnapshot()
            let latest = try decoder.decode(LocalBackup.self, from: source.current).playableSnapshot()
            guard initial.games.count == source.gameCount, initial.games.map(\.id) == latest.games.map(\.id),
                  initial.teams == latest.teams, initial.opponentTeams == latest.opponentTeams,
                  initial.currentTeamID == latest.currentTeamID, initial.archivedTeams == latest.archivedTeams,
                  initial.seasons == latest.seasons, initial.playerGameRecords == latest.playerGameRecords else { throw invalid }
            // A source may consist solely of personal entries. They have no game
            // mapping in appleSources, but must belong to the same roster in both files.
            let ownersByPlayer = Dictionary(uniqueKeysWithValues: latest.teams.flatMap { team in
                team.players.map { ($0.id, team.id) }
            })
            let sourceSeasons = Dictionary(uniqueKeysWithValues: latest.seasons.map { ($0.id, $0) })
            let needed = Set(latest.games.map(\.seasonID) + latest.playerGameRecords.map(\.seasonID))
            for id in needed {
                guard let season = sourceSeasons[id] else { continue }
                if let existing = returnedSeasons[id], existing != season { throw invalid }
                returnedSeasons[id] = season
            }
            for record in latest.playerGameRecords {
                guard let owner = ownersByPlayer[record.playerID], deviceOwners[record.playerID] == owner,
                      sourceSeasons[record.seasonID] != nil else { throw invalid }
                if let existing = byRecordID[record.id] {
                    guard existing == record else { throw invalid }
                } else {
                    records.append(record)
                    byRecordID[record.id] = record
                }
            }
            for (before, after) in zip(initial.games, latest.games) {
                let key = after.id.uuidString.lowercased()
                let change = BackupGameVersion.compare(local: before, incoming: after)
                guard change == .identical || change == .continuation, owners[key] == source.id,
                      let row = games[key], [4, 5].contains(row.payloadVersion),
                      row.revision == (after.revision ?? 0), recovered.insert(key).inserted else { throw invalid }
                let payload = Data(row.payload.utf8)
                let match = try decoder.decode(AndroidBackupReader.Match.self, from: payload)
                guard match.isScheduled == (after.status == .scheduled), match.isFinal == after.state.isFinal,
                      match.ourTeamID.flatMap(UUID.init(uuidString:)) == after.ourTeamID,
                      match.postgameSharingChoice?.teamID == nil, match.postgameSharingChoice?.teamName == nil else { throw invalid }
                try AndroidGameReplay.verifySource(after, match, payload)
                returned.append(after)
            }
        }
        guard recovered == Set(owners.keys) else { throw invalid }
        seasons.removeAll { returnedSeasons[$0.id] != nil }
        seasons += returnedSeasons.values.sorted { $0.id < $1.id }
        let merged = RosterSnapshot(teams: snapshot.teams, opponentTeams: snapshot.opponentTeams,
            currentTeamID: snapshot.currentTeamID, seasons: seasons, playerGameRecords: records,
            games: snapshot.games + returned)
        try LocalBackup.validate(merged)
        return BackupMergeSource(name: base.name, createdAt: base.createdAt, snapshot: merged,
            unavailable: base.unavailable.filter { !recovered.contains($0.id.lowercased()) },
            teamCount: base.teamCount, playerCount: base.playerCount, seasonCount: seasons.count, ongoingCount: base.ongoingCount)
    }
}
