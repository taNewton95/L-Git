package legit.app.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import legit.core.git.ChangeSet
import legit.core.git.Commit
import legit.core.git.FileChange
import legit.core.git.FileStatus
import legit.core.git.LeftChanges
import legit.core.git.Ref
import legit.core.git.RefKind
import legit.core.git.RefusedException
import legit.core.git.Repository
import legit.core.git.Unfinished
import legit.core.git.WorkingTree

/** Something to find out from the user before going any further. */
sealed interface Ask {
    /** [from] says where the branch will start. */
    data class NewBranch(val start: Ref, val from: String) : Ask
    data class RenameBranch(val branch: Ref) : Ask
    data class NewTag(val commit: Commit) : Ask
    data class NewStash(val fileCount: Int) : Ask

    data class Reset(
        val commit: Commit,
        val branch: String,
        /** How many commits the branch would no longer have. */
        val commitCount: Int,
        val fileCount: Int,
    ) : Ask

    data class Squash(
        /** Newest first. */
        val commits: List<Commit>,
        val branch: String,
        /** All of their messages, to edit into one. */
        val draft: Draft,
        /** Other branches and tags with the same commits. */
        val others: List<String>,
    ) : Ask

    class Confirm(
        val title: String,
        val text: String,
        val action: String,
        val cancel: String = "Cancel",
        val files: List<String> = emptyList(),
        /** For something there's no getting back from. */
        val isDangerous: Boolean = false,
        val onConfirm: () -> Unit,
    ) : Ask
}

/** The files that discarding everything would delete, and the ones it would put back to how they were committed. */
private class Losses(tree: WorkingTree) {
    // Another repository inside this one is left alone, and one that's only been unstaged is still in the last commit.
    private val all = (tree.unstaged + tree.staged).filter { !it.path.endsWith('/') }.map { it.path }.toSet()
    val new = tree.unstaged.filter { it.isNew }.map { it.path }.toSet().intersect(all) - tree.staged.map { it.path }.toSet()
    val changed = all - new
    val isEmpty: Boolean get() = all.isEmpty()

    /** Whether losing [other] is no more than was already going to be lost. */
    operator fun contains(other: Losses) = new.containsAll(other.new) && (changed + new).containsAll(other.changed)
}

/** Everything a menu can do to a branch, tag, stash, commit or file. Anything that loses work asks first. */
class ActionState(private val state: AppState) {

    /** The answer is always about the open repository, so anything asked about another has to go. */
    var ask by mutableStateOf<Ask?>(null)

    /** Asks something that took a while to work out, unless another repository has been opened since. */
    internal fun askAbout(repository: Repository, question: Ask) {
        if (repository == state.repository) ask = question
    }

    private val here: String get() = state.view?.snapshot?.head?.branch ?: "this commit"

    private fun work(failed: String, action: suspend (Repository) -> Unit) = state.branches.run(Busy.Working, failed, action)

    // Branches

    fun askForBranch(start: Ref, from: String) {
        ask = Ask.NewBranch(start, from)
    }

    /** Starts a branch from where things are now. */
    fun askForBranch() {
        val view = state.view ?: return
        val commit = view.snapshot.commits.find { it.hash == view.snapshot.head.hash } ?: return

        askForBranch(commit.asRef(), view.snapshot.head.branch ?: commit.shortHash)
    }

    fun createBranch(name: String, start: Ref, isSwitching: Boolean) {
        ask = null
        work("The branch wasn't made") { repository ->
            repository.branches.create(name, start)

            if (!isSwitching) {
                state.message = "Made $name"
                return@work
            }

            val branch = Ref(RefKind.Local, name, start.hash, start.time)
            val now = repository.read()
            val startsHere = now.head.hash == now.refs.find { it.fullName == branch.fullName }?.hash
            // Changes can still be waiting on an older branch with the same name, and there's only room for one lot.
            val hasRoom = now.workingTree.fileCount == 0 || name !in now.left

            // Nothing changes when it starts here, so any unfinished work can stay where it is.
            if (startsHere && hasRoom) {
                state.branches.switch(repository, branch, Unfinished.Bring, isNew = true)
            } else {
                state.branches.after { switchTo(branch) }
            }
        }
    }

    suspend fun isValidName(name: String): Boolean = state.repository?.branches?.isValidName(name) == true

    fun rename(branch: Ref, name: String) {
        ask = null
        work("The branch wasn't renamed") { repository ->
            repository.branches.rename(branch, name)
            state.message = "Renamed ${branch.name} to $name"
        }
    }

    fun askToDelete(branch: Ref) {
        if (branch.kind == RefKind.Remote) {
            val remote = branch.remote.orEmpty()

            ask = Ask.Confirm(
                title = "Delete ${branch.name} from $remote?",
                text = "It will be gone for everyone who uses $remote. A copy on this computer stays.",
                action = "Delete from $remote",
                isDangerous = true,
            ) {
                work("The branch wasn't deleted") { repository ->
                    repository.branches.deleteFrom(remote, "refs/heads/${branch.name}")
                    state.message = "Deleted ${branch.name} from $remote"
                }
            }
            return
        }

        work("The branch wasn't deleted") { repository ->
            val count = repository.branches.countOnlyOn(branch)
            val left = repository.read().left[branch.name]
            val tracking = branch.tracking?.takeIf { !it.isGone }
            val question = Ask.Confirm(
                title = "Delete ${branch.name}?",
                text = listOfNotNull(
                    if (count == 0) "Its commits are all on other branches, so nothing is lost."
                    else "${commits(count)} on it ${if (count == 1) "isn't" else "aren't"} anywhere else, and will be lost.",
                    tracking?.let { "${it.remote} keeps its copy." },
                    left?.let { "The changes left on it in ${files(it.fileCount)} stay in a stash." },
                ).joinToString(" "),
                action = "Delete",
                isDangerous = count > 0,
            ) {
                work("The branch wasn't deleted") {
                    it.branches.delete(branch)
                    state.message = "Deleted ${branch.name}"
                }
            }

            askAbout(repository, question)
        }
    }

    fun merge(branch: Ref) {
        val into = here

        work("The merge didn't go through") { repository ->
            val before = repository.read().head.hash
            val hasConflicts = repository.operations.merge(branch)

            if (!hasConflicts) {
                state.message = if (repository.read().head.hash == before) "$into already has everything on ${branch.name}"
                else "Merged ${branch.name} into $into"
            }
        }
    }

    fun rebase(target: Ref) {
        val branch = here

        fun start() = work("The rebase didn't go through") { repository ->
            val before = repository.read().head.hash
            val hasConflicts = repository.operations.rebase(target)

            if (!hasConflicts) {
                state.message = if (repository.read().head.hash == before) "$branch is already on top of ${target.name}"
                else "Rebased $branch onto ${target.name}"
            }
        }

        work("The rebase didn't go through") { repository ->
            val count = repository.branches.countPushedSince(target)

            if (count == 0) {
                state.branches.after { start() }
            } else {
                val question = Ask.Confirm(
                    title = "Rebase $branch onto ${target.name}?",
                    text = "${commits(count)} on $branch ${if (count == 1) "is" else "are"} already pushed. Rebasing replaces " +
                        "them with new ones, and pushing those would need a forced push, which LéGit doesn't do. Merging " +
                        "${target.name} into $branch avoids that.",
                    action = "Rebase anyway",
                    isDangerous = true,
                ) { start() }

                askAbout(repository, question)
            }
        }
    }

    // Tags

    fun createTag(name: String, commit: Commit, message: String) {
        ask = null
        work("The tag wasn't made") { repository ->
            repository.history.createTag(name, commit, message)
            state.message = "Tagged ${commit.shortHash} as $name"
        }
    }

    fun pushTag(tag: Ref, remote: String) = state.branches.run(Busy.Pushing, "The tag wasn't pushed") { repository ->
        repository.history.pushTag(tag.name, remote)
        state.message = "Pushed ${tag.name} to $remote"
    }

    fun askToDeleteTag(tag: Ref) {
        ask = Ask.Confirm(
            title = "Delete the tag ${tag.name}?",
            text = "The commit it's on stays. If the tag has been pushed, the copy there stays as well.",
            action = "Delete",
        ) {
            work("The tag wasn't deleted") { repository ->
                repository.history.deleteTag(tag.name)
                state.message = "Deleted ${tag.name}"
            }
        }
    }

    // Stashes

    fun askToStash() {
        val count = state.view?.snapshot?.workingTree?.fileCount ?: return

        if (count > 0) ask = Ask.NewStash(count)
    }

    fun stash(name: String) {
        ask = null
        work("The changes weren't stashed") { repository ->
            val stash = repository.stashes.push(name.trim())

            state.message = if (stash == null) "There was nothing that could be stashed" else "Stashed your changes"
        }
    }

    fun applyStash(stash: Commit, isPop: Boolean) = putBack(stash.hash, isPop, stash.leftMessage)

    /** Gets back changes that were left on a branch and clash with it now. */
    internal fun putBack(left: LeftChanges) = putBack(left.hash, isPop = true, left.message)

    /** Puts a stash back, along with the commit [message] that was being written if it holds changes left on a branch. */
    private fun putBack(hash: String, isPop: Boolean, message: String) =
        work("The stash wasn't put back") { repository ->
            val hasConflicts = repository.stashes.apply(hash, isPop)

            state.startAgain()
            state.returnDraft(repository, Draft.parse(message))
            if (!hasConflicts) {
                state.message = if (isPop) "The stashed changes are back" else "The stashed changes are back, and still in the stash too"
            }
        }

    fun askToDrop(stash: Commit) = work("The stash wasn't dropped") { repository ->
        val (new, changed) = repository.readChanges(stash).partition { it.isUntracked }
        val contents = listOfNotNull(
            "changes to ${files(changed.size)}".takeIf { changed.isNotEmpty() },
            (if (new.size == 1) "1 new file" else "${new.size} new files").takeIf { new.isNotEmpty() },
        ).joinToString(" and ")
        val question = Ask.Confirm(
            title = "Drop this stash?",
            text = "“${stash.subject.substringAfter(": ")}”, made on ${stash.stashedOn}, will be gone for good." +
                if (contents.isEmpty()) "" else " It has $contents in it.",
            action = "Drop",
            isDangerous = true,
        ) {
            work("The stash wasn't dropped") {
                it.stashes.drop(stash.hash)
                state.message = "Dropped the stash"
            }
        }

        askAbout(repository, question)
    }

    // Commits

    fun cherryPick(commit: Commit) {
        val onto = here

        work("The commit wasn't picked") { repository ->
            if (!repository.operations.cherryPick(commit)) state.message = "Copied ${commit.shortHash} onto $onto"
        }
    }

    fun revert(commit: Commit) = work("The commit wasn't reverted") { repository ->
        if (!repository.operations.revert(commit)) state.message = "Made a commit that undoes ${commit.shortHash}"
    }

    fun askToReset(commit: Commit) {
        val branch = here

        work("The branch wasn't reset") { repository ->
            val count = repository.history.countSince(commit)

            askAbout(repository, Ask.Reset(commit, branch, count, repository.readWorkingTree().fileCount))
        }
    }

    fun reset(commit: Commit, isDiscarding: Boolean) {
        val branch = here

        ask = null
        work("The branch wasn't reset") { repository ->
            repository.history.reset(commit, isDiscarding)
            state.startAgain()
            state.message = "Reset $branch to ${commit.shortHash}"
        }
    }

    fun askToSquash(commits: List<Commit>) {
        val branch = here
        val messages = commits.asReversed().map { "${it.subject}\n\n${it.body}".trim() }.filter { it.isNotEmpty() }
            .joinToString("\n\n")
        val draft = Draft(messages.substringBefore('\n'), messages.substringAfter('\n', "").trimStart('\n'))

        work("The commits weren't squashed") { repository ->
            repository.history.refuseSquashing(commits.last())
            askAbout(repository, Ask.Squash(commits, branch, draft, repository.history.othersWith(commits.last())))
        }
    }

    fun squash(question: Ask.Squash, written: Draft) {
        ask = null
        work("The commits weren't squashed") { repository ->
            try {
                val made = repository.history.squash(question.commits, written.message)

                state.startAgain(made)
                state.message = "Squashed ${commits(question.commits.size)} into ${made.take(Commit.SHORT_HASH_LENGTH)}"
            } catch (e: Exception) {
                if (e is CancellationException) throw e

                // It might only be the message that's wrong, so it isn't lost.
                askAbout(repository, question.copy(draft = written))
                // An ordinary message would be behind the box.
                if (e is RefusedException) state.failure = Failure("The commits weren't squashed", e.message, "") else throw e
            }
        }
    }

    // Files

    fun askToDiscard(file: FileChange) {
        val isNew = file.isNew
        val old = file.oldPath

        ask = Ask.Confirm(
            title = if (isNew) "Delete ${file.name}?" else "Discard changes to ${file.name}?",
            text = when {
                isNew -> "Git doesn't have a copy of it, so there's no getting it back."
                old != null -> "It's deleted, and $old comes back as it was. There's no getting back anything you've changed in it since."
                else -> "It goes back to how it was last staged or committed. There's no getting the changes back."
            },
            action = if (isNew) "Delete" else "Discard",
            isDangerous = true,
        ) {
            work("The changes weren't discarded") { repository ->
                // What's been staged since it was asked about might mean there's less to discard, but never more.
                val current = repository.readWorkingTree().unstaged
                    .filter { it.path == file.path && it.isNew == isNew && it.oldPath == old && it.status != FileStatus.Conflicted }

                repository.staging.discard(current)
                state.message = when {
                    current.isEmpty() -> "${file.name} has changed since you were asked, so it was left alone"
                    isNew -> "Deleted ${file.name}"
                    old != null -> "Deleted ${file.name} and put back $old"
                    else -> "Discarded changes to ${file.name}"
                }
            }
        }
    }

    fun askToDiscardAll() {
        val tree = state.view?.snapshot?.workingTree ?: return

        if (Losses(tree).isEmpty) state.message = "The only changes are in other repositories inside this one, which are left alone"
        else ask = discardQuestion(tree)
    }

    /** What discarding everything in [tree] would throw away. [isMore] is when it's grown since it was last asked about. */
    private fun discardQuestion(tree: WorkingTree, isMore: Boolean = false): Ask {
        val losses = Losses(tree)

        return Ask.Confirm(
            title = "Discard all changes?",
            text = listOfNotNull(
                "More files have changed since you were asked.".takeIf { isMore },
                "Throws away every change to ${files(losses.changed.size)} since the last commit.".takeIf { losses.changed.isNotEmpty() },
                "Deletes ${files(losses.new.size)} that Git doesn't have a copy of.".takeIf { losses.new.isNotEmpty() },
                "There's no getting any of it back. Stashing puts it away instead.",
            ).joinToString(" "),
            action = "Discard all",
            isDangerous = true,
        ) {
            work("The changes weren't discarded") { repository ->
                val now = repository.readWorkingTree()

                // Another program may have changed something else while the question was showing.
                if (Losses(now) in losses) {
                    repository.staging.discardAll(now)
                    state.startAgain()
                    state.message = "Discarded all changes"
                } else {
                    askAbout(repository, discardQuestion(now, isMore = true))
                }
            }
        }
    }

    fun stageAll() {
        state.view?.snapshot?.workingTree?.unstaged?.let { state.move(it, ChangeSet.Unstaged) }
    }
}
