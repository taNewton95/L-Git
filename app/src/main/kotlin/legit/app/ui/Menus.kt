package legit.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import legit.app.state.AppState
import legit.app.state.Ask
import legit.app.state.commits
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles
import legit.core.git.ChangeSet
import legit.core.git.Commit
import legit.core.git.FileChange
import legit.core.git.FileStatus
import legit.core.git.Ref
import legit.core.git.RefKind
import legit.core.github.GitHubName
import legit.core.github.issueOfBranch
import java.awt.datatransfer.StringSelection
import java.nio.file.Path

/** What goes in a menu. */
class MenuScope(private val onDismiss: () -> Unit, val copy: (String) -> Unit, val browse: (String) -> Unit) {

    /** Greyed out, a [hint] says why. */
    @Composable
    fun Item(text: String, hint: String? = null, enabled: Boolean = true, onClick: () -> Unit) = DropdownMenuItem(
        text = { Text(text, style = TextStyles.body) },
        trailingIcon = hint?.let { { Text(it, color = LegitTheme.colours.dim, style = TextStyles.small) } },
        enabled = enabled,
        onClick = {
            onDismiss()
            onClick()
        },
        modifier = Modifier.height(36.dp),
    )

    @Composable
    fun Line() {
        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = LegitTheme.colours.outline.copy(alpha = 0.3f))
    }
}

/** Opens [menu] on a right-click. Something inside with a menu of its own opens that instead. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun MenuArea(
    menu: (@Composable MenuScope.() -> Unit)?,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    var menuAt by remember { mutableStateOf<DpOffset?>(null) }
    var height by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val clipboard = LocalClipboard.current
    val browser = LocalUriHandler.current

    Box(
        modifier.onSizeChanged { height = it.height }.onPointerEvent(PointerEventType.Press) { event ->
            if (menu != null && event.buttons.isSecondaryPressed && event.changes.none { it.isConsumed }) {
                val at = event.changes.first().position

                // Menus are placed from the bottom of what they belong to.
                menuAt = with(density) { DpOffset(at.x.toDp(), (at.y - height).toDp()) }
                event.changes.forEach { it.consume() }
                onOpen()
            }
        },
    ) {
        content()

        if (menu != null && menuAt != null) {
            DropdownMenu(
                expanded = true,
                onDismissRequest = { menuAt = null },
                offset = menuAt ?: DpOffset.Zero,
                containerColor = LegitTheme.colours.raised,
            ) {
                MenuScope(
                    onDismiss = { menuAt = null },
                    copy = { scope.launch { clipboard.setClipEntry(ClipEntry(StringSelection(it))) } },
                    browse = { browser.openUri(it) },
                ).menu()
            }
        }
    }
}

private val AppState.isFree: Boolean get() = branches.busy == null

private val AppState.here: String get() = view?.snapshot?.head?.branch ?: "this commit"

/** The menu for a branch or tag. */
@Composable
fun MenuScope.RefMenu(state: AppState, ref: Ref) = if (ref.isBranch) BranchMenu(state, ref) else TagMenu(state, ref)

@Composable
private fun MenuScope.BranchMenu(state: AppState, branch: Ref) {
    val branches = state.branches
    val actions = state.actions
    val isLocal = branch.kind == RefKind.Local
    val isCurrent = isLocal && branch == state.view?.current
    val isFree = state.isFree

    Item("Switch to this branch", enabled = !isCurrent && isFree) { branches.switchTo(branch) }

    if (isLocal) {
        val tracking = branch.tracking?.takeIf { !it.isGone }
        val push = branch.push
        val behind = tracking?.behind ?: 0
        val ahead = tracking?.ahead ?: 0

        when {
            tracking == null -> Item("Pull", "Not on a remote yet", enabled = false) {}
            behind == 0 -> Item("Pull", "Up to date", enabled = false) {}
            // Merging needs the branch's files, so it can't be done from another one.
            ahead > 0 && !isCurrent -> Item("Switch and pull", commits(behind), isFree) {
                branches.switchTo(branch, isPulling = true)
            }
            else -> Item("Pull ${commits(behind)}", enabled = isFree) { branches.pull(branch) }
        }
        when {
            push == null -> Item("Push", "Nowhere to push to", enabled = false) {}
            push.isNew || tracking?.remote != push.remote -> Item("Push to ${push.remote}", enabled = isFree) {
                branches.push(branch)
            }
            behind > 0 -> Item("Push", "Pull first", enabled = false) {}
            ahead == 0 -> Item("Push", "Nothing to push", enabled = false) {}
            else -> Item("Push ${commits(ahead)}", enabled = isFree) { branches.push(branch) }
        }
    }
    PullRequestItem(state, branch)

    if (!isCurrent) {
        Line()
        Item("Merge into ${state.here}", enabled = isFree) { actions.merge(branch) }
        if (state.view?.current != null) {
            Item("Rebase ${state.here} onto this", enabled = isFree) { actions.rebase(branch) }
        }
    }

    Line()
    Item("Create branch here…", enabled = isFree) { actions.askForBranch(branch, branch.name) }
    if (isLocal) Item("Rename…", enabled = isFree) { actions.ask = Ask.RenameBranch(branch) }
    Item("Copy branch name") { copy(branch.name) }
    IssueItem(state, branch.name)

    Line()
    HideItem(state, branch, isCurrent)
    Item("Show only this") { state.showOnly(branch) }
    ShowAllItem(state)

    if (!isCurrent) {
        Line()
        Item(if (isLocal) "Delete…" else "Delete from ${branch.remote}…", enabled = isFree) { actions.askToDelete(branch) }
    }
}

@Composable
private fun MenuScope.HideItem(state: AppState, ref: Ref, isCurrent: Boolean = false) {
    val isHidden = state.view?.hidden?.contains(ref) == true

    Item(if (isHidden) "Show in graph" else "Hide from graph", "You're on it".takeIf { isCurrent }, enabled = !isCurrent) {
        state.setHidden(ref, !isHidden)
    }
}

@Composable
private fun MenuScope.ShowAllItem(state: AppState) {
    val count = state.view?.hiddenCount ?: 0

    if (count > 0) Item("Show all", "$count hidden") { state.showAll() }
}

/** Opens GitHub's page for making a pull request of a branch, after pushing whatever isn't there yet. */
@Composable
private fun MenuScope.PullRequestItem(state: AppState, branch: Ref) {
    val push = branch.push
    val remote = branch.remote ?: push?.remote ?: return
    val gitHub = state.gitHub.remotes[remote] ?: return
    val repository = (if (push == null) gitHub.fetch else gitHub.push) ?: return
    val name = push?.ref?.removePrefix("refs/heads/") ?: branch.name
    // Commits are counted against where they're fetched from, which says nothing about a fork.
    val tracking = branch.tracking?.takeIf { push?.isNew == false && it.remote == remote && gitHub.fetch == gitHub.push }
    val open = { browse(repository.pullRequestAddress(name)) }

    when {
        state.view?.isDefault(remote, name) == true -> Item("Create pull request", "Make a branch first", enabled = false) {}
        push == null || tracking?.ahead == 0 -> Item("Create pull request", onClick = open)
        tracking != null && tracking.behind > 0 -> Item("Create pull request", "Pull first", enabled = false) {}
        else -> Item("Push and create pull request", enabled = state.isFree) { state.branches.push(branch, open) }
    }
}

/** Opens the issue a branch was made for, when its name gives one. */
@Composable
private fun MenuScope.IssueItem(state: AppState, branch: String) {
    val repository = state.gitHub.name ?: return
    val issue = issueOfBranch(branch) ?: return

    Item("Open #$issue on GitHub") { browse(repository.issueAddress(issue)) }
}

@Composable
private fun MenuScope.TagMenu(state: AppState, tag: Ref) {
    val remotes = state.view?.snapshot?.remotes.orEmpty()

    Item("Check out this tag", enabled = state.isFree) { state.branches.switchTo(tag) }
    Item("Create branch here…", enabled = state.isFree) { state.actions.askForBranch(tag, tag.name) }
    Line()
    remotes.forEach { remote ->
        Item("Push tag to $remote", enabled = state.isFree) { state.actions.pushTag(tag, remote) }
    }
    Item("Copy tag name") { copy(tag.name) }
    HideItem(state, tag)
    ShowAllItem(state)
    Line()
    Item("Delete tag…", enabled = state.isFree) { state.actions.askToDeleteTag(tag) }
}

@Composable
fun MenuScope.StashMenu(state: AppState, stash: Commit) {
    Item("Apply stash", enabled = state.isFree) { state.actions.applyStash(stash, isPop = false) }
    Item("Pop stash", enabled = state.isFree) { state.actions.applyStash(stash, isPop = true) }
    Line()
    Item("Drop stash…", enabled = state.isFree) { state.actions.askToDrop(stash) }
}

@Composable
fun MenuScope.UncommittedMenu(state: AppState) {
    val hasUnstaged = state.view?.snapshot?.workingTree?.unstaged?.isNotEmpty() == true

    Item("Stage all", enabled = hasUnstaged) { state.actions.stageAll() }
    Item("Stash changes…", enabled = state.isFree) { state.actions.askToStash() }
    Line()
    Item("Discard all changes…", enabled = state.isFree) { state.actions.askToDiscardAll() }
}

@Composable
fun MenuScope.CommitMenu(state: AppState, commit: Commit) {
    val view = state.view ?: return
    val actions = state.actions
    val isHead = commit.hash == view.snapshot.head.hash
    val isInHistory = commit.hash in view.history
    val isFree = state.isFree

    Item("Check out this commit", "You're on it".takeIf { isHead }, enabled = isFree && !isHead) {
        state.branches.switchTo(commit.asRef())
    }
    Item("Create branch here…", enabled = isFree) { actions.askForBranch(commit.asRef(), commit.shortHash) }
    Item("Create tag here…", enabled = isFree) { actions.ask = Ask.NewTag(commit) }
    Line()
    Item("Cherry-pick onto ${state.here}", "Already on it".takeIf { isInHistory }, enabled = isFree && !isInHistory) {
        actions.cherryPick(commit)
    }
    Item("Revert commit", "Not on ${state.here}".takeIf { !isInHistory }, enabled = isFree && isInHistory) {
        actions.revert(commit)
    }
    if (view.current != null) Item("Reset ${state.here} to here…", enabled = isFree && !isHead) { actions.askToReset(commit) }
    Item("Squash…", "Shift-click another first", enabled = false) {}
    Line()
    Item("Copy commit SHA") { copy(commit.hash) }
    state.gitHub.name?.takeIf { commit.hash in view.pushed }?.let { repository ->
        Item("View on GitHub") { browse(repository.commitAddress(commit.hash)) }
    }
}

/** The menu for several commits at once. */
@Composable
fun MenuScope.RunMenu(state: AppState) {
    val run = state.run
    val problem = state.view?.squashProblem(run)

    Item("Squash ${commits(run.size)}…", problem, enabled = state.isFree && problem == null) { state.actions.askToSquash(run) }
}

/** The menu for a whole repository, which needn't be the open one. */
@Composable
fun MenuScope.RepositoryItems(state: AppState, folder: Path) {
    val isOpen = folder == state.repository?.root
    val found by produceState<GitHubName?>(null, folder) { if (!isOpen) value = state.gitHub.nameOf(folder) }

    Item("Copy repo path") { copy(folder.toString()) }
    (if (isOpen) state.gitHub.name else found)?.let { name -> Item("View on GitHub") { browse(name.address) } }
    Item("Show in file manager") { state.showInFileManager(folder) }
}

/** The menu for a file in a list of changes. */
@Composable
fun MenuScope.FileMenu(state: AppState, file: FileChange, changes: ChangeSet) {
    if (changes !is ChangeSet.Committed) {
        Item(if (changes == ChangeSet.Staged) "Unstage" else "Stage") { state.move(listOf(file), changes) }
    }
    Item("Copy path") { copy(file.path) }

    if (changes == ChangeSet.Unstaged && file.status != FileStatus.Conflicted && !file.path.endsWith('/')) {
        Line()
        Item(if (file.isNew) "Delete…" else "Discard changes…", enabled = state.isFree) {
            state.actions.askToDiscard(file)
        }
    }
}
