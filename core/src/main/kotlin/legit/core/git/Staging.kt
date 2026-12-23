package legit.core.git

import legit.core.diff.FileDiff
import legit.core.diff.LineKind
import legit.core.diff.OutOfDateException
import legit.core.diff.Pick
import legit.core.diff.applyPick
import legit.core.diff.applyShownPick
import legit.core.diff.parseDiff
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Chooses what the next commit will hold. Only Git's own record of that is ever changed, never the files themselves.
 *
 * Paths are given to `update-index` rather than `add` and `reset`, because it takes each one exactly. The others also
 * match everything inside a folder, which matters when a folder has taken a file's place.
 */
class Staging internal constructor(private val repository: Repository, private val git: Git) {

    /**
     * Stages everything in [files], and returns the ones that weren't because they still have conflicts in them. Git
     * would take those as resolved and commit the conflict markers.
     */
    suspend fun stage(files: List<FileChange>): List<FileChange> {
        val (unresolved, ready) = files.partition { it.status == FileStatus.Conflicted && hasMarkers(it) }

        if (ready.isNotEmpty()) {
            // Deleted files go first, to make way for a folder or file with the same name.
            val paths = ready.sortedBy { it.status != FileStatus.Deleted }
                .flatMap { listOfNotNull(it.oldPath, it.path.trimEnd('/')) }

            git.run("update-index", "--add", "--remove", "-z", "--stdin", input = paths.joinToString("") { "$it\u0000" })
        }

        return unresolved
    }

    /**
     * Throws away the unstaged changes in [files]. New files are deleted, and the rest go back to what's staged, or to the
     * last commit when nothing is. There's no getting them back. It refuses if that would take anything else with it.
     */
    suspend fun discard(files: List<FileChange>) {
        // Another repository inside this one isn't this one's to delete.
        val (new, changed) = files.filter { it.status != FileStatus.Conflicted && !it.path.endsWith('/') }
            .partition { it.isNew || it.status == FileStatus.Renamed }
        // Git has been told about these, but not given anything of them.
        val known = new.filter { !it.isUntracked }
        val restored = changed.map { it.path } + new.mapNotNull { it.oldPath }

        val inner = restored.filter { isFolder(it) && readStaged(it)?.isRepository == true }.toSet()

        checkRoom(restored, going = new.map { it.path }.toSet(), inner)
        for (file in new) delete(repository.root.resolve(file.path))
        if (known.isNotEmpty()) {
            git.run("update-index", "--force-remove", "-z", "--stdin", input = known.joinToString("") { "${it.path}$NUL" })
        }

        if (restored.isNotEmpty()) {
            git.run("checkout-index", "--force", "-z", "--stdin", input = restored.joinToString("") { "$it$NUL" })
        }
    }

    /**
     * Throws away everything since the last commit, staged or not. The only new files that are deleted are ones in [tree],
     * so any made since it was read are still there. It refuses if that would take anything else with it.
     */
    suspend fun discardAll(tree: WorkingTree) {
        repository.operations.refuseMidway("discarding changes")

        val new = tree.unstaged.filter { it.isNew && !it.path.endsWith('/') }.map { it.path }

        if (repository.readHead().hash != null) {
            val changed = git.run("diff", "--name-only", "--no-renames", "--ignore-submodules", "-z", "HEAD").names()

            // Another repository inside this one can take a file's place in what's staged, and would go with everything in it.
            val inner = git.run("ls-tree", "-r", "-z", "HEAD").names().filter { it.startsWith("$REPOSITORY ") }
                .map { it.substringAfter('\t') }.toSet()

            checkRoom(changed, going = (new + changed).toSet(), inner)
        }

        git.run("reset", "--quiet", "--hard")

        // One that's only been left out of the next commit is a new file as well, and is now back to how it was. Another may
        // have been where a folder now is again, or in a folder that's now a link to somewhere else.
        val committed = git.run("ls-files", "-z").names().toSet()

        for (path in new - committed) {
            if (!isFolder(path) && !isThroughLink(path)) delete(repository.root.resolve(path))
        }
    }

    private fun isFolder(path: String): Boolean = Files.isDirectory(repository.root.resolve(path), LinkOption.NOFOLLOW_LINKS)

    private fun isThroughLink(path: String): Boolean = foldersOf(path).any { Files.isSymbolicLink(repository.root.resolve(it)) }

    /** Every folder a file is in, from the outside in. */
    private fun foldersOf(path: String): List<String> =
        path.split('/').dropLast(1).runningReduce { folder, name -> "$folder/$name" }

    /**
     * Checks that there's room to put files back at [paths]. Git deletes whatever has taken a file's place, such as a
     * folder and everything in it. Only the files in [going] are meant to go. Any in [inner] are other repositories, which
     * are meant to be folders.
     */
    private fun checkRoom(paths: List<String>, going: Set<String>, inner: Set<String>) {
        val inTheWay = paths.mapNotNull { findInTheWay(it, going, inner) }.distinct()

        if (inTheWay.isNotEmpty()) {
            throw RefusedException("Something else has taken the place of a file, and would be deleted", inTheWay)
        }
    }

    private fun findInTheWay(path: String, going: Set<String>, inner: Set<String>): String? {
        val taken = foldersOf(path).firstOrNull {
            !isFolder(it) && Files.exists(repository.root.resolve(it), LinkOption.NOFOLLOW_LINKS)
        }

        return when {
            taken != null -> taken.takeIf { it !in going }
            !isFolder(path) || path in inner -> null
            else -> "$path/".takeIf {
                repository.root.resolve(path).holdsFile { repository.root.relativize(it).joinToString("/") !in going }
            }
        }
    }

    /** Deletes a file, and any folders that leaves empty, as Git does. */
    private fun delete(file: Path) {
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return

        Files.delete(file)

        var folder = file.parent

        while (folder != null && folder != repository.root && Files.list(folder).use { it.findAny().isEmpty }) {
            Files.delete(folder)
            folder = folder.parent
        }
    }

    /** Puts [files] back to how they were in the last commit, as far as the next one is concerned. */
    suspend fun unstage(files: List<FileChange>) {
        val paths = files.flatMap { listOfNotNull(it.oldPath, it.path) }.toSet()
        val entries = readCommitted().filterKeys { it in paths }

        // Ones to take out go first, for the same reason as when staging.
        writeEntries(entries.toList().sortedBy { (_, entry) -> entry.mode != NONE })
    }

    /**
     * Stages only the picked lines of [file]. [shown] is the diff they were picked from, read with [ignoreWhitespace]. If
     * the file has changed since, the numbers would mean other lines, so it throws an [OutOfDateException] instead.
     */
    suspend fun stage(file: FileChange, shown: FileDiff, pick: Pick, ignoreWhitespace: Boolean) {
        check(file, ChangeSet.Unstaged, shown, ignoreWhitespace)

        // Telling Git about a new file gives it something to compare with, and applies any line ending settings.
        if (file.isUntracked && !Files.isSymbolicLink(repository.root.resolve(file.path))) {
            git.run("--literal-pathspecs", "add", "--intent-to-add", "--", file.path)
        }

        val entry = readStaged(file.path)
        val tracked = file.copy(isUntracked = false)
        val diff = readWhole(tracked, ChangeSet.Unstaged)

        if (entry == null || !entry.isText || file.status == FileStatus.Renamed || pick.takesAll(diff)) {
            stage(listOf(file))
            return
        }

        write(file.path, entry.mode, apply(readBlob(entry), diff, shown.takeIf { ignoreWhitespace }, pick, isUndo = false))
    }

    /** Takes only the picked lines of [file] back out, in the same way as staging them. */
    suspend fun unstage(file: FileChange, shown: FileDiff, pick: Pick, ignoreWhitespace: Boolean) {
        check(file, ChangeSet.Staged, shown, ignoreWhitespace)

        val staged = readStaged(file.path)
        // A file that's staged as deleted has nothing there, so it starts from empty with the mode it used to have.
        val entry = staged ?: readCommitted()[file.path]
        val diff = readWhole(file, ChangeSet.Staged)

        // Taking every line out of a renamed file still leaves it renamed.
        if (entry == null || !entry.isText || (file.status != FileStatus.Renamed && pick.takesAll(diff))) {
            unstage(listOf(file))
            return
        }

        val text = staged?.let { readBlob(it) }.orEmpty()

        write(file.path, entry.mode, apply(text, diff, shown.takeIf { ignoreWhitespace }, pick, isUndo = true))
    }

    /**
     * Makes the picked changes to [text], or undoes them. When they were picked with changes to spacing hidden, [shown] is
     * what they were picked from, as it's lined up differently from [all] of the changes.
     */
    private fun apply(text: String, all: FileDiff, shown: FileDiff?, pick: Pick, isUndo: Boolean): String {
        if (shown == null) return applyPick(text, all.hunks, pick, isUndo)

        val other = applyPick(text, all.hunks, Pick.of(all.hunks), isUndo)

        return applyShownPick(text, other, shown.hunks, pick, isUndo)
    }

    private suspend fun check(file: FileChange, changes: ChangeSet, shown: FileDiff, ignoreWhitespace: Boolean) {
        if (shown.isCut || repository.readDiff(file, changes, ignoreWhitespace) != shown) throw OutOfDateException()
    }

    /** All of a file's changes, with its bytes as they are. */
    private suspend fun readWhole(file: FileChange, changes: ChangeSet): FileDiff =
        parseDiff(repository.readPatch(file, changes, listOf("-U3"), Charsets.ISO_8859_1), maxLines = Int.MAX_VALUE)

    private fun Pick.takesAll(diff: FileDiff) =
        diff.hunks.all { hunk -> hunk.lines.all { it.kind == LineKind.Same || it in this } }

    /** A file as Git has it recorded. A mode of [NONE] means it isn't there. */
    private class Entry(val mode: String, val hash: String) {
        /** An ordinary file, rather than a link or another repository, which can only be staged whole. */
        val isText: Boolean get() = mode.startsWith("100")
        val isRepository: Boolean get() = mode == REPOSITORY
    }

    private suspend fun readStaged(path: String): Entry? =
        git.run("--literal-pathspecs", "ls-files", "--stage", "-z", "--", path).split(NUL)
            .firstOrNull { it.substringAfter('\t', "") == path && it.substringBefore('\t').endsWith(" 0") }
            ?.split(' ')?.let { (mode, hash) -> Entry(mode, hash) }

    /** How every file with staged changes was in the last commit. */
    private suspend fun readCommitted(): Map<String, Entry> {
        // Before the first commit, everything is compared with an empty folder.
        val base = git.runOrNull("rev-parse", "--quiet", "--verify", "HEAD")?.trim()
            ?: git.run("hash-object", "-t", "tree", "--stdin").trim()

        return git.run("diff-index", "--cached", "--raw", "--no-abbrev", "--no-renames", "-z", base).split(NUL)
            .chunked(2).filter { it.size == 2 }.associate { (status, path) ->
                val (mode, _, hash) = status.removePrefix(":").split(' ')

                path to Entry(if (mode.all { it == '0' }) NONE else mode, hash)
            }
    }

    private suspend fun readBlob(entry: Entry): String =
        git.run("cat-file", "blob", entry.hash, charset = Charsets.ISO_8859_1)

    private suspend fun write(path: String, mode: String, text: String) {
        val hash = git.run("hash-object", "-w", "--stdin", input = text, charset = Charsets.ISO_8859_1).trim()

        writeEntries(listOf(path to Entry(mode, hash)))
    }

    private suspend fun writeEntries(entries: List<Pair<String, Entry>>) {
        if (entries.isEmpty()) return

        git.run(
            "update-index", "-z", "--index-info",
            input = entries.joinToString("") { (path, entry) -> "${entry.mode} ${entry.hash}\t$path$NUL" },
        )
    }

    private fun hasMarkers(file: FileChange): Boolean = try {
        Files.newInputStream(repository.root.resolve(file.path)).bufferedReader(Charsets.ISO_8859_1).useLines { lines ->
            lines.any { it.startsWith("<<<<<<< ") || it.startsWith(">>>>>>> ") }
        }
    } catch (_: IOException) {
        // One side deleted it, so there's nothing left to have markers in.
        false
    }

    private companion object {
        const val NUL = '\u0000'

        /** The mode that takes a file out. */
        const val NONE = "0"
    }
}

/** The mode Git gives another repository inside this one, which it only keeps a commit of. */
internal const val REPOSITORY = "160000"

/** Whether this is a file, or has one anywhere inside it, that [isWanted]. Anything that can't even be looked at counts. */
internal fun Path.holdsFile(isWanted: (Path) -> Boolean = { true }): Boolean = try {
    Files.walk(this).use { files -> files.anyMatch { !Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) && isWanted(it) } }
} catch (_: IOException) {
    true
} catch (_: UncheckedIOException) {
    true
}
