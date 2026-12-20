package cc.baseballmaster.scoring.rules

/** Resolve the lineup against the players who now occupy the original slots.
 * Imported archives must compare their unprojected commands and timestamps:
 * a native projection alone cannot prove that an old lineup was unchanged.
 */
internal class LineupReplay(
    private val revisions: List<HistoryRevision>,
    private val sameSource: ((revisionID: String, operationID: String) -> Boolean)? = null,
) {
    fun resolve(record: RecordedCommand, before: HistoryContext, aliases: Map<String, String>): Command {
        val original = record.command
        val home = original.homeSide ?: error("请核对阵容所属球队")
        val source = sourceRecord(record, home, aliases)
        val context = requireNotNull(source.context)
        val sourceOrder = if (home) context.homeOrder else context.awayOrder
        val actualOrder = if (home) before.homeOrder else before.awayOrder
        val originalPositions = if (home) context.homePositions else context.awayPositions
        val actualPositions = if (home) before.homePositions else before.awayPositions
        fun slot(id: String): String {
            val index = sourceOrder.indexOf(id)
            if (index >= 0) return actualOrder.getOrNull(index) ?: id
            // A pitcher with a DH can be on the field without a batting slot.
            // A prior lineup may have explicitly returned the same pitcher.
            if (id in originalPositions.values && id !in actualPositions.values) return aliases[id] ?: id
            return id // An incoming player, including an explicit return from the bench.
        }
        val positions = original.positions?.map { (position, id) ->
            val actualID = slot(id)
            val target = if (originalPositions[position] == id)
                actualPositions.entries.firstOrNull { it.value == actualID }?.key ?: position
            else position
            target to actualID
        }
        require(positions == null || positions.map { it.first }.distinct().size == positions.size) {
            "补记影响此处守位，请重新核对阵容"
        }
        // Imported replacements are inferred from the saved order. Use the
        // audited order when the old save had already replaced the context.
        val replacements = source.command.lineupReplacements
        val mapped = replacements?.mapKeys { (outgoing, _) -> slot(outgoing) }
        require(mapped?.size == replacements?.size) { "补记影响此处换人，请重新核对阵容" }
        return original.copy(
            order = original.order?.map(::slot),
            positions = positions?.toMap(),
            playerID = original.playerID?.let(::slot),
            designatedHitterID = original.designatedHitterID?.let(::slot),
            lineupReplacements = mapped,
        )
    }

    // Old saves could pair the original command with the corrected context.
    // Only follow a contiguous audit trail for the very same operation.
    private fun sourceRecord(record: RecordedCommand, home: Boolean, aliases: Map<String, String>): RecordedCommand {
        val old = record.command.positions?.get(1) ?: return record
        val replacement = aliases[old] ?: return record
        if (replacement == old || record.acceptContext) return record
        fun fielders(context: HistoryContext) = if (home) context.homePositions else context.awayPositions
        val current = fielders(record.context ?: return record)
        if (old in current.values || replacement !in current.values) return record
        for (revision in revisions.asReversed()) {
            if (record.id !in revision.appliedOperationIDs) break
            val prior = revision.previousRecords.singleOrNull { it.id == record.id } ?: break
            if (!(sameSource?.invoke(revision.id, record.id) ?: (prior.command == record.command))) break
            val previous = fielders(prior.context ?: break)
            if (previous[1] == old && replacement !in previous.values) return prior
        }
        return record
    }
}
