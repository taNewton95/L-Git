package legit.core.git

import java.time.Instant

data class Commit(
    val hash: String,
    val parents: List<String>,
    val author: String,
    val email: String,
    val time: Instant,
    val subject: String,
    val body: String,
    /** Set when this is a stash rather than a commit on a branch, to the branch it was made on. */
    val stashedOn: String? = null,
) {
    val shortHash: String get() = hash.take(SHORT_HASH_LENGTH)
    val isMerge: Boolean get() = parents.size > 1
    val isStash: Boolean get() = stashedOn != null

    /** The commit message that was being written, when this is a stash of the changes left on a branch. */
    val leftMessage: String get() = body.substringAfter(LEFT_MESSAGE.trimEnd(), "").removePrefix("\n")

    fun asRef() = Ref(RefKind.Commit, shortHash, hash, time)

    companion object {
        const val SHORT_HASH_LENGTH = 9
    }
}

/** [Commit] isn't a name for a commit but the commit itself, which can be switched to in the same way. */
enum class RefKind { Local, Remote, Tag, Commit }

data class Ref(
    val kind: RefKind,
    /** The name without its remote, such as `main` for `origin/main`. */
    val name: String,
    /** The commit it points at. */
    val hash: String,
    val time: Instant,
    val remote: String? = null,
    val tracking: Tracking? = null,
    /** Where a local branch goes when it's pushed, or null when there's nowhere. */
    val push: PushTarget? = null,
    /** The branch on a remote that the others are merged into, such as `main`, when Git knows which that is. */
    val isDefault: Boolean = false,
) {
    val fullName: String
        get() = when (kind) {
            RefKind.Local -> "refs/heads/$name"
            RefKind.Remote -> "refs/remotes/$remote/$name"
            RefKind.Tag -> "refs/tags/$name"
            RefKind.Commit -> hash
        }

    /** A tag or commit can be looked at, but new commits need a branch to go on. */
    val isBranch: Boolean get() = kind == RefKind.Local || kind == RefKind.Remote
}

/** How a local branch compares with the one it follows on the remote. */
data class Tracking(
    val remote: String,
    val branch: String,
    /** Commits only on this computer, to push. */
    val ahead: Int,
    /** Commits only on the remote, to pull. */
    val behind: Int,
    /** The remote branch has been deleted. */
    val isGone: Boolean = false,
    /** The branch's full name on the remote itself. */
    val ref: String = "refs/heads/$branch",
)

data class PushTarget(
    val remote: String,
    /** The branch's full name on the remote. */
    val ref: String,
    /** It isn't there yet, and pushing it makes the local branch follow it. */
    val isNew: Boolean,
)

/** Unfinished changes that stayed on [branch] when another was switched to. They're kept in an ordinary stash. */
data class LeftChanges(
    val branch: String,
    /** The stash they're in. */
    val hash: String,
    val fileCount: Int,
    /** The commit message that was being written. */
    val message: String,
)

data class Head(
    /** The current branch, or null when a commit is checked out directly. */
    val branch: String?,
    /** The current commit, or null before the first one. */
    val hash: String?,
)

enum class FileStatus { Added, Deleted, Changed, Renamed, Conflicted }

data class FileChange(
    val path: String,
    val status: FileStatus,
    /** Null for a binary file. */
    val added: Int?,
    /** Null for a binary file. */
    val removed: Int?,
    val oldPath: String? = null,
    /** A new file Git hasn't been told about, or hadn't when it was stashed. */
    val isUntracked: Boolean = false,
) {
    /** Whether Git has no copy of an unstaged file. `git add --intent-to-add` tells it the name and nothing else. */
    val isNew: Boolean get() = isUntracked || status == FileStatus.Added

    // Another repository inside this one is listed as a folder, with a slash at the end.
    val name: String get() = path.trimEnd('/').substringAfterLast('/')
    val folder: String get() = path.trimEnd('/').substringBeforeLast('/', "")
}

/** Which set of changes a file belongs to, as one can have both staged and unstaged changes. */
sealed interface ChangeSet {
    data object Unstaged : ChangeSet
    data object Staged : ChangeSet
    data class Committed(val commit: Commit) : ChangeSet
}

enum class OperationKind { Merge, Rebase, CherryPick, Revert, Stash }

/** Something Git started and hasn't finished, usually because of conflicts. */
data class Operation(
    val kind: OperationKind,
    /** The branch it's happening to, or null when there isn't one. */
    val branch: String?,
    /** A name for each side of a conflict. */
    val ours: String,
    val theirs: String,
    /** How far a rebase has got. */
    val step: Int? = null,
    val stepCount: Int? = null,
    /** False when it was started somewhere else in a way that can't safely be undone. */
    val canAbort: Boolean = true,
    /** The commit or stash being brought in, which stays the same while the names of the sides can change. */
    val commit: String? = null,
)

data class WorkingTree(val unstaged: List<FileChange>, val staged: List<FileChange>) {
    /** Files with changes, counting one that is part staged once. */
    val fileCount: Int get() = (unstaged + staged).distinctBy { it.path }.size

    /** What's happened to each file since the last commit, giving one that is part staged a single answer. */
    fun statuses(): Map<String, FileStatus> {
        val before = staged.associate { it.path to it.status }

        return before + unstaged.associate { file ->
            // Changing a file that's staged as new or renamed doesn't stop it being that.
            file.path to if (file.status == FileStatus.Changed) before[file.path] ?: file.status else file.status
        }
    }

    companion object {
        val Clean = WorkingTree(emptyList(), emptyList())
    }
}

/** Everything the main window shows, read at one moment. */
data class Snapshot(
    val head: Head,
    val commits: List<Commit>,
    val refs: List<Ref>,
    val workingTree: WorkingTree,
    val remotes: List<String> = emptyList(),
    /** By branch, the newest when there are several. */
    val left: Map<String, LeftChanges> = emptyMap(),
    /** What Git is part way through, or null when it isn't. */
    val operation: Operation? = null,
    /** Files that had conflicts in the [operation] and don't any more. */
    val resolved: List<String> = emptyList(),
)
