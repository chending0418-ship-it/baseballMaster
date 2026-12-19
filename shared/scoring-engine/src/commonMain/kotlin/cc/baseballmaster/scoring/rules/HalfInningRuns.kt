package cc.baseballmaster.scoring.rules

private const val earnedReview = "自责分待复核，请核对本半局去掉失误和捕逸后的得分。"

internal const val splitEarnedReview = "本次判罚涉及多位投手。比分与失分已记录，自责分尚未分配。请在历史纠错中修改此条，逐投手复核。"

internal val PitchEntry.needsSplitEarnedReview: Boolean
    get() = kind == "adjudication" && earnedRunVersion == 1 && incomplete && reviewedAt == null && reviewNote == splitEarnedReview

internal val PitchEntry.needsEarnedRunReview: Boolean
    get() = needsSplitEarnedReview || incomplete && reviewedAt == null && reviewNote?.endsWith(earnedReview) == true

/** Runs charged on this play, without any deferred ER from an earlier play. */
internal val PitchEntry.earnedReviewPitchers: Map<String, Int>
    get() = HalfInningRuns.charges(this, excludeAutomatic = false)

internal val PitchEntry.earnedReviewLimits: Map<String, Int>
    get() = HalfInningRuns.charges(this, excludeAutomatic = earnedRunVersion == 1)

/**
 * OBR 9.16. Recreate the error-free paths from this half's immutable events.
 * The game already contains the real outs, score and runs allowed. Only the ER
 * increment for this operation (including guaranteed earlier runs) is replaced.
 * No extra mutable state needs to survive undo, a journal edit or a handoff.
 */
internal object HalfInningRuns {
    private val scoring = setOf(
        "play", "pitch", "runner", "intentionalWalk", "hitByPitch", "foulBunt",
        "droppedThirdStrike", "adjudication", "violation",
    )

    /** 9.16(g) The oldest liability travels to the lead survivor of a fielder's choice. */
    private fun choiceTransfers(ds: List<Decision>): List<Pair<Decision, Decision>> {
        if (ds.none { it.origin == 0 && it.destination != -1 } || ds.none { it.destination == -1 }) return emptyList()
        val order = ds.sortedByDescending { it.origin }
        return order.filter { it.destination != -1 }.zip(order)
    }

    fun transferChoice(g: Game, ds: List<Decision>) {
        val charges = g.runnerPitcherIDs.toMap()
        val unearned = g.unearnedRunnerIDs
        for ((runner, source) in choiceTransfers(ds)) {
            g.runnerPitcherIDs[runner.playerID] = charges[source.playerID] ?: g.pitcher.id
            if (source.playerID in unearned) g.unearnedRunnerIDs += runner.playerID
        }
    }

    /** Returns only the previous plays' ER. A manual ruling on this event cannot replace them. */
    fun update(
        g: Game,
        entry: PitchEntry,
        command: Command,
        earnedBefore: Map<String, Int>,
        priorRecords: List<RecordedCommand>,
    ): Map<String, Int> {
        if (command.earnedRunVersion != 1 || g.rules.mode != GameMode.standard ||
            entry.kind !in scoring || entry.decisions.isEmpty()) return emptyMap()
        val inHalf = g.entries.takeLastWhile { it.inning == entry.inning && it.isTop == entry.isTop }
        val runs = (if (entry.isTop) g.awayRunsByInning else g.homeRunsByInning).getOrNull(entry.inning - 1) ?: 0
        if (runs == 0) return emptyMap()
        fun unresolved(): Map<String, Int> {
            if (entry.runCount > 0 && command.adjudication == null) mark(g, entry.id)
            return emptyMap()
        }
        val start = inHalf.first()
        if (start.before?.outs != 0 || start.before.bases.filterNotNull().any { it !in start.automaticBefore } ||
            inHalf.sumOf { it.runCount } != runs) return unresolved()
        val records = priorRecords.takeLast(inHalf.size).associateBy { it.id }
        val half = Reconstruction()
        for (event in inHalf) {
            if (event.kind == "situation") return unresolved()
            if (event.kind == "pinchRunner" || event.kind == "lineup") {
                val before = event.before ?: return unresolved()
                val after = event.after ?: return unresolved()
                before.bases.zip(after.bases) { old, new ->
                    if (old != null && new != null && old != new) half.replace(old, new)
                }
            }
            if (event.kind !in scoring || event.decisions.isEmpty()) continue
            val record = records[event.id]
            val op = if (event.id == entry.id) command else record?.command ?: return unresolved()
            if (op.earnedRunVersion != 1 || !half.apply(event, op, record?.statisticsRuling)) return unresolved()
        }
        for ((pitcher, line) in g.pitching) {
            if (line.earnedRuns == (earnedBefore[pitcher] ?: 0) &&
                pitcher !in half.earned && pitcher !in half.recovered) continue
            val base = if (command.adjudication != null) line.earnedRuns
                else (earnedBefore[pitcher] ?: 0) + (half.earned[pitcher] ?: 0)
            line.earnedRuns = minOf(line.runs, base + (half.recovered[pitcher] ?: 0))
        }
        half.pending.filter { it.uncertain }.forEach { mark(g, it.event) }
        for (id in half.reconciled) {
            if (half.pending.none { it.event == id }) mark(g, id, resolved = true)
        }
        return half.recovered
    }

    private val PitchEntry.runCount: Int
        get() {
            val a = after ?: return 0
            val b = before ?: return 0
            return a.awayScore + a.homeScore - b.awayScore - b.homeScore
        }

    fun charges(e: PitchEntry, excludeAutomatic: Boolean): Map<String, Int> {
        val current = e.pitcherID ?: return emptyMap()
        val transferred = if (e.kind == "play" && e.outcome == Outcome.fieldersChoice && e.earnedRunVersion == 1)
            choiceTransfers(e.decisions).associate { (target, source) -> target.playerID to source }
        else emptyMap()
        val runs = mutableMapOf<String, Int>()
        for (move in e.scoringMoves()) {
            val source = transferred[move.playerID] ?: move
            val owner = if (source.origin == 0) current else e.runnerOwnersBefore[source.playerID] ?: current
            val charge = if (excludeAutomatic && move.playerID in e.automaticBefore) 0 else 1
            runs[owner] = (runs[owner] ?: 0) + charge
        }
        return runs
    }

    internal fun PitchEntry.scoringMoves() =
        decisions.filter { it.destination == 4 && (kind == "adjudication" || it.scoredBeforeThirdOut != false) }
            .take(runCount.coerceAtLeast(0))

    /** An RBI-only edit or one of two owners is not a complete ER review. */
    fun confirm(g: Game, id: String, ruling: StatisticsRuling, adjudication: Ruling?) {
        val entry = g.entries.lastOrNull { it.id == id } ?: return
        if (!entry.needsEarnedRunReview || ruling.earnedRuns.isEmpty()) return
        if (entry.needsSplitEarnedReview) {
            // History has checked the total and the per-owner limits. Missing
            // owners in a sparse iOS dictionary have zero earned runs.
            val final = requireNotNull(adjudication).isFinal
            g.entries = g.entries.map { if (it.id != id) it else it.copy(
                incomplete = !final,
                reviewNote = if (final) null else "投手责任已复核，裁判宣判待确认。",
            ) }
            return
        }
        val pitchers = entry.earnedReviewPitchers.keys
        if (pitchers.isNotEmpty() && ruling.earnedRuns.keys.containsAll(pitchers)) mark(g, id, resolved = true)
    }

    private fun mark(g: Game, id: String, resolved: Boolean = false) {
        val index = g.entries.indexOfLast { it.id == id }
        if (index < 0) return
        val event = g.entries[index]
        // Never erase another review reason or overwrite an adjudicator's note.
        if (event.reviewedAt != null) return
        val revised = if (resolved) {
            if (!event.needsEarnedRunReview) return
            event.copy(incomplete = event.reviewNote != earnedReview, reviewNote = null)
        } else {
            if (event.reviewNote != null) return
            val note = if (event.needsReview) "原记录待确认。$earnedReview" else earnedReview
            event.copy(incomplete = true, reviewNote = note)
        }
        g.entries = g.entries.toMutableList().apply { this[index] = revised }
    }

    // A runner may bat again before the earlier run is settled. Do not identify
    // a run awaiting reconstruction by this person's roster identity.
    private data class Early(val event: String, val pitcher: String, var base: Int, var uncertain: Boolean)

    private class Reconstruction {
        // Only changes from the actual bases are stored. A zero denotes a missed out.
        private val bases = mutableMapOf<String, Int>()
        private val excluded = mutableSetOf<String>()
        private val retired = mutableMapOf<String, Set<String>>()
        private val misses = mutableMapOf<String, Int>()
        val earned = mutableMapOf<String, Int>()
        val recovered = mutableMapOf<String, Int>()
        val pending = mutableListOf<Early>()
        val reconciled = mutableSetOf<String>()

        fun replace(old: String, new: String) {
            bases.remove(old)?.let { bases[new] = it }
            retired.remove(old)?.let { retired[new] = it }
            if (excluded.remove(old)) excluded.add(new)
        }

        fun apply(e: PitchEntry, c: Command, manual: StatisticsRuling?): Boolean {
            val before = e.before ?: return false
            val after = e.after ?: return false
            val pitcher = e.pitcherID ?: return false
            val batter = e.batterID ?: return false
            val pitch = e.playRuling?.pitchCase
            val call = e.playRuling?.battingCall
            val result = e.outcome.takeUnless { call == "interferenceAward" }
            if (result in setOf(Outcome.pending, Outcome.pendingOut, Outcome.other) ||
                c.kind == "droppedThirdStrike" && pitch == null ||
                c.kind == "runner" && (c.runnerKind == "uncertainLooseBall" ||
                    c.runnerKind == "defensiveErrorAdvance" && c.runnerErrorResponsibility == null &&
                        c.followUps.isEmpty() && pitch == null) ||
                c.adjudication?.let { !it.isFinal || it.previousPlay == "cancel" } == true) return false
            val scored = e.scoringMoves().map { it.playerID }.toSet()
            if (scored.size != e.runCount) return false
            val outs = e.decisions.filter { it.destination == -1 }
            val active = if (before.inning == after.inning && before.isTop == after.isTop && after.outs < 3)
                after.bases.filterNotNull().toSet() else emptySet()
            fun owner(id: String) = if (id == batter) pitcher else e.runnerOwnersBefore[id] ?: pitcher
            val owners = before.bases.filterNotNull().map(::owner).toSet() + pitcher + pending.map { it.pitcher }
            val transferred = if (result == Outcome.fieldersChoice)
                choiceTransfers(e.decisions).associate { (target, source) -> target.playerID to owner(source.playerID) }
            else emptyMap()
            val earlier = misses.toMap()
            // An award requested on the sheet can become a live hit when
            // everyone advances. Use the settled event, including in previews.
            val interference = if (c.kind == "play") call == "interferenceAward" else c.awardsFirstForInterference
            excluded += e.automaticBefore
            excluded += manual?.unearnedRunnerIDs.orEmpty()
            if (interference) excluded += batter
            for (out in outs) {
                val transfer = result == Outcome.fieldersChoice && batter in active
                if (transfer && out.playerID in excluded) excluded += batter
                val affected = retired.remove(out.playerID) ?: continue
                if (transfer) {
                    retired[batter] = affected
                    bases[batter] = 0
                } else {
                    // A real out on that same runner replaces the hypothetical one.
                    for (id in affected) misses[id] = misses.getValue(id) - 1
                }
            }
            fun missed(id: String) {
                if (id in retired) return
                retired[id] = owners
                bases[id] = 0
                for (p in owners) misses[p] = (misses[p] ?: 0) + 1
            }
            if (!interference && (batter in active || batter in scored) &&
                (result == Outcome.error || call in setOf("sacrificeError", "doublePlayDrop") ||
                    pitch in setOf("thirdStrikePB", "thirdStrikeThrowError", "thirdStrikeCatchError"))) missed(batter)
            for (d in e.decisions) if (d.advancesFromBase && d.runnerDefense is RunnerDefenseCredit.CaughtStealing)
                missed(d.playerID)
            fun eligible(id: String): Boolean {
                if (before.outs + (earlier[id] ?: 0) >= 3) return false
                val real = before.outs + outs.size
                val unused = misses[id] ?: 0
                // A legitimate run on a time play precedes the real third out.
                return real + unused < 3 || real == 3 && unused == 0
            }

            earned.clear()
            recovered.clear()
            val next = mutableListOf<Early>()
            val errors = e.followUps.filter { it.kind.isError }.flatMap { it.legs }.map { it.origin }.toSet()
            val forced = (c.kind == "pitch" && c.pitch == PitchAction.ball && before.balls == 3 ||
                c.kind == "intentionalWalk" || c.kind == "hitByPitch") && pitch != "fourthBallWP"
            val hold = c.runnerKind in setOf("passedBall", "defensiveErrorAdvance") ||
                pitch == "thirdStrikePB" || result == Outcome.error || interference
            var trailing = 0
            for (d in e.decisions.sortedBy { it.origin }) {
                val id = d.playerID
                val actual = when (id) {
                    in scored -> 4
                    in active -> after.bases.indexOf(id) + 1
                    else -> continue
                }
                val error = d.origin in errors || d.cause == "error" || call?.startsWith("award") == true
                val prior = bases[id] ?: d.origin
                val minimum = if (trailing == 0) 0 else minOf(4, trailing + 1)
                val clean = when {
                    bases[id] == 0 -> 0
                    result == Outcome.homeRun || result == Outcome.triple && d.origin > 0 && actual == 4 -> 4
                    forced -> maxOf(prior, if (d.origin == 0) 1 else minimum)
                    else -> {
                        val destination = when {
                            hold -> d.origin
                            !error -> actual
                            d.origin == 0 -> when (result) {
                                Outcome.single -> 1
                                Outcome.double -> 2
                                Outcome.triple -> 3
                                else -> 0
                            }
                            else -> c.decisions?.firstOrNull { it.origin == d.origin }?.arrivedAt
                                ?.takeIf { it < actual } ?: d.origin
                        }
                        minOf(actual, maxOf(minimum, prior + (destination - d.origin).coerceAtLeast(0)))
                    }
                }
                if (clean > 0) trailing = clean
                if (actual < 4) {
                    bases[id] = clean
                    continue
                }
                val p = transferred[id] ?: owner(id)
                if (c.adjudication != null || manual?.earnedRuns?.containsKey(p) == true ||
                    !eligible(p) || id in excluded || clean == 0) continue
                if (clean == 4) earned[p] = (earned[p] ?: 0) + 1
                else next += Early(e.id, p, clean, result != null && !error)
            }
            // A scored runner ahead of the real baserunners may still be on a
            // virtual base. A later hit or force can now guarantee that run.
            for (run in pending) {
                if (!eligible(run.pitcher)) continue
                if (result == Outcome.homeRun || result == Outcome.triple || trailing >= 3) {
                    recovered[run.pitcher] = (recovered[run.pitcher] ?: 0) + 1
                    reconciled += run.event
                    trailing = 4
                } else {
                    if (trailing > 0) run.base = maxOf(run.base, trailing + 1)
                    if (result?.isHit == true || result == Outcome.sacrificeFly || result == Outcome.sacrificeBunt)
                        run.uncertain = true
                    trailing = run.base
                    next += run
                }
            }
            pending.clear()
            pending += next
            bases.keys.retainAll(active)
            retired.keys.retainAll(active)
            excluded.retainAll(active)
            return true
        }
    }
}
