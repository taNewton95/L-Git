package legit.app.state

import legit.core.diff.DiffLine
import legit.core.diff.FileDiff
import legit.core.diff.Hunk
import legit.core.diff.LineKind
import legit.core.diff.Syntax
import legit.core.git.ChangeSet
import legit.core.git.FileChange
import legit.core.git.FileStatus

data class OpenFile(val file: FileChange, val changes: ChangeSet)

/** A line ready to show: tabs are spaces, and anything too long to read has been cut. */
class ShownLine(val line: DiffLine, val text: String, val changed: IntRange?)

class ShownHunk(val hunk: Hunk, val title: String, val context: String, val lines: List<ShownLine>)

/** A [FileDiff] worked out ready for the screen. */
class DiffView(private val open: OpenFile, val diff: FileDiff, val isWhitespaceHidden: Boolean) {
    private val file = open.file

    val hunks: List<ShownHunk> = diff.hunks.map { hunk ->
        ShownHunk(
            hunk = hunk,
            title = titleOf(hunk, diff),
            context = if (isWhole(diff)) "" else hunk.context,
            lines = hunk.lines.map { show(it) },
        )
    }

    val syntax: Syntax? = Syntax.of(file.path)

    /** The width of the longest line, in characters of an even width. */
    val columns: Int = hunks.maxOfOrNull { hunk -> hunk.lines.maxOfOrNull { columnsIn(it) } ?: 0 } ?: 0

    /** The highest line number, which decides how much room they need. */
    val lastNumber: Int = diff.hunks.maxOfOrNull { hunk ->
        hunk.lines.maxOf { maxOf(it.oldNumber ?: 0, it.newNumber ?: 0) }
    } ?: 0

    // With spacing hidden there can be fewer than Git counted.
    val added: Int? = if (diff.isBinary) null else if (diff.isCut) file.added else diff.added
    val removed: Int? = if (diff.isBinary) null else if (diff.isCut) file.removed else diff.removed

    /** Said above the changes, or in place of them when there are none to show. */
    val note: String? = when {
        diff.isBinary -> "This isn't a text file, so its changes can't be shown"
        hunks.isNotEmpty() -> file.oldPath?.takeIf { file.status == FileStatus.Renamed }?.let { "Renamed from $it" }
        file.path.endsWith('/') -> "This folder is a repository of its own"
        file.status == FileStatus.Renamed -> "Renamed from ${file.oldPath}, with nothing else changed"
        diff.isModeChanged -> "Only whether it can be run as a program changed"
        file.status == FileStatus.Added || file.status == FileStatus.Deleted -> "This file is empty"
        isWhitespaceHidden -> "Only the spacing changed"
        else -> "There are no changes to show"
    }

    /** Whether part of the file can be staged or unstaged, rather than only all of it. */
    val isPickable: Boolean = open.changes !is ChangeSet.Committed && !diff.isCut && !diff.isBinary &&
        file.status != FileStatus.Conflicted && (open.changes == ChangeSet.Staged || file.status != FileStatus.Renamed)

    /** Whether staging one hunk is any different from staging the file. */
    val hasSeparateHunks: Boolean = isPickable && !isWhole(diff)

    fun shows(other: OpenFile, read: FileDiff, isHidden: Boolean) =
        open == other && diff == read && isWhitespaceHidden == isHidden

    /** The file is entirely new or gone, so there's nowhere in it to describe. */
    private fun isWhole(diff: FileDiff) =
        diff.hunks.size == 1 && (file.status == FileStatus.Added || file.status == FileStatus.Deleted)

    private fun titleOf(hunk: Hunk, diff: FileDiff): String {
        val lines = hunk.range

        return when {
            isWhole(diff) -> {
                val state = if (file.status == FileStatus.Added) "New file" else "Deleted file"
                val count = hunk.lines.size

                when {
                    diff.isCut -> "$state, first %,d lines".format(count)
                    count == 1 -> "$state, 1 line"
                    else -> "$state, %,d lines".format(count)
                }
            }
            lines.first == lines.last -> "Line ${lines.first}"
            else -> "Lines ${lines.first} to ${lines.last}"
        }
    }
}

private const val TAB = 4
private const val MAX_LENGTH = 2_000

/** A line of a file ready to show, in the same way as the lines of a diff. */
internal fun showText(line: String): String = show(DiffLine(LineKind.Same, line.trimEnd('\r', '\n'), null, null)).text

private fun show(line: DiffLine): ShownLine {
    val source = line.text
    val changed = line.changed
    val text = StringBuilder(source.length)
    var start = 0
    var end = 0

    for ((index, char) in source.withIndex()) {
        if (text.length >= MAX_LENGTH) {
            text.append("… (%,d more characters)".format(source.length - index))
            break
        }
        if (changed != null && index == changed.first) start = text.length

        when {
            char == '\t' -> repeat(TAB - text.length % TAB) { text.append(' ') }
            char != '\r' -> text.append(char)
            // A Windows line ending is only worth showing when it's what changed.
            index != source.lastIndex || (changed != null && index in changed) -> text.append('␍')
        }

        if (changed != null && index == changed.last) end = text.length
    }

    return ShownLine(line, text.toString(), if (end > start) start until end else null)
}

/** Characters from outside Latin alphabets are often twice as wide, so there's always enough room for them. */
private fun columnsIn(line: ShownLine): Int = line.text.sumOf { if (it.code < 0x500) 1L else 2L }.toInt()
