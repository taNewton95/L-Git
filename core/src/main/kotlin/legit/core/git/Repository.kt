package legit.core.git

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import legit.core.diff.FileDiff
import legit.core.diff.parseDiff
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path

/** A repository on this computer. [root] is its top folder. */
class Repository private constructor(val root: Path) {

    private val git = Git(root)

    val staging = Staging(this, git)
    val operations = Operations(this, git)
    val conflicts = Conflicts(this, git)
    val stashes = Stashes(this, git)
    val branches = Branches(this, git)
    val history = History(this, git)

    val name: String get() = root.fileName?.toString() ?: root.toString()

    /** Reads the history, branches and uncommitted changes. */
    suspend fun read(maxCommits: Int = MAX_COMMITS): Snapshot = coroutineScope {
        val head = async { readHead() }
        val remotes = async { readRemotes() }
        val refs = async { readRefs(remotes.await()) }
        val stashes = async { readStashes() }
        val workingTree = async { readWorkingTree() }
        val operation = async { operations.read() }
        val resolved = async { conflicts.readResolved() }
        val commits = readCommits(head.await(), refs.await(), maxCommits)

        Snapshot(
            head = head.await(),
            commits = mergeStashes(commits, stashes.await(), hasAll = commits.size < maxCommits),
            refs = refs.await(),
            workingTree = workingTree.await(),
            remotes = remotes.await(),
            left = readLeft(stashes.await()),
            operation = operation.await(),
            resolved = if (operation.await() == null) emptyList() else resolved.await(),
        )
    }

    suspend fun readRemotes(): List<String> = git.run("remote").lines().filter { it.isNotEmpty() }

    /** Where a remote is. */
    suspend fun readAddress(remote: String): String? = git.runOrNull("ls-remote", "--get-url", remote)?.trim()

    /** Where pushing to a remote goes, which can be somewhere else. */
    suspend fun readPushAddress(remote: String): String? = git.runOrNull("remote", "get-url", "--push", "--", remote)?.trim()

    /** The files a commit changed, compared with its first parent. */
    suspend fun readChanges(commit: Commit): List<FileChange> {
        val options = arrayOf("diff-tree", "-r", "-M", "-z", "--raw", "--numstat", "--no-commit-id")
        val changes = parseChanges(git.run(*options, *commit.range()))
        val new = if (!commit.isStash) emptyList() else {
            parseChanges(git.runOrNull(*options, *commit.untracked()).orEmpty()).map { it.copy(isUntracked = true) }
        }

        // One that Git was told to forget is in both, as deleted and as new.
        return (new + changes).distinctBy { it.path }.sortedBy { it.path.lowercase() }
    }

    /** What changed inside [file], leaving out changes to spacing when [ignoreWhitespace] is set. */
    suspend fun readDiff(file: FileChange, changes: ChangeSet, ignoreWhitespace: Boolean = false): FileDiff {
        // Another repository inside this one has nothing of its own to show.
        if (file.path.endsWith('/')) return FileDiff(emptyList())

        val patch = readPatch(file, changes, listOfNotNull("-w".takeIf { ignoreWhitespace }))

        return withContext(Dispatchers.Default) { parseDiff(patch) }
    }

    /** What Git says changed inside [file], with [extra] options for how to say it. */
    internal suspend fun readPatch(
        file: FileChange,
        changes: ChangeSet,
        extra: List<String> = emptyList(),
        charset: Charset = Charsets.UTF_8,
    ): String {
        // Settings that would change the output in ways that can't be read are switched off.
        val options = arrayOf(
            "--patch", "--no-color", "--no-ext-diff", "--no-textconv", "--submodule=short", "-M", *extra.toTypedArray(),
        )
        val paths = listOfNotNull(file.oldPath, file.path).toTypedArray()

        return when {
            changes is ChangeSet.Committed -> git.run(
                "--literal-pathspecs", "diff-tree", "-r", "--no-commit-id", *options,
                *if (file.isUntracked) changes.commit.untracked() else changes.commit.range(), "--", *paths,
                charset = charset,
            )
            changes is ChangeSet.Staged ->
                git.run("--literal-pathspecs", "diff", "--cached", *options, "--", *paths, charset = charset)
            // Git exits with 1 here to say the files differ, which they always do.
            file.isUntracked ->
                git.run("diff", "--no-index", *options, "--", "/dev/null", file.path, success = 0..1, charset = charset)
            // Compared with this branch's side, as comparing with both at once is a format of its own.
            file.status == FileStatus.Conflicted ->
                git.run("--literal-pathspecs", "diff", "--ours", *options, "--", *paths, charset = charset)
            else -> git.run("--literal-pathspecs", "diff", *options, "--", *paths, charset = charset)
        }
    }

    /** Commits what's staged. Git's own hooks and settings all apply, and it fails if one of them stops it. */
    suspend fun commit(message: String) {
        // Lines starting with # are kept, as they'd be comments only if the message had been written in an editor.
        git.run("commit", "--file=-", "--cleanup=whitespace", input = message)
    }

    /** The two commits to compare to see what this one changed. The very first commit has nothing before it. */
    private fun Commit.range(): Array<String> = parents.firstOrNull()?.let { arrayOf(it, hash) } ?: arrayOf("--root", hash)

    /** What to compare to see the new files in a stash, which Git keeps in a commit of their own when there are any. */
    private fun Commit.untracked(): Array<String> = arrayOf("--root", "$hash^3")

    internal suspend fun readHead(): Head = Head(
        // The short name isn't only the branch's when a tag has the same one.
        branch = git.runOrNull("symbolic-ref", "--quiet", "HEAD")?.trim()?.removePrefix("refs/heads/"),
        hash = git.runOrNull("rev-parse", "--quiet", "--verify", "HEAD")?.trim(),
    )

    private suspend fun readRefs(remotes: List<String>): List<Ref> = parseRefs(
        git.run("for-each-ref", "--format=$REF_FORMAT", "refs/heads", "refs/remotes", "refs/tags"),
        remotes,
        pushesToUpstream = git.runOrNull("config", "--get", "push.default")?.trim() in setOf("upstream", "tracking"),
    )

    private suspend fun readCommits(head: Head, refs: List<Ref>, max: Int): List<Commit> {
        // Git treats having nothing to start from as an error, but here it's just a new repository.
        if (head.hash == null && refs.isEmpty()) return emptyList()

        return parseCommits(
            git.run(
                "log", "-z", "--date-order", "--max-count=$max", "--format=$COMMIT_FORMAT",
                "--branches", "--remotes", "--tags", *listOfNotNull(head.hash).toTypedArray(), "--",
            ),
        )
    }

    internal suspend fun readStashes(): List<Commit> =
        parseStashes(git.run("stash", "list", "-z", "--format=$COMMIT_FORMAT"))

    /** Picks out the stashes holding changes that were left on a branch. They're listed newest first. */
    internal suspend fun readLeft(stashes: List<Commit>): Map<String, LeftChanges> = stashes
        .filter { ": $LEFT_ON" in it.subject }
        .distinctBy { it.subject.substringAfter(": $LEFT_ON") }
        .associate { stash ->
            val branch = stash.subject.substringAfter(": $LEFT_ON")
            val tracked = git.run("diff-tree", "-r", "--name-only", "--no-renames", "-z", "${stash.hash}^1", stash.hash)
            // New files are in a third parent, which is only there when there are some.
            val new = git.runOrNull("ls-tree", "-r", "--name-only", "-z", "${stash.hash}^3").orEmpty()

            branch to LeftChanges(
                branch = branch,
                hash = stash.hash,
                fileCount = (tracked.split('\u0000') + new.split('\u0000')).filter { it.isNotEmpty() }.distinct().size,
                message = stash.leftMessage,
            )
        }

    suspend fun readWorkingTree(): WorkingTree = coroutineScope {
        val unstaged = async { parseChanges(git.run("diff", "--raw", "--numstat", "-z", "-M")) }
        val staged = async { parseChanges(git.run("diff", "--cached", "--raw", "--numstat", "-z", "-M")) }
        val untracked = async {
            git.run("ls-files", "--others", "--exclude-standard", "-z").split('\u0000').filter { it.isNotEmpty() }
        }
        val new = withContext(Dispatchers.IO) {
            untracked.await().map { FileChange(it, FileStatus.Added, countLines(root.resolve(it)), 0, isUntracked = true) }
        }

        // A conflict isn't staged until it's resolved, though Git lists it on both sides.
        val conflicted = unstaged.await().filter { it.status == FileStatus.Conflicted }.map { it.path }.toSet()

        WorkingTree(
            unstaged = (unstaged.await() + new).sortedBy { it.path.lowercase() },
            staged = staged.await().filter { it.path !in conflicted }.sortedBy { it.path.lowercase() },
        )
    }

    /** Whether anything is uncommitted, which is much less work than reading what it is. */
    suspend fun hasChanges(): Boolean =
        git.run("status", "--porcelain", "-z", "--untracked-files=normal").isNotEmpty()

    /** The lines in a file Git doesn't know yet, or null if it looks binary or is too big to be worth reading. */
    private fun countLines(file: Path): Int? = try {
        if (!Files.isRegularFile(file) || Files.size(file) > MAX_COUNTED_BYTES) {
            null
        } else {
            val bytes = Files.readAllBytes(file)

            when {
                bytes.any { it == 0.toByte() } -> null
                bytes.isEmpty() -> 0
                else -> bytes.count { it == '\n'.code.toByte() } + if (bytes.last() == '\n'.code.toByte()) 0 else 1
            }
        }
    } catch (e: IOException) {
        null
    }

    companion object {
        const val MAX_COMMITS = 20_000
        private const val MAX_COUNTED_BYTES = 2_000_000L

        /** Opens the repository [folder] is in, or returns null if it isn't in one. */
        suspend fun open(folder: Path): Repository? {
            if (!Files.isDirectory(folder)) return null

            val root = Git(folder).runOrNull("rev-parse", "--show-toplevel")?.trimEnd('\n', '\r')

            return if (root.isNullOrEmpty()) null else Repository(Path.of(root))
        }

        /** Puts each stash in date order, but always above the commit it was made on. */
        internal fun mergeStashes(commits: List<Commit>, stashes: List<Commit>, hasAll: Boolean): List<Commit> {
            if (stashes.isEmpty()) return commits

            val waiting = stashes.sortedByDescending { it.time }.toMutableList()
            val merged = ArrayList<Commit>(commits.size + stashes.size)

            for (commit in commits) {
                val due = waiting.filter { it.time >= commit.time || commit.hash in it.parents }
                merged += due
                waiting -= due.toSet()
                merged += commit
            }

            // Anything left was made on a commit that's too old to have been read, or that's been replaced since.
            return if (hasAll) merged + waiting else merged
        }
    }
}
