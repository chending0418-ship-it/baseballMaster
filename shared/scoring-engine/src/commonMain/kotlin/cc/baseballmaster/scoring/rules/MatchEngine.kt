package cc.baseballmaster.scoring.rules

import kotlin.math.min

// The engine replaces immutable histories, orders and sets. Detach every
// in-place mutable part before running a command, including player snapshots.
// This avoids a JSON round trip through the entire journal for every pitch.
internal fun Game.detachedScoringState(): Game = copy(
    home = home.copy(players = home.players.map { it.copy() }),
    away = away.copy(players = away.players.map { it.copy() }),
    batting = batting.mapValuesTo(linkedMapOf()) { it.value.copy() },
    pitching = pitching.mapValuesTo(linkedMapOf()) { it.value.copy() },
    fielding = fielding.mapValuesTo(linkedMapOf()) { it.value.copy() },
    runnerPitcherIDs = runnerPitcherIDs.toMutableMap(),
    pitcherInnings = pitcherInnings.toMutableMap(),
)

private val appleSourcePattern = Regex("[a-f0-9]{64}")

// Validate the complete position after each command. A separate set per
// lineup lets bases, fielders and batting order reuse the same player IDs.
internal fun Game.validatePlayingState() {
    require(appleSourceID?.let { appleSourcePattern.matches(it) } != false) { "iOS 来源编号无效" }
    require(home.players.isNotEmpty() && away.players.isNotEmpty() && home.id != away.id)
    val homeIDs = HashSet<String>(home.players.size * 2)
    val awayIDs = HashSet<String>(away.players.size * 2)
    for (player in home.players) require(homeIDs.add(player.id))
    for (player in away.players) require(player.id !in homeIDs && awayIDs.add(player.id))
    validateScore()
    val seen = HashSet<String>(rules.fielders * 2)
    fun lineup(ids: Set<String>, positions: Map<Int, String>?, order: List<String>?) {
        if (positions != null) {
            seen.clear()
            require(positions.size == rules.fielders)
            for ((position, id) in positions)
                require(position in 1..rules.fielders && id in ids && seen.add(id))
        }
        // A missing order uses the team's already validated roster.
        if (order != null) {
            seen.clear()
            require(order.isNotEmpty())
            for (id in order) require(id in ids && seen.add(id))
        }
    }
    lineup(homeIDs, homePositions, homeOrder)
    lineup(awayIDs, awayPositions, awayOrder)
}

private fun Game.validateScore() {
    require(bases.size == 3)
    for (i in bases.indices) {
        val id = bases[i] ?: continue
        require(battingTeam.players.any { it.id == id } && bases.indexOf(id) == i)
    }
    require(balls in 0..3 && strikes in 0..2 && outs in 0..3 && inning >= 1)
    require(homeRunsByInning.sum() == homeRuns && awayRunsByInning.sum() == awayRuns)
    require(homeRuns >= 0 && awayRuns >= 0 && homeRunsByInning.all { it >= 0 } && awayRunsByInning.all { it >= 0 })
}

/**
 * Owned by one unobserved replay. Only consecutive pitches may reuse an
 * already validated lineup. Substitutions, cancellations, persisted snapshots
 * and external observers always take the full path. The first pitch after
 * switching sides builds fresh defensive credit, even without a substitution.
 */
internal class ReplayPitches {
    private var checked: Game? = null
    private var defense: Team? = null
    private var fielders: List<Participant>? = null
    private var entries: ArrayList<PitchEntry>? = null

    fun participants(g: Game): List<Participant> {
        if (defense !== g.fieldingTeam) {
            defense = g.fieldingTeam
            fielders = g.defensiveSnapshot()
        }
        return checkNotNull(fielders)
    }

    fun append(g: Game, entry: PitchEntry) {
        // An earned-run ruling may have replaced earlier entries.
        if (entries !== g.entries) entries = ArrayList(g.entries)
        val buffer = checkNotNull(entries)
        buffer.add(entry)
        g.entries = buffer
    }

    fun validate(g: Game) {
        if (checked === g) {
            // A pitch changes the count, half, runners and score, never the roster.
            g.validateScore()
        } else {
            g.validate()
            if (g.sharedRosterOrigin == null && !g.scheduledSetupPending && g.scheduleVenue == null) checked = g
        }
    }
}

private fun Game.defensiveSnapshot() = fieldingPositions.map { (pos, pid) ->
    val p = fieldingTeam.players.first { it.id == pid }
    Participant(pos, p.id, p.name, p.number)
}

/** Copy-on-write command processor. No persistence or UI side effects. */
internal object MatchEngine {
    internal fun checkpoint(game: Game) = GameJson.encodeToString(checkpointState(game))

    internal fun checkpointState(game: Game) = game.detachedScoringState().apply {
        restorePitcherInningUsage()
        journal = emptyList()
        cursor = 0
        checkpoint = null
        correctionRevisions = emptyList()
        historyRevisions = emptyList()
        correctionBoundary = 0
    }

    /** A presentation choice; switching modes never removes scoring history or redo. */
    fun changeRecordingMethod(input: Game, method: String, at: Long = input.nextTick()): Game {
        require(method in setOf("traditional", "situation"))
        require(!input.isFinal && !input.isScheduled && input.pendingDecision == null) { "请先处理终场或半局确认" }
        require(input.appleSourceID == null) { "这场 iOS 来源比赛暂不支持切换记录方式" }
        if (input.rules.recordingMethod == method) return input
        return input.copy(
            rules = input.rules.copy(recordingMethod = method),
            revision = input.revision + 1,
            updatedAt = at,
        ).also { it.validate() }
    }

    fun apply(input: Game, command: Command, id: String = input.nextOperationID("pitch"),
              preserveVersion: Boolean = false): Game {
        require(!input.scheduledSetupPending) { "请先完成预告比赛的名单、规则和阵容设置" }
        require(command.kind != "reopen" || !input.requiresLegacyResumeConfirmation || command.flag) {
            "旧比赛缺少结束阶段，请先核对局次、棒次及垒况"
        }
        require(
            id.isNotBlank() &&
                input.journal.none { it.id == id } &&
                input.entries.none { it.id == id }
        ) {
            "重复操作"
        }
        require(command.at >= 0L)
        val timed = if (command.at == 0L) command.copy(at = input.nextTick()) else command
        val cmd = if (preserveVersion) timed else timed.withEarnedRunVersion(input)
        val start = input.checkpoint ?: checkpoint(input)
        val base =
            if (cmd.kind == "adjudication" && cmd.adjudication?.previousPlay == "cancel") {
                require(input.cursor > 0) { "没有可以取消的上一结果" }
                replay(input, input.journal, input.cursor - 1)
            } else if (cmd.kind == "review" && input.checkpoint != null)
                replay(input, input.journal, input.cursor)
            else input.detachedScoringState()
        if (base.rules.recordingMethod != input.rules.recordingMethod) base.keepRecordingMethod(input)
        val result = Session(base, cmd, id, validateNewLineupReplacements = true).run()
        result.journal =
            input.journal.take(input.cursor) +
                RecordedCommand(
                    id,
                    if (cmd.kind == "play") cmd.copy(playRuling = result.entries.last().playRuling) else cmd,
                    input.batter.id,
                    input.bases,
                    context = HistoryContext.capture(input),
                )
        result.cursor = result.journal.size
        result.checkpoint = start
        result.revision = input.revision + 1
        result.updatedAt = cmd.at
        result.validate()
        return result
    }

    private fun replay(
        input: Game,
        records: List<RecordedCommand>,
        cursor: Int,
        strict: Boolean = false,
    ): Game {
        val preview = History.run(input, records, cursor, strict)
        check(preview.canSave) { preview.conflict ?: "无法重放记录" }
        return preview.game!!.also { state ->
            if (cursor == 0 && input.clockHasStarted) {
                state.clockHasStarted = true
                state.clockElapsedMs = input.clockElapsedMs
                state.clockRunningSince = input.clockRunningSince
                // The first scoring command can start Play Ball. Undoing the
                // pitch preserves both the clock and the confirmed mound entry.
                val opening = state.situation()
                if (state.rules.mode != GameMode.coachPitch &&
                    opening.inning in input.pitcherInnings[opening.pitcherID].orEmpty()
                ) state.includeMoundAppearance(opening)
            }
            state.playedAt = input.playedAt
            state.playedTimeZoneID = input.playedTimeZoneID
            state.dateRevisions = input.dateRevisions
        }
    }

    fun stateBefore(input: Game, index: Int): Game {
        require(index in 0 until input.cursor)
        return replay(input, input.journal, index)
    }

    fun undo(input: Game): Game {
        val target =
            (input.correctionBoundary until input.cursor).lastOrNull {
                input.journal[it].command.kind !in setOf("clock", "date", "method")
            }
        require(target != null) { "没有可撤销的记分；更正请从更正历史撤回" }
        return replay(input, input.journal, target).also { it.keepRecordingMethod(input) }
    }

    fun redo(input: Game): Game {
        require(input.cursor < input.journal.size) { "没有可恢复的记录" }
        var target = input.cursor + 1
        while (
            target < input.journal.size &&
                input.journal[target].command.kind in setOf("clock", "date", "method")
        ) target++
        return replay(input, input.journal, target).also { it.keepRecordingMethod(input) }
    }

    private fun Game.keepRecordingMethod(input: Game) {
        rules = rules.copy(recordingMethod = input.rules.recordingMethod)
    }

    fun correct(
        input: Game,
        index: Int,
        replacement: Command?,
        reason: String,
        acceptContext: Boolean = false,
    ): Game {
        require(index in 0 until input.cursor && reason.isNotBlank()) { "请选择记录并填写纠错原因" }
        val draft = History.draft(input)
        val records = draft.records.toMutableList()
        if (replacement == null) records.removeAt(index)
        else
            records[index] =
                records[index].copy(
                    command = replacement.copy(at = records[index].command.at),
                    acceptContext = acceptContext,
                    edited = true,
                )
        return History.commit(input, draft.copy(records = records, reason = reason))
    }

    fun amendObservation(input: Game, index: Int, observation: Observation?, reason: String): Game {
        require(index in 0 until input.cursor && input.journal[index].command.kind == "play") {
            "只有击球记录可以补充观察"
        }
        return correct(
            input,
            index,
            input.journal[index].command.copy(observation = observation),
            reason,
        )
    }

    fun needsTiming(game: Game, command: Command): Boolean {
        val ds = command.finalDecisions()
        if (game.outs + ds.count { it.destination == -1 } < 3 || ds.none { it.destination == 4 })
            return false
        if (command.playRuling?.battingCall == "interferenceAward" ||
            RunAdjudication.noTimePlay(game, command, ds)) return false
        command.playRuling?.thirdOut?.let { third ->
            return third !in setOf("force", "beforeFirst", "appealForce") &&
                ds.any { it.destination == 4 && it.origin > (command.playRuling.appealOrigin ?: -1) }
        }
        if (command.followUps.any { it.kind == ActionKind.tagOut }) return true
        return when (command.kind) {
            "play",
            "illegal" ->
                if (command.observation?.fielding != null)
                    !(game.outs == 2 && ds.any { it.origin == 0 && it.destination == -1 })
                else command.outcome == Outcome.runnerTagOut
            "runner" ->
                command.runnerKind !in
                    listOf(
                        "forceOut",
                        "stolenBase",
                        "doubleSteal",
                        "delayedSteal",
                        "relayAdvance",
                        "defensiveErrorAdvance",
                        "wildPitch",
                        "passedBall",
                        "uncertainLooseBall",
                        "balk",
                    )
            else -> false
        }
    }

    fun suggested(game: Game, outcome: Outcome) = suggested(game.bases, game.batter.id, outcome)

    /** Expand a journal's omitted defaults from the pre-play context, never from today's runners. */
    fun suggested(record: RecordedCommand, outcome: Outcome) = suggested(record.bases, record.batterID, outcome)

    private fun suggested(bases: List<String?>, batterID: String, outcome: Outcome): List<Decision> {
        val decisions =
            (3 downTo 1)
                .mapNotNull { base ->
                    bases[base - 1]?.let { id ->
                        Decision(
                            id,
                            base,
                            when (outcome) {
                                Outcome.homeRun,
                                Outcome.triple -> 4
                                Outcome.double -> if (base == 1) 3 else 4
                                Outcome.single,
                                Outcome.error,
                                Outcome.pending,
                                Outcome.sacrificeBunt -> base + 1
                                Outcome.sacrificeFly -> if (base == 3) 4 else 0
                                else -> 0
                            },
                        )
                    }
                }
                .toMutableList()
        decisions +=
            Decision(
                batterID,
                0,
                when (outcome) {
                    Outcome.single,
                    Outcome.error,
                    Outcome.fieldersChoice,
                    Outcome.runnerTagOut,
                    Outcome.pending,
                    Outcome.other -> 1
                    Outcome.double -> 2
                    Outcome.triple -> 3
                    Outcome.homeRun -> 4
                    else -> -1
                },
            )
        val extra =
            when (outcome) {
                Outcome.fieldersChoice,
                Outcome.doublePlay -> 1
                Outcome.triplePlay -> 2
                else -> 0
            }
        decisions.indices
            .filter { decisions[it].origin > 0 }
            .take(extra)
            .forEach { i -> decisions[i] = decisions[i].copy(destination = -1) }
        return decisions
    }

    fun forced(game: Game): List<Decision> =
        (3 downTo 1).mapNotNull { base ->
            game.bases[base - 1]?.let { id ->
                Decision(
                    id,
                    base,
                    LiveScoring.forcedDestination(base, game.bases[0] != null, game.bases[1] != null),
                )
            }
        } + Decision(game.batter.id, 0, 1)

    fun suggestedRunner(game: Game, kind: String): List<Decision> {
        val ds =
            (1..3).mapNotNull { b -> game.bases[b - 1]?.let { Decision(it, b, 0) } }.toMutableList()
        if (kind in listOf("wildPitch", "passedBall", "uncertainLooseBall", "balk", "doubleSteal"))
            return ds.map { it.copy(destination = it.origin + 1) }
        if (kind in listOf("stolenBase", "delayedSteal", "relayAdvance", "defensiveErrorAdvance")) {
            if (ds.isNotEmpty())
                ds[ds.lastIndex] = ds.last().copy(destination = ds.last().origin + 1)
        } else if (ds.isNotEmpty()) ds[0] = ds[0].copy(destination = -1)
        return ds
    }

    /**
     * AN02 snapshots contain pitches only. Rebuild only if their canonical result matches exactly.
     */
    fun upgradeLegacy(input: Game): Game {
        if (input.checkpoint != null || input.entries.isEmpty()) return input
        return runCatching {
            var fresh = Game(input.id, input.home, input.away, input.rules)
            for (event in input.entries) {
                require(event.action != null)
                fresh =
                    apply(
                        fresh,
                        Command(
                            "pitch",
                            pitch = event.action,
                            at = event.at.takeIf { it > 0 } ?: 1,
                            timeUnknown = event.at <= 0,
                        ),
                        event.id,
                    )
            }
            require(
                fresh.situation() == input.situation() && fresh.totalPitches == input.totalPitches
            )
            fresh.revision = input.revision
            fresh
        }
            .getOrElse { input.detachedScoringState().apply { incompletePrefix = true } }
    }
}

internal class Session(
    val g: Game, val c: Command, val id: String,
    private val validateNewLineupReplacements: Boolean = false,
    private val priorRecords: List<RecordedCommand> = g.journal.take(g.cursor),
    private val pitches: ReplayPitches? = null,
) {
    init {
        g.restorePitcherInningUsage()
    }

    private val before = g.situation()
    // A statistics correction covers only the runs on this play. Runs recovered
    // for an earlier play and automatic runners are accounted for separately.
    var recoveredEarnedRuns: Map<String, Int> = emptyMap()
        private set
    var pendingEarnedRuns: Int? = null
        private set
    val automaticRuns = mutableMapOf<String, Int>()
    private val earnedBefore = g.pitching.mapValues { it.value.earnedRuns }
    private var adjudicated = c.playRuling
    private val alreadyPlaying = !g.isPregame
    private val ownersBefore = g.runnerPitcherIDs.toMap()
    private val unearnedBefore = g.unearnedRunnerIDs.toSet()
    private val automaticBefore = g.automaticRunnerIDs.toSet()
    private val oldBatter = g.batter
    private val oldPitcher = g.pitcher
    private var notation = ""
    private var title = c.text
    private var outcome: Outcome? = null
    private var decisions: List<Decision> = emptyList()
    private var incomplete = false
    private val participants = c.participantSnapshots?.also { snapshots ->
        require(snapshots.size <= g.rules.fielders && snapshots.map { it.position }.distinct().size == snapshots.size && snapshots.map { it.playerID }.distinct().size == snapshots.size && snapshots.all { it.position in 1..g.rules.fielders && g.fieldingPositions[it.position] == it.playerID }) { "历史守备球员资料与当时守位不符" }
    } ?: pitches?.participants(g) ?: g.defensiveSnapshot()

    private fun bat(pid: String) = g.batting.getOrPut(pid) { BattingLine() }

    private fun pit(pid: String) =
        if (g.rules.mode == GameMode.coachPitch) PitchingLine()
        else g.pitching.getOrPut(pid) { PitchingLine() }

    private fun field(pid: String) = g.fielding.getOrPut(pid) { FieldingLine() }

    private fun start() {
        if (g.startedAt == null && !g.practice && !c.timeUnknown) g.startedAt = c.at
        g.isScheduled = false
        if (!g.clockHasStarted && !g.practice && !c.timeUnknown) {
            g.clockHasStarted = true
            g.clockRunningSince = c.at
            if (g.rules.mode != GameMode.coachPitch) g.includeMoundAppearance(before)
        }
    }

    fun run(): Game {
        c.validateActions(g)
        c.validateRuling(g)
        if (c.kind == "scheduleSnapshot") return replaySchedule(g, c, id)
        require(c.kind == "lineup" || c.benchAdditions.isEmpty() && !c.matchOnlyProfiles && c.playerUpdates.isNullOrEmpty() && c.lineupReplacements.isNullOrEmpty()) { "球员资料和替补映射只能随阵容保存" }
        require(c.runnerErrorResponsibility == null || c.kind == "runner" && c.runnerKind == "defensiveErrorAdvance") {
            "失误责任人只用于守备失误进垒"
        }
        require(c.kind == "runner" || c.decisions.orEmpty().none { it.runnerDefense != null }) {
            "捕手归属只用于跑垒事件"
        }
        c.recordingMethod?.let {
            require(it in listOf("traditional", "situation"))
            g.rules = g.rules.copy(recordingMethod = it)
        }
        require(
            c.kind in
                listOf(
                    "finish",
                    "suspend",
                    "reopen",
                    "decision",
                    "clock",
                    "date",
                    "note",
                    "review",
                ) || (!g.isFinal && g.pendingDecision == null)
        ) {
            "请先处理终场或半局确认"
        }
        when (c.kind) {
            "activate" -> {
                g.isScheduled = false
                title = "进入比赛，等待 Play Ball"
                notation = "START"
            }
            "configure" -> {
                require(!g.openingPitchRecorded) { "首球后比赛规则已固定" }
                val rules = c.rules ?: error("请核对规则")
                require(
                    g.home.players.size >= rules.fielders && g.away.players.size >= rules.fielders
                )
                require(g.fieldingPositions.size == rules.fielders) { "请先确认对应人数的守备阵容" }
                g.rules = rules
                g.balls = rules.initialBalls
                g.strikes = rules.initialStrikes
                title = "赛前规则设置"
                notation = "RULES"
            }
            "method" -> {
                require(c.text in listOf("traditional", "situation"))
                g.rules = g.rules.copy(recordingMethod = c.text)
                title = if (c.text == "situation") "切换 Pro 版" else "切换基础版"
                notation = "METHOD"
            }
            "pitch" -> {
                start()
                pitch(c.pitch ?: error("缺少投球结果"), true)
            }
            "play" -> {
                start()
                play(c.outcome ?: error("缺少击球结果"))
            }
            "hitByPitch" -> {
                start()
                if (g.rules.mode == GameMode.coachPitch) {
                    g.totalPitches++
                    g.appearancePitches++
                    notation = "HBP-CONTINUE"
                    title = "触身球，继续打击"
                    coachLimit()
                } else {
                    pit(g.pitcher.id).pitches++
                    g.totalPitches++
                    award("HBP", true)
                }
            }
            "intentionalWalk" -> {
                require(g.rules.mode != GameMode.coachPitch) { "教练投手不适用故意保送" }
                start()
                award("IBB")
            }
            "foulBunt" -> {
                require(g.rules.mode != GameMode.slowPitch && g.strikes == 2) { "仅两好球后可记录触击界外三振" }
                start()
                g.totalPitches++
                g.appearancePitches++
                pit(g.pitcher.id).apply {
                    pitches++
                    strikes++
                }
                strikeout("K-BUNT")
            }
            "droppedThirdStrike" -> {
                start()
                droppedThirdStrike()
            }
            "runner" -> {
                start()
                if (c.hasRunnerPitch) {
                    require(g.rules.mode == GameMode.standard && c.pitch != PitchAction.foul) { "请核对原投球" }
                    pitch(requireNotNull(c.pitch), true)
                    require(notation in setOf("B", "C", "S")) { "结束打席的投球不能直接补入跑垒" }
                }
                runner(c.runnerKind ?: error("请选择跑垒事件"))
            }
            "illegal" -> {
                require(g.rules.mode == GameMode.slowPitch) { "Illegal 仅用于成人慢垒" }
                require(c.wasThrown || c.outcome == null && (c.pitch == null || c.pitch == PitchAction.ball)) { "未实际投出时只可记录判罚坏球或 No Pitch" }
                if(c.wasThrown) start()
                if (c.outcome != null) play(c.outcome)
                else if (c.pitch != null) pitch(c.pitch, c.wasThrown)
                else {
                    if (c.wasThrown) {
                        g.totalPitches++
                        g.appearancePitches++
                        pit(g.pitcher.id).pitches++
                    }
                    notation = "ILLEGAL-NP"
                    title = "No Pitch"
                }
                title = "Illegal · ${if(c.penaltyApplied)"罚则适用" else "未适用罚则，按最终结果"} · ${if(c.wasThrown)"实际投出" else "未实际投出"} · $title"
            }
            "adjudication" -> {
                start()
                adjudication(c.adjudication ?: error("请核对最终判罚"))
            }
            "violation" -> {
                start()
                violation(c.runnerKind ?: error("请选择判罚"))
            }
            "pitcher" -> changePitcher(c.playerID ?: error("请选择投手"))
            "batter" -> replaceBatter(c.playerID ?: error("请选择代打"))
            "pinchRunner" -> pinchRunner(c.position ?: error("请选择垒位"), c.playerID ?: error("请选择代跑"))
            "fielder" ->
                replaceFielder(c.playerID ?: error("请选择原球员"), c.replacementID ?: error("请选择新球员"))
            "position" -> {
                require(c.playerID in g.fieldingPositions.values) { "只可调整实际在场的守备球员" }
                position(c.playerID ?: error("请选择球员"), c.position ?: error("请选择守位"))
            }
            "lineup" -> lineup()
            "doubleSwitch" -> doubleSwitch()
            "extraInning",
            "enableTB" -> {
                require(
                    if (c.kind == "extraInning") g.canConfirmExtraInning(c.at)
                    else g.canEnableTiebreak(c.at)
                ) {
                    "尚未满足延长赛或 TB 条件"
                }
                require(c.runnerBases.all { it in 1..3 })
                g.extraInningConfirmed = true
                if (c.kind == "enableTB" || c.flag) {
                    g.tiebreakStartInning = g.inning
                    g.tiebreakRunnerBases = c.runnerBases.distinct().sorted().ifEmpty { listOf(2) }
                }
                notation = if (g.tiebreakStartInning != null) "TB" else "EX"
                title = if (notation == "TB") "启用 TB 垒上放人" else "确认普通延长赛"
            }
            "placeTB" -> {
                val pid = c.playerID ?: error("请选择自动跑者")
                val base =
                    c.position
                        ?: g.tiebreakRunnerBases.firstOrNull {
                            "${g.halfKey}-base$it" !in g.tiebreakPlacementKeys &&
                                g.bases[it - 1] == null
                        }
                        ?: error("本半局放人已完成")
                require(
                    g.requiresTiebreakPlacement &&
                        base in g.tiebreakRunnerBases &&
                        g.bases[base - 1] == null &&
                        g.eligibleTiebreakRunners.any { it.id == pid }
                ) {
                    "自动跑者或放置垒位不适用"
                }
                g.bases = g.bases.toMutableList().apply { set(base - 1, pid) }
                g.automaticRunnerIDs += pid
                g.tiebreakPlacementKeys += "${g.halfKey}-base$base"
                notation = "TB-R$base"
                title = "TB 自动跑者置于 $base 垒"
            }
            "skipTB" -> {
                require(g.requiresTiebreakPlacement)
                g.tiebreakPlacementKeys += g.tiebreakRunnerBases.map { "${g.halfKey}-base$it" }
                incomplete = true
                notation = "TB?"
                title = "本半局未放置 TB 自动跑者，待确认"
            }
            "review" -> review()

            "situation" -> situation(c.situation ?: error("请核对局面"))
            "swap" -> {
                require(g.canSwapOpeningSides) { "仅能在比赛首球前互换先攻／后攻" }
                val h = g.home
                g.home = g.away
                g.away = h
                val ho = g.homeOrder
                g.homeOrder = g.awayOrder
                g.awayOrder = ho
                val hp = g.homePositions
                g.homePositions = g.awayPositions
                g.awayPositions = hp
                val dh = g.homeDesignatedHitterID
                g.homeDesignatedHitterID = g.awayDesignatedHitterID
                g.awayDesignatedHitterID = dh
                val index = g.homeBatterIndex
                g.homeBatterIndex = g.awayBatterIndex
                g.awayBatterIndex = index
                val pi = g.homePitcherID
                g.homePitcherID = g.awayPitcherID
                g.awayPitcherID = pi
                title = "互换先攻／后攻"
                notation = "SWAP"
            }
            "endHalf" -> {
                endHalf()
                title = "结束半局"
                notation = "HALF-END"
            }
            "decision" -> decision(c.flag)
            "suspend" -> {
                require(!g.isFinal)
                g.clockElapsedMs = g.elapsed(c.at)
                g.clockRunningSince = null
                notation = "SUSP"
                title = "比赛中断，已保存当前局面"
            }
            "finish" -> {
                require(!g.isFinal) { "比赛已经结束" }
                finish(c.text.ifBlank { "scorerDecision" })
                notation = "END"
                title = "比赛结束"
            }
            "reopen" -> {
                require(g.isFinal)
                g.isFinal = false
                g.endedAt = null
                g.endReason = null
                g.clockRunningSince = null
                g.pendingDecision = null
                g.dismissedWalkOffHalf = g.halfKey
                if (g.halfEndedAwaitingDecision) switchHalf()
                notation = "REOPEN"
                title = "恢复比赛，计时暂停"
            }
            "clock" -> {
                require(!g.isFinal) { "终场后请先恢复比赛" }
                require(!g.isScheduled) { "请先进入比赛再开始计时" }
                when (c.text) {
                    "start",
                    "resume" -> {
                        require(g.clockRunningSince == null) { "比赛正在计时" }
                        if (!g.clockHasStarted && g.rules.mode != GameMode.coachPitch)
                            g.includeMoundAppearance(before)
                        g.clockHasStarted = true
                        g.clockRunningSince = c.at
                    }
                    "pause" -> {
                        g.clockElapsedMs = g.elapsed(c.at)
                        g.clockRunningSince = null
                    }
                    "display" ->
                        g.clockDisplayMode =
                            if (g.clockDisplayMode == "elapsed") "remaining" else "elapsed"
                    else -> error("未知计时操作")
                }
                notation = "CLOCK"
                title = if (c.text == "pause") "暂停计时" else "开始／继续计时"
            }
            "tiebreak" -> {
                require(c.decisions != null)
                validate(c.decisions, false, allowPlacement = true)
                g.bases = listOf(null, null, null)
                g.automaticRunnerIDs = emptySet()
                for (d in c.decisions) {
                    require(d.destination in 1..3)
                    g.bases = g.bases.toMutableList().apply { set(d.destination - 1, d.playerID) }
                    g.automaticRunnerIDs += d.playerID
                    g.unearnedRunnerIDs += d.playerID
                    g.runnerPitcherIDs[d.playerID] = g.pitcher.id
                }
                title = "TB 自动跑者安排"
                notation = "TB"
            }
            "date", "schedule" -> {
                val metadata = applyCalendar(g, c)
                title = metadata.first
                notation = metadata.second
            }
            "note" -> {
                require(c.text.isNotBlank())
                title=c.text
                notation = "NOTE"
            }
            else -> error("不支持的记录操作，原资料未修改")
        }
        if (
            c.kind in listOf("pitch", "play", "hitByPitch", "foulBunt", "droppedThirdStrike") ||
                (c.kind == "illegal" && c.wasThrown) ||
                (c.earnedRunVersion == 1 && c.kind in setOf("adjudication", "violation") &&
                    c.runnerKind in setOf("quickPitch", "illegalPitch", "batterOutOfBox", "batterInterference", "illegalBat", "catcherInterference")) ||
                c.kind == "runner" &&
                    (c.runnerKind in listOf("wildPitch", "passedBall", "uncertainLooseBall") ||
                        c.hasRunnerPitch)
        )
            g.openingPitchRecorded = true
        if (
            !g.isFinal &&
                g.pendingDecision == null &&
                g.rules.halfRunLimit != null &&
                g.remainingRuns == 0 &&
                g.dismissedRunLimitHalf != g.halfKey
        )
            g.pendingDecision = "runLimit"
        val entry = PitchEntry(
            id,
            c.pitch,
            title.ifBlank { c.kind },
            c.kind,
            notation,
            oldBatter.id,
            if (g.rules.mode == GameMode.coachPitch) null else oldPitcher.id,
            outcome,
            decisions,
            c.observation,
            participants,
            before.inning,
            before.isTop,
            c.at,
            before,
            g.situation(),
            incomplete || pendingEarnedRuns != null,
            reviewNote = if (pendingEarnedRuns != null) splitEarnedReview else null,
            runnerOwnersBefore = ownersBefore,
            unearnedBefore = unearnedBefore,
            automaticBefore = automaticBefore,
            followUps = c.followUps,
            playRuling = adjudicated,
            earnedRunVersion = c.earnedRunVersion,
        )
        if (g.rules.mode != GameMode.coachPitch)
            g.includeMoundAppearance(entry.moundAppearance(c, alreadyPlaying))
        if (pitches == null) g.entries = g.entries + entry else pitches.append(g, entry)
        recoveredEarnedRuns = HalfInningRuns.update(g, entry, c, earnedBefore, priorRecords)
        if (pitches == null) g.validate() else pitches.validate(g)
        return g
    }

    private fun pitch(action: PitchAction, thrown: Boolean) {
        val coach = g.rules.mode == GameMode.coachPitch
        val result = LiveScoring.pitch(
            LivePitch.valueOf(action.name), g.balls, g.strikes, g.appearancePitches, thrown,
            if (coach) g.rules.coachPitchLimit else 0,
            g.rules.mode == GameMode.slowPitch, g.rules.oneExtraFoul, g.extraFoulUsed,
        )
        g.totalPitches += result.pitchDelta
        g.appearancePitches = result.appearancePitches
        if (thrown) pit(g.pitcher.id).apply {
            pitches += result.pitchDelta
            strikes += result.strikeDelta
        }
        title = "${g.batter.name} · ${action.title}"
        notation = result.pitchNotation
        // Coach-pitch journals can contain a manually entered count. In this
        // format only an explicit correction or a new batter resets that count.
        if (!coach) g.balls = result.balls
        g.strikes = result.strikes
        g.extraFoulUsed = result.extraFoul
        when (result.finish) {
            LiveFinish.ongoing -> Unit
            LiveFinish.walk -> award("BB")
            LiveFinish.calledOut, LiveFinish.swingingOut, LiveFinish.foulOut -> strikeout(result.notation)
            LiveFinish.pitchLimit -> coachLimit()
        }
    }

    private fun coachLimit() {
        if (g.rules.mode == GameMode.coachPitch && LiveScoring.reachedPitchLimit(g.appearancePitches, g.rules.coachPitchLimit)) {
            bat(g.batter.id).apply {
                plateAppearances++
                atBats++
            }
            notation = "PITCH-LIMIT"
            title = "规定投球数用尽，打者出局（不记三振）"
            advance()
            registerOuts(1)
        }
    }

    private fun strikeout(n: String) {
        bat(g.strikeoutResponsibleBatterID ?: g.batter.id).apply {
            plateAppearances++
            atBats++
            strikeouts++
        }
        pit(g.pitcher.id).apply {
            battersFaced++
            strikeouts++
        }
        notation = n
        title = "${g.batter.name} · 三振出局"
        advance()
        registerOuts(1)
    }

    private fun creditPitchDefense(fact: PlayRuling, automatic: Boolean = false) {
        val route = if (automatic) listOf(2) else fact.pitchRoute.orEmpty()
        val out = automatic || fact.pitchCase in setOf("thirdStrikeOut", "looseBallOut", "rundownBack", "rundownForward")
        if (out) field(g.fieldingPositions.getValue(route.last())).putouts++
        if (out || fact.pitchCase == "thirdStrikeCatchError")
            route.dropLast(1).distinct().forEach { field(g.fieldingPositions.getValue(it)).assists++ }
        fact.pitchErrorPosition?.let {
            field(g.fieldingPositions.getValue(it)).errors++
            if (g.isTop) g.homeErrors++ else g.awayErrors++
        }
    }

    private fun List<Decision>.withPassedBall(index: Int): List<Decision> {
        val catcher = requireNotNull(g.fieldingPositions[2]) { "请核对本球捕手" }
        require(index in indices) { "请确认因捕逸额外推进的跑者" }
        return mapIndexed { i, move ->
            if (i == index) move.copy(runnerDefense = RunnerDefenseCredit.PassedBall(catcher)) else move
        }
    }

    private fun droppedThirdStrike() {
        val fact = c.playRuling
        val choice = fact?.pitchCase
        val automatic = g.outs < 2 && g.bases[0] != null
        require(g.rules.mode == GameMode.standard && (fact != null || !automatic)) { "当前局面不适用三振未接住上垒" }
        val ds = requireNotNull(c.decisions) { "请核对跑者" }
        validate(ds, true)
        g.totalPitches++
        g.appearancePitches++
        bat(g.strikeoutResponsibleBatterID ?: g.batter.id).apply {
            plateAppearances++
            atBats++
            strikeouts++
        }
        pit(g.pitcher.id).apply {
            pitches++
            strikes++
            strikeouts++
            battersFaced++
            if (choice == "thirdStrikeWP") wildPitches++
        }
        decisions = if (choice == "thirdStrikePB") ds.withPassedBall(
            ds.indexOfFirst { if (automatic) it.advancesFromBase else it.origin == 0 }
        ) else ds
        if (fact != null) creditPitchDefense(fact, automatic)
        val unearned = choice == "thirdStrikePB" || fact?.pitchErrorPosition != null
        var res = resolve(decisions, unearnedBatter = unearned && !automatic)
        if (choice == "thirdStrikeOut" && g.outs == 2) res = emptyList<String>() to res.second
        credit(res, !unearned)
        notation = "K WP/PB"
        title = "三振未接住"
        incomplete = fact == null
        if (fact != null) {
            notation = when {
                choice == "thirdStrikeWP" -> "K WP"
                choice == "thirdStrikePB" -> "K PB"
                fact.pitchErrorPosition != null -> "K E${fact.pitchErrorPosition}"
                else -> "K " + (fact.pitchRoute ?: listOf(2)).joinToString("-")
            }
            title += " · " + fact.pitchDescription
            if (automatic && choice != "thirdStrikeAutomatic") title += "，打者直接出局"
            if (choice == "thirdStrikeOut" && ds.any { it.advancesFromBase }) title += "，其他跑者依野手选择进垒"
            title += " · " + g.moveSummary(ds, res.first)
            walkOff()
        }
        advance()
        registerOuts(res.second)
    }

    private fun award(n: String, hbp: Boolean = false) {
        val owner = if (hbp) g.pitcher.id else g.walkResponsiblePitcherID ?: g.pitcher.id
        bat(g.batter.id).apply {
            plateAppearances++
            if (hbp) hitByPitch++ else walks++
        }
        pit(owner).apply {
            battersFaced++
            if (hbp) hitByPitch++ else walks++
        }
        val forced = MatchEngine.forced(g)
        val fact = c.playRuling
        val ds = fact?.walkMoves(forced) ?: forced
        val extras = ds.indices.filter { ds[it].arrivedAt > forced[it].arrivedAt }
        val passed = extras.isNotEmpty() && fact?.pitchCase == "fourthBallPB"
        decisions = if (passed) ds.withPassedBall(extras.first()) else ds
        if (extras.isNotEmpty() && !passed) pit(g.pitcher.id).wildPitches++
        val res = resolve(decisions, owner)
        val forcedScorers = forced.filter { it.destination == 4 }.map { it.playerID }
        bat(g.batter.id).runsBattedIn += res.first.count { it in forcedScorers }
        credit(res, true, if (passed) res.first - forcedScorers.toSet() else emptyList())
        notation = n
        title = "${g.batter.name} · ${if(hbp)"触身球" else "保送"}"
        if (extras.isNotEmpty()) {
            notation = if (passed) "BB PB" else "BB WP"
            title += " · " + requireNotNull(fact).pitchDescription + " · " + g.moveSummary(ds, res.first)
        }
        walkOff()
        advance()
    }

    private fun advance() {
        g.walkResponsiblePitcherID = null
        g.strikeoutResponsibleBatterID = null
        if (g.isTop) g.awayBatterIndex = LiveScoring.nextBatter(g.awayBatterIndex, g.battingOrder.size)
        else g.homeBatterIndex = LiveScoring.nextBatter(g.homeBatterIndex, g.battingOrder.size)
        g.balls = g.rules.initialBalls
        g.strikes = g.rules.initialStrikes
        g.appearancePitches = 0
        g.extraFoulUsed = false
    }

    private fun validate(
        ds: List<Decision>,
        includesBatter: Boolean,
        allowPlacement: Boolean = false,
    ) {
        require(ds.map { it.playerID }.distinct().size == ds.size) { "同一球员不能出现两次" }
        if (!allowPlacement) {
            require(
                ds.filter { it.origin > 0 }.map { it.playerID }.toSet() ==
                    g.bases.filterNotNull().toSet()
            ) {
                "跑者名单与局面不一致"
            }
            for (d in ds.filter { it.origin > 0 }) require(
                d.origin in 1..3 &&
                    g.bases[d.origin - 1] == d.playerID &&
                    (d.destination in listOf(-1, 0, 4) || d.destination in (d.origin + 1)..3)
            ) {
                "跑者起点或去向无效"
            }
            val batters = ds.filter { it.origin == 0 }
            require(
                if (includesBatter)
                    batters.size == 1 &&
                        batters[0].playerID == g.batter.id &&
                        batters[0].destination in listOf(-1, 1, 2, 3, 4)
                else batters.isEmpty()
            ) {
                "打者结果与当前棒次不一致"
            }
        } else require(ds.all { d -> g.battingTeam.players.any { it.id == d.playerID } })
        val bases = ds.mapNotNull {
            if (it.destination in 1..3) it.destination
            else if (it.destination == 0 && it.origin > 0) it.origin else null
        }
        require(bases.distinct().size == bases.size) { "同一垒位不能站两名跑者" }
        require(g.outs + ds.count { it.destination == -1 } <= 3) { "超过三个出局" }
    }

    private fun resolve(
        ds: List<Decision>,
        batterOwner: String = g.pitcher.id,
        unearnedBatter: Boolean = false,
    ): Pair<List<String>, Int> {
        g.unearnedRunnerIDs += g.automaticRunnerIDs
        for (pid in g.bases.filterNotNull()) g.runnerPitcherIDs.getOrPut(pid) { g.pitcher.id }
        val resolved = LiveScoring.resolve(ds.mapIndexed { i, d ->
            LiveMove(i, d.origin, d.arrivedAt, true)
        }, g.remainingRuns)
        val newBases = MutableList<String?>(3) { null }
        for (move in resolved.occupied) newBases[move.destination - 1] = ds[move.index].playerID
        for (d in ds) {
            if (d.origin == 0) {
                g.runnerPitcherIDs[d.playerID] = batterOwner
                g.unearnedRunnerIDs -= d.playerID
                if (unearnedBatter) g.unearnedRunnerIDs += d.playerID
            }
            if (d.destination == -1 || d.destination == 4) g.automaticRunnerIDs -= d.playerID
        }
        g.bases = newBases
        return resolved.scorers.map { ds[it.index].playerID } to resolved.outs
    }

    private fun credit(res: Pair<List<String>, Int>, earned: Boolean, unearned: List<String> = emptyList()) {
        val scorers = res.first
        // An error that brought a runner home affects this run only. Do not permanently
        // mark a hit runner unearned just because they moved an extra base on an error.
        val errorRuns = c.followUps.filter { it.kind.isError }.flatMap { it.legs }
            .filter { it.to == 4 }.map { it.origin }.toSet()
        // Keep the same responsibility history as iOS until this player bats again
        // or the half ends. A runner who only advanced on an error is not included.
        if (errorRuns.isNotEmpty()) {
            g.unearnedRunnerIDs += c.decisions.orEmpty().filter { it.origin in errorRuns }.map { it.playerID }
        }
        if (g.isTop) {
            g.awayRuns += scorers.size
            g.awayRunsByInning = addInning(g.awayRunsByInning, scorers.size)
        } else {
            g.homeRuns += scorers.size
            g.homeRunsByInning = addInning(g.homeRunsByInning, scorers.size)
        }
        for (pid in scorers) {
            bat(pid).runs++
            val owner = g.runnerPitcherIDs[pid] ?: oldPitcher.id
            if (pid in automaticBefore) automaticRuns[owner] = (automaticRuns[owner] ?: 0) + 1
            pit(owner).apply {
                runs++
                if (earned && pid !in unearned && pid !in g.unearnedRunnerIDs && pid !in g.automaticRunnerIDs) earnedRuns++
            }
        }
    }

    private fun addInning(list: List<Int>, runs: Int): List<Int> {
        val l = list.toMutableList()
        while (l.size < g.inning) l += 0
        l[g.inning - 1] += runs
        return l
    }

    private fun play(o: Outcome) {
        c.observation?.validate(g.rules)
        val initial = c.decisions ?: MatchEngine.suggested(g, o)
        validate(initial, true)
        val observed = if (c.followUps.isEmpty()) initial else c.finalDecisions().also { validate(it, true) }
        val awarded = c.battingMoves(g, observed)
        if (awarded !== observed) validate(awarded, true)
        val ruling = RunAdjudication.resolve(g, c, awarded)
        ruling?.walkOffBases?.let { bases ->
            // In the stored ruling 4 means over the fence. A batter may also
            // run all four bases on the field. Keep that input for replay.
            val insidePark = o == Outcome.homeRun && bases == 4 && (c.playRuling?.walkOffBases ?: 4) in 1..3
            if (!insidePark) adjudicated = (c.playRuling ?: PlayRuling()).copy(walkOffBases = bases)
        }
        val ds = ruling?.decisions ?: awarded
        val call = c.playRuling?.battingCall
        val interference = call == "interferenceAward"
        val credited = if (interference) Outcome.other else ruling?.outcome ?: o
        val replaced = c.playRuling?.replacesDefense == true
        require(!(g.rules.mode == GameMode.slowPitch && o == Outcome.sacrificeBunt)) { "成人慢垒不适用触击" }
        when (o) {
            Outcome.infieldFly ->
                require(g.outs < 2 && g.bases[0] != null && g.bases[1] != null) {
                    "内野高飞必死需一二垒有人且不足两出局"
                }
            Outcome.doublePlay -> require(g.outs <= 1 && g.bases.any { it != null }) { "当前局面无法双杀" }
            Outcome.triplePlay ->
                require(g.outs == 0 && g.bases.count { it != null } >= 2) { "当前局面无法三杀" }
            Outcome.sacrificeFly -> require(g.outs < 2 && (g.bases[2] != null ||
                g.rules.mode == GameMode.standard && g.bases[1] != null)) { "牺牲高飞需二垒或三垒有人且不足两出局" }
            Outcome.sacrificeBunt ->
                require(g.outs < 2 && g.bases.any { it != null }) { "当前局面无法牺牲触击" }
            else -> Unit
        }
        val obs = c.observation
        if (obs?.fielding != null) {
            require(
                obs.precision != "unknown" &&
                    obs.fielding.status in listOf("recorded", "pending", "noFielding")
            )
            require(obs.fielding.status != "noFielding" || o == Outcome.homeRun)
            require(
                o != Outcome.error || replaced ||
                    obs.fielding.status == "pending" ||
                    obs.fielding.errorPosition != null
            ) {
                "请确认失误责任"
            }
        }
        if (obs?.fielding != null) {
            val count = observed.count { it.destination == -1 }
            require(o != Outcome.doublePlay || count == 2) { "双杀必须确认两个实际出局" }
            require(o != Outcome.triplePlay || count == 3) { "三杀必须确认三个实际出局" }
            require(
                o !in
                    listOf(
                        Outcome.groundOut,
                        Outcome.flyOut,
                        Outcome.lineOut,
                        Outcome.foulFlyOut,
                        Outcome.infieldFly,
                        Outcome.sacrificeBunt,
                        Outcome.sacrificeFly,
                        Outcome.pendingOut,
                    ) || call == "sacrificeError" || observed.any { it.origin == 0 && it.destination == -1 }
            ) {
                "该结果要求打者出局"
            }
            for (d in ds) {
                require(d.cause in ScoringOptions.causes)
                if (d.cause in listOf("relay", "error", "tag", "appeal") && d.destination != 0) {
                    val f =
                        d.fielding
                            ?: if (d.route.isNotEmpty())
                                Fielding(d.route, errorPosition = d.errorPosition)
                            else error("请补充跑垒处理路线或标记待补")
                    f.validate(g.rules)
                    require(f.status != "noFielding")
                    require(
                        d.cause != "error" || f.status == "pending" || f.errorPosition != null
                    ) {
                        "请选择跑垒失误责任人"
                    }
                }
            }
        }
        val thirds = g.outs + ds.count { it.destination == -1 } >= 3
        val timing = if (c.followUps.isNotEmpty()) MatchEngine.needsTiming(g, c) else
            thirds &&
                ds.any { it.destination == 4 } &&
                (if (obs?.fielding != null)
                    !(g.outs == 2 && ds.any { it.origin == 0 && it.destination == -1 })
                else o == Outcome.runnerTagOut)
        require(!timing || ruling != null || c.timingRunCounts != null) { "请确认得分和第三出局的先后" }
        val batter = g.batter.id
        val pitcher = g.pitcher.id
        g.totalPitches++
        g.appearancePitches++
        val b = bat(batter)
        b.plateAppearances++
        pit(pitcher).apply {
            battersFaced++
            pitches++
            strikes++
        }
        val contact = when (credited) {
            Outcome.single -> LiveContact.single
            Outcome.double -> LiveContact.double
            Outcome.triple -> LiveContact.triple
            Outcome.homeRun -> LiveContact.homeRun
            Outcome.sacrificeBunt, Outcome.sacrificeFly -> LiveContact.sacrifice
            Outcome.error -> LiveContact.error
            Outcome.pending, Outcome.pendingOut -> LiveContact.pending
            Outcome.other -> LiveContact.other
            else -> LiveContact.ordinary
        }
        val stats = LiveScoring.credit(contact, interference, call in setOf("groundDoublePlay", "doublePlayDrop"))
        if (stats.atBat) b.atBats++
        if (stats.sacrifice) b.sacrifices++
        if (stats.bases > 0) {
            b.hits++
            pit(pitcher).hits++
            if (stats.bases == 2) b.doubles++
            if (stats.bases == 3) b.triples++
            if (stats.bases == 4) b.homeRuns++
            if (g.isTop) g.awayHits++ else g.homeHits++
        }
        for (d in ds) if (d.cause == "error" && d.destination != 0)
            g.unearnedRunnerIDs += d.playerID
        if (c.playRuling?.isThrowAward == true) {
            val beforeAward = initial.filter { it.destination == 4 }.map { it.playerID }
            g.unearnedRunnerIDs += ds.filter { it.destination == 4 && it.playerID !in beforeAward }.map { it.playerID }
        }
        var res = resolve(ds, unearnedBatter = interference || credited == Outcome.error ||
            call in setOf("sacrificeError", "doublePlayDrop"))
        if (c.earnedRunVersion == 1 && credited == Outcome.fieldersChoice) HalfInningRuns.transferChoice(g, ds)
        else if (credited == Outcome.fieldersChoice && ds.any { it.origin == 0 && it.destination != -1 })
            ds.firstOrNull { it.origin > 0 && it.destination == -1 }
                ?.let { d ->
                    g.runnerPitcherIDs[d.playerID]?.let { g.runnerPitcherIDs[batter] = it }
                    if (d.playerID in g.unearnedRunnerIDs) g.unearnedRunnerIDs += batter
                }
        if (ruling != null) res = ruling.scorers.take(g.remainingRuns) to res.second
        else if (!interference && (
            thirds &&
                ((g.outs == 2 && initial.any { it.origin == 0 && it.destination == -1 }) ||
                    (obs?.fielding == null &&
                        o in
                            listOf(
                                Outcome.groundOut,
                                Outcome.fieldersChoice,
                                Outcome.doublePlay,
                                Outcome.triplePlay,
                                Outcome.pendingOut,
                            ))) ||
                (o == Outcome.runnerTagOut || obs?.fielding != null || timing) && c.timingRunCounts == false
        )) res = emptyList<String>() to res.second
        if (interference) b.runsBattedIn += res.first.size
        else if (stats.allowRBI)
            b.runsBattedIn +=
                res.first.count { pid ->
                    val move = initial.first { it.playerID == pid }
                    move.destination == 4 && move.cause !in listOf("relay", "error", "award", "pending")
                }
        credit(res, stats.earned)
        val initialOuts = if (interference) 0 else initial.count { it.destination == -1 }
        val defense = c.playRuling?.adjudicatedDefense() ?:
            obs?.fielding?.let { main ->
                val extra = initial.filter { it.destination == -1 && it.fielding?.status == "recorded" }
                val mainOuts = (initialOuts - extra.size).coerceAtLeast(0)
                val catch =
                    o in
                        listOf(
                            Outcome.flyOut,
                            Outcome.lineOut,
                            Outcome.foulFlyOut,
                            Outcome.sacrificeFly,
                            Outcome.infieldFly,
                        )
                val po =
                    if (main.status == "recorded" && mainOuts > 0) {
                        if (catch) main.route.take(1) else main.route.takeLast(mainOuts)
                    } else emptyList()
                val assists =
                    if (main.status == "recorded" && mainOuts > 0 && !catch) main.route.dropLast(1)
                    else emptyList()
                main.copy(
                    putouts = po + extra.map { it.fielding!!.route.last() },
                    assists =
                        (assists + extra.flatMap { it.fielding!!.route.dropLast(1) }).distinct(),
                )
            } ?: c.fielding
        defensive(defense, credited, initialOuts)
        if (credited == Outcome.error && obs?.fielding != null && defense?.errorPosition == null) {
            if (g.isTop) g.homeErrors++ else g.awayErrors++
        }
        ds.mapNotNull {
                if (it.cause == "error" && it.destination != 0)
                    (it.fielding?.errorPosition ?: it.errorPosition)
                else null
            }
            .toSet()
            .filter { it != defense?.errorPosition }
            .forEach {
                defensive(Fielding(errorPosition = it, status = "pending"), Outcome.error, 0)
            }
        decisions = ds
        outcome = credited.takeUnless { interference }
        notation = if (interference) "CI" else credited.notation
        title = "${oldBatter.name} · " + if (interference) "捕手干扰，打者上一垒" else credited.title
        adjudicated?.let { title += " · " + it.battingDescription }
        if ((adjudicated != null || ruling != null) && c.followUps.isEmpty())
            title += " · " + g.moveSummary(ds, res.first)
        incomplete =
            !interference && credited in listOf(Outcome.other, Outcome.pendingOut, Outcome.pending) ||
                !replaced && obs?.fielding?.status == "pending" ||
                ds.any { it.cause == "pending" || it.fielding?.status == "pending" }
        followUps(res.first)
        walkOff()
        advance()
        registerOuts(res.second)
    }

    private fun defensive(d: Fielding?, o: Outcome, outs: Int) {
        if (d == null) return
        val catchOut =
            o in
                listOf(
                    Outcome.flyOut,
                    Outcome.lineOut,
                    Outcome.foulFlyOut,
                    Outcome.sacrificeFly,
                    Outcome.infieldFly,
                )
        val assists =
            if (c.observation?.fielding != null) d.assists
            else if (d.assists.isNotEmpty()) d.assists
            else if (d.status == "recorded" && outs > 0 && !catchOut) d.route.dropLast(1).distinct()
            else emptyList()
        val putouts =
            if (c.observation?.fielding != null) d.putouts
            else if (d.putouts.isNotEmpty()) d.putouts
            else if (d.status == "recorded" && outs > 0 && d.route.isNotEmpty()) {
                if (catchOut) listOf(d.route.first()) else d.route.takeLast(outs)
            } else emptyList()
        assists.forEach { p -> g.fieldingPositions[p]?.let { field(it).assists++ } }
        putouts.forEach { p -> g.fieldingPositions[p]?.let { field(it).putouts++ } }
        if (o == Outcome.doublePlay)
            d.route.toSet().forEach { p -> g.fieldingPositions[p]?.let { field(it).doublePlays++ } }
        d.errorPosition?.let { p ->
            g.fieldingPositions[p]?.let {
                field(it).errors++
                if (g.isTop) g.homeErrors++ else g.awayErrors++
            }
        }
    }

    private fun followUps(scorers: List<String>) {
        if (c.followUps.isEmpty()) return
        for (action in c.followUps) {
            if (action.kind.isError) {
                if (g.isTop) g.homeErrors++ else g.awayErrors++
                action.errorPosition?.let { field(g.fieldingPositions.getValue(it)).errors++ }
                if (action.pending) incomplete = true
            } else if (action.kind == ActionKind.tagOut) {
                field(g.fieldingPositions.getValue(action.route.last())).putouts++
                action.route.dropLast(1).distinct().forEach { field(g.fieldingPositions.getValue(it)).assists++ }
            }
        }
        title += " · " + c.followUpText(g, participants, scorers)
    }

    private fun runner(kind: String) {
        require(ScoringOptions.runnerAllowed(g.rules.mode, kind)) { "此模式不适用该跑垒事件" }
        val stolen = listOf("stolenBase", "doubleSteal", "delayedSteal")
        val advancing =
            stolen +
                listOf(
                    "relayAdvance",
                    "defensiveErrorAdvance",
                    "wildPitch",
                    "passedBall",
                    "uncertainLooseBall",
                    "balk",
                )
        require(
            !(g.rules.mode == GameMode.slowPitch && kind in stolen + "leftEarly") &&
                !(g.rules.mode == GameMode.coachPitch &&
                    kind in
                        stolen +
                            listOf(
                                "caughtStealing",
                                "leftEarly",
                                "wildPitch",
                                "passedBall",
                                "uncertainLooseBall",
                                "balk",
                            ))
        ) {
            "此模式不适用该跑垒事件"
        }
        val initial = c.decisions ?: MatchEngine.suggestedRunner(g, kind)
        require(initial.isNotEmpty()) { "没有跑者变化" }
        validate(initial, false)
        if (c.earnedRunVersion == 1) {
            if (kind == "passedBall" || kind == "wildPitch")
                require(initial.any { it.advancesFromBase }) { "无人因漏球进垒。若跑者被杀，请选择漏球后传杀" }
            if (kind == "caughtStealing") require(initial.any { it.destination == -1 || it.runnerDefense != null }) {
                "请选择被杀跑者，或记录使跑者安全进垒的接球失误"
            }
            if (kind == "defensiveErrorAdvance" && c.hasRunnerPitch && c.followUps.isNotEmpty())
                require(c.followUps.first().route.firstOrNull() == 2) { "投球后的牵制请从捕手记录" }
        }
        val observed = if (c.followUps.isEmpty()) initial else c.finalDecisions().also { validate(it, false) }
        val ruling = RunAdjudication.resolve(g, c, observed)
        val ds = ruling?.decisions ?: observed
        val pitchFact = c.playRuling?.takeIf { it.pitchCase != null }
        if (ruling == null && c.followUps.isNotEmpty() && MatchEngine.needsTiming(g, c))
            require(c.timingRunCounts != null) { "请确认得分与第三出局的先后" }
        val responsibility = c.runnerErrorResponsibility
        val errorFielder = responsibility?.fielderID?.let { id ->
            requireNotNull(participants.firstOrNull { it.playerID == id }) { "请选择当时在场的失误责任人" }
        }
        var res = resolve(ds)
        val thirds = g.outs + res.second >= 3 && res.first.isNotEmpty()
        require(
            ruling != null || !(thirds && kind !in advancing && kind != "forceOut" && c.timingRunCounts == null)
        ) {
            "请确认得分与第三出局的先后"
        }
        if (ruling != null) res = ruling.scorers.take(g.remainingRuns) to res.second
        else if ((kind == "forceOut" && g.outs + res.second >= 3) || c.timingRunCounts == false)
            res = emptyList<String>() to res.second
        val caught = initial.filter { it.caughtDuringDoubleSteal == true }
        if (kind == "doubleSteal" && caught.isNotEmpty())
            caught.forEach { bat(it.playerID).caughtStealing++ }
        else if (kind in stolen)
            initial.filter { it.advancesFromBase && (pitchFact == null || it.origin == pitchFact.pitchOrigin) }
                .forEach { bat(it.playerID).stolenBases++ }
        if (pitchFact != null) creditPitchDefense(pitchFact)
        val catcherSummary = runnerDefense(kind, initial)
        if (kind == "caughtStealing")
            ds.filter { it.destination == -1 || it.runnerDefense is RunnerDefenseCredit.CaughtStealing }
                .forEach { bat(it.playerID).caughtStealing++ }
        if (kind == "wildPitch") pit(g.pitcher.id).wildPitches++
        if (responsibility != null) {
            if (g.isTop) g.homeErrors++ else g.awayErrors++
            errorFielder?.let { field(it.playerID).errors++ }
        }
        credit(res, responsibility == null && pitchFact?.pitchCase != "rundownError" &&
            kind !in listOf("passedBall", "uncertainLooseBall"))
        decisions = ds
        notation = if (pitchFact?.pitchCase == "defensiveIndifference") "FC" else kind
        title = pitchFact?.pitchDescription ?: ScoringOptions.runnerEvents.getValue(kind)
        if (c.earnedRunVersion == 1 && kind == "caughtStealing" &&
            initial.any { it.advancesFromBase && it.runnerDefense is RunnerDefenseCredit.CaughtStealing })
            title = "盗垒失败（CS）"
        if (c.playRuling?.thirdOut != null) title += " · " + c.playRuling.battingDescription
        if (caught.isNotEmpty()) title += " · 盗垒失败，同球其他进垒不计盗垒"
        if ((pitchFact != null || ruling != null || caught.isNotEmpty()) && c.followUps.isEmpty())
            title += " · " + g.moveSummary(ds, res.first)
        if (c.hasRunnerPitch) title = "${c.pitch!!.title} · $title"
        if (catcherSummary.isNotEmpty()) title += " · " + catcherSummary.joinToString("；")
        if (errorFielder != null) {
            val position = ScoringOptions.positions[errorFielder.position - 1]
            title += " · ${position} #${errorFielder.number} ${errorFielder.name}"
        } else if (responsibility != null) {
            title += " · 责任人待确认"
        }
        val catcherPending = when (kind) {
            "caughtStealing" -> pitchFact == null && ds.any { it.destination == -1 && it.runnerDefense == null }
            "passedBall" -> ds.none { it.runnerDefense is RunnerDefenseCredit.PassedBall }
            else -> false
        }
        if (catcherPending) title += " · 守备归属待确认"
        incomplete = catcherPending || kind == "uncertainLooseBall" ||
            kind == "defensiveErrorAdvance" && pitchFact == null && errorFielder == null && c.followUps.isEmpty()
        followUps(res.first)
        walkOff()
        registerOuts(res.second)
    }

    private fun runnerDefense(kind: String, moves: List<Decision>): List<String> {
        val fielders = participants.associateBy { it.playerID }
        val summaries = mutableListOf<String>()
        val errors = mutableSetOf<String>()
        var passedBallAssigned = false
        fun catcher(id: String) = fielders[id]?.takeIf { it.position == 2 }
        for (move in moves) when (val credit = move.runnerDefense) {
            null -> Unit
            RunnerDefenseCredit.NoCatcherAssist -> require(kind in setOf("caughtStealing", "doubleSteal") && move.destination == -1) {
                "无捕手助杀只适用于盗垒出局"
            }
            is RunnerDefenseCredit.CaughtStealing -> {
                val thrower = catcher(credit.catcherID)
                val receiver = fielders[credit.receiverID]
                require(
                    (kind == "caughtStealing" || kind == "doubleSteal" && move.destination == -1) &&
                        credit.target in (move.origin + 1)..4 &&
                        thrower != null && receiver != null && thrower.playerID != receiver.playerID &&
                        (move.destination == -1 || move.destination >= credit.target)
                ) { "请核对盗垒目标、传球捕手和接球野手" }
                val out = move.destination == -1
                field(thrower.playerID).assists++
                if (out) {
                    field(receiver.playerID).putouts++
                } else {
                    errors.add(receiver.playerID)
                    g.unearnedRunnerIDs += move.playerID
                }
                val runner = g.battingTeam.players.first { it.id == move.playerID }
                val base = listOf("一垒", "二垒", "三垒", "本垒")[credit.target - 1]
                val result = when {
                    out -> "出局"
                    c.earnedRunVersion != 1 -> "接球失误"
                    else -> "，接球失误（E${receiver.position}），跑者安全" +
                        if (move.destination == credit.target) "" else if (move.destination == 4) "回本垒" else "到${move.destination}垒"
                }
                val receiverPosition = ScoringOptions.positions[receiver.position - 1]
                summaries += "#${runner.number} ${runner.name} 盗$base$result · 捕手 #${thrower.number} ${thrower.name} 传$receiverPosition #${receiver.number} ${receiver.name}（2–${receiver.position}）"
            }
            is RunnerDefenseCredit.PassedBall -> {
                val responsible = catcher(credit.catcherID)
                require(kind == "passedBall" && move.advancesFromBase && !passedBallAssigned && responsible != null) {
                    "请确认捕逸推进的跑者和当时接球的捕手"
                }
                passedBallAssigned = true
                summaries += "捕手 #${responsible.number} ${responsible.name}"
            }
        }
        errors.forEach { receiver ->
            field(receiver).errors++
            if (g.isTop) g.homeErrors++ else g.awayErrors++
        }
        return summaries
    }

    private fun adjudication(r: Ruling) {
        val kind = c.runnerKind ?: error("请选择判罚")
        require(
            kind in ScoringOptions.violations &&
                !(g.rules.mode == GameMode.coachPitch &&
                    kind in listOf("balk", "quickPitch", "illegalPitch", "foreignSubstance"))
        ) {
            "此模式不适用该判罚"
        }
        require(
            r.ballStatus in ScoringOptions.adjudicationBallStatuses &&
                r.previousPlay in listOf("notApplicable", "keep", "cancel") &&
                r.plateAppearance in listOf("continueAtBat", "batterOut", "batterFirst")
        ) {
            "判罚选项无效"
        }
        outcome = when (r.battingCredit) {
            "none" -> null
            "single" -> Outcome.single
            "double" -> Outcome.double
            "triple" -> Outcome.triple
            "homeRun" -> Outcome.homeRun
            "sacrifice" -> Outcome.sacrificeFly
            "reachedOnError" -> Outcome.error
            "fieldersChoice" -> Outcome.fieldersChoice
            else -> error("未知打击统计责任")
        }
        val ds = c.decisions ?: error("请核对判罚后的跑者")
        validate(ds, r.plateAppearance != "continueAtBat")
        val scored = ds.count { it.destination == 4 }
        val automatic = if (c.earnedRunVersion == 1)
            ds.filter { it.destination == 4 }.take(g.remainingRuns).count { it.playerID in automaticBefore }
        else ds.count { it.destination == 4 && it.playerID in g.automaticRunnerIDs }
        require(r.runsBattedIn in 0..scored && r.earnedRuns in 0..(scored - automatic)) {
            "打点或自责分超过本次有效得分"
        }
        require(r.battingCredit == "none" || r.plateAppearance != "continueAtBat") {
            "打席继续时不能记入最终打击结果"
        }
        val hit = outcome?.isHit == true
        val batterDecision = ds.firstOrNull { it.origin == 0 }
        require(!hit || batterDecision?.destination != -1) { "打者被判出局时不能记为安打" }
        require(r.battingCredit != "homeRun" || batterDecision?.destination == 4) { "本垒打要求打者得分" }
        if (r.battingCredit == "reachedOnError")
            require(r.errorPlayerID in g.fieldingPositions.values) { "请选择场上失误责任人" }
        val batter = g.batter.id
        var res = resolve(ds, unearnedBatter = c.earnedRunVersion == 1 && c.awardsFirstForInterference)
        if (r.plateAppearance == "batterOut" && g.outs + res.second >= 3)
            res = emptyList<String>() to res.second
        if (r.plateAppearance != "continueAtBat") {
            bat(batter).apply {
                plateAppearances++
                if (r.countsAsAtBat) atBats++
            }
            pit(g.pitcher.id).battersFaced++
        }
        if (hit) {
            bat(batter).apply {
                hits++
                when (r.battingCredit) {
                    "double" -> doubles++
                    "triple" -> triples++
                    "homeRun" -> homeRuns++
                }
            }
            pit(g.pitcher.id).hits++
            if (g.isTop) g.awayHits++ else g.homeHits++
        } else if (r.battingCredit == "sacrifice") bat(batter).sacrifices++
        else if (r.battingCredit == "reachedOnError") {
            field(r.errorPlayerID!!).errors++
            if (g.isTop) g.homeErrors++ else g.awayErrors++
        }
        bat(batter).runsBattedIn += min(r.runsBattedIn, res.first.size)
        credit(res, false)
        if (c.earnedRunVersion == 1) {
            // A total is unambiguous only for one owner, no ER, or all
            // eligible runs. A split requires the per-pitcher statistics ruling.
            val owners = res.first.filterNot { it in automaticBefore }
                .map { if (it == batter) oldPitcher.id else ownersBefore[it] ?: oldPitcher.id }
            val total = min(r.earnedRuns, owners.size)
            if (g.rules.mode == GameMode.standard && total in 1 until owners.size && owners.distinct().size > 1) {
                // Preserve the umpire's total in the command. Do not assign it
                // to a pitcher based on the order in which the runners scored.
                pendingEarnedRuns = total
            } else {
                owners.take(total).forEach { pit(it).earnedRuns++ }
            }
        } else {
            // Preserve the pitcher credited by unversioned adjudications.
            pit(g.pitcher.id).earnedRuns +=
                min(r.earnedRuns, (res.first.size - automatic).coerceAtLeast(0))
        }
        decisions = ds
        notation = outcome?.notation ?: "RULING"
        val status = ScoringOptions.adjudicationBallStatuses.getValue(r.ballStatus)
        val ruling = if (r.isFinal) "裁判最终宣判" else "裁判判罚待确认"
        title = "$ruling · ${ScoringOptions.violations.getValue(kind)} · $status"
        outcome?.let { title += " · ${it.title}" }
        if (r.previousPlay == "cancel") title += " · 取消前一结果"
        incomplete = !r.isFinal
        if (r.plateAppearance != "continueAtBat") advance()
        walkOff()
        registerOuts(res.second)
    }

    private fun violation(kind: String) {
        require(kind in ScoringOptions.violations) { "未知判罚，原记录未修改" }
        require(
            !(g.rules.mode == GameMode.coachPitch &&
                kind in listOf("balk", "quickPitch", "illegalPitch", "foreignSubstance"))
        ) {
            "教练投手不适用投手犯规"
        }
        if (g.rules.mode == GameMode.slowPitch && kind == "illegalPitch") {
            pitch(PitchAction.ball, true)
            return
        }
        when (kind) {
            "balk",
            "quickPitch",
            "illegalPitch" -> {
                if (g.bases.all { it == null }) {
                    g.balls++
                    g.totalPitches++
                    pit(g.pitcher.id).pitches++
                    if (g.balls >= 4) award("BB")
                } else {
                    val ds = c.decisions ?: MatchEngine.suggestedRunner(g, "balk")
                    validate(ds, false)
                    val res = resolve(ds)
                    credit(res, false)
                    decisions = ds
                    registerOuts(res.second)
                }
            }
            "batterOutOfBox",
            "batterInterference",
            "illegalBat",
            "runningLaneInterference" -> {
                bat(g.batter.id).apply {
                    plateAppearances++
                    atBats++
                }
                pit(g.pitcher.id).battersFaced++
                advance()
                registerOuts(1)
            }
            "catcherInterference" -> {
                val ds = c.decisions ?: MatchEngine.forced(g)
                validate(ds, true)
                bat(g.batter.id).plateAppearances++
                pit(g.pitcher.id).battersFaced++
                val res = resolve(ds, unearnedBatter = c.earnedRunVersion == 1 && c.awardsFirstForInterference)
                credit(res, false)
                decisions = ds
                advance()
                registerOuts(res.second)
            }
            "foreignSubstance",
            "battingOutOfTurn" -> incomplete = true
            else -> {
                val ds =
                    c.decisions
                        ?: (1..3)
                            .mapNotNull { b -> g.bases[b - 1]?.let { Decision(it, b, 0) } }
                            .let { moves ->
                                if (
                                    kind in
                                        listOf(
                                            "runnerInterference",
                                            "coachInterference",
                                            "passingRunner",
                                        )
                                )
                                    moves.mapIndexed { i, d ->
                                        if (i == 0) d.copy(destination = -1) else d
                                    }
                                else moves
                            }
                validate(ds, false)
                val res = resolve(ds)
                credit(res, false)
                decisions = ds
                registerOuts(res.second)
            }
        }
        notation = "VIOLATION"
        title = "裁判判罚 · ${ScoringOptions.violations.getValue(kind)}"
        walkOff()
    }

    private fun changePitcher(pid: String) {
        require(g.fieldingTeam.players.any { it.id == pid }) {
            "投手不在可用名单中"
        }
        val old = g.pitcher.id
        require(pid != old) { "该球员已是当前投手" }
        g.bases.filterNotNull().forEach { g.runnerPitcherIDs.getOrPut(it) { old } }
        g.walkResponsiblePitcherID =
            if (g.balls >= 3 || (g.balls == 2 && g.strikes < 2)) g.walkResponsiblePitcherID ?: old
            else null
        val fromBench = pid !in g.fieldingPositions.values
        val dh = if (g.isTop) g.homeDesignatedHitterID else g.awayDesignatedHitterID
        val keepsDH = g.rules.twoWayEnabled && dh == old && fromBench
        position(pid, 1)
        if (fromBench && !keepsDH) {
            val order =
                ((if (g.isTop) g.homeOrder else g.awayOrder)
                        ?: g.fieldingTeam.players.map { it.id })
                    .map { if (it == old) pid else it }
            if (g.isTop) g.homeOrder = order else g.awayOrder = order
            g.exitedPlayers += old
        }
        if (!fromBench && g.rules.twoWayEnabled && dh == old) {
            if (g.isTop) g.homeDesignatedHitterID = null else g.awayDesignatedHitterID = null
        }
        if (g.isTop) g.homePitcherID = pid else g.awayPitcherID = pid
        notation = "PITCHER"
        title = "换投 ${g.pitcher.name}"
    }

    private fun replaceBatter(pid: String) {
        require(
            g.battingTeam.players.any { it.id == pid } &&
                pid !in g.battingOrder &&
                pid !in (if (g.isTop) g.awayPositions else g.homePositions).orEmpty().values
        ) {
            "代打不在可用名单中或已在打序"
        }
        val old = g.batter.id
        if (g.strikes == 2) g.strikeoutResponsibleBatterID = g.strikeoutResponsibleBatterID ?: old
        val order = g.battingOrder.toMutableList()
        order[g.batterIndex] = pid
        if (g.isTop) g.awayOrder = order else g.homeOrder = order
        val positions =
            if (g.isTop) g.awayPositions ?: defaultPositions(g.away)
            else g.homePositions ?: defaultPositions(g.home)
        val changed = positions.mapValues { if (it.value == old) pid else it.value }
        setTeamPositions(!g.isTop, changed)
        replaceDH(old, pid, !g.isTop)
        g.exitedPlayers += old
        notation = "BATTER"
        title = "代打 ${g.batter.name}"
    }

    private fun pinchRunner(base: Int, pid: String) {
        require(base in 1..3 && g.bases[base - 1] != null)
        require(
            g.battingTeam.players.any { it.id == pid } &&
                pid !in g.battingOrder &&
                pid !in (if (g.isTop) g.awayPositions else g.homePositions).orEmpty().values
        ) {
            "代跑不在可用名单中"
        }
        val old = g.bases[base - 1]!!
        val order = g.battingOrder.toMutableList()
        val index = order.indexOf(old)
        require(index >= 0)
        order[index] = pid
        if (g.isTop) g.awayOrder = order else g.homeOrder = order
        val positions =
            (if (g.isTop) g.awayPositions ?: defaultPositions(g.away)
                else g.homePositions ?: defaultPositions(g.home))
                .mapValues { if (it.value == old) pid else it.value }
        setTeamPositions(!g.isTop, positions)
        g.bases = g.bases.toMutableList().apply { set(base - 1, pid) }
        g.runnerPitcherIDs[pid] = g.runnerPitcherIDs[old] ?: g.pitcher.id
        if (old in g.unearnedRunnerIDs) g.unearnedRunnerIDs += pid
        if (old in g.automaticRunnerIDs) {
            g.automaticRunnerIDs -= old
            g.automaticRunnerIDs += pid
        }
        replaceDH(old, pid, !g.isTop)
        g.exitedPlayers += old
        notation = "PINCH-RUNNER"
        title = "代跑"
    }

    private fun setTeamPositions(home: Boolean, positions: Map<Int, String>) {
        if (home) {
            g.homePositions = positions
            g.homePitcherID = positions[1]
        } else {
            g.awayPositions = positions
            g.awayPitcherID = positions[1]
        }
    }

    private fun replaceDH(old: String, new: String, home: Boolean) {
        if (home && g.homeDesignatedHitterID == old) g.homeDesignatedHitterID = new
        if (!home && g.awayDesignatedHitterID == old) g.awayDesignatedHitterID = new
    }

    private fun defaultPositions(t: Team) =
        t.players.take(g.rules.fielders).mapIndexed { i, p -> i + 1 to p.id }.toMap()

    private fun position(pid: String, pos: Int) {
        require(pos in 1..g.rules.fielders && g.fieldingTeam.players.any { it.id == pid })
        val positions = g.fieldingPositions.toMutableMap()
        val old = positions.entries.firstOrNull { it.value == pid }?.key
        val occupant = positions[pos]
        if (old != null && occupant != null) positions[old] = occupant
        else if (old != null) positions.remove(old)
        positions[pos] = pid
        if (g.isTop) {
            g.homePositions = positions
            g.homePitcherID = positions[1]
        } else {
            g.awayPositions = positions
            g.awayPitcherID = positions[1]
        }
        val currentDH = if (g.isTop) g.homeDesignatedHitterID else g.awayDesignatedHitterID
        if (currentDH in positions.values && currentDH != positions[1]) {
            if (g.isTop) g.homeDesignatedHitterID = null else g.awayDesignatedHitterID = null
        }
        notation = "POSITION"
        title = "守位调整"
    }

    private fun replaceFielder(old: String, new: String) {
        require(new !in g.fieldingPositions.values && g.fieldingTeam.players.any { it.id == new }) {
            "换上的守备球员已经上场或不在本队名单，请核对这次换人"
        }
        val pos =
            g.fieldingPositions.entries.firstOrNull { it.value == old }?.key ?: error("原球员不在守备阵容")
        position(new, pos)
        val teamOrder =
            (if (g.isTop) g.homeOrder else g.awayOrder) ?: g.fieldingTeam.players.map { it.id }
        val order = teamOrder.map { if (it == old) new else it }
        if (g.isTop) g.homeOrder = order else g.awayOrder = order
        replaceDH(old, new, g.isTop)
        g.exitedPlayers += old
        notation = "SUB"
        title = "守备换人"
    }

    private fun lineup() {
        val home = c.homeSide ?: error("请指定球队")
        val previousTeam = if (home) g.home else g.away
        val additions = c.benchAdditions
        val team = if (additions.isEmpty()) previousTeam else {
            val allIDs = (g.home.players + g.away.players).mapTo(mutableSetOf()) { it.id.lowercase() }
            require(previousTeam.players.size + additions.size <= 200) { "本场每队最多 200 人" }
            additions.forEach { player ->
                Roster.validate(player)
                require(!player.archived && player.id.isNotBlank() && allIDs.add(player.id.lowercase())) { "这名队员已在本场名单中" }
            }
            previousTeam.copy(players = previousTeam.players + additions).also {
                if (home) g.home = it else g.away = it
            }
        }
        val order = c.order ?: error("请核对打序")
        val positions = c.positions ?: error("请核对守位")
        require(
            order.distinct() == order &&
                order.size >= g.rules.fielders &&
                order.all { id -> team.players.any { it.id == id } }
        ) { "打序需要至少 ${g.rules.fielders} 名有效且不重复的球员" }
        require(
            positions.keys == (1..g.rules.fielders).toSet() &&
                positions.values.distinct().size == g.rules.fielders &&
                positions.values.all { id -> team.players.any { it.id == id } }
        ) { "请完整设置 ${g.rules.fielders} 个守位，每名球员只能占一个守位" }
        val old =
            if (home) g.homeOrder ?: g.home.players.map { it.id }
            else g.awayOrder ?: g.away.players.map { it.id }
        val current = old[(if (home) g.homeBatterIndex else g.awayBatterIndex) % old.size]
        require(
            if (g.rules.mode == GameMode.slowPitch && g.isPregame) order.size >= 10
            else order.size == old.size
        ) {
            "本场打序人数已固定"
        }
        val replacements = c.lineupReplacements.orEmpty()
        if (!g.isPregame && validateNewLineupReplacements) {
            require(old.toSet() - order.toSet() == replacements.keys &&
                order.toSet() - old.toSet() == replacements.values.toSet()) {
                "请先保存换人，再调整棒次；每位替补须接替原棒次"
            }
        }
        require(replacements.values.distinct().size == replacements.size) { "替补球员不能重复" }
        replacements.forEach { (outgoing, incoming) ->
            require(outgoing in old && outgoing !in order && incoming !in old && incoming in order &&
                order.indexOf(incoming) == old.indexOf(outgoing)) { "换人须接替原棒次" }
        }
        val anchor = if (g.isPregame) order.first() else c.playerID ?: replacements[current] ?: current
        require(anchor in order) { "请保留当前打者或明确接替者" }
        val resultingBases = if (home != g.isTop) g.bases.map { replacements[it] ?: it } else g.bases
        if (home != g.isTop)
            require(resultingBases.filterNotNull().all { it in order } && anchor !in resultingBases) {
                "打者或跑者身份发生冲突"
            }
        val dh = c.designatedHitterID
        if (dh != null)
            require(
                g.rules.dhEnabled &&
                    dh in order &&
                    (dh !in positions.values || g.rules.twoWayEnabled && dh == positions[1])
            ) {
                "DH 与守备身份不一致"
            }
        if (home) g.homeDesignatedHitterID = dh else g.awayDesignatedHitterID = dh
        Participation.validate(g.rules, order, positions, dh)
        val updates = c.playerUpdates.orEmpty()
        require(updates.map { it.id }.distinct().size == updates.size && updates.all { p -> team.players.any { it.id == p.id } }) { "更正球员身份无效" }
        updates.forEach { p ->
            Roster.validate(p)
            val previous = team.players.first { it.id == p.id }
            require(p.position == previous.position && p.archived == previous.archived) { "资料更正不能改变球员身份" }
        }
        if (!g.isPregame) {
            if (home == g.isTop && positions[1] != g.pitcher.id) {
                val previouslyExited = g.exitedPlayers
                changePitcher(requireNotNull(positions[1]))
                // A slow-pitch extra hitter may take P while the old pitcher
                // stays in the batting order. Retain earlier exit history; only
                // undo marks this change just added for retained participants.
                val retainedNewMarks = (g.exitedPlayers - previouslyExited).filter { it in order || it in positions.values }.toSet()
                g.exitedPlayers -= retainedNewMarks
            }
            replacements.forEach { (outgoing, incoming) ->
                if (home != g.isTop) {
                    if (outgoing == current && g.strikes == 2) g.strikeoutResponsibleBatterID = g.strikeoutResponsibleBatterID ?: outgoing
                    if (outgoing in g.bases) {
                        g.runnerPitcherIDs[incoming] = g.runnerPitcherIDs[outgoing] ?: g.pitcher.id
                        if (outgoing in g.unearnedRunnerIDs) g.unearnedRunnerIDs += incoming
                        if (outgoing in g.automaticRunnerIDs) { g.automaticRunnerIDs -= outgoing; g.automaticRunnerIDs += incoming }
                    }
                }
                g.exitedPlayers += outgoing
            }
            if (home != g.isTop) g.bases = resultingBases
        }
        if (updates.isNotEmpty()) {
            val updatedTeam = team.copy(players = team.players.map { p -> updates.firstOrNull { it.id == p.id } ?: p })
            if (home) g.home = updatedTeam else g.away = updatedTeam
        }
        val newIndex = if (g.isPregame) 0 else order.indexOf(anchor)
        if (home) {
            g.homeOrder = order
            g.homePositions = positions
            g.homePitcherID = positions[1]
            g.homeBatterIndex = newIndex
        } else {
            g.awayOrder = order
            g.awayPositions = positions
            g.awayPitcherID = positions[1]
            g.awayBatterIndex = newIndex
        }
        notation = "LINEUP"
        title = "阵容调整"
    }

    private fun doubleSwitch() {
        val a = c.playerID ?: error("请选择第一名退场球员")
        val b = c.secondPlayerID ?: error("请选择第二名退场球员")
        val x = c.replacementID ?: error("请选择第一名替补")
        val y = c.secondReplacementID ?: error("请选择第二名替补")
        val p = c.position ?: error("请选择守位")
        val q = c.secondPosition ?: error("请选择守位")
        val positions = g.fieldingPositions
        val order =
            if (g.isTop) g.homeOrder ?: g.home.players.map { it.id }
            else g.awayOrder ?: g.away.players.map { it.id }
        val dh = if (g.isTop) g.homeDesignatedHitterID else g.awayDesignatedHitterID
        require(dh == null) { "启用 DH 时请先处理 DH／投手关系" }
        require(
            a != b &&
                x != y &&
                a in positions.values &&
                b in positions.values &&
                x !in positions.values &&
                y !in positions.values &&
                x !in order &&
                y !in order &&
                g.fieldingTeam.players.any { it.id == x } &&
                g.fieldingTeam.players.any { it.id == y } &&
                p != q &&
                p in positions &&
                q in positions
        ) {
            "请核对两名退场球员、替补与守位"
        }
        require(positions.filterValues { it != a && it != b }.keys.none { it == p || it == q }) {
            "所选守位仍由其他球员占用"
        }
        val next = positions.filterValues { it != a && it != b } + mapOf(p to x, q to y)
        val nextOrder = order.map { if (it == a) x else if (it == b) y else it }
        setTeamPositions(g.isTop, next)
        if (g.isTop) {
            g.homeOrder = nextOrder
            g.homePitcherID = next[1]
        } else {
            g.awayOrder = nextOrder
            g.awayPitcherID = next[1]
        }
        g.exitedPlayers += setOf(a, b)
        notation = "DS"
        title =
            "双重换人：${g.fieldingTeam.players.first{it.id==x}.name}、${g.fieldingTeam.players.first{it.id==y}.name}上场"
    }

    private fun review() {
        val index = g.entries.indexOfFirst { it.id == c.eventID && it.incomplete }
        require(index >= 0 && c.text.isNotBlank()) { "请选择待确认事件并填写复核说明" }
        val event = g.entries[index]
        require(!event.needsSplitEarnedReview) { "请在历史纠错中逐投手分配自责分" }
        require(!event.requiresHistoryReview) { "请从历史纠错核对当时的捕手及守备归属" }
        val resolved = c.outcome
        if (event.outcome in listOf(Outcome.pending, Outcome.pendingOut, Outcome.other)) {
            require(
                resolved != null &&
                    resolved !in listOf(Outcome.pending, Outcome.pendingOut, Outcome.other)
            ) {
                "请选择正式击球结果"
            }
            val batterMove = event.decisions.firstOrNull { it.origin == 0 } ?: error("原事件缺少打者去向")
            val out = batterMove.destination == -1
            require(
                !(resolved.isHit || resolved in listOf(Outcome.error, Outcome.fieldersChoice)) ||
                    !out
            ) {
                "原打者已出局，请先修正历史局面"
            }
            require(
                resolved !in
                    listOf(
                        Outcome.groundOut,
                        Outcome.flyOut,
                        Outcome.lineOut,
                        Outcome.foulFlyOut,
                        Outcome.infieldFly,
                        Outcome.sacrificeBunt,
                        Outcome.sacrificeFly,
                    ) || out
            ) {
                "原打者安全上垒，请先修正历史局面"
            }
            require(resolved != Outcome.homeRun || batterMove.destination == 4)
            val bid = event.batterID ?: error("缺少原打者")
            val pitcher = event.pitcherID
            val line = bat(bid)
            if (
                event.outcome == Outcome.other &&
                    resolved !in listOf(Outcome.sacrificeBunt, Outcome.sacrificeFly)
            )
                line.atBats++
            if (resolved.isHit) {
                line.hits++
                if (resolved == Outcome.double) line.doubles++
                if (resolved == Outcome.triple) line.triples++
                if (resolved == Outcome.homeRun) line.homeRuns++
                if (event.isTop) g.awayHits++ else g.homeHits++
                pitcher?.let { pit(it).hits++ }
            }
            if (resolved in listOf(Outcome.sacrificeBunt, Outcome.sacrificeFly)) {
                line.atBats = (line.atBats - 1).coerceAtLeast(0)
                line.sacrifices++
            }
            if (resolved == Outcome.error) {
                val pid = c.playerID ?: error("请选择当时的失误责任人")
                require(event.participants.any { it.playerID == pid })
                field(pid).errors++
                if (event.isTop) g.homeErrors++ else g.awayErrors++
            } else {
                val runs =
                    ((event.after?.let { it.awayScore + it.homeScore } ?: 0) -
                            (event.before?.let { it.awayScore + it.homeScore } ?: 0))
                        .coerceAtLeast(0)
                line.runsBattedIn += runs
                // Reconstruct ownership at this exact event; later pitching changes must not steal
                // ER.
                event.decisions
                    .filter { it.destination == 4 }
                    .take(runs)
                    .filter {
                        it.playerID !in event.unearnedBefore &&
                            it.playerID !in event.automaticBefore
                    }
                    .forEach { d ->
                        (event.runnerOwnersBefore[d.playerID] ?: pitcher)?.let {
                            pit(it).earnedRuns++
                        }
                    }
            }
        }
        g.entries =
            g.entries.toMutableList().apply {
                set(
                    index,
                    event.copy(
                        text = c.text,
                        notation = resolved?.notation ?: event.notation,
                        outcome = resolved ?: event.outcome,
                        incomplete = false,
                        reviewNote = c.reviewNote ?: c.text,
                        reviewedAt = c.at,
                    ),
                )
            }
        notation = "REVIEW"
        title = "待确认记录已复核：${c.text}"
    }

    private fun situation(s: Situation) {
        require(
            s.inning >= 1 &&
                s.balls in 0..3 &&
                s.strikes in 0..2 &&
                s.outs in 0..2 &&
                s.awayScore >= 0 &&
                s.homeScore >= 0
        )
        g.inning = s.inning
        g.isTop = s.isTop
        g.balls = s.balls
        g.strikes = s.strikes
        g.outs = s.outs
        g.bases = s.bases
        require(s.batterIndex in g.battingOrder.indices)
        if (g.isTop) g.awayBatterIndex = s.batterIndex else g.homeBatterIndex = s.batterIndex
        fun score(old: List<Int>, total: Int): List<Int> {
            val l = old.toMutableList()
            while (l.size < g.inning) l += 0
            var diff = total - l.sum()
            if (diff >= 0) l[g.inning - 1] += diff
            else
                for (i in l.indices.reversed()) {
                    val remove = min(l[i], -diff)
                    l[i] -= remove
                    diff += remove
                    if (diff == 0) break
                }
            return l
        }
        g.awayRunsByInning = score(g.awayRunsByInning, s.awayScore)
        g.homeRunsByInning = score(g.homeRunsByInning, s.homeScore)
        g.awayRuns = s.awayScore
        g.homeRuns = s.homeScore
        require(g.bases.filterNotNull().all { it in g.battingOrder }) { "跑者必须属于当前进攻阵容" }
        s.pitcherID?.let { pid ->
            require(pid in g.fieldingPositions.values) { "当前投手必须是实际在场的守备球员" }
            if (g.isTop) g.homePitcherID = pid else g.awayPitcherID = pid
        }
        g.incompletePrefix = true
        g.statisticsIncomplete = true
        notation = "CORRECTION"
        title = "局面修正，过程待确认"
    }

    private fun registerOuts(n: Int) {
        val result = LiveScoring.outs(g.outs, n)
        pit(g.pitcher.id).outsRecorded += result.recorded
        g.outs = result.total
        if (result.endsHalf) endHalf()
    }

    private fun endHalf() {
        g.appearancePitches = 0
        if (LiveScoring.needsDecision(g.inning, g.isTop, g.rules.regulationInnings ?: 0, g.homeRuns, g.awayRuns)) {
            // The winning run was already settled before the out. Legacy
            // operations without a walk-off ruling keep the old decision.
            if (adjudicated?.walkOffBases == null || g.pendingDecision != "walkOff")
                g.pendingDecision = "regulationHalf"
            g.halfEndedAwaitingDecision = true
        } else switchHalf()
    }

    private fun switchHalf() {
        g.outs = 0
        g.balls = g.rules.initialBalls
        g.strikes = g.rules.initialStrikes
        g.extraFoulUsed = false
        g.bases = listOf(null, null, null)
        g.automaticRunnerIDs = emptySet()
        g.runnerPitcherIDs.clear()
        g.unearnedRunnerIDs = emptySet()
        g.walkResponsiblePitcherID = null
        g.strikeoutResponsibleBatterID = null
        g.pendingDecision = null
        g.halfEndedAwaitingDecision = false
        g.isTop = !g.isTop
        if (g.isTop) g.inning++
        while (g.homeRunsByInning.size < g.inning) {
            g.homeRunsByInning += 0
            g.awayRunsByInning += 0
        }
        g.appearancePitches = 0
    }

    private fun walkOff() {
        if (LiveScoring.walkOff(g.inning, g.isTop, g.rules.regulationInnings ?: 0,
                g.homeRuns, g.awayRuns, g.dismissedWalkOffHalf == g.halfKey))
            g.pendingDecision = "walkOff"
    }

    private fun decision(finish: Boolean) {
        val pending = g.pendingDecision ?: error("没有待确认事项")
        g.pendingDecision = null
        when (pending) {
            "runLimit" -> {
                g.dismissedRunLimitHalf = g.halfKey
                if (finish) endHalf()
            }
            "regulationHalf" -> if (finish) finish("regulation") else switchHalf()
            "walkOff" -> {
                g.dismissedWalkOffHalf = g.halfKey
                if (finish) finish("walkOff")
                else if (g.halfEndedAwaitingDecision) switchHalf()
            }
        }
        notation = "DECISION"
        title = if (finish) "确认结束" else "确认继续"
    }

    private fun finish(reason: String) {
        require(
            reason in
                listOf(
                    "regulation",
                    "walkOff",
                    "timeLimit",
                    "mercyRule",
                    "forfeit",
                    "weather",
                    "suspended",
                    "scorerDecision",
                )
        )
        g.clockElapsedMs = g.elapsed(c.at)
        g.clockRunningSince = null
        g.isFinal = true
        g.endedAt = c.at
        g.endReason = reason
        g.pendingDecision = null
    }
}
