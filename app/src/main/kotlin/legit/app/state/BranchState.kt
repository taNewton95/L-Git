package legit.app.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import legit.core.git.GitException
import legit.core.git.Ref
import legit.core.git.RefKind
import legit.core.git.RefusedException
import legit.core.git.Repository
import legit.core.git.Switched
import legit.core.git.Tracking
import legit.core.git.Unfinished
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

enum class Busy { Fetching, Pulling, Pushing, Switching, Working }

/** What to ask before switching to [target], as there are unfinished changes. */
data class SwitchChoice(
    val target: Ref,
    /** The current branch, or null when there isn't one to leave the changes on. */
    val from: String?,
    val fileCount: Int,
    /** Files that stop the changes being brought along. */
    val clashes: List<String>,
    /** How many files are already waiting on the other branch. */
    val waitingCount: Int,
    /** Pull as well, once it's switched. */
    val isPulling: Boolean,
)

/** Fetching, pulling, pushing and switching branch, one at a time. */
class BranchState(private val state: AppState) {

    /** What's being done, if anything. */
    var busy by mutableStateOf<Busy?>(null)
        private set

    var choice by mutableStateOf<SwitchChoice?>(null)
        private set

    private var quietFetch: Job? = null

    fun fetch() = run(Busy.Fetching, "The fetch didn't go through") { repository ->
        state.message = if (repository.branches.fetch()) "Fetched new commits" else "Nothing new"
    }

    fun pull(branch: Ref) = run(Busy.Pulling, "The pull didn't go through") { it.pull(branch) }

    private suspend fun Repository.pull(branch: Ref) {
        val (count, hasConflicts) = branches.pull(branch)

        // The conflicts are shown instead of a message.
        if (hasConflicts) return

        val current = read().head.branch

        state.message = when {
            count == 0 -> "Nothing to pull"
            branch.name == current -> "Pulled ${commits(count)}"
            else -> "Pulled ${commits(count)} into ${branch.name}. You're still on ${current ?: "the same commit"}."
        }
    }

    /** Pushes [branch], and then opens the page for making a pull request of it when that's what it's for. */
    fun push(branch: Ref, openPullRequest: (() -> Unit)? = null) {
        val target = branch.push ?: return
        val tracking = branch.tracking?.takeIf { !target.isNew && it.remote == target.remote }

        if (tracking != null && tracking.behind > 0) {
            state.message = "Pull first: ${tracking.remote} has ${commits(tracking.behind)} you don't have"
            return
        }

        run(Busy.Pushing, "The push didn't go through") { repository ->
            if (openPullRequest != null) repository.branches.refuseDefault(branch)
            repository.branches.push(branch)

            val isCurrent = branch == state.view?.current

            state.message = when {
                tracking == null -> "Pushed ${branch.name} to ${target.remote}"
                tracking.ahead == 0 -> "Nothing to push"
                isCurrent -> "Pushed ${commits(tracking.ahead)}"
                else -> "Pushed ${commits(tracking.ahead)} on ${branch.name}"
            }
            try {
                openPullRequest?.invoke()
            } catch (_: Exception) {
                state.message = "${state.message}, but your browser couldn't be opened"
            }
        }
    }

    /** Switches to [target], asking first what to do with any unfinished changes. */
    fun switchTo(target: Ref, isPulling: Boolean = false) {
        val view = state.view ?: return
        // A branch that's on this computer as well is the one to work on.
        val branch = if (target.kind == RefKind.Remote) view.locals.find { it.name == target.name } ?: target else target

        if (branch.kind == RefKind.Local && branch.name == view.snapshot.head.branch) {
            state.message = "You're already on ${branch.name}"
            return
        }

        run(Busy.Switching, FAILED) { repository ->
            val fresh = repository.read()

            if (fresh.workingTree.fileCount == 0) {
                switch(repository, branch, Unfinished.Leave, isPulling)
            } else {
                val found = SwitchChoice(
                    target = branch,
                    from = fresh.head.branch,
                    fileCount = fresh.workingTree.fileCount,
                    clashes = repository.branches.findClashes(branch),
                    waitingCount = fresh.left[branch.name]?.takeIf { branch.isBranch }?.fileCount ?: 0,
                    isPulling = isPulling,
                )

                if (repository == state.repository) choice = found
            }
        }
    }

    fun choose(unfinished: Unfinished) {
        val chosen = choice ?: return

        choice = null
        run(Busy.Switching, FAILED) { switch(it, chosen.target, unfinished, chosen.isPulling) }
    }

    fun cancelSwitch() {
        choice = null
    }

    /** Switches to [target], which has only just been made if it [isNew], and says what became of unfinished changes. */
    internal suspend fun switch(
        repository: Repository,
        target: Ref,
        unfinished: Unfinished,
        isPulling: Boolean = false,
        isNew: Boolean = false,
    ) {
        val from = repository.read().head.branch
        val result = repository.branches.switch(target, unfinished, state.draftOf(repository).saved)

        if (result.hasLeft) state.takeDraft(repository)
        result.restored?.let { state.returnDraft(repository, Draft.parse(it.message)) }
        state.startAgain()

        val waiting = result.waiting

        if (waiting != null && result.canResolve) {
            val question = Ask.Confirm(
                title = "Your changes clash with newer commits",
                text = "You're on ${target.name}, and the changes you left here are safe in a stash. These files were changed " +
                    "in the newer commits as well:",
                files = result.clashes,
                action = "Resolve conflicts",
                cancel = "Leave them waiting",
            ) { state.actions.putBack(waiting) }

            state.actions.askAbout(repository, question)
        } else if (waiting != null) {
            state.failure = Failure(
                title = "Your changes are still waiting",
                note = "You're on ${target.name}, but it has new files that you'd also made in the changes you left here. " +
                    "They're safe in a stash. These files are in the way:",
                details = result.clashes.joinToString("\n"),
            )
        } else {
            state.message = describe(result, from, target, unfinished, isNew)
        }

        if (isPulling) repository.pull(target)
    }

    private fun describe(result: Switched, from: String?, to: Ref, unfinished: Unfinished, isNew: Boolean): String {
        val restored = result.restored
        val parts = listOfNotNull(
            if (isNew) "Made ${to.name} and switched to it" else "Switched to ${to.name}",
            "You aren't on a branch now, so make one before you commit".takeIf { !to.isBranch },
            "Your changes are waiting on $from".takeIf { result.hasLeft },
            restored?.let { "Your changes in ${files(it.fileCount)} are back" },
            "Your changes came with you".takeIf { unfinished == Unfinished.Bring && !isNew },
            "None of them are staged now, as that didn't fit the newer commits".takeIf { result.hasLostStaging },
        )

        return if (parts.size == 1) parts.single() else parts.joinToString(". ", postfix = ".")
    }

    private var next: (BranchState.() -> Unit)? = null

    /** Goes on to [action] once what's being done has finished, unless another repository has been opened by then. */
    internal fun after(action: BranchState.() -> Unit) {
        next = action
    }

    /** Does one thing at a time, and says if it [failed]. */
    internal fun run(doing: Busy, failed: String, action: suspend (Repository) -> Unit) {
        if (busy != null) return

        busy = doing
        // Files can still be staged and committed while waiting for a remote.
        state.write(isAlone = doing != Busy.Fetching && doing != Busy.Pushing) { repository ->
            try {
                quietFetch?.cancelAndJoin()
                action(repository)
            } catch (e: RefusedException) {
                if (e.files.isEmpty()) state.message = e.message
                else state.failure = Failure(failed, "${e.message}. These files are in the way:", e.files.joinToString("\n"))
            } catch (e: GitException) {
                state.failure = Failure(failed, signInNote(e.message.orEmpty()), e.message.orEmpty())
            } catch (e: IOException) {
                state.failure = Failure(failed, "A file couldn't be changed. Another program may be using it.", e.message.orEmpty())
            } finally {
                busy = null
                next?.also { next = null }?.takeIf { repository == state.repository }?.invoke(this)
            }
        }
    }

    /** Fetches every few minutes without a word, for as long as the same repository is open. */
    suspend fun keepFetching() {
        val repository = state.repository ?: return
        var wait = EVERY

        while (true) {
            // Trying less often when it isn't working is kinder to a laptop that's offline, and to a server saying no.
            wait = if (fetchQuietly(repository)) EVERY else (wait * 2).coerceAtMost(1.hours)
            delay(wait)
        }
    }

    internal suspend fun fetchQuietly(repository: Repository): Boolean {
        if (busy != null || state.view?.snapshot?.remotes.isNullOrEmpty()) return true

        var hasWorked = true

        coroutineScope {
            quietFetch = launch {
                try {
                    val isNew = withTimeoutOrNull(2.minutes) { repository.branches.fetch(isQuiet = true) }

                    if (isNew == null) hasWorked = false
                    if (isNew == true && state.repository == repository) state.refresh()
                } catch (_: GitException) {
                    hasWorked = false
                }
            }
        }

        return hasWorked
    }

    private companion object {
        const val FAILED = "The branch wasn't switched"
        val EVERY: Duration = 5.minutes
    }
}

private val SIGN_IN = listOf(
    "terminal prompts disabled", "Authentication failed", "Permission denied (publickey", "could not read Username",
    "could not read Password", "Host key verification failed",
)

/** Says so when what Git said means it couldn't sign in. */
internal fun signInNote(details: String): String? =
    "Git couldn't sign in to the remote. LéGit uses the sign-in your Git is set up with.".takeIf { SIGN_IN.any { it in details } }

fun commits(count: Int): String = if (count == 1) "1 commit" else "$count commits"

fun files(count: Int): String = if (count == 1) "1 file" else "$count files"

/** Such as "2 to push, 5 to pull", or null when there's nothing to do. */
fun Tracking.describe(): String? = listOfNotNull(
    ahead.takeIf { it > 0 }?.let { "$it to push" },
    behind.takeIf { it > 0 }?.let { "$it to pull" },
).joinToString(", ").ifEmpty { null }
