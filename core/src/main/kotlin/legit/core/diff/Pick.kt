package legit.core.diff

/** Lines picked out of a file's changes, by their numbers in the old file and in the new one. */
data class Pick(val old: Set<Int> = emptySet(), val new: Set<Int> = emptySet()) {
    val size: Int get() = old.size + new.size

    operator fun contains(line: DiffLine): Boolean = when (line.kind) {
        LineKind.Same -> false
        LineKind.Removed -> line.oldNumber in old
        LineKind.Added -> line.newNumber in new
    }

    /** Picks a line, or lets go of it if it's already picked. */
    fun toggle(line: DiffLine): Pick {
        fun Set<Int>.toggle(number: Int?) = if (number == null) this else if (number in this) this - number else this + number

        return when (line.kind) {
            LineKind.Same -> this
            LineKind.Removed -> copy(old = old.toggle(line.oldNumber))
            LineKind.Added -> copy(new = new.toggle(line.newNumber))
        }
    }

    companion object {
        /**
         * Everything a hunk covers. The unchanged lines count too, as when changes to spacing are hidden some of those
         * did change, and a hunk is staged as it really is.
         */
        fun of(hunk: Hunk) = of(listOf(hunk))

        fun of(hunks: List<Hunk>) = Pick(
            old = hunks.flatMap { hunk -> hunk.lines.mapNotNull { it.oldNumber } }.toSet(),
            new = hunks.flatMap { hunk -> hunk.lines.mapNotNull { it.newNumber } }.toSet(),
        )
    }
}

/** The file isn't as the changes say it was, so nothing can be worked out from them. */
class OutOfDateException : Exception("The file has changed since its changes were read")

/**
 * Works out a file with only some of its changes made.
 *
 * [text] is the file before the changes, and the picked ones are made to it. With [isUndo] it's the file after them, and
 * the picked ones are taken back out. [hunks] are the changes between the two, with nothing left out of them.
 */
internal fun applyPick(text: String, hunks: List<Hunk>, pick: Pick, isUndo: Boolean): String {
    val source = splitLines(text)
    val result = ArrayList<String>(source.size)
    var next = 0

    fun take(expected: DiffLine): String {
        val line = source.getOrNull(next++)

        if (line == null || line.removeSuffix("\n") != expected.text) throw OutOfDateException()

        return line
    }

    for (hunk in hunks) {
        val start = hunk.start(isUndo)

        if (start < next || start > source.size) throw OutOfDateException()

        while (next < start) result += source[next++]

        var index = 0

        while (index < hunk.lines.size) {
            if (hunk.lines[index].kind == LineKind.Same) {
                result += take(hunk.lines[index++])
                continue
            }

            val block = hunk.lines.drop(index).takeWhile { it.kind != LineKind.Same }
            val old = block.filter { it.kind == LineKind.Removed }.map { line ->
                val text = if (isUndo) line.source else take(line)
                text.takeIf { (line in pick) == isUndo }
            }
            val new = block.filter { it.kind == LineKind.Added }.map { line ->
                val text = if (isUndo) take(line) else line.source
                text.takeIf { (line in pick) != isUndo }
            }

            result += arrange(old, new)
            index += block.size
        }
    }

    while (next < source.size) result += source[next++]

    return joinLines(result)
}

/**
 * Does the same as [applyPick] for [hunks] that leave out changes to spacing, where lines that aren't quite alike are shown
 * as one. [other] is the file with everything done that isn't yet in [text], as the hunks don't have all of it.
 */
internal fun applyShownPick(text: String, other: String, hunks: List<Hunk>, pick: Pick, isUndo: Boolean): String {
    val source = splitLines(text)
    val (oldLines, newLines) = splitLines(other).let { if (isUndo) it to source else source to it }
    val result = ArrayList<String>(source.size)
    var next = 0

    fun textOf(lines: List<String>, number: Int?) = lines.getOrNull((number ?: 0) - 1) ?: throw OutOfDateException()

    for (hunk in hunks) {
        val start = hunk.start(isUndo)

        if (start < next || start > source.size) throw OutOfDateException()

        while (next < start) result += source[next++]

        var index = 0

        while (index < hunk.lines.size) {
            val line = hunk.lines[index]

            if (line.kind == LineKind.Same) {
                val isPicked = line.oldNumber in pick.old && line.newNumber in pick.new

                result += if (isPicked != isUndo) textOf(newLines, line.newNumber) else textOf(oldLines, line.oldNumber)
                index++
                next++
                continue
            }

            val block = hunk.lines.drop(index).takeWhile { it.kind != LineKind.Same }
            val (old, new) = block.partition { it.kind == LineKind.Removed }

            result += arrange(
                old.map { removed -> textOf(oldLines, removed.oldNumber).takeIf { (removed in pick) == isUndo } },
                new.map { added -> textOf(newLines, added.newNumber).takeIf { (added in pick) != isUndo } },
            )
            index += block.size
            next += if (isUndo) new.size else old.size
        }
    }

    while (next < source.size) result += source[next++]

    return joinLines(result)
}

/** How many lines come before a hunk in the file it's being applied to. */
private fun Hunk.start(isUndo: Boolean): Int {
    val first = lines.firstNotNullOfOrNull { if (isUndo) it.newNumber else it.oldNumber }

    // With no lines on this side, the number is of the line before, and 0 when the file is empty.
    return if (first != null) first - 1 else if (isUndo) newStart else oldStart
}

/** Lines that replace each other one for one stay side by side when only some of them are picked, which leaves out nulls. */
private fun arrange(old: List<String?>, new: List<String?>): List<String> =
    if (old.size == new.size) old.zip(new).flatMap { listOfNotNull(it.first, it.second) } else (old + new).filterNotNull()

private val DiffLine.source: String get() = if (isUnfinished) text else text + "\n"

/** Splits after each new line, keeping it, so that putting the pieces together gives back the same text. */
internal fun splitLines(text: String): List<String> {
    val lines = ArrayList<String>()
    var start = 0

    while (start < text.length) {
        val end = text.indexOf('\n', start).let { if (it < 0) text.length else it + 1 }

        lines += text.substring(start, end)
        start = end
    }

    return lines
}

/** A line that was last in its file may no longer be, and then it needs the new line it went without. */
internal fun joinLines(lines: List<String>): String = buildString {
    lines.forEachIndexed { index, line ->
        append(line)

        if (index < lines.lastIndex && !line.endsWith('\n')) {
            val isWindows = lines.firstOrNull { it.endsWith('\n') }?.endsWith("\r\n") == true

            append(if (isWindows && !line.endsWith('\r')) "\r\n" else "\n")
        }
    }
}
