package legit.core.git

import java.nio.file.Files

/** Tags, moving a branch back to an earlier commit, and making several commits into one. */
class History internal constructor(private val repository: Repository, private val git: Git) {

    /** Tags a commit. With a [message] the tag records who made it and when, as well. */
    suspend fun createTag(name: String, commit: Commit, message: String) {
        // Someone who signs their tags needs a message on every one, and Git would open an editor for it.
        val isSigned = git.runOrNull("config", "--get", "--type=bool", "tag.gpgSign")?.trim() == "true"
        val text = message.ifBlank { if (isSigned) name else "" }
        val named = if (text.isEmpty()) emptyArray() else arrayOf("--message", text)

        git.run("tag", *named, "--", name, commit.hash)
    }

    suspend fun deleteTag(name: String) {
        git.run("tag", "--delete", "--", name)
    }

    suspend fun pushTag(name: String, remote: String) {
        git.run("push", remote, "refs/tags/$name")
    }

    /**
     * Moves the current branch to [commit]. Its later commits are either turned back into unfinished changes, or lost
     * along with any others when it [isDiscarding].
     */
    suspend fun reset(commit: Commit, isDiscarding: Boolean) {
        repository.operations.refuseMidway("resetting")
        git.run("reset", "--quiet", if (isDiscarding) "--hard" else "--mixed", commit.hash)
    }

    /** How many commits the current branch has that [commit] doesn't. */
    suspend fun countSince(commit: Commit): Int = git.run("rev-list", "--count", "${commit.hash}..HEAD").trim().toInt()

    /** The other branches and tags that have [commit]. They keep it when it's replaced on the current branch. */
    suspend fun othersWith(commit: Commit): List<String> {
        val current = repository.readHead().branch?.let { "refs/heads/$it" }

        return git.run("for-each-ref", "--contains=${commit.hash}", "--format=%(refname)", "refs/heads", "refs/tags")
            .lines().filter { it.isNotEmpty() && it != current }.map { it.removePrefix("refs/heads/").removePrefix("refs/tags/") }
    }

    /** Throws if commits back to [oldest] can't be squashed, so that's known before anyone writes a message for them. */
    suspend fun refuseSquashing(oldest: Commit) {
        repository.operations.refuseMidway("squashing")
        refusePushed(oldest)
    }

    private suspend fun refusePushed(oldest: Commit) {
        if (isPushed(oldest)) {
            throw RefusedException("These commits have been pushed, and LéGit doesn't force a push to replace them")
        }
    }

    private suspend fun isPushed(commit: Commit): Boolean {
        if (git.run("rev-list", "--max-count=1", commit.hash, "--not", "--remotes").isBlank()) return true

        val branch = repository.readHead().branch ?: return false
        val remote = git.runOrNull("config", "--get", "branch.$branch.remote")?.trim() ?: return false
        val pushedTo = git.runOrNull("config", "--get", "branch.$branch.merge")?.trim() ?: return false
        val isTracked = git.run("for-each-ref", "--format=%(upstream)", "refs/heads/$branch").isNotBlank()

        if (remote == "." || isTracked) return false

        // A clone of a single branch keeps no note of what's been pushed to any other, so only the remote knows.
        val there = git.run("ls-remote", "--", remote, pushedTo).lines().find { it.endsWith("\t$pushedTo") } ?: return false

        // One that isn't here was pushed from somewhere else, and may well have this commit too.
        return git.runOrNull("rev-list", "--max-count=1", commit.hash, "--not", there.substringBefore('\t')).isNullOrBlank()
    }

    /** A commit as it's stored, with a letter for each byte of the message and of who wrote it. */
    private class Written(val hash: String, val parents: List<String>, val author: List<String>, val message: String)

    /**
     * Makes several commits in a row into one, and returns it. [commits] has the newest first, and all of them have to be
     * on the current branch and nowhere else.
     *
     * The files end up just as they were, so neither they nor what's staged is touched. That also means that the commits
     * made since can be made again on top without any conflicts.
     */
    suspend fun squash(commits: List<Commit>, message: String): String {
        require(commits.size > 1) { "There's nothing to squash" }
        repository.operations.refuseMidway("squashing")

        val head = repository.readHead().hash ?: throw RefusedException(MOVED_ON)
        val hashes = commits.map { it.hash }
        // Everything on the branch from the oldest one on, with parents before children.
        val since = readWritten("--topo-order", "--reverse", head, "--not", "${hashes.last()}^@")
        val byHash = since.associateBy { it.hash }
        val run = hashes.map { byHash[it] ?: throw RefusedException(MOVED_ON) }
        val oldest = run.last()

        if (run.any { it.parents.size > 1 }) throw RefusedException("A merge can't be squashed")
        if (run.zipWithNext().any { (child, parent) -> child.parents != listOf(parent.hash) }) throw RefusedException(MOVED_ON)
        refusePushed(commits.last())
        // It would bring the old commits back in beside the new one.
        if (since.any { it.hash !in hashes && it.parents.any { parent -> parent in hashes.drop(1) } }) {
            throw RefusedException("A branch that was merged later starts part way through these commits")
        }

        // Git only signs by itself for its everyday commands.
        val isSigned = git.runOrNull("config", "--get", "--type=bool", "commit.gpgSign")?.trim() == "true"
        val replaced = LinkedHashMap<String, String>()

        replaced[hashes.first()] = make(hashes.first(), oldest.parents, oldest, checkMessage(message), isSigned)
        for (commit in since) {
            if (commit.hash in hashes || commit.parents.none { it in replaced }) continue

            val parents = commit.parents.map { replaced[it] ?: it }

            replaced[commit.hash] = make(commit.hash, parents, commit, commit.message, isSigned)
        }

        // Not every name can be handed to another program on every computer.
        val before = listOf(oldest) + replaced.keys.drop(1).map { byHash.getValue(it) }
        val after = readWritten("--no-walk=unsorted", "--stdin", input = replaced.values.joinToString("\n"))

        if (before.map { it.author.plain() } != after.map { it.author.plain() }) {
            throw RefusedException("Not everyone who wrote these commits could be kept, so nothing was changed")
        }

        // Fails if the branch has moved since.
        git.run("update-ref", "-m", "squash: ${commits.size} commits into one", "HEAD", replaced.getValue(head), head)

        return replaced.getValue(hashes.first())
    }

    private suspend fun readWritten(vararg args: String, input: String = ""): List<Written> = git.run(
        "log", "-z", "--no-show-signature", "--encoding=UTF-8", "--date=raw", "--format=%H%x00%P%x00%an%x00%ae%x00%ad%x00%B",
        *args, input = input, charset = Charsets.ISO_8859_1,
    ).split('\u0000').chunked(6).filter { it.size == 6 }.map { fields ->
        Written(fields[0], fields[1].split(' ').filter { it.isNotEmpty() }, fields.subList(2, 5), fields[5])
    }

    /** Makes a commit with the files of [tree], by the author of another. [message] has a letter for each byte. */
    private suspend fun make(
        tree: String,
        parents: List<String>,
        by: Written,
        message: String,
        isSigned: Boolean,
    ): String {
        val (name, email, date) = by.author.map { String(it.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8) }

        return git.run(
            "-c", "i18n.commitEncoding=UTF-8", "commit-tree", *if (isSigned) arrayOf("--gpg-sign") else emptyArray(),
            *parents.flatMap { listOf("-p", it) }.toTypedArray(), "$tree^{tree}",
            input = message, charset = Charsets.ISO_8859_1,
            environment = mapOf("GIT_AUTHOR_NAME" to name, "GIT_AUTHOR_EMAIL" to email, "GIT_AUTHOR_DATE" to "@$date"),
        ).trim()
    }

    /**
     * Lets the user's own hook check a message, as Git would, and returns it with any changes the hook made. What comes back
     * has a letter for each byte, as a hook can write anything.
     */
    private suspend fun checkMessage(message: String): String {
        val (file, hook) = git.run("rev-parse", "--git-path", "COMMIT_EDITMSG", "--git-path", "hooks/commit-msg").lines()
        val path = repository.root.resolve(file)

        Files.writeString(path, message.trimEnd() + "\n")
        try {
            git.run("hook", "run", "--ignore-missing", "commit-msg", "--", file)
        } catch (e: GitException) {
            if ("is not a git command" !in e.message.orEmpty()) throw e
            if (Files.isExecutable(repository.root.resolve(hook))) {
                throw RefusedException("Squashing needs Git 2.36 or newer to run your commit-msg hook")
            }
        }

        return git.run("stripspace", input = Files.readString(path, Charsets.ISO_8859_1), charset = Charsets.ISO_8859_1)
            .ifBlank { throw RefusedException("The commit needs a message") }
    }

    /** Without what Git takes out of a name when it makes a commit. */
    private fun List<String>.plain() = map { text -> text.filter { it > ' ' && it !in ".,:;<>\"\\'" } }

    private companion object {
        const val MOVED_ON = "The branch has changed since these commits were shown, so nothing was squashed"
    }
}
