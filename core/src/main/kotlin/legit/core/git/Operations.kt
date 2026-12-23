package legit.core.git

import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Merges, rebases and the like: starting them, and finishing or giving up on ones that stopped part way. */
class Operations internal constructor(private val repository: Repository, private val git: Git) {

    /** Files Git keeps while it's part way through something. */
    private class Markers(val paths: Map<String, Path>) {
        fun has(name: String) = Files.exists(paths.getValue(name), LinkOption.NOFOLLOW_LINKS)

        fun read(name: String, file: String? = null, charset: Charset = Charsets.UTF_8): String? = try {
            val path = paths.getValue(name)

            Files.readString(if (file == null) path else path.resolve(file), charset).trimSpace()
        } catch (_: IOException) {
            null
        }
    }

    private suspend fun markers(): Markers {
        val names = listOf(MERGE, "MERGE_MSG", REBASE, "rebase-apply", CHERRY_PICK, REVERT, SEQUENCER, STASH, "SQUASH_MSG")
        val paths = git.run("rev-parse", *names.flatMap { listOf("--git-path", it) }.toTypedArray()).lines()

        return Markers(names.zip(paths) { name, path -> name to repository.root.resolve(path) }.toMap())
    }

    /** The stash that's being put back, and whether it goes once it is. */
    private class PutBack(val hash: String, val isPop: Boolean)

    /**
     * Reads the note left by [markStash]. It's only true for as long as nothing has moved on, as the note is still there
     * when the conflicts are finished with or given up on in another program.
     */
    private suspend fun readPutBack(markers: Markers): PutBack? {
        val note = markers.read(STASH) ?: return null
        val (hash, isPop) = note.lines().takeIf { it.size > 2 } ?: return null

        return PutBack(hash, isPop == "true").takeIf { note == noteOf(it.hash, it.isPop).trimSpace() }
    }

    /** Which stash it is, with the commit it's being put back on and the sides of each conflict that caused. */
    private suspend fun noteOf(hash: String, isPop: Boolean): String =
        "$hash\n$isPop\n${repository.readHead().hash}\n${repository.conflicts.readSides().joinToString("\n")}\n"

    internal suspend fun read(): Operation? {
        val markers = markers()
        val branch = repository.readHead().branch
        val here = branch ?: "this commit"
        val putBack = readPutBack(markers)

        return when {
            markers.has(REBASE) || markers.has("rebase-apply") -> {
                val folder = if (markers.has(REBASE)) REBASE else "rebase-apply"
                val rebased = markers.read(folder, "head-name")?.removePrefix("refs/heads/")
                val commit = markers.read(folder, "stopped-sha") ?: markers.read(folder, "original-commit")

                Operation(
                    kind = OperationKind.Rebase,
                    branch = rebased,
                    ours = markers.read(folder, "onto")?.let { nameOf(it) } ?: here,
                    theirs = commit?.let { subjectOf(it) } ?: rebased ?: "your commit",
                    step = markers.read(folder, if (folder == REBASE) "msgnum" else "next")?.toIntOrNull(),
                    stepCount = markers.read(folder, if (folder == REBASE) "end" else "last")?.toIntOrNull(),
                    commit = commit,
                )
            }
            markers.has(MERGE) -> Operation(
                kind = OperationKind.Merge,
                branch = branch,
                ours = here,
                theirs = markers.read("MERGE_MSG")?.let { MERGED.find(it) }?.groupValues?.get(1)
                    ?: nameOf(markers.read(MERGE).orEmpty().lines().first()),
                commit = markers.read(MERGE),
            )
            markers.has(CHERRY_PICK) -> {
                val commit = markers.read(CHERRY_PICK).orEmpty()

                Operation(OperationKind.CherryPick, branch, here, subjectOf(commit), commit = commit)
            }
            markers.has(REVERT) -> {
                val commit = markers.read(REVERT).orEmpty()

                Operation(OperationKind.Revert, branch, here, "Without: " + subjectOf(commit), commit = commit)
            }
            // Git leaves nothing behind to say a stash is being put back, apart from the conflicts.
            repository.conflicts.readPaths().isNotEmpty() ||
                (putBack != null && repository.conflicts.readResolved().isNotEmpty()) -> Operation(
                OperationKind.Stash, branch, here, "Stashed changes", canAbort = putBack != null, commit = putBack?.hash,
            )
            else -> null
        }
    }

    private suspend fun nameOf(hash: String): String =
        // A remote's HEAD only points at one of its branches, so it isn't a name worth showing.
        git.runOrNull(
            "for-each-ref", "--format=%(if)%(symref)%(then)%(else)%(refname:short)%(end)", "--points-at=$hash",
            "refs/heads", "refs/remotes",
        )?.lines()?.firstOrNull { it.isNotEmpty() } ?: hash.take(Commit.SHORT_HASH_LENGTH)

    private suspend fun subjectOf(hash: String): String =
        git.runOrNull("log", "-1", "--format=%s", hash)?.trim()?.ifEmpty { null } ?: hash.take(Commit.SHORT_HASH_LENGTH)

    internal suspend fun refuseMidway(doing: String) {
        if (read() != null) throw RefusedException("Finish or abort what's already under way before $doing")
    }

    /** Runs a command that can stop for conflicts, and returns whether it did. */
    internal suspend fun start(vararg args: String): Boolean {
        try {
            git.run(*args)
        } catch (e: GitException) {
            if (repository.conflicts.readPaths().isNotEmpty()) return true

            val kind = read()?.kind

            // Every change it would have made is already here.
            if ((kind == OperationKind.CherryPick || kind == OperationKind.Revert) && isNothingStaged()) {
                git.run(commandOf(kind), "--skip")
                throw RefusedException("There was nothing to do, as ${repository.readHead().branch ?: "this commit"} already has it")
            }
            throw e
        }

        return false
    }

    /** Merges [target] into the current branch, and returns whether it stopped for conflicts. */
    suspend fun merge(target: Ref): Boolean {
        refuseMidway("merging")

        val name = if (target.kind == RefKind.Remote) "${target.remote}/${target.name}" else target.name
        // The short name reads better in the message, but a tag could have the same one.
        val isClear = git.runOrNull("rev-parse", "--verify", "--quiet", name) == git.run("rev-parse", target.fullName)

        return start("merge", "--no-edit", if (isClear) name else target.fullName)
    }

    /** Moves the current branch's commits on top of [target], and returns whether it stopped for conflicts. */
    suspend fun rebase(target: Ref): Boolean {
        refuseMidway("rebasing")

        val putsAway = git.runOrNull("config", "--get", "--type=bool", "rebase.autoStash")?.trim() == "true"

        if (!putsAway && repository.stashes.readChanged().isNotEmpty()) {
            throw RefusedException("Commit or stash your changes before rebasing")
        }

        return start("rebase", target.fullName)
    }

    /** Copies a commit onto the current branch. A merge brings what it added to its first parent. */
    suspend fun cherryPick(commit: Commit): Boolean {
        refuseMidway("cherry-picking")

        return start("cherry-pick", *mainline(commit), commit.hash)
    }

    /** Makes a commit that undoes another. */
    suspend fun revert(commit: Commit): Boolean {
        refuseMidway("reverting")

        return start("revert", "--no-edit", *mainline(commit), commit.hash)
    }

    private fun mainline(commit: Commit) = if (commit.isMerge) arrayOf("--mainline", "1") else emptyArray()

    /** Carries on once every conflict is resolved, and returns whether it stopped for more of them. */
    suspend fun finish(): Boolean {
        val kind = read()?.kind ?: return false

        if (repository.conflicts.readPaths().isNotEmpty()) throw RefusedException("There are still conflicts to resolve")

        val markers = markers()

        return when (kind) {
            OperationKind.Merge -> !commitWhole(kind, markers) && start("commit", "--no-edit", "--cleanup=strip")
            OperationKind.Stash -> {
                val stash = readPutBack(markers)?.takeIf { it.isPop }?.hash
                // It may have been given up on in another program, which leaves no other sign of that.
                val isStaged = stash == null || repository.stashes.isStaged(stash)

                Files.deleteIfExists(markers.paths.getValue(STASH))
                if (!isStaged) {
                    throw RefusedException(
                        "Nothing the stash changed is staged, so it's been kept. You can drop it if you don't need it.",
                    )
                }
                if (stash != null) repository.stashes.drop(stash)
                false
            }
            OperationKind.Rebase -> {
                val unstaged = git.run("diff", "--name-only", "--ignore-submodules", "-z").names()

                // Git won't carry on with these either, but says that there are conflicts.
                if (unstaged.isNotEmpty()) throw RefusedException("Stage or undo your other changes first", unstaged)

                // Git's older way of rebasing stops for good at a commit there's nothing left of, unless it's skipped. It keeps
                // messages whole by itself.
                if (!markers.has(REBASE)) return start("rebase", if (isNothingStaged()) "--skip" else "--continue")
                commitWhole(kind, markers)
                start("rebase", "--continue")
            }
            else -> when {
                // With nothing left of the commit there's nothing to carry on with.
                isNothingStaged() -> start(commandOf(kind), "--skip")
                // There's only more to do when it was one of several.
                commitWhole(kind, markers) -> markers.has(SEQUENCER) && start(commandOf(kind), "--continue")
                else -> start(commandOf(kind), "--continue")
            }
        }
    }

    /**
     * Commits what's been resolved, if its message has lines that Git would take out as comments, such as "#12 is about
     * this". Returns whether it did. Only this commit is made in this way, as Git writes comments of its own in the message
     * of the next one.
     */
    private suspend fun commitWhole(kind: OperationKind, markers: Markers): Boolean {
        val settings = git.run(
            "config", "-z", "--get-regexp", "^core\\.comment(char|string)$", success = 0..1, charset = Charsets.ISO_8859_1,
        ).names()
        val mark = settings.lastOrNull()?.substringAfter('\n')?.takeIf { it.isNotEmpty() && it != "auto" } ?: "#"

        if (kind == OperationKind.Rebase) return commitStep(markers, mark)

        // Git would put this first. It's left from squashing a branch, which can't still be going on.
        Files.deleteIfExists(markers.paths.getValue("SQUASH_MSG"))

        val written = markers.read("MERGE_MSG", charset = Charsets.ISO_8859_1) ?: return false
        // Git puts the others together itself, with more comments than the list of conflicts.
        val message = if (kind == OperationKind.CherryPick) withoutConflictList(written, mark) else written.withoutComments(mark)

        if (message.lines().none { it.startsWith(mark) }) return false

        // Hooks are told that a message is new unless Git finds it here.
        Files.writeString(markers.paths.getValue("MERGE_MSG"), message, Charsets.ISO_8859_1)
        git.run("commit", "--quiet", "--no-edit", "--cleanup=whitespace")

        return true
    }

    /** Does the same for the commit that a rebase has stopped at. */
    private suspend fun commitStep(markers: Markers, mark: String): Boolean {
        fun read(name: String) = markers.read(REBASE, name, Charsets.ISO_8859_1)

        // The commit that this one changes, or is made into one with.
        val changing = read("amend")
        val combined = read("current-fixups")?.lines().orEmpty()
        val message = when {
            // It's been changed already, so Git won't carry on with anything more for it.
            changing != null && changing != repository.readHead().hash -> null
            // With nothing left of the last of several, Git still goes over the message of the others again.
            isNothingStaged() -> if (combined.size < 2 || COMBINES.containsMatchIn(read("git-rebase-todo").orEmpty())) null
            else readMessage().withoutComments(mark)
            changing == null -> read("message")?.let { withoutConflictList(it, mark) }
            combined.isEmpty() -> readMessage()
            // Git keeps the first commit's message to one side when that's the only one that's wanted.
            else -> read("message-fixup") ?: read("message")?.withoutComments(mark)
        }

        if (message == null || message.lines().none { it.startsWith(mark) }) return false

        val author = markers.read(REBASE, "author-script")?.let { readAuthor(it) }
        // What the rebase was started with. It doesn't run the hooks that check a commit either.
        val isDatedNow = read("ignore_date") != null
        val options = listOfNotNull(
            "--quiet", "--no-verify", read("gpg_sign_opt") ?: "--no-gpg-sign",
            "--date=now".takeIf { isDatedNow && changing == null },
        ).toTypedArray()
        val dates = if (isDatedNow || read("cdate_is_adate") == null) emptyMap() else {
            mapOf("GIT_COMMITTER_DATE" to (author?.get("GIT_AUTHOR_DATE") ?: "@${readCommit("%ad", "REBASE_HEAD").trim()}"))
        }
        // A name that isn't in UTF-8 can't be passed on, but Git can take who it's by from the commit itself.
        val isCopied = changing == null && author == null

        if (isCopied) git.run("commit", "--reuse-message=REBASE_HEAD", *options, environment = dates)
        git.run(
            "commit", "--cleanup=whitespace", "--file=-", *options,
            *if (isCopied || changing != null) arrayOf("--amend") else emptyArray(),
            input = message, charset = Charsets.ISO_8859_1,
            environment = dates + if (changing == null) author.orEmpty() else emptyMap(),
        )

        return true
    }

    private suspend fun readMessage(): String = readCommit("%B", "HEAD")

    private suspend fun readCommit(format: String, commit: String): String =
        git.run("log", "-1", "--no-show-signature", "--date=raw", "--format=$format", commit, charset = Charsets.ISO_8859_1)

    /** Reads who wrote the commit a rebase has stopped at, which Git keeps as settings for a shell. */
    private fun readAuthor(script: String): Map<String, String> = script.lines().filter { "='" in it }.associate { line ->
        line.substringBefore('=') to line.substringAfter("='").removeSuffix("'").replace(Regex("'\\\\(.)'"), "$1")
    }

    /** Takes out what Git has written in a message to explain it, which always has a space or a tab after the [mark]. */
    private fun String.withoutComments(mark: String) = lines().filterNot { line ->
        line.startsWith(mark) && line.drop(mark.length).let { it.isEmpty() || it[0] == ' ' || it[0] == '\t' }
    }.joinToString("\n")

    /** Whether giving up now would lose anything that's been done since it started. */
    suspend fun hasProgress(): Boolean {
        val operation = read() ?: return false
        val markers = markers()
        val isRebase = operation.kind == OperationKind.Rebase
        val tree = repository.readWorkingTree()
        val conflicted = tree.unstaged.filter { it.status == FileStatus.Conflicted }
        // The commit it stopped at, unless there are more since. A single commit that's being copied has nothing before it.
        val stoppedAt = when {
            !isRebase -> markers.read(SEQUENCER, "head")
            markers.has(REBASE) -> markers.read(REBASE, "amend") ?: markers.read(REBASE, "onto")
            else -> markers.read("rebase-apply", "onto")
        }

        return repository.conflicts.readResolved().isNotEmpty() ||
            // Git doesn't say whether there were conflicts in the commits before this one.
            (operation.step ?: 1) > 1 ||
            (stoppedAt != null && stoppedAt != repository.readHead().hash) ||
            // Aborting puts everything that's staged back, and for a rebase every other file as well.
            repository.conflicts.hasStagedSince(tree) ||
            (isRebase && tree.unstaged.any { it !in conflicted && !it.isUntracked }) ||
            conflicted.any { repository.conflicts.read(it.path).isEditedElsewhere }
    }

    /** Puts everything back as it was before it started. */
    suspend fun abort() {
        val operation = read() ?: return

        if (operation.kind != OperationKind.Stash) {
            git.run(commandOf(operation.kind), "--abort")
            return
        }

        val markers = markers()
        val hash = readPutBack(markers)?.hash ?: throw RefusedException("This can't be undone safely from here")
        val new = git.runOrNull("ls-tree", "-r", "-z", "$hash^3").orEmpty().names()

        git.run("reset", "--quiet", "--merge")

        for (entry in new) {
            val path = entry.substringAfter('\t')
            val file = repository.root.resolve(path)

            // One that's been changed since isn't only in the stash any more, so it stays.
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                val now = git.run("hash-object", "--", path).trim()

                if (now == entry.substringBefore('\t').substringAfterLast(' ')) Files.delete(file)
            }
        }
        Files.deleteIfExists(markers.paths.getValue(STASH))
    }

    /** Remembers which stash is being put back, as Git doesn't. Its conflicts have to be there already. */
    internal suspend fun markStash(hash: String, isPop: Boolean) {
        Files.writeString(markers().paths.getValue(STASH), noteOf(hash, isPop))
    }

    private suspend fun isNothingStaged(): Boolean = git.run("diff", "--cached", "--name-only").isBlank()

    private fun commandOf(kind: OperationKind) = when (kind) {
        OperationKind.Merge -> "merge"
        OperationKind.Rebase -> "rebase"
        OperationKind.CherryPick -> "cherry-pick"
        OperationKind.Revert -> "revert"
        OperationKind.Stash -> "stash"
    }

    private companion object {
        const val MERGE = "MERGE_HEAD"
        const val REBASE = "rebase-merge"
        const val CHERRY_PICK = "CHERRY_PICK_HEAD"
        const val REVERT = "REVERT_HEAD"
        /** Where Git keeps the rest of what it's been asked to do, when that's to copy or undo several commits. */
        const val SEQUENCER = "sequencer"
        const val STASH = "legit-stash"
        /** What a rebase still has to do, when the next commit is made into one with the last. Git passes over any it drops. */
        val COMBINES = Regex("^(?:(?:drop|d) .*\\n)*(?:fixup|squash|f|s) ")
        /** Leaves out a pull, which gives the name the branch has on the remote and then says where that is. */
        val MERGED = Regex("^Merge (?:remote-tracking )?(?:branch|tag|commit) '(.+?)'(?! of )")
    }
}

/** Takes off the list of conflicts Git puts at the end of a message, with [mark] in front of every line. */
internal fun withoutConflictList(message: String, mark: String): String {
    val lines = message.split('\n')
    val title = lines.lastIndexOf("$mark Conflicts:")

    if (title < 0 || lines.drop(title + 1).any { it.isNotEmpty() && !it.startsWith(mark) }) return message

    // With commit.cleanup set to scissors, there's a line to cut along above it.
    val cut = lines.indexOf("$mark ------------------------ >8 ------------------------")

    return lines.take(if (cut in 0..<title) cut else title).joinToString("\n")
}

/** Splits output that has a null character after each name. */
internal fun String.names(): List<String> = split('\u0000').filter { it.isNotEmpty() }

/** Text without the space around it. In ISO-8859-1, the last byte of a letter can look like a space of another kind. */
private fun String.trimSpace(): String = trim { it <= ' ' }
