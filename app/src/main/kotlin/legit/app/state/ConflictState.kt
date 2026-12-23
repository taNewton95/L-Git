package legit.app.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import legit.core.diff.Syntax
import legit.core.git.Choice
import legit.core.git.ConflictFile
import legit.core.git.FileStatus
import legit.core.git.Operation
import legit.core.git.OperationKind
import legit.core.git.Part
import legit.core.git.Repository
import legit.core.git.Side
import legit.core.git.Snapshot
import legit.core.git.choose

/** A file with conflicts, and what's been chosen for each so far. */
class ConflictView(file: ConflictFile) {
    var file by mutableStateOf(file)
        internal set

    val clashes: List<Part.Clash> = file.parts.orEmpty().filterIsInstance<Part.Clash>()

    var choices by mutableStateOf(clashes.map { Choice() })
        private set

    /** The side to use for a file that can only be taken whole. */
    var side by mutableStateOf<Side?>(null)
        private set

    val syntax: Syntax? = Syntax.of(file.path)

    /** The file as it was left when it was last marked as resolved here. */
    internal var saved: ConflictFile? = null

    /** It was resolved without being marked here, so what's chosen here since isn't what's in it. */
    var isResolvedElsewhere by mutableStateOf(false)
        internal set

    /** The file as it was staged elsewhere, if that was with its conflicts still in it. */
    internal var staged: ConflictFile? = null

    /** Whether it's been changed in another program, which marking it as resolved would replace. */
    val isEditedElsewhere: Boolean get() = file.isEditedElsewhere || saved?.let { it.found != file.found } == true

    val isWhole: Boolean get() = file.parts == null

    /** Whether there's a choice for every conflict. */
    val isReady: Boolean get() = if (isWhole) side != null else choices.all { it.isMade }

    val isStarted: Boolean get() = side != null || choices.any { it.isMade }

    internal fun set(index: Int, choice: Choice) {
        choices = choices.mapIndexed { i, old -> if (i == index) choice else old }
    }

    internal fun setAll(change: (Choice, Part.Clash) -> Choice) {
        choices = choices.zip(clashes, change)
    }

    internal fun set(whole: Side) {
        side = whole
    }

    /** Forgets everything that's been chosen. */
    internal fun reset() {
        choices = clashes.map { Choice() }
        side = null
    }
}

/** Resolving the conflicts of a merge, rebase or anything else that stopped for them. */
class ConflictState(private val state: AppState) {

    /** What sets one stop for conflicts apart from another. A fetch can change what the sides are called, so that isn't in it. */
    private data class Stop(val kind: OperationKind, val step: Int?, val commit: String?, val head: String?)

    private var repository: Repository? = null
    private var stop: Stop? = null

    /** Files that have been looked at, by path. */
    private val views = mutableStateMapOf<String, ConflictView>()

    /** Files that were resolved and have been changed since, so they need marking again. */
    private var reopened by mutableStateOf(emptySet<String>())

    var openPath by mutableStateOf<String?>(null)
        private set

    val open: ConflictView? get() = openPath?.let { views[it] }

    private val snapshot: Snapshot? get() = state.view?.snapshot

    val unresolved: List<String>
        get() = (snapshot?.workingTree?.unstaged.orEmpty().filter { it.status == FileStatus.Conflicted }.map { it.path } + reopened)
            .distinct().sortedBy { it.lowercase() }

    val resolved: List<String> get() = (snapshot?.resolved.orEmpty() - unresolved.toSet()).sortedBy { it.lowercase() }

    /** Every file, in an order that stays the same as they're resolved. */
    val all: List<String> get() = (unresolved + resolved).sortedBy { it.lowercase() }

    /** Whether there's anything to show in place of the graph. */
    val isActive: Boolean get() = snapshot?.operation != null && all.isNotEmpty()

    private var isSaving by mutableStateOf(false)

    val canResolve: Boolean
        get() = !isSaving && openPath in unresolved && open?.isReady == true

    val canFinish: Boolean get() = !isSaving && unresolved.isEmpty() && state.branches.busy == null

    /** Follows what's just been read, keeping the choices made for files that still have the same conflicts. */
    internal suspend fun update(repository: Repository, snapshot: Snapshot) {
        val now = snapshot.operation?.let { Stop(it.kind, it.step, it.commit, snapshot.head.hash) }

        if (this.repository != repository || stop != now) {
            views.clear()
            reopened = emptySet()
            openPath = null
            this.repository = repository
            stop = now
        }

        if (snapshot.operation == null) return

        reopened = reopened.filter { it in snapshot.resolved }.toSet()

        val before = views.mapValues { (_, view) -> view.file }

        if (openPath !in all) openPath = unresolved.firstOrNull() ?: resolved.firstOrNull()
        openPath?.let { load(repository, it) }

        for ((path, view) in views.toMap()) {
            if (path !in snapshot.resolved) {
                // One that's been put back to how it conflicted has nothing of what was saved in it.
                view.saved = null
                view.isResolvedElsewhere = false
                view.staged = null
            } else if (view.saved == null && !isSaving) {
                followElsewhere(repository, path, view, before[path])
            }
        }
    }

    /**
     * Drops what was chosen for a file once another program has resolved it. It may only have been staged along with
     * everything else, with its conflicts still in it, and then nothing better than what was chosen has been done yet.
     */
    private suspend fun followElsewhere(repository: Repository, path: String, view: ConflictView, before: ConflictFile?) {
        val isFirst = !view.isResolvedElsewhere
        val old = if (isFirst) before else view.staged

        view.isResolvedElsewhere = true
        if (old == null) return

        // Staging a file that's taken whole is how it's resolved, even as it is.
        if (!view.isWhole && !old.isEditedElsewhere && repository.conflicts.isUnchanged(old)) {
            view.staged = old
            if (isFirst && view.isStarted) reopened = reopened + path
        } else if (isFirst || !repository.conflicts.read(path).isEditedElsewhere) {
            view.staged = null
            view.reset()
            reopened = reopened - path
        }
    }

    private suspend fun load(repository: Repository, path: String) {
        val read = repository.conflicts.read(path)
        val shown = views[path]

        if (shown != null && shown.file.parts == read.parts && shown.file.hasOurs == read.hasOurs && shown.file.hasTheirs == read.hasTheirs) {
            shown.file = read
        } else {
            views[path] = ConflictView(read)
        }
    }

    fun open(path: String) {
        openPath = path
        // Nothing is written, but this waits for anything that is and shows the file as it is afterwards. It's read every
        // time, as another program could have changed it since.
        state.write { }
    }

    /** Opens the next file, or the one before with a negative [step], going round at the ends. */
    fun step(step: Int) {
        val files = all
        val index = files.indexOf(openPath)

        if (files.size > 1 && index >= 0) open(files[(index + step).mod(files.size)])
    }

    private fun change(action: ConflictView.() -> Unit) {
        val view = open ?: return

        view.action()
        // It's only as it was saved until something is changed.
        if (view.file.path in snapshot?.resolved.orEmpty()) reopened = reopened + view.file.path
    }

    fun toggle(clash: Int, side: Side, line: Int) = change { set(clash, choices[clash].toggle(side, line)) }

    fun toggleAll(clash: Int, side: Side) = change { set(clash, choices[clash].toggleAll(side, clashes[clash])) }

    fun edit(clash: Int, text: String) = change { set(clash, choices[clash].copy(text = text)) }

    /** Says why something typed or pasted hasn't been added. */
    fun turnDownEdit() {
        state.message = "That's too long to edit here, so it wasn't added"
    }

    fun takeBoth() = change { setAll { choice, clash -> choice.takeBoth(clash) } }

    fun takeNeither() = change { setAll { _, _ -> Choice.NEITHER } }

    fun swap() = change { setAll { choice, _ -> if (choice.hasBoth) choice.swap() else choice } }

    fun discardEdits() = change { setAll { choice, _ -> choice.copy(text = null) } }

    fun take(side: Side) = change { set(side) }

    /** Saves the open file as chosen, and goes on to the next one with conflicts. */
    fun resolve() {
        val view = open?.takeIf { canResolve } ?: return
        val file = view.file
        val parts = file.parts
        val side = view.side

        save(view) { repository ->
            if (parts != null) repository.conflicts.resolve(file, parts.choose(view.choices))
            else if (side != null) repository.conflicts.resolve(file.path, side)
        }
    }

    /** Takes the file as another program left it. */
    fun useAsIs() {
        val view = open ?: return

        save(view) { repository ->
            repository.conflicts.resolveAsIs(view.file.path)
            // Nothing that was chosen here says what's in it now.
            view.reset()
        }
    }

    private fun save(view: ConflictView, action: suspend (Repository) -> Unit) {
        val file = view.file
        val path = file.path

        isSaving = true
        state.write { repository ->
            try {
                if (!repository.conflicts.isUnchanged(file)) {
                    state.message = "${path.substringAfterLast('/')} has changed since it was shown, so it wasn't saved. Have another look first."
                    return@write
                }

                action(repository)
                view.file = repository.conflicts.read(path)
                view.saved = view.file
                view.isResolvedElsewhere = false
                reopened = reopened - path
                (all.dropWhile { it != path } + all).firstOrNull { it != path && it in unresolved }?.let { openPath = it }
            } finally {
                isSaving = false
            }
        }
    }

    /** Finishes the whole thing, or carries on to the next commit of a rebase. */
    fun finish() {
        val operation = snapshot?.operation ?: return

        state.branches.run(Busy.Working, "It couldn't be finished") { repository ->
            val hasMore = repository.operations.finish()

            if (!hasMore) {
                state.startAgain()
                state.message = when (operation.kind) {
                    OperationKind.Merge -> "Merged ${operation.theirs} into ${operation.ours}"
                    OperationKind.Rebase -> "Rebased ${operation.branch ?: "your commits"} onto ${operation.ours}"
                    OperationKind.CherryPick -> "Copied the commit onto ${operation.ours}"
                    OperationKind.Revert -> "Made a commit that undoes it"
                    OperationKind.Stash -> "The stashed changes are back"
                }
            }
        }
    }

    fun askToAbort() {
        val operation = snapshot?.operation ?: return
        val question = Ask.Confirm(
            title = "${operation.kind.abort}?",
            text = "Everything goes back to how it was before. Any conflicts you've resolved and changes you've made since it " +
                "started are lost.",
            action = operation.kind.abort,
            cancel = "Carry on",
            isDangerous = true,
        ) { abort() }

        if (resolved.isNotEmpty() || views.values.any { it.isStarted }) {
            state.actions.ask = question
            return
        }

        state.branches.run(Busy.Working, "It couldn't be undone") { repository ->
            if (repository.operations.hasProgress()) state.actions.askAbout(repository, question)
            else state.branches.after { abort() }
        }
    }

    private fun abort() = state.branches.run(Busy.Working, "It couldn't be undone") { repository ->
        repository.operations.abort()
        state.startAgain()
        state.message = "Everything is back as it was"
    }
}

val OperationKind.abort: String
    get() = when (this) {
        OperationKind.Merge -> "Abort merge"
        OperationKind.Rebase -> "Abort rebase"
        OperationKind.CherryPick -> "Abort cherry-pick"
        OperationKind.Revert -> "Abort revert"
        OperationKind.Stash -> "Put back in the stash"
    }

/** Such as "Merging development into main". */
val Operation.title: String
    get() = when (kind) {
        OperationKind.Merge -> "Merging $theirs into $ours"
        OperationKind.Rebase -> "Rebasing ${branch ?: "your commits"} onto $ours"
        OperationKind.CherryPick -> "Cherry-picking onto $ours"
        OperationKind.Revert -> "Reverting a commit on $ours"
        OperationKind.Stash -> "Putting stashed changes back on $ours"
    }

/** What the button that finishes it says. */
val Operation.finish: String
    get() = when (kind) {
        OperationKind.Merge -> "Commit merge"
        OperationKind.Rebase -> "Continue rebase"
        OperationKind.CherryPick, OperationKind.Revert -> "Commit"
        OperationKind.Stash -> "Finish"
    }

/** What each side of a conflict is, beside its name. */
fun Operation.describe(side: Side): String = when (kind) {
    OperationKind.Merge -> if (side == Side.Ours) "current branch" else "being merged in"
    OperationKind.Rebase -> if (side == Side.Ours) "what you're moving onto" else "your commit"
    OperationKind.CherryPick -> if (side == Side.Ours) "current branch" else "the commit you're picking"
    OperationKind.Revert -> if (side == Side.Ours) "current branch" else "as it was before the commit"
    OperationKind.Stash -> if (side == Side.Ours) "current branch" else "what you stashed"
}
