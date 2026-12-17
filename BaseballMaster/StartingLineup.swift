import Foundation

extension GameRules {
    var separateDesignatedHitter: Bool { designatedHitterEnabled && !twoWayPlayerEnabled }
}

extension StoredGame {
    /// Before 3.2 the saved defensive slots did not carry the actual DH.
    /// Recover only from the original batting order, never from roster sorting.
    func savedStartingLineup(home: Bool) -> [LineupAssignment] {
        var slots = (isObservation ? !home : isHome == home) ? lineup : (secondaryLineup ?? [])
        guard rules.separateDesignatedHitter,
              let p = slots.firstIndex(where: { $0.position == .pitcher }),
              slots[p].designatedHitterID == nil else { return slots }
        let original = state.historyJournal?.operations.first?.context
        let order = home ? (original?.homeOrder ?? state.homeBattingOrderIDs)
                         : (original?.awayOrder ?? state.awayBattingOrderIDs)
        let defense = home ? (original?.homeFielders ?? state.homeFieldingPlayerIDs)
                           : (original?.awayFielders ?? state.awayFieldingPlayerIDs)
        guard let defense, Set(defense) == Set(slots.map(\.playerID)),
              order.count == slots.count, Set(order).count == order.count,
              Set(order).subtracting(defense).count == 1,
              !order.contains(slots[p].playerID),
              let index = order.indices.first(where: { $0 + 1 == slots[p].battingOrder }),
              !defense.contains(order[index]) else { return slots }
        slots[p].designatedHitterID = order[index]
        return slots
    }
}

/// One slot per batting turn. A separate DH shares a slot with the non-batting
/// pitcher so older archives keep their original nine defensive assignments.
struct StartingLineup {
    let slots: [LineupAssignment]
    var pitcherIndex: Int? { slots.firstIndex { $0.position == .pitcher } }
    var pitcherID: UUID? { pitcherIndex.map { slots[$0].playerID } }
    var hitterID: UUID? { pitcherIndex.flatMap { slots[$0].designatedHitterID } }
    var selected: Set<UUID> { Set(slots.map(\.playerID) + slots.compactMap(\.designatedHitterID)) }

    func validationMessage(team: Team, rules: GameRules) -> String? {
        guard rules.separateDesignatedHitter else { return nil }
        let available = Set(team.players.map(\.id))
        guard let p = pitcherIndex else { return "请指定先发投手。" }
        guard available.contains(slots[p].playerID) else { return "原投手不在名单中，请重新指定先发投手。" }
        guard let dh = hitterID else { return "请指定第 \(p + 1) 棒的 DH。" }
        guard available.contains(dh) else { return "原 DH 不在名单中，请重新指定第 \(p + 1) 棒的 DH。" }
        guard !slots.contains(where: { $0.playerID == dh }), slots.compactMap(\.designatedHitterID).count == 1 else {
            return "指定打击 DH 不能同时守备或重复上场。"
        }
        guard Set(slots.map(\.battingOrder)) == Set(slots.indices.map { $0 + 1 }) else {
            return "请核对第 1 至 \(rules.fieldersCount) 棒，不能重复或缺少棒次。"
        }
        for slot in slots where !available.contains(slot.playerID) {
            return "第 \(slot.battingOrder) 棒的\(slot.position?.fullName ?? "球员")不在名单中，请重新指定。"
        }
        if rules.fieldersCount == 9, let missing = rules.positions.first(where: { position in
            !slots.contains(where: { $0.position == position })
        }) { return "缺少\(missing.fullName)，请检查守位。" }
        return nil
    }

    /// Swap roles in one proposed edit. The caller previews all affected slots
    /// before committing. When there is no DH yet the vacated position needs a
    /// specifically chosen replacement.
    func selectingPitcher(_ id: UUID) -> [LineupAssignment]? {
        guard let p = pitcherIndex, slots[p].playerID != id else { return nil }
        var next = slots
        if id == hitterID {
            next[p].designatedHitterID = slots[p].playerID
        } else if let other = slots.firstIndex(where: { $0.playerID == id }) {
            next[other].playerID = slots[p].playerID
        }
        next[p].playerID = id
        return next
    }

    func selectingDH(_ id: UUID, atOwnSlot: Bool = false, replacement: UUID? = nil) -> [LineupAssignment]? {
        guard let p = pitcherIndex, id != hitterID else { return nil }
        if id == pitcherID {
            guard let hitterID else { return nil }
            return selectingPitcher(hitterID)
        }
        var next = slots
        next[p].designatedHitterID = id
        if let other = slots.firstIndex(where: { $0.playerID == id }) {
            guard let substitute = replacement ?? hitterID, !slots.contains(where: { $0.playerID == substitute }) else { return nil }
            next[other].playerID = substitute
            if atOwnSlot {
                next.swapAt(p, other)
                next[p].battingOrder = p + 1
                next[other].battingOrder = other + 1
            }
        }
        return next
    }

    func summary(for team: Team) -> String? {
        guard let p = pitcherIndex, let pitcher = team.players.first(where: { $0.id == pitcherID }),
              let hitter = team.players.first(where: { $0.id == hitterID }) else { return nil }
        return "\(team.shortName) · 投手 \(pitcher.compactName)，第 \(p + 1) 棒 DH \(hitter.compactName)"
    }
}

extension LiveLineupDraft {
    /// Used for both the local pregame editor and the lineup scorer's opening proposal.
    @discardableResult
    mutating func swapStartingDH(with fielderID: UUID) -> Bool {
        guard isPregame, !allowsTwoWayPlayer, let designatedHitterID, let pitcherID,
              let incoming = player(fielderID), let dhIndex = players.firstIndex(where: { $0.id == designatedHitterID }),
              let fieldIndex = fieldingIDs.firstIndex(of: fielderID),
              let orderIndex = battingOrderIDs.firstIndex(of: designatedHitterID) else { return false }
        if fielderID == pitcherID {
            battingOrderIDs[orderIndex] = pitcherID
            self.pitcherID = designatedHitterID
        } else if !battingOrderIDs.contains(fielderID) {
            return false
        }
        self.designatedHitterID = fielderID
        fieldingIDs[fieldIndex] = designatedHitterID
        players[dhIndex].primaryPosition = incoming.primaryPosition
        batterAnchorID = battingOrderIDs.first
        changes.append("\(incoming.compactName) 担任 DH，\(players[dhIndex].compactName) 接替\(incoming.primaryPosition.fullName)")
        return true
    }
}

extension GameStore {
    /// The shared opening frame carries rosters and batting/fielding IDs, not
    /// local LineupAssignment objects. Check both sides before accepting it.
    func openingDHMessage(_ state: GameState, rules: GameRules) -> String? {
        guard rules.separateDesignatedHitter else { return nil }
        for home in [false, true] {
            let team = home ? state.homeTeam : state.awayTeam
            let defense = home ? state.homeFieldingPlayerIDs : state.awayFieldingPlayerIDs
            let slots = state.startingAssignments(for: team.id, rules: rules)
            if let problem = lineupValidationMessage(slots, team: team, rules: rules) { return problem }
            guard let defense, defense.count == slots.count,
                  Set(defense) == Set(slots.map(\.playerID)),
                  StartingLineup(slots: slots).pitcherID == (home ? state.activeHomePitcherID : state.activeAwayPitcherID) else {
                return "\(team.shortName) · 先发投手和守备名单不一致，请重新确认。"
            }
        }
        return nil
    }
}
