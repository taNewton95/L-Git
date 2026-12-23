package legit.core.git

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/** Puts unfinished changes away, and gets them back. */
class Stashes internal constructor(private val repository: Repository, private val git: Git) {

    /** Puts everything that isn't committed into a stash, and returns it, or null if there was nothing it could take. */
    suspend fun push(message: String): String? {
        // Git can't stash a new file it's been told about but given nothing of, so it goes back to being unknown.
        val empty = git.run("diff", "--name-only", "--no-renames", "--diff-filter=A", "-z")

        if (empty.isNotEmpty()) git.run("update-index", "--force-remove", "-z", "--stdin", input = empty)

        val before = readNewest()
        val named = if (message.isBlank()) emptyArray() else arrayOf("--message", message)

        try {
            git.run("stash", "push", "--include-untracked", "--quiet", *named)
        } catch (e: GitException) {
            // Git makes the stash before it clears anything away, so some of the changes may only be in there now.
            readNewest()?.takeIf { it != before }?.let { undoPush(it, e) }
            throw e
        }

        // Some things can't be stashed, such as another repository inside this one, and there may be nothing else.
        return readNewest()?.takeIf { it != before }
    }

    private suspend fun readNewest(): String? = git.runOrNull("rev-parse", "--quiet", "--verify", "refs/stash")?.trim()

    /** Puts back what [stash] took before the rest couldn't be cleared away, which is why it [failed]. */
    private suspend fun undoPush(stash: String, failed: GitException) {
        val new = readNew(stash)

        try {
            restoreFiles(stash, readFiles(stash))
            if (new.isNotEmpty()) restoreFiles("$stash^3", new)
        } catch (e: Exception) {
            if (e !is GitException && e !is IOException) throw e

            val message = "${failed.message}\n\nSome of your changes are only in the newest stash now, as they couldn't be " +
                "put back:\n${e.message}"

            throw GitException(failed.command, failed.exitCode, message)
        }

        drop(stash)
    }

    /** Puts [files] back in the folder as they are in [commit], leaving alone any that already are. */
    private suspend fun restoreFiles(commit: String, files: List<String>) {
        val folder = Files.createTempDirectory("legit-stash")
        // What's staged is still right, so this works from a list of its own.
        val environment = mapOf("GIT_INDEX_FILE" to folder.resolve("index").toString())

        try {
            git.run("read-tree", commit, environment = environment)
            git.run("update-index", "-q", "--refresh", success = 0..1, environment = environment)

            val wanted = files.toSet()
            val different = git.run("diff-files", "--name-only", "-z", environment = environment).names().filter { it in wanted }
            val kept = git.run("ls-files", "-z", environment = environment).names().toSet()

            if (different.isNotEmpty()) {
                git.run(
                    "checkout-index", "--force", "-z", "--stdin",
                    input = different.joinToString("") { "$it\u0000" }, environment = environment,
                )
            }
            // Ones that had been deleted may have come back. Any that Git was only told to forget are in with the new files.
            val new = readNew(commit).toSet()

            for (file in wanted - kept - new) {
                val path = repository.root.resolve(file)

                // A folder may have taken its place, or a file the place of the folder it was in.
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) Files.delete(path)
            }
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    /** The new files in a stash, which are in a third parent that's only there when there are some. */
    private suspend fun readNew(stash: String): List<String> =
        git.runOrNull("ls-tree", "-r", "--name-only", "-z", "$stash^3").orEmpty().names()

    /**
     * Puts a stash's changes back, and drops it if it [isPop]. Returns whether there are conflicts to resolve, which is
     * only allowed when there's nothing else unfinished for them to get mixed up with.
     */
    suspend fun apply(stash: String, isPop: Boolean): Boolean {
        repository.operations.refuseMidway("putting changes back")

        val inTheWay = findNewInTheWay(stash)
        val files = readFiles(stash)
        val changed = readChanged()
        val both = files.filter { it in changed }

        if (inTheWay.isNotEmpty()) throw RefusedException("The stash has new files that are already here", inTheWay)
        if (both.isNotEmpty()) throw RefusedException("You have unfinished changes to files that are in the stash", both)

        val conflicts = findClashes(stash)

        if (conflicts.isEmpty()) {
            restore(stash, isPop)
            return false
        }
        if (changed.isNotEmpty()) {
            throw RefusedException("The stash conflicts with newer commits. Commit or stash your own changes first", conflicts)
        }

        val hasConflicts = try {
            repository.operations.start("stash", "apply", "--quiet", stash)
        } catch (e: GitException) {
            // Git can remember how the same conflicts were resolved before. It does that again, but still counts it as failing.
            if (repository.conflicts.readResolved().isEmpty()) throw e
            true
        }

        if (hasConflicts) repository.operations.markStash(stash, isPop)
        else if (isPop) drop(stash)

        return hasConflicts
    }

    /**
     * Whether anything a stash changed is staged. Git stages what fits, and resolving a conflict stages the rest. A file could
     * have another name by now, but then it's one that conflicted.
     */
    internal suspend fun isStaged(stash: String): Boolean {
        val staged = git.run("diff", "--cached", "--name-only", "--no-renames", "-z").names().toSet()

        return (readFiles(stash) + repository.conflicts.readResolved()).any { it in staged }
    }

    suspend fun drop(stash: String) {
        val index = git.run("stash", "list", "--format=%H").lines().indexOf(stash)

        if (index >= 0) git.run("stash", "drop", "--quiet", "stash@{$index}")
    }

    /** Files that a stash would add, but that already exist. */
    internal suspend fun findNewInTheWay(stash: String): List<String> =
        readNew(stash).filter { Files.exists(repository.root.resolve(it), LinkOption.NOFOLLOW_LINKS) }

    /** Files that a stash and the commits since both changed, in ways that don't fit together. */
    internal suspend fun findClashes(stash: String): List<String> {
        if (git.run("rev-parse", "HEAD") == git.run("rev-parse", "$stash^1")) return emptyList()

        // An older Git can't say, so they're treated as clashing rather than risking a mess.
        return findConflicts("$stash^1", "HEAD", stash) ?: readFiles(stash)
    }

    private suspend fun readFiles(stash: String): List<String> =
        git.run("diff-tree", "-r", "--name-only", "--no-renames", "-z", "$stash^1", stash).names()

    /** The files that would conflict if two commits were merged, or null if this version of Git can't tell. */
    internal suspend fun findConflicts(base: String, ours: String, theirs: String): List<String>? = try {
        git.run(
            "merge-tree", "--write-tree", "--name-only", "--no-messages", "-z", "--merge-base=$base", ours, theirs,
            success = 0..1,
        ).names().drop(1).distinct()
    } catch (_: GitException) {
        null
    }

    internal suspend fun readChanged(): List<String> = (
        git.run("diff", "--name-only", "--no-renames", "-z", "HEAD").names() +
            git.run("diff", "--cached", "--name-only", "--no-renames", "-z").names()
        ).distinct()

    /**
     * Puts back a stash that's known to fit. It's only dropped once the changes are safely back. Returns whether what was
     * staged still is.
     */
    internal suspend fun restore(stash: String, isPop: Boolean = true): Boolean {
        val hasStaging = try {
            git.run("stash", "apply", "--quiet", "--index", stash)
            true
        } catch (_: GitException) {
            // Git checks this before it changes anything.
            git.run("stash", "apply", "--quiet", stash)
            false
        }

        if (isPop) drop(stash)

        return hasStaging
    }

    /** Moves the changes left on a branch along with it when it's renamed, by giving their stash a new message. */
    internal suspend fun rename(left: LeftChanges, branch: String) {
        val parents = git.run("rev-list", "--parents", "--max-count=1", left.hash).trim().split(' ').drop(1)
        val message = "On $branch: ${leftMessage(branch, left.message)}"
        val renamed = git.run(
            "commit-tree", "${left.hash}^{tree}", *parents.flatMap { listOf("-p", it) }.toTypedArray(), input = message,
        ).trim()

        git.run("stash", "store", "--message", "On $branch: $LEFT_ON$branch", renamed)
        drop(left.hash)
    }

    internal fun leftMessage(branch: String, message: String) =
        LEFT_ON + branch + if (message.isBlank()) "" else "\n\n$LEFT_MESSAGE$message"
}
