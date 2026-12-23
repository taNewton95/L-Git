package legit.core.git

/** What to use in place of a [Part.Clash]: lines from either side, or [text] that's been written by hand. */
data class Choice(
    val ours: Set<Int> = emptySet(),
    val theirs: Set<Int> = emptySet(),
    /** The side whose lines go above the other's. It's whichever was chosen from first. */
    val first: Side = Side.Ours,
    val text: String? = null,
    /** Nothing from either side is wanted, which isn't the same as not having chosen yet. */
    val isNeither: Boolean = false,
) {
    val isMade: Boolean get() = text != null || isNeither || ours.isNotEmpty() || theirs.isNotEmpty()

    /** Whether the order of the sides makes any difference. */
    val hasBoth: Boolean get() = text == null && ours.isNotEmpty() && theirs.isNotEmpty()

    operator fun get(side: Side): Set<Int> = if (side == Side.Ours) ours else theirs

    private fun with(side: Side, lines: Set<Int>): Choice {
        val other = if (side == Side.Ours) theirs else ours

        return Choice(
            ours = if (side == Side.Ours) lines else ours,
            theirs = if (side == Side.Theirs) lines else theirs,
            first = if (other.isEmpty() && lines.isNotEmpty()) side else first,
        )
    }

    /** Takes one line, or lets go of it. Anything written by hand goes. */
    fun toggle(side: Side, line: Int): Choice = with(side, if (line in this[side]) this[side] - line else this[side] + line)

    /** Takes every line of a side, or lets go of them all. A side with none can only be taken by wanting nothing. */
    fun toggleAll(side: Side, clash: Part.Clash): Choice {
        val all = clash[side].indices.toSet()

        return when {
            all.isEmpty() -> if (isNeither) Choice() else NEITHER
            this[side] == all -> with(side, emptySet())
            else -> with(side, all)
        }
    }

    fun takeBoth(clash: Part.Clash): Choice {
        val both = Choice(clash.ours.indices.toSet(), clash.theirs.indices.toSet(), if (hasBoth) first else Side.Ours)

        return if (both.isMade) both else NEITHER
    }

    fun swap(): Choice = copy(first = if (first == Side.Ours) Side.Theirs else Side.Ours)

    /** The lines taken from each side, in order. */
    fun picked(clash: Part.Clash): List<Pair<Side, String>> =
        (if (first == Side.Ours) Side.entries else Side.entries.reversed()).flatMap { side ->
            this[side].sorted().map { side to clash[side][it] }
        }

    /** The text to show for the result, without its line endings. */
    fun shown(clash: Part.Clash): String =
        text ?: picked(clash).joinToString("\n") { (_, line) -> line.trimEnd('\r', '\n') }

    /** The finished lines, given the [ending] the rest of the file uses. */
    fun lines(clash: Part.Clash, ending: String): List<String> {
        val written = text ?: return picked(clash).map { it.second }

        if (written.isEmpty()) return emptyList()

        // At the very end of a file, it only goes without a last new line if both sides do.
        val isUnfinished = (clash.ours.lastOrNull() ?: clash.theirs.last()).let { !it.endsWith('\n') } &&
            (clash.theirs.lastOrNull() ?: clash.ours.last()).let { !it.endsWith('\n') }
        val lines = written.replace("\r\n", "\n").split('\n').map { it + ending }

        return if (isUnfinished) lines.dropLast(1) + lines.last().removeSuffix(ending) else lines
    }

    companion object {
        val NEITHER = Choice(isNeither = true)
    }
}

operator fun Part.Clash.get(side: Side): List<String> = if (side == Side.Ours) ours else theirs

/** The whole file with a choice made for each clash, in order. */
fun List<Part>.choose(choices: List<Choice>): List<String> {
    val all = flatMap { if (it is Part.Same) it.lines else (it as Part.Clash).ours + it.theirs }
    val ending = if (all.firstOrNull { it.endsWith('\n') }?.endsWith("\r\n") == true) "\r\n" else "\n"
    val next = choices.iterator()

    return flatMap { part ->
        when (part) {
            is Part.Same -> part.lines
            is Part.Clash -> next.next().lines(part, ending)
        }
    }
}
