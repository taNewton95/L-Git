package legit.app.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import legit.core.diff.DiffLine
import legit.core.diff.OutOfDateException
import legit.core.diff.Pick
import legit.core.git.ChangeSet
import legit.core.git.Commit
import legit.core.git.FileChange
import legit.core.git.GitException
import legit.core.git.Ref
import legit.core.git.RefusedException
import legit.core.git.Repository
import legit.core.git.Snapshot
import legit.core.github.GitHub
import java.nio.file.Path

/** A commit message that's being written. */
data class Draft(val summary: String = "", val description: String = "") {
    val message: String get() = listOf(summary.trim(), description.trim('\n', '\r').trimEnd()).filter { it.isNotEmpty() }
        .joinToString("\n\n")

    /** Everything as it was typed, for [parse] to read back. */
    val saved: String get() = if (message.isEmpty()) "" else "$summary\n$description"

    companion object {
        fun parse(saved: String) = Draft(saved.substringBefore('\n'), saved.substringAfter('\n', ""))
    }
}

/** What went wrong, with [details] in Git's words or a list of files when there are any. */
data class Failure(val title: String, val note: String?, val details: String)

/** The list a file moves to when it's staged or unstaged. */
private val ChangeSet.opposite: ChangeSet
    get() = when (this) {
        ChangeSet.Unstaged -> ChangeSet.Staged
        ChangeSet.Staged -> ChangeSet.Unstaged
        is ChangeSet.Committed -> this
    }

/** How many repositories to offer going back to. */
private const val MOST_RECENT = 5

/** What's open and what's selected, for the whole window. */
class AppState(
    private val scope: CoroutineScope,
    private val store: SettingsStore,
    /** Looks for the GitHub CLI. */
    findGitHub: suspend () -> GitHub? = { null },
    private val openFolder: (Path) -> Unit = ::openInFileManager,
) {

    var settings by mutableStateOf(store.load())
        private set

    var repository by mutableStateOf<Repository?>(null)
        private set

    var view by mutableStateOf<RepositoryView?>(null)
        private set

    /** The selected row's id, which stays the same when the history around it changes. */
    var selected by mutableStateOf(HistoryRow.UNCOMMITTED)
        private set

    /** When several commits are selected at once, all of them with the newest first. [selected] is at one end. */
    var run by mutableStateOf(emptyList<Commit>())
        private set

    /** How wide the side panels are, which is only saved once they've been let go of. */
    var panels by mutableStateOf(settings.panels)

    /** The selected commit's files, or null while they're being read. */
    var changes by mutableStateOf<List<FileChange>?>(null)
        private set

    /** The file whose changes are shown in place of the graph. */
    var openFile by mutableStateOf<OpenFile?>(null)
        private set

    /** What changed in [openFile], or null while it's being read. */
    var diff by mutableStateOf<DiffView?>(null)
        private set

    /** Lines picked out of [diff], to stage or unstage on their own. */
    var pick by mutableStateOf(Pick())
        private set

    /** The commit message being written for each repository, kept while looking at other things. */
    private val drafts = mutableStateMapOf<Path, Draft>()

    var isCommitting by mutableStateOf(false)
        private set

    /** Something that didn't work and needs reading, unlike [message], which goes by itself. */
    var failure by mutableStateOf<Failure?>(null)

    val branches = BranchState(this)
    val actions = ActionState(this)
    val conflicts = ConflictState(this)
    val cloning = CloneState(this, scope)
    val gitHub = GitHubState(scope, findGitHub)

    /** Goes up each time the graph should bring the selected row into view. */
    var reveal by mutableStateOf(0)
        private set

    var query by mutableStateOf("")
        private set

    var matches by mutableStateOf<List<Int>?>(null)
        private set

    var message by mutableStateOf<String?>(null)

    /** Every listed repository, by the folder it's in. */
    var listed by mutableStateOf(emptyMap<Path, List<Path>>())
        private set

    /** The last few repositories that were open before this one, leaving out any that aren't listed any more. */
    val recent: List<Path>
        get() {
            val all = listed.values.flatten().toSet()

            return settings.recent.filter { it != repository?.root && it in all }.take(MOST_RECENT)
        }

    /** Whether each listed repository had uncommitted changes when it was last looked at. */
    private val changed = mutableStateMapOf<Path, Boolean>()

    /** Whether a repository is on its way, so the window isn't told there isn't one. */
    var isOpening by mutableStateOf(store.load().lastRepository != null)
        private set

    private var refreshing: Job? = null

    /** Something may have changed after it was last read, so it needs reading once more. */
    private var isStale = false
    private var reading: Job? = null
    private var readingDiff: Job? = null
    private val writing = Mutex()

    /** Set when the selection should go back to the top the next time everything is read, or to [startAt] if it's there. */
    private var isStartingAgain = false
    private var startAt: String? = null

    /** The diff that part of is being moved, so a second click does nothing until it's been read again. */
    private var moving: DiffView? = null

    fun start() {
        gitHub.start()
        scope.launch {
            list()

            val first = settings.lastRepository ?: listed.values.flatten().firstOrNull()

            if (first != null) open(first) else isOpening = false
        }
    }

    fun open(folder: Path) {
        refreshing?.cancel()
        isOpening = true
        isStale = false
        refreshing = scope.launch {
            attempt {
                val opened = Repository.open(folder)

                if (opened == null) {
                    message = "${folder.display()} isn't a Git repository any more"
                    return@attempt
                }

                val read = prepare(opened, opened.read())

                repository = opened
                // Whatever was being asked was about the last one.
                actions.ask = null
                branches.cancelSwitch()
                close()
                view = read
                conflicts.update(opened, read.snapshot)
                search("")
                selectStart()
                change(
                    settings.copy(
                        lastRepository = opened.root,
                        recent = (listOf(opened.root) + settings.recent.filter { it != opened.root }).take(MOST_RECENT + 1),
                    ),
                )
                gitHub.update(opened, read)
            }
            isOpening = false
            keepUp()
        }
    }

    /** Reads the repository again, keeping the selection. If it's already being read, that's done once more afterwards. */
    fun refresh() {
        if (repository == null) return

        isStale = true
        if (refreshing?.isActive != true) refreshing = scope.launch { keepUp() }
    }

    private suspend fun keepUp() {
        while (isStale) {
            isStale = false
            attempt { readAgain(repository ?: return@attempt) }
        }
    }

    /** Works out what to show, starting over if what's hidden changes meanwhile. */
    private suspend fun prepare(open: Repository, snapshot: Snapshot): RepositoryView {
        while (true) {
            val chosen = settings.hidden[open.root] ?: Hidden()
            val hidden = chosen.tidy(snapshot.refs, snapshot.head)

            if (hidden != chosen) saveHidden(open, hidden)

            val prepared = withContext(Dispatchers.Default) { RepositoryView(snapshot, hidden) }

            if (hidden == (settings.hidden[open.root] ?: Hidden())) return prepared
        }
    }

    private fun saveHidden(open: Repository, hidden: Hidden) = change(
        settings.copy(
            hidden = if (hidden == Hidden()) settings.hidden.filterKeys { it != open.root } else settings.hidden + (open.root to hidden),
        ),
    )

    /** Changes what's left out of the graph. */
    private fun hide(change: Hidden.(Snapshot) -> Hidden) {
        val open = repository ?: return
        val snapshot = view?.snapshot ?: return

        saveHidden(open, (settings.hidden[open.root] ?: Hidden()).change(snapshot))
        scope.launch {
            val from = view ?: return@launch
            val prepared = prepare(open, from.snapshot)

            // Something newer may have been read meanwhile, which has the same left out.
            if (view !== from) return@launch

            view = prepared
            matches = query.takeIf { it.isNotEmpty() }?.let { prepared.search(it) }
            if (run.any { prepared.indexOf(it.hash) == null }) run = emptyList()
            if (prepared.indexOf(selected) == null) selectStart()
        }
    }

    /** Hides or shows a branch or tag in the graph. */
    fun setHidden(ref: Ref, isHidden: Boolean) = hide { with(ref, it.refs, isHidden) }

    /** Hides or shows a whole list of them. */
    fun setHidden(refs: List<Ref>, isHidden: Boolean) = hide { withGroup(refs, it.head, isHidden) }

    fun showOnly(branch: Ref) = hide { Hidden.allBut(branch, it.refs, it.head) }

    fun showAll() = hide { Hidden() }

    private suspend fun readAgain(open: Repository) {
        val read = prepare(open, open.read())

        view = read
        conflicts.update(open, read.snapshot)
        matches = query.takeIf { it.isNotEmpty() }?.let { read.search(it) }

        if (run.any { read.indexOf(it.hash) == null }) run = emptyList()
        if (isStartingAgain || read.indexOf(selected) == null) selectStart(startAt?.takeIf { read.indexOf(it) != null })
        isStartingAgain = false
        startAt = null
        refreshOpenFile()
        // Takes a moment, so everything else is shown together first.
        gitHub.update(open, read)
    }

    fun select(id: String, reveal: Boolean = false) {
        val open = repository ?: return
        val row = view?.let { view -> view.indexOf(id)?.let { view.rows[it] } }

        if (row == null) {
            message = if (view?.isHidden(id) == true) "That's hidden from the graph"
            else "That commit is older than the history that's loaded"
            return
        }

        close()
        run = emptyList()

        if (reveal) this.reveal++
        if (id == selected && changes != null) return

        selected = id
        changes = null
        reading?.cancel()

        val commit = row.commit ?: return

        reading = scope.launch {
            attempt { changes = open.readChanges(commit) }
        }
    }

    /** Selects every commit between the selected one and another. */
    fun selectTo(id: String) {
        val view = view ?: return
        val found = view.run(selected, id)

        if (found == null) {
            fun isCommit(id: String) = view.indexOf(id)?.let { view.rows[it].commit }?.isStash == false

            if (isCommit(selected) && isCommit(id)) message = "Those commits aren't on the same line, so only the last one is selected"
            select(id)
        } else {
            run = found.takeIf { it.size > 1 }.orEmpty()
        }
    }

    /** Shows what changed in a file. */
    fun open(file: FileChange, changes: ChangeSet) {
        val target = OpenFile(file, changes)

        if (target == openFile) return

        openFile = target
        diff = null
        pick = Pick()
        readDiff()
    }

    /** Puts the graph back in place of the open file. */
    fun close() {
        readingDiff?.cancel()
        openFile = null
        diff = null
        pick = Pick()
    }

    /** The files listed with the open one, which can be stepped through. */
    val siblings: List<FileChange> get() = openFile?.let { filesIn(it.changes) }.orEmpty()

    private fun filesIn(set: ChangeSet): List<FileChange> = when (set) {
        ChangeSet.Unstaged -> view?.snapshot?.workingTree?.unstaged.orEmpty()
        ChangeSet.Staged -> view?.snapshot?.workingTree?.staged.orEmpty()
        is ChangeSet.Committed -> changes.orEmpty()
    }

    /** Opens the next file in the list, or the one before with a negative [step], going round at the ends. */
    fun stepFile(step: Int) {
        val open = openFile ?: return
        val files = siblings
        val index = files.indexOfFirst { it.path == open.file.path }

        if (files.size > 1 && index >= 0) open(files[(index + step).mod(files.size)], open.changes)
    }

    fun toggleWhitespace() {
        change(settings.copy(hideWhitespace = !settings.hideWhitespace))
        readDiff()
    }

    /** Follows the open file after a refresh. What a commit changed never changes, but the rest might have. */
    private fun refreshOpenFile() {
        val open = openFile ?: return

        if (open.changes is ChangeSet.Committed) return

        // Staging the last of its changes moves it to the other list, where it can be put straight back.
        val updated = listOf(open.changes, open.changes.opposite).firstNotNullOfOrNull { set ->
            filesIn(set).find { it.path == open.file.path }?.let { OpenFile(it, set) }
        } ?: return close()

        openFile = updated
        readDiff()
    }

    private fun readDiff() {
        val repository = repository ?: return
        val open = openFile ?: return

        readingDiff?.cancel()
        readingDiff = scope.launch {
            attempt {
                val isHidden = settings.hideWhitespace
                val read = repository.readDiff(open.file, open.changes, isHidden)

                moving = null

                // Nothing is different, so any picked lines still mean the same.
                if (diff?.shows(open, read, isHidden) == true) return@attempt

                val shown = withContext(Dispatchers.Default) { DiffView(open, read, isHidden) }

                diff = shown
                pick = Pick()
            }
        }
    }

    /** Stages [files] when they're unstaged, or takes them back out when they're staged. */
    fun move(files: List<FileChange>, from: ChangeSet) = write { repository ->
        if (from == ChangeSet.Staged) {
            repository.staging.unstage(files)
        } else {
            val unresolved = repository.staging.stage(files)

            when (unresolved.size) {
                0 -> Unit
                1 -> message = "${unresolved.single().name} still has conflicts in it, so it wasn't staged"
                else -> message = "${unresolved.size} files still have conflicts in them, so they weren't staged"
            }
        }
    }

    fun toggle(line: DiffLine) {
        if (diff?.isPickable == true) pick = pick.toggle(line)
    }

    /** Stages or unstages part of the open file. */
    fun movePart(part: Pick) {
        val open = openFile ?: return
        val shown = diff?.takeIf { it.isPickable && it !== moving } ?: return

        moving = shown
        pick = Pick()
        write { repository ->
            try {
                if (open.changes == ChangeSet.Staged) {
                    repository.staging.unstage(open.file, shown.diff, part, shown.isWhitespaceHidden)
                } else {
                    repository.staging.stage(open.file, shown.diff, part, shown.isWhitespaceHidden)
                }
            } catch (_: OutOfDateException) {
                message = "${open.file.name} has changed since it was shown, so nothing was moved. Have another look first."
            }
        }
    }

    var draft: Draft
        get() = repository?.let { drafts[it.root] } ?: Draft()
        set(value) {
            repository?.let { drafts[it.root] = value }
        }

    val canCommit: Boolean
        get() = !isCommitting && draft.summary.isNotBlank() && !view?.snapshot?.workingTree?.staged.isNullOrEmpty()

    fun commit() {
        if (!canCommit) return

        val written = draft

        isCommitting = true
        write { repository ->
            try {
                repository.commit(written.message)
                // Unless it's already become the next one.
                drafts.remove(repository.root, written)
            } catch (e: GitException) {
                failure = Failure(
                    title = "The commit didn't go through",
                    note = "Your message and staged files are as you left them.",
                    details = e.message.orEmpty(),
                )
            } finally {
                isCommitting = false
            }
        }
    }

    internal fun draftOf(repository: Repository) = drafts[repository.root] ?: Draft()

    /** Forgets the message being written, now that it's been put somewhere else. */
    internal fun takeDraft(repository: Repository) = drafts.remove(repository.root)

    /** Brings back a message that was put away, after anything that's been written since. */
    internal fun returnDraft(repository: Repository, returned: Draft) {
        val current = drafts[repository.root]?.takeIf { it.message.isNotEmpty() }

        // It can come back more than once, such as from a stash that's kept.
        if (returned.message.isEmpty()) return
        if (current != null && "\n\n${returned.message}\n\n" in "\n\n${current.message}\n\n") return

        drafts[repository.root] = if (current == null) returned else {
            current.copy(description = listOf(current.description, returned.message).filter { it.isNotBlank() }.joinToString("\n\n"))
        }
    }

    /** Selects the commit [at], or else what's at the top, once everything has been read again. */
    internal fun startAgain(at: String? = null) {
        isStartingAgain = true
        startAt = at
    }

    /**
     * Changes the repository, then shows how it is now. Changes are made one at a time and in order, except for ones that
     * don't touch the files or what's staged, which needn't be [isAlone].
     */
    internal fun write(isAlone: Boolean = true, action: suspend (Repository) -> Unit) {
        val open = repository ?: return

        scope.launch {
            if (isAlone) writing.withLock { attempt { action(open) } } else attempt { action(open) }

            if (repository == open) {
                refreshing?.cancel()
                refresh()
            }
        }
    }

    private fun selectStart(at: String? = null) {
        (at ?: view?.start)?.let { select(it, reveal = true) }
    }

    /** Moves the selection up or down the graph by [step] rows. */
    fun move(step: Int) {
        val view = view?.takeIf { it.rows.isNotEmpty() } ?: return
        val index = ((view.indexOf(selected) ?: 0) + step).coerceIn(view.rows.indices)

        select(view.rows[index].id, reveal = true)
    }

    fun search(text: String) {
        query = text
        matches = text.trim().takeIf { it.isNotEmpty() }?.let { view?.search(it) }
    }

    /** Goes to the next match below the selection, or above it with a negative [step], going round at the ends. */
    fun moveMatch(step: Int) {
        val view = view ?: return
        val found = matches?.takeIf { it.isNotEmpty() } ?: return
        val index = view.indexOf(selected) ?: 0
        val next = if (step > 0) found.firstOrNull { it > index } ?: found.first()
        else found.lastOrNull { it < index } ?: found.last()

        select(view.rows[next].id, reveal = true)
    }

    fun setTheme(theme: ThemeChoice) = change(settings.copy(theme = theme))

    /** The titles of the lists that are collapsed in the tree. */
    val collapsed: Set<String> get() = repository?.let { settings.collapsed[it.root] }.orEmpty()

    fun toggleList(title: String) {
        val open = repository ?: return
        val updated = if (title in collapsed) collapsed - title else collapsed + title
        val others = settings.collapsed.filterKeys { it != open.root }

        change(settings.copy(collapsed = if (updated.isEmpty()) others else others + (open.root to updated)))
    }

    fun savePanels() = change(settings.copy(panels = panels))

    fun showInFileManager(folder: Path) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { openFolder(folder) }
            } catch (_: java.io.IOException) {
                message = "${folder.display()} couldn't be shown"
            } catch (_: IllegalArgumentException) {
                message = "${folder.display()} isn't there any more"
            }
        }
    }

    /** Looks in the listed folders again, as repositories come and go. */
    suspend fun list() {
        val current = settings

        listed = withContext(Dispatchers.IO) {
            (current.folders.flatMap { repositoriesIn(it) } + current.repositories)
                .distinct().groupBy { it.parent ?: it }.toSortedMap(compareBy { it.toString().lowercase() })
                .mapValues { (_, all) -> all.sortedBy { it.fileName.toString().lowercase() } }
        }
    }

    /** Looks for uncommitted changes in every listed repository, starting with the recent ones. */
    suspend fun findChanges() = coroutineScope {
        // Only a few at a time, as there can be a lot of them.
        val turns = Semaphore(4)

        (recent + listed.values.flatten()).distinct().forEach { path ->
            launch {
                val hasChanges = turns.withPermit {
                    try {
                        Repository.open(path)?.hasChanges()
                    } catch (_: GitException) {
                        // Opening it says what's wrong.
                        null
                    }
                }

                if (hasChanges == null) changed.remove(path) else changed[path] = hasChanges
            }
        }
    }

    /** Whether a listed repository has uncommitted changes, as far as is known yet. */
    fun hasChanges(path: Path): Boolean =
        view?.takeIf { path == repository?.root }?.let { it.snapshot.workingTree.fileCount > 0 } ?: changed[path] ?: false

    fun add(contents: FolderContents) {
        // A path is itself a list of names, so a plain + would add each of those instead.
        val updated = when (contents) {
            is FolderContents.Single ->
                settings.copy(repositories = settings.repositories.plusElement(contents.repository).distinct())
            is FolderContents.Several ->
                settings.copy(folders = settings.folders.plusElement(contents.folder).distinct())
            FolderContents.Nothing -> return
        }

        change(updated)
        scope.launch {
            list()

            if (repository == null) {
                when (contents) {
                    is FolderContents.Single -> open(contents.repository)
                    is FolderContents.Several -> open(contents.repositories.first())
                    FolderContents.Nothing -> Unit
                }
            }
        }
    }

    /** Lists a repository that's just been cloned, if its folder isn't already, and opens it. */
    internal suspend fun openCloned(folder: Path) {
        if (folder.parent !in settings.folders) {
            change(settings.copy(repositories = settings.repositories.plusElement(folder).distinct()))
        }
        list()
        open(folder)
        message = "Cloned ${folder.fileName}"
    }

    /** Takes a folder off the list. Nothing on disk is touched. */
    fun remove(folder: Path) {
        change(
            settings.copy(
                folders = settings.folders.minusElement(folder),
                repositories = settings.repositories.filter { it.parent != folder },
            ),
        )
        scope.launch { list() }
    }

    private fun change(updated: Settings) {
        settings = updated

        try {
            store.save(updated)
        } catch (e: java.io.IOException) {
            message = "Your settings couldn't be saved: ${e.message}"
        }
    }

    private suspend fun attempt(block: suspend () -> Unit) = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: GitException) {
        message = e.message
        moving = null
    } catch (e: RefusedException) {
        message = e.message
    } catch (e: java.io.IOException) {
        message = "A file couldn't be read or changed: ${e.message}"
        moving = null
    }
}
