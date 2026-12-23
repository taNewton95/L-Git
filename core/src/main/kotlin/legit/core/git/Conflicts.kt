package legit.core.git

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import legit.core.diff.joinLines
import legit.core.diff.splitLines
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Collections
import java.nio.file.Path

enum class Side { Ours, Theirs }

/** A stretch of a file with conflicts in it. Lines keep the new line they end with. */
sealed interface Part {
    data class Same(val lines: List<String>) : Part
    data class Clash(val ours: List<String>, val theirs: List<String>) : Part
}

data class ConflictFile(
    val path: String,
    /** Null when it can only be taken whole, such as when it's binary or one side deleted it. */
    val parts: List<Part>?,
    /** Whether each side still has the file. */
    val hasOurs: Boolean,
    val hasTheirs: Boolean,
    /** It's been changed in another program since Git stopped, or since it was marked as resolved. */
    val isEditedElsewhere: Boolean,
    /** Whether there are still conflict markers in it, so it can't be used as it is. */
    val hasMarkers: Boolean,
    /** What's in the file at the moment, a character for each byte, or null when it isn't an ordinary one. */
    val found: String?,
    internal val charset: Charset,
)

/** Files that changed in two ways at once, and putting them back together. */
class Conflicts internal constructor(private val repository: Repository, private val git: Git) {

    /** The files that still have conflicts. */
    internal suspend fun readPaths(): List<String> = git.run("diff", "--name-only", "--diff-filter=U", "-z").names().distinct()

    /** The versions of every file that conflicted, whether or not it's been resolved since. */
    internal suspend fun readSides(): List<String> = listOf("--unmerged", "--resolve-undo")
        .flatMap { git.run("ls-files", it, "-z").names() }.distinct().sorted()

    /** Git remembers the sides of a conflict after it's resolved, until the next commit. */
    internal suspend fun readResolved(): List<String> =
        git.run("ls-files", "--resolve-undo", "-z").names().map { it.substringAfter('\t') }.distinct()

    private class Stage(val mode: String, val hash: String)

    private suspend fun readStages(path: String): Map<Int, Stage> {
        val stages = git.run("--literal-pathspecs", "ls-files", "--unmerged", "-z", "--", path).names()
            .ifEmpty { git.run("ls-files", "--resolve-undo", "-z").names() }

        return stages.filter { it.substringAfter('\t') == path }.associate {
            val (mode, hash, stage) = it.substringBefore('\t').split(' ')

            stage.toInt() to Stage(mode, hash)
        }
    }

    /** Works out which parts of a file clash, from the versions Git has rather than from the markers in the file. */
    suspend fun read(path: String): ConflictFile {
        val stages = readStages(path)
        val ours = stages[2]
        val theirs = stages[3]
        val texts = listOf(ours, stages[1], theirs).map { stage ->
            // With no version in common, both sides added everything.
            if (stage == null) "" else if (!stage.mode.startsWith("100")) null else readFile(path, stage.hash)
        }
        val isWhole = ours == null || theirs == null || texts.any { it == null || '\u0000' in it }
        val charset = if (texts.all { it == null || it.isUtf8() }) Charsets.UTF_8 else Charsets.ISO_8859_1
        // Git can stop at a file without any of its lines clashing, when it's been told not to merge that kind itself.
        val parts = if (isWhole) null else merge(texts.map { it!! }).takeIf { parts -> parts.any { it is Part.Clash } }
        val found = readFound(path)
        val isUnresolved = path in readPaths()
        val isChanged = if (isUnresolved) readLeft()?.let { isChangedSince(it, path, found) } else isDifferent(path)

        return ConflictFile(
            path = path,
            parts = parts?.map { it.decode(charset) },
            hasOurs = ours != null,
            hasTheirs = theirs != null,
            // Git can also be told to start a conflict again, which gives the sides other names in the markers.
            isEditedElsewhere = if (isChanged == null || (isChanged && isUnresolved && parts != null)) {
                !isAsGitLeftIt(found, texts, parts)
            } else isChanged,
            hasMarkers = found != null && MARKERS.containsMatchIn(found.replace("\u0000", "")),
            found = found,
            charset = charset,
        )
    }

    /** How every file was when Git stopped, with its markers in them. Older versions don't always say, and it goes in time. */
    private suspend fun readLeft(): String? = git.runOrNull("rev-parse", "--verify", "--quiet", "AUTO_MERGE^{tree}")?.trim()

    private suspend fun isChangedSince(left: String, path: String, found: String?): Boolean {
        if (!isDifferent(path, left)) return false

        // Git tidies up line endings before it compares them, even ones that it wrote like that.
        val written = try {
            git.run("cat-file", "--filters", "$left:$path", charset = Charsets.ISO_8859_1)
        } catch (_: GitException) {
            null
        }

        return written == null || written != found
    }

    /** Whether a file isn't as it is in [tree], or as it's staged. */
    private suspend fun isDifferent(path: String, vararg tree: String): Boolean =
        git.run("--literal-pathspecs", "diff", "--name-only", "--ignore-submodules", "-z", *tree, "--", path).isNotEmpty()

    /** Whether anything has been staged since Git stopped. If it doesn't say how it left things, whatever is staged counts. */
    internal suspend fun hasStagedSince(tree: WorkingTree): Boolean {
        val left = readLeft() ?: return tree.staged.isNotEmpty()
        val staged = git.run("diff", "--cached", "--name-only", "--no-renames", "--ignore-submodules=dirty", "-z", left).names()

        return (staged - readPaths().toSet()).isNotEmpty()
    }

    private suspend fun readFound(path: String): String? = withContext(Dispatchers.IO) {
        val file = repository.root.resolve(path)

        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) String(Files.readAllBytes(file), Charsets.ISO_8859_1) else null
    }

    /** Whether [file] is still as it was when it was read, so nothing in it would be lost without having been seen. */
    suspend fun isUnchanged(file: ConflictFile): Boolean = readFound(file.path) == file.found

    /**
     * Works out whether a file still has everything Git put in it from the markers. Where those go depends on the user's
     * settings, but taking the same side of every conflict always gives the same lines.
     */
    private fun isAsGitLeftIt(found: String?, texts: List<String?>, parts: List<Part>?): Boolean {
        // One that's taken whole is left as it was on one side, when that can be compared at all.
        if (parts == null) return found == null || texts.any { it == null } || found == texts[0] || found == texts[2]
        if (found == null) return false

        val lines = splitLines(found)
        val before = splitLines(texts[1].orEmpty()).map { it.trimEnd('\r', '\n') }
        val (ours, theirs) = Side.entries.map { side -> parts.flatMap { if (it is Part.Clash) it[side] else (it as Part.Same).lines } }
        var ourNext = 0
        var theirNext = 0
        var index = 0

        while (index < lines.size) {
            if (!isMarker(lines[index], '<')) {
                if (ours.getOrNull(ourNext++) != lines[index] || theirs.getOrNull(theirNext++) != lines[index]) return false
                index++
                continue
            }

            val end = (index + 1..<lines.size).firstOrNull { isMarker(lines[it], '>') } ?: return false
            // Either side can have a line that looks like the one between them.
            val (our, their) = (index + 1..<end).filter { isMarker(lines[it], '=') }.map { middle ->
                // What they both started from is shown as well when Git is set to.
                val ourEnd = (index + 1..<middle).firstOrNull { isMarker(lines[it], '|') } ?: middle
                val common = lines.subList(minOf(ourEnd + 1, middle), middle).map { it.trimEnd('\r', '\n') }

                Triple(lines.subList(index + 1, ourEnd), lines.subList(middle + 1, end), common)
            }.firstOrNull { (our, their, common) ->
                Collections.indexOfSubList(before, common) >= 0 &&
                    our.withIndex().all { (at, line) -> isAt(ours, ourNext + at, line) } &&
                    their.withIndex().all { (at, line) -> isAt(theirs, theirNext + at, line) }
            } ?: return false

            ourNext += our.size
            theirNext += their.size
            index = end + 1
        }

        return ourNext == ours.size && theirNext == theirs.size
    }

    private fun isMarker(line: String, mark: Char): Boolean {
        val rest = line.trimStart(mark)

        return line.length - rest.length >= 7 && (rest.isBlank() || rest.startsWith(' '))
    }

    /** Git gives the last line of a file a new line when it needs to put a marker after it. */
    private fun isAt(lines: List<String>, index: Int, line: String): Boolean {
        val expected = lines.getOrNull(index) ?: return false

        return line == expected || (!expected.endsWith('\n') && line.trimEnd('\r', '\n') == expected.trimEnd('\r'))
    }

    /** A version of a file as it would be on disk, with its bytes as they are. */
    private suspend fun readFile(path: String, hash: String): String =
        git.run("cat-file", "--filters", "--path=$path", hash, charset = Charsets.ISO_8859_1)

    private suspend fun merge(texts: List<String>): List<Part> {
        val folder = Files.createTempDirectory("legit-merge")

        try {
            val files = texts.mapIndexed { index, text ->
                Files.write(folder.resolve("$index"), text.toByteArray(Charsets.ISO_8859_1)).toString()
            }
            // The markers are far longer than Git's usual ones, so that nothing in a file looks like one.
            suspend fun run(vararg options: String) = git.run(
                "-c", "merge.conflictStyle=merge", "merge-file", "--stdout", "--marker-size=$MARKER", *options, *files.toTypedArray(),
                success = 0..127, charset = Charsets.ISO_8859_1,
            )
            // Compared as Git itself does when it merges, so that the same lines clash.
            val algorithm = git.runOrNull("config", "--get", "diff.algorithm")?.trim() ?: "histogram"
            val merged = try {
                run("--diff-algorithm=$algorithm")
            } catch (_: GitException) {
                // Versions before 2.44 can't be told how.
                run()
            }

            return parse(merged, ours = texts[0], theirs = texts[2])
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    private fun parse(merged: String, ours: String, theirs: String): List<Part> {
        val parts = ArrayList<Part>()
        var same = ArrayList<String>()
        var left: ArrayList<String>? = null
        var right: ArrayList<String>? = null

        for (line in splitLines(merged)) {
            when {
                line.startsWith("<".repeat(MARKER)) -> {
                    if (same.isNotEmpty()) parts += Part.Same(same)
                    same = ArrayList()
                    left = ArrayList()
                }
                left != null && right == null && line.trimEnd() == "=".repeat(MARKER) -> right = ArrayList()
                right != null && line.startsWith(">".repeat(MARKER)) -> {
                    parts += Part.Clash(left.orEmpty(), right)
                    left = null
                    right = null
                }
                right != null -> right += line
                left != null -> left += line
                else -> same += line
            }
        }
        if (same.isNotEmpty()) parts += Part.Same(same)

        val last = parts.lastOrNull()

        // Git adds a new line at the end of each side to fit its marker in, even when the file has none.
        if (last is Part.Clash) {
            parts[parts.lastIndex] = Part.Clash(last.ours.endingLike(ours), last.theirs.endingLike(theirs))
        }

        return parts
    }

    private fun List<String>.endingLike(text: String) =
        if (isEmpty() || text.isEmpty() || text.endsWith('\n')) this else dropLast(1) + splitLines(text).last()

    private fun String.isUtf8(): Boolean = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(toByteArray(Charsets.ISO_8859_1)))
        true
    } catch (_: CharacterCodingException) {
        false
    }

    private fun Part.decode(charset: Charset): Part {
        fun List<String>.decode() = map { String(it.toByteArray(Charsets.ISO_8859_1), charset) }

        return when (this) {
            is Part.Same -> Part.Same(lines.decode())
            is Part.Clash -> Part.Clash(ours.decode(), theirs.decode())
        }
    }

    /** Saves [lines] as the file, and marks it as resolved. */
    suspend fun resolve(file: ConflictFile, lines: List<String>) {
        val path = repository.root.resolve(file.path)

        path.parent?.let { Files.createDirectories(it) }
        Files.write(path, joinLines(lines.filter { it.isNotEmpty() }).toByteArray(file.charset))
        add(file.path)
    }

    /** Takes the whole of one side, which deletes the file when that side did. */
    suspend fun resolve(path: String, side: Side) {
        val stage = readStages(path)[if (side == Side.Ours) 2 else 3]
        val file = repository.root.resolve(path)

        when {
            stage == null -> {
                if (!Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(file)
                git.run("update-index", "--force-remove", "-z", "--stdin", input = "$path\u0000")
            }
            // Another repository inside this one only has a commit to point at.
            stage.mode == REPOSITORY ->
                git.run("update-index", "--add", "--cacheinfo", "${stage.mode},${stage.hash},$path")
            else -> {
                git.run("update-index", "-z", "--index-info", input = "${stage.mode} ${stage.hash}\t$path\u0000")
                git.run("checkout-index", "--force", "-z", "--stdin", input = "$path\u0000")
            }
        }
    }

    /** Takes the file as it is on disk, after it's been put right somewhere else. */
    suspend fun resolveAsIs(path: String) {
        val modes = readStages(path).values.map { it.mode }

        when {
            // The folder of another repository doesn't say which of its commits this was resolved to.
            REPOSITORY in modes && path !in readPaths() -> {}
            // A computer without links has an ordinary file in place of one, which this knows to keep as a link.
            LINK in modes && readFound(path) != null -> git.run("--literal-pathspecs", "add", "--", path)
            else -> add(path)
        }
    }

    private suspend fun add(path: String) {
        git.run("update-index", "--add", "--remove", "-z", "--stdin", input = "$path\u0000")
    }

    private companion object {
        const val LINK = "120000"
        const val MARKER = 60
        /** The start of a conflict in a file. Git uses more characters for one inside another. */
        val MARKERS = Regex("(?:^|\n)(?:\u00ff\u00fe|\u00fe\u00ff|\u00ef\u00bb\u00bf)?<{7,} ")
    }
}
