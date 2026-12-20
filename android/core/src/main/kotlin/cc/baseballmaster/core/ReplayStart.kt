package cc.baseballmaster.core

import java.lang.ref.SoftReference

/**
 * Editing, undo and review repeatedly parse the same opening lineup. Remember
 * at most one small opening position. Key by the complete JSON, never by match
 * ID or revision: edits to the bench can keep both unchanged. There is no
 * memoized replay result. Every operation still runs against a private copy.
 */
internal object ReplayStart {
    private const val MAX_CHARS = 128 * 1024
    private class Opening(val json: String, val position: Game)
    @Volatile private var recent = SoftReference<Opening>(null)

    fun read(json: String): Game {
        if (json.length > MAX_CHARS) return GameJson.decodeFromString<Game>(json)
        recent.get()?.let { if (it.json == json) return it.position.privateCopy() }
        val g = GameJson.decodeFromString<Game>(json)
        // Legacy prefixes can contain arbitrary nested records and private
        // collaboration snapshots. Use the independent decoder in that case.
        if (g.entries.isNotEmpty() || g.journal.isNotEmpty() || g.historyRevisions.isNotEmpty() ||
            g.checkpoint != null || g.sharedRosterOrigin != null || g.postgameSharingChoice != null ||
            g.appleSourceID != null || g.scheduledSetupPending) return g
        recent = SoftReference(Opening(json, g))
        return g.privateCopy()
    }
}
