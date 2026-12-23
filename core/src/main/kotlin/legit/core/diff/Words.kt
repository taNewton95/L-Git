package legit.core.diff

/** Marks what differs between each removed line and the added line that replaced it, when there's one for each. */
internal fun markChanges(lines: List<DiffLine>): List<DiffLine> {
    val marked = lines.toMutableList()
    var start = 0

    while (start < lines.size) {
        var added = start
        while (lines.getOrNull(added)?.kind == LineKind.Removed) added++
        var end = added
        while (lines.getOrNull(end)?.kind == LineKind.Added) end++

        val count = added - start

        if (count > 0 && end - added == count) {
            for (index in 0 until count) {
                val (old, new) = compare(lines[start + index].text, lines[added + index].text) ?: continue

                marked[start + index] = lines[start + index].copy(changed = old.takeIf { !it.isEmpty() })
                marked[added + index] = lines[added + index].copy(changed = new.takeIf { !it.isEmpty() })
            }
        }

        start = maxOf(end, start + 1)
    }

    return marked
}

/** Lines need this much in common for the difference to mean anything. Otherwise it's simply another line. */
private const val ALIKE = 0.35

/** The part of each line between what they share at both ends, widened to whole words. Null if they have little in common. */
internal fun compare(old: String, new: String): Pair<IntRange, IntRange>? {
    if (old == new) return null

    val shortest = minOf(old.length, new.length)
    var before = 0
    var after = 0

    while (before < shortest && old[before] == new[before]) before++
    while (after < shortest - before && old[old.length - 1 - after] == new[new.length - 1 - after]) after++

    fun String.isWord(index: Int) = getOrNull(index)?.let { it.isLetterOrDigit() || it == '_' } == true

    while (before > 0 && old.isWord(before - 1) && (old.isWord(before) || new.isWord(before))) before--
    while (
        after > 0 && old.isWord(old.length - after) &&
        (old.isWord(old.length - after - 1) || new.isWord(new.length - after - 1))
    ) {
        after--
    }

    fun String.weight(from: Int, to: Int) = (from until to).count { !this[it].isWhitespace() }

    val shared = old.weight(0, before) + old.weight(old.length - after, old.length)
    val longest = maxOf(old.weight(0, old.length), new.weight(0, new.length))

    return if (shared < longest * ALIKE) null else (before until old.length - after) to (before until new.length - after)
}
