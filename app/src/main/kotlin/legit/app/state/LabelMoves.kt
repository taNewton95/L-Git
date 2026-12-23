package legit.app.state

/** A label that's now beside another commit. [from] and [to] are rows. */
data class LabelMove(val label: Label, val from: Int, val to: Int)

/** The most that's worth watching at once. Fetching a busy repository can move far more. */
private const val MOST_MOVES = 8

/** Finds the labels that have moved between two views of the same repository, as rows of the [new] one. */
fun findLabelMoves(old: RepositoryView, new: RepositoryView): List<LabelMove> {
    val before = old.places()
    val moves = new.places().mapNotNull { (label, id) ->
        val from = before[label]?.takeIf { it != id } ?: return@mapNotNull null
        // The commit it was at can be gone, when a branch has been reset or rebased.
        val row = new.indexOf(from) ?: old.indexOf(from)?.coerceAtMost(new.rows.lastIndex) ?: return@mapNotNull null
        val to = new.indexOf(id) ?: return@mapNotNull null

        LabelMove(label.copy(isCurrent = label.isLocal && label.name == new.snapshot.head.branch), row, to).takeIf { row != to }
    }

    return if (moves.size > MOST_MOVES) emptyList() else moves
}

/** Where each branch and tag is, with a branch's copy on the remote kept apart from it. */
private fun RepositoryView.places(): Map<Label, String> = buildMap {
    for ((id, labels) in this@places.labels) for (label in labels) {
        val plain = label.copy(isCurrent = false)

        if (label.isLocal) put(plain.copy(isRemote = false), id)
        if (label.isRemote) put(plain.copy(isLocal = false), id)
        if (label.isTag) put(plain, id)
    }
}

/** The labels to show at [row] while [moves] are still on their way there. */
fun List<Label>.without(moves: List<LabelMove>, row: Int): List<Label> {
    val coming = moves.filter { it.to == row }.map { it.label }

    if (coming.isEmpty()) return this

    return map { label ->
        val same = coming.filter { it.name == label.name && it.isTag == label.isTag }

        label.copy(
            isLocal = label.isLocal && same.none { it.isLocal },
            isRemote = label.isRemote && same.none { it.isRemote },
            isTag = label.isTag && same.none { it.isTag },
        )
    }.filter { it.isLocal || it.isRemote || it.isTag }
}
