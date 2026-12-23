package legit.core.git

import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption

/** Something that would have gone wrong, so it wasn't done and nothing has changed. [files] are the ones in the way. */
class RefusedException(message: String, val files: List<String> = emptyList()) : Exception(message)

/** What to do with unfinished changes when switching branch. */
enum class Unfinished { Leave, Bring }

/** How switching branch went. */
data class Switched(
    /** The changes were left behind on the branch that was switched from. */
    val hasLeft: Boolean = false,
    /** Changes that had been left on this branch, and are now back. */
    val restored: LeftChanges? = null,
    /** Changes left on this branch that couldn't be put back, because of [clashes] with newer commits. */
    val waiting: LeftChanges? = null,
    val clashes: List<String> = emptyList(),
    /** Whether the clashes can be sorted out as conflicts, rather than being new files that are already there. */
    val canResolve: Boolean = false,
    /** The changes are back, but which of them were staged couldn't be kept. */
    val hasLostStaging: Boolean = false,
)

/** How a pull went. */
data class Pulled(val commitCount: Int, val hasConflicts: Boolean = false)

/** Keeps branches in step with their remotes, and switches between them. */
class Branches internal constructor(private val repository: Repository, private val git: Git) {

    /**
     * Fetches from every remote, and returns whether there was anything new. When it [isQuiet], nothing asks for a
     * password, as nobody has asked for the fetch either.
     */
    suspend fun fetch(isQuiet: Boolean = false): Boolean {
        val before = readRemoteRefs()

        git.run("fetch", "--all", environment = if (isQuiet) QUIET else emptyMap())

        return readRemoteRefs() != before
    }

    private suspend fun readRemoteRefs() =
        git.run("for-each-ref", "--format=%(refname) %(objectname)", "refs/remotes", "refs/tags")

    /**
     * Brings [branch] up to date with the one it follows, without switching to it. When both sides have new commits it has
     * to be the current branch, and they're merged or rebased as the user has set Git to do, which can stop for conflicts.
     */
    suspend fun pull(branch: Ref): Pulled {
        val tracking = branch.tracking ?: return Pulled(0)
        val before = git.run("rev-parse", branch.fullName).trim()

        if (repository.readHead().branch != branch.name) {
            // Git only allows this when nothing on this side would be lost.
            git.run("fetch", tracking.remote, "${tracking.ref}:${branch.fullName}")

            return Pulled(countCommits(before, branch.fullName))
        }

        repository.operations.refuseMidway("pulling")

        // Without any of these settings, Git would stop to ask for one when both sides have new commits.
        val hasChoice = listOf("pull.rebase", "pull.ff", "branch.${branch.name}.rebase")
            .any { git.runOrNull("config", "--get", it) != null }

        val hasConflicts = repository.operations
            .start("pull", "--no-edit", *listOfNotNull("--no-rebase".takeUnless { hasChoice }).toTypedArray())

        return Pulled(countCommits(before, "${branch.name}@{upstream}"), hasConflicts)
    }

    private suspend fun countCommits(from: String, to: String): Int =
        git.run("rev-list", "--count", "$from..$to").trim().toInt()

    /** Pushes [branch] to the same branch on its remote. It's never forced. */
    suspend fun push(branch: Ref) {
        val target = branch.push ?: return
        val options = listOfNotNull("--set-upstream".takeIf { target.isNew }).toTypedArray()

        try {
            git.run("push", *options, target.remote, "${branch.fullName}:${target.ref}")
        } catch (e: GitException) {
            if (BEHIND.none { it in e.message.orEmpty() }) throw e

            // So that the commits it was missing can be seen.
            git.runOrNull("fetch", target.remote)

            throw RefusedException("Pull first: ${target.remote} has commits you don't have")
        }
    }

    /**
     * Throws if [branch] is pushed to the one that the remote's others are merged into. The remote is asked, as Git's own
     * note of which that is can be missing, or out of date.
     */
    suspend fun refuseDefault(branch: Ref) {
        val target = branch.push ?: return
        val address = repository.readPushAddress(target.remote) ?: return
        val default = git.run("ls-remote", "--symref", "--", address, "HEAD").lines().find { it.startsWith("ref: ") }
            ?.removePrefix("ref: ")?.substringBefore('\t')

        if (default == target.ref) {
            throw RefusedException("Make a branch first: ${target.ref.removePrefix("refs/heads/")} is what pull requests are merged into")
        }
    }

    /**
     * The files that stop unfinished changes from being brought to [target], because it has different versions of them
     * that they don't fit. Most of the time there are none.
     */
    suspend fun findClashes(target: Ref): List<String> {
        val different = findDifferent(target)
        val new = readUntracked().filter { it in different }
        val changed = repository.stashes.readChanged().filter { it in different }

        if (changed.isEmpty()) return new

        // The changes as a commit, without touching the files or the list of stashes.
        val changes = git.run("stash", "create").trim()

        if (changes.isEmpty()) return new

        return (new + (repository.stashes.findConflicts("HEAD", target.fullName, changes) ?: changed)).distinct().sorted()
    }

    /**
     * Switches to [target], making a local branch when it's one on a remote. Any changes that were left on it before
     * come back. [message] is the commit message being written, which stays with the changes when they're left behind.
     */
    suspend fun switch(target: Ref, unfinished: Unfinished = Unfinished.Leave, message: String = ""): Switched {
        repository.operations.refuseMidway("switching")

        val ignored = findIgnoredInTheWay(target)

        if (ignored.isNotEmpty()) {
            throw RefusedException("${target.name} would replace files that Git ignores here, and has no copy of", ignored)
        }

        val from = repository.readHead().branch
        val isDirty = repository.readWorkingTree().fileCount > 0
        val isBringing = isDirty && unfinished == Unfinished.Bring
        var stash: String? = null

        if (isBringing) {
            val clashes = findClashes(target)

            if (clashes.isNotEmpty()) {
                throw RefusedException("Your changes don't fit the versions of these files on ${target.name}", clashes)
            }
            if (target.isBranch && findLeft(target.name) != null) {
                throw RefusedException("${target.name} already has changes waiting on it")
            }
            // Git takes the changes along by itself, unless a file is different on the other branch.
            val different = findDifferent(target)

            if (repository.stashes.readChanged().any { it in different }) {
                stash = repository.stashes.push("Changes brought from ${from ?: "another commit"}")
            }
        } else if (isDirty) {
            if (from == null) throw RefusedException("You aren't on a branch, so there's nowhere to leave your changes")

            stash = repository.stashes.push(repository.stashes.leftMessage(from, message))
        }

        try {
            // Git would replace ignored files without a word if it was left to.
            when (target.kind) {
                RefKind.Remote ->
                    git.run("switch", KEEP_IGNORED, "--create", target.name, "--track", "${target.remote}/${target.name}")
                RefKind.Local -> git.run("switch", KEEP_IGNORED, "--no-guess", target.name)
                RefKind.Tag, RefKind.Commit -> git.run("switch", KEEP_IGNORED, "--detach", target.fullName)
            }
        } catch (e: GitException) {
            // A hook that runs after switching can fail, but the switch has still happened.
            if (!isOn(target)) {
                if (stash != null) repository.stashes.restore(stash)
                throw e
            }
        }

        if (isBringing) return Switched(hasLostStaging = stash != null && !repository.stashes.restore(stash))

        val left = findLeft(target.name).takeIf { target.isBranch } ?: return Switched(hasLeft = stash != null)
        val new = repository.stashes.findNewInTheWay(left.hash)
        val clashes = (new + repository.stashes.findClashes(left.hash)).distinct().sorted()

        if (clashes.isNotEmpty()) {
            return Switched(hasLeft = stash != null, waiting = left, clashes = clashes, canResolve = new.isEmpty())
        }

        return Switched(hasLeft = stash != null, restored = left, hasLostStaging = !repository.stashes.restore(left.hash))
    }

    private suspend fun isOn(target: Ref): Boolean {
        val head = repository.readHead()

        return if (target.isBranch) head.branch == target.name
        else head.branch == null && head.hash == git.run("rev-parse", "${target.fullName}^{commit}").trim()
    }

    /** Makes a branch at [start]. It follows nothing until it's pushed. */
    suspend fun create(name: String, start: Ref) {
        git.run("branch", "--no-track", "--", name, start.fullName)
    }

    /** Whether [name] is one Git would accept, whether or not it's taken. */
    suspend fun isValidName(name: String): Boolean = git.runOrNull("check-ref-format", "--branch", name)?.trim() == name

    /** Renames a branch here. Anything on a remote keeps its name. */
    suspend fun rename(branch: Ref, name: String) {
        val left = findLeft(branch.name)

        git.run("branch", "--move", "--", branch.name, name)
        if (left != null) repository.stashes.rename(left, name)
    }

    /** How many commits would be lost with [branch], because nothing else has them. */
    suspend fun countOnlyOn(branch: Ref): Int = git.run(
        "rev-list", "--count", branch.fullName, "--not", "--exclude=${branch.name}", "--branches", "--remotes", "--tags", "HEAD",
    ).trim().toInt()

    /** How many of the commits that rebasing onto [target] would replace have already been pushed. */
    suspend fun countPushedSince(target: Ref): Int {
        val all = git.run("rev-list", "--count", "HEAD", "--not", target.fullName).trim().toInt()
        val mine = git.run("rev-list", "--count", "HEAD", "--not", target.fullName, "--remotes").trim().toInt()

        return all - mine
    }

    /** Deletes a branch here, whether or not anything else has its commits. */
    suspend fun delete(branch: Ref) {
        git.run("branch", "--delete", "--force", "--", branch.name)
    }

    /** Deletes something from a remote, by its full name there. */
    suspend fun deleteFrom(remote: String, ref: String) {
        git.run("push", remote, "--delete", ref)
    }

    private suspend fun findLeft(branch: String): LeftChanges? = repository.readLeft(repository.readStashes())[branch]

    private suspend fun findDifferent(target: Ref): Set<String> =
        git.run("diff-tree", "-r", "--name-only", "--no-renames", "-z", "HEAD", target.fullName).names().toSet()

    /** Files that Git ignores, and that [target] has versions of its own to put in their place. */
    private suspend fun findIgnoredInTheWay(target: Ref): List<String> {
        // Before the first commit, everything is compared with an empty folder.
        val base = if (repository.readHead().hash == null) git.run("hash-object", "-t", "tree", "--stdin").trim() else "HEAD"
        val new = git.run(
            "diff-tree", "-r", "--name-only", "--no-renames", "--ignore-submodules", "--diff-filter=A", "-z", base,
            target.fullName,
        )
        val here = new.names().filter { isInUse(it) }

        if (here.isEmpty()) return emptyList()

        return try {
            git.run("check-ignore", "-z", "--stdin", input = here.joinToString("") { "$it\u0000" }, success = 0..1).names()
        } catch (_: GitException) {
            // It can't say for a file inside another repository. Git still won't replace anything when it switches.
            emptyList()
        }
    }

    /** Whether there's a file at [path], or in a folder there. Git replaces an empty folder without losing anything. */
    private fun isInUse(path: String): Boolean {
        val place = try {
            repository.root.resolve(path)
        } catch (_: InvalidPathException) {
            // This computer can't have a file with that name, which is for Git to say when it tries.
            return false
        }

        return Files.exists(place, LinkOption.NOFOLLOW_LINKS) && place.holdsFile()
    }

    private suspend fun readUntracked(): List<String> =
        git.run("ls-files", "--others", "--exclude-standard", "-z").names()

    private companion object {
        const val KEEP_IGNORED = "--no-overwrite-ignore"

        /** What Git says when a push is turned down because the remote has something newer. */
        val BEHIND = listOf("(fetch first)", "(non-fast-forward)")

        val QUIET = mapOf(
            "GIT_ASKPASS" to "",
            "SSH_ASKPASS" to "",
            "SSH_ASKPASS_REQUIRE" to "force",
            "GCM_INTERACTIVE" to "never",
        )
    }
}
