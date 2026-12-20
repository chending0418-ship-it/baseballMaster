package cc.baseballmaster.scoring.rules

/**
 * Stateless rules used by both Session and the Apple scorebook. The host
 * owns identities, history, corrections and the single durable write. No
 * serialized Game or synthetic match is needed to score the next pitch.
 */
enum class LivePitch(val notation: String) { ball("B"), calledStrike("C"), swingingStrike("S"), foul("F") }
enum class LiveFinish(val notation: String) {
    ongoing(""), walk("BB"), calledOut("ꓘ"), swingingOut("K"), foulOut("K-F"), pitchLimit("PITCH-LIMIT")
}

class LiveCount(
    val balls: Int, val strikes: Int, val extraFoul: Boolean,
    val pitchDelta: Int, val strikeDelta: Int, val appearancePitches: Int,
    val pitchNotation: String, val finish: LiveFinish,
) {
    val notation: String get() = finish.notation.ifEmpty { pitchNotation }
}

// Positions use 0 for the batter, 1...3 for bases, 4 for home and -1 for out.
// Entry indices preserve the original order and identity even for a time play.
class LiveMove(val index: Int, val origin: Int, val destination: Int, val onTime: Boolean)
class LiveBases(val occupied: List<LiveMove>, val scorers: List<LiveMove>, val outs: Int)
class LiveRuns(val valid: List<LiveMove>, val effective: List<LiveMove>, val walkOffBases: Int)
class LiveOuts(val recorded: Int, val total: Int) {
    val endsHalf: Boolean get() = total >= 3
}

enum class LiveContact { single, double, triple, homeRun, sacrifice, error, pending, other, ordinary }
class LiveCredit(
    val bases: Int, val atBat: Boolean, val sacrifice: Boolean,
    val allowRBI: Boolean, val earned: Boolean,
)

object LiveScoring {
    /** Counts at the instant of the pitch, before any new batter or half-inning reset. */
    fun pitch(
        action: LivePitch, balls: Int, strikes: Int, appearancePitches: Int, thrown: Boolean,
        coachLimit: Int, slowPitch: Boolean, oneExtraFoul: Boolean, extraFoul: Boolean,
    ): LiveCount {
        val delta = if (thrown) 1 else 0
        val pitches = appearancePitches + delta
        var b = balls
        var s = strikes
        var extra = extraFoul
        var finish = LiveFinish.ongoing
        when (action) {
            LivePitch.ball -> {
                b = if (coachLimit > 0) 0 else b + 1
                if (b >= 4) finish = LiveFinish.walk
            }
            LivePitch.calledStrike, LivePitch.swingingStrike -> {
                s++
                if (s >= 3) finish =
                    if (action == LivePitch.swingingStrike) LiveFinish.swingingOut else LiveFinish.calledOut
            }
            LivePitch.foul -> {
                if (s < 2) s++
                else if (slowPitch) {
                    if (!oneExtraFoul || extra) finish = LiveFinish.foulOut else extra = true
                }
            }
        }
        if (finish == LiveFinish.ongoing && reachedPitchLimit(pitches, coachLimit)) finish = LiveFinish.pitchLimit
        return LiveCount(b, s, extra, delta, if (action == LivePitch.ball) 0 else delta,
            pitches, action.notation, finish)
    }

    fun reachedPitchLimit(pitches: Int, limit: Int): Boolean = limit > 0 && pitches >= limit

    /** Award first, moving only the chain of runners forced by the batter. */
    fun forcedDestination(origin: Int, firstOccupied: Boolean, secondOccupied: Boolean): Int =
        when (origin) {
            0 -> 1
            1 -> 2
            2 -> if (firstOccupied) 3 else 0
            3 -> if (firstOccupied && secondOccupied) 4 else 0
            else -> 0
        }

    fun resolve(moves: List<LiveMove>, remainingRuns: Int): LiveBases {
        val occupied = moves.filter { it.destination in 1..3 }
        val scorers = moves.filter { it.destination == 4 && it.onTime }.take(remainingRuns.coerceAtLeast(0))
        return LiveBases(occupied, scorers, moves.count { it.destination == -1 })
    }

    /**
     * An appeal can replace the third out. Keep recorded touches intact.
     * For a walk-off, the lead runner scores first regardless of entry order.
     * Over-the-fence home runs retain every valid run.
     */
    fun adjudicate(
        moves: List<LiveMove>, cancel: Boolean, appealOrigin: Int, remainingRuns: Int,
        winningRun: Int, hitBases: Int, reached: Int, overFence: Boolean,
    ): LiveRuns {
        var valid = if (cancel) emptyList() else moves.filter {
            it.destination == 4 && it.onTime && it.origin > appealOrigin
        }
        var credit = 0
        if (hitBases in 1..4 && winningRun in 1..minOf(valid.size, remainingRuns)) {
            valid = valid.sortedByDescending { it.origin }
            if (overFence && hitBases == 4) credit = 4
            else {
                credit = minOf(hitBases, 4 - valid[winningRun - 1].origin, maxOf(1, reached))
                valid = valid.take(winningRun)
            }
        }
        return LiveRuns(valid, valid.take(remainingRuns.coerceAtLeast(0)), credit)
    }

    fun credit(contact: LiveContact, interference: Boolean, noRBI: Boolean): LiveCredit {
        if (interference) return LiveCredit(0, false, false, true, false)
        val bases = when (contact) {
            LiveContact.single -> 1
            LiveContact.double -> 2
            LiveContact.triple -> 3
            LiveContact.homeRun -> 4
            else -> 0
        }
        val sacrifice = contact == LiveContact.sacrifice
        val counted = contact != LiveContact.other
        val earned = contact != LiveContact.error && contact != LiveContact.pending
        return LiveCredit(bases, counted && !sacrifice, sacrifice, counted && earned && !noRBI, earned)
    }

    fun outs(current: Int, added: Int): LiveOuts {
        val actual = minOf(added, 3 - current).coerceAtLeast(0)
        return LiveOuts(actual, current + actual)
    }

    fun nextBatter(index: Int, lineupSize: Int): Int = (index + 1) % lineupSize.coerceAtLeast(1)

    // A regulation of zero means there is no inning-based ending.
    fun needsDecision(inning: Int, top: Boolean, regulation: Int, home: Int, away: Int): Boolean =
        regulation > 0 && inning >= regulation && (!top || home > away)

    fun walkOff(inning: Int, top: Boolean, regulation: Int, home: Int, away: Int, dismissed: Boolean): Boolean =
        !dismissed && !top && regulation > 0 && inning >= regulation && home > away
}
