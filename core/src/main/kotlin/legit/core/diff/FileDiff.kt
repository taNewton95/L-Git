package legit.core.diff

/** What changed inside one file. */
data class FileDiff(
    val hunks: List<Hunk>,
    val isBinary: Boolean = false,
    /** Whether the file can be run as a program was changed. */
    val isModeChanged: Boolean = false,
    /** There's more to it, left out because of its size. */
    val isCut: Boolean = false,
) {
    val added: Int get() = hunks.sumOf { hunk -> hunk.lines.count { it.kind == LineKind.Added } }
    val removed: Int get() = hunks.sumOf { hunk -> hunk.lines.count { it.kind == LineKind.Removed } }
}

/** A run of changed lines, with a few unchanged ones either side. */
data class Hunk(
    val oldStart: Int,
    val newStart: Int,
    /** The class or function it's in, when Git can tell. */
    val context: String,
    val lines: List<DiffLine>,
) {
    /** The lines it covers in the new file, or in the old one when nothing is left in the new one. */
    val range: IntRange
        get() {
            val new = lines.mapNotNull { it.newNumber }
            val numbers = new.ifEmpty { lines.mapNotNull { it.oldNumber } }

            return (numbers.firstOrNull() ?: newStart)..(numbers.lastOrNull() ?: newStart)
        }
}

enum class LineKind { Same, Added, Removed }

data class DiffLine(
    val kind: LineKind,
    val text: String,
    val oldNumber: Int?,
    val newNumber: Int?,
    /** The part that differs from the line it replaced or was replaced by, when the two are alike. */
    val changed: IntRange? = null,
    /** The file ends here without a new line. */
    val isUnfinished: Boolean = false,
)

/** More than anyone would read, and enough to slow everything else down. */
private const val MAX_LINES = 50_000

/** The heading can hold anything, including characters that `.` takes for the end of a line. */
private val HunkHeader = Regex("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@ ?([\\s\\S]*)$")

/**
 * Reads the patch for a single file. A path can also match files inside a folder that has taken the file's place, so
 * only the parts with the same heading as the first are read. There's more than one when a file became a link.
 */
internal fun parseDiff(output: String, maxLines: Int = MAX_LINES): FileDiff {
    // Not lines(), which would also split at the \r inside a line.
    val lines = output.split('\n')
    val heading = lines.firstOrNull { it.startsWith("diff --git ") } ?: return FileDiff(emptyList())
    val hunks = ArrayList<Hunk>()
    var isBinary = false
    var isModeChanged = false
    var isWanted = false
    var count = 0
    var index = 0

    while (index < lines.size) {
        val line = lines[index++]

        if (line.startsWith("diff --git ")) isWanted = line == heading
        if (!isWanted) continue
        if (line.startsWith("Binary files ")) isBinary = true
        if (line.startsWith("old mode ")) isModeChanged = true

        val header = HunkHeader.find(line)?.groupValues ?: continue

        var old = header[1].toInt()
        var new = header[3].toInt()
        val oldEnd = old + (header[2].toIntOrNull() ?: 1)
        val newEnd = new + (header[4].toIntOrNull() ?: 1)
        val content = ArrayList<DiffLine>()

        // The numbers say where it ends, as a line of the file could look like anything.
        while (index < lines.size && (old < oldEnd || new < newEnd || lines[index].startsWith('\\'))) {
            if (count + content.size == maxLines) {
                hunks += hunkOf(header, content)
                return FileDiff(hunks, isBinary, isModeChanged, isCut = true)
            }

            val text = lines[index++]

            when (text.firstOrNull()) {
                '+' -> content += DiffLine(LineKind.Added, text.drop(1), null, new++)
                '-' -> content += DiffLine(LineKind.Removed, text.drop(1), old++, null)
                '\\' -> if (content.isNotEmpty()) content += content.removeLast().copy(isUnfinished = true)
                // Git can be set to leave the space off an empty line.
                else -> content += DiffLine(LineKind.Same, text.drop(1), old++, new++)
            }
        }

        count += content.size
        hunks += hunkOf(header, content)
    }

    return FileDiff(hunks, isBinary, isModeChanged)
}

private fun hunkOf(header: List<String>, lines: List<DiffLine>) =
    Hunk(header[1].toInt(), header[3].toInt(), header[5].trimEnd('\r'), markChanges(lines))
