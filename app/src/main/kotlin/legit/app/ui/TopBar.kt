package legit.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import legit.app.Res
import legit.app.appVersion
import legit.app.logo
import legit.app.state.AppState
import legit.app.state.Busy
import legit.app.state.RepositoryView
import legit.app.state.ThemeChoice
import legit.app.state.describe
import legit.app.theme.Icons
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles
import legit.core.git.Commit
import legit.core.git.OperationKind
import legit.core.git.PushTarget
import legit.core.git.Tracking
import org.jetbrains.compose.resources.painterResource

@Composable
fun TopBar(state: AppState, search: FocusRequester, onAdd: () -> Unit) {
    BoxWithConstraints {
        val isNarrow = maxWidth < 1240.dp

        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(painterResource(Res.drawable.logo), "LéGit", Modifier.padding(end = 4.dp).size(32.dp))
            RepositoryPicker(state, onAdd)
            state.view?.let { view ->
                BranchPicker(state, view)
                Spacer(Modifier.width(8.dp))
                SyncButtons(state, view, isNarrow)
                Box(Modifier.padding(horizontal = 6.dp).width(1.dp).height(24.dp).background(LegitTheme.colours.line))
                WorkButtons(state, view, isNarrow)
            }
            Spacer(Modifier.weight(1f))
            if (state.view != null && !state.conflicts.isActive) SearchBox(state, search, if (isNarrow) 270.dp else 340.dp)
            SettingsMenu(state)
        }
    }
}

/** A small heading over the thing it names. */
@Composable
private fun Heading(icon: ImageVector, heading: String, name: String) {
    val colours = LegitTheme.colours

    Icon(icon, null, Modifier.size(20.dp), tint = colours.dim)
    Column(Modifier.widthIn(max = 240.dp)) {
        LineText(heading, style = TextStyles.caption, color = colours.dim)
        LineText(name, style = TextStyles.body, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun RepositoryPicker(state: AppState, onAdd: () -> Unit) {
    val repository = state.repository
    var isOpen by remember { mutableStateOf(false) }

    Box {
        MenuArea(menu = if (repository == null) null else { { RepositoryItems(state, repository.root) } }) {
            Row(
                Modifier.height(44.dp).clip(RoundedCornerShape(8.dp)).clickable { isOpen = true }
                    .padding(start = 12.dp, end = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Heading(Icons.Folder, "Repository", repository?.name ?: "None open")
                Icon(Icons.DropDown, null, Modifier.size(20.dp), tint = LegitTheme.colours.dim)
            }
        }

        if (isOpen) RepositoryMenu(state, onAdd, onDismiss = { isOpen = false })
    }
}

@Composable
private fun BranchPicker(state: AppState, view: RepositoryView) {
    val head = view.snapshot.head
    val current = view.current
    val operation = view.snapshot.operation
    var isOpen by remember { mutableStateOf(false) }

    Box {
        Row(
            Modifier.height(44.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = operation == null) { isOpen = true }
                .padding(start = 12.dp, end = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (operation != null) {
                Heading(Icons.Branch, operation.kind.heading, operation.branch ?: "Not on a branch")
            } else if (head.branch != null) {
                val status = when {
                    current == null || view.snapshot.remotes.isEmpty() -> null
                    current.tracking == null || current.tracking?.isGone == true -> "not pushed yet"
                    else -> current.tracking?.describe() ?: "up to date"
                }

                Heading(Icons.Branch, listOfNotNull("Current branch", status).joinToString(", "), head.branch.orEmpty())
            } else {
                Heading(Icons.Branch, "Not on a branch", head.hash.orEmpty().take(Commit.SHORT_HASH_LENGTH))
            }
            if (operation == null) Icon(Icons.DropDown, null, Modifier.size(20.dp), tint = LegitTheme.colours.dim)
        }

        if (isOpen) BranchPickerMenu(state, view, onDismiss = { isOpen = false })
    }
}

private val OperationKind.heading: String
    get() = when (this) {
        OperationKind.Merge -> "Merging into"
        OperationKind.Rebase -> "Rebasing"
        OperationKind.CherryPick -> "Cherry-picking onto"
        OperationKind.Revert -> "Reverting on"
        OperationKind.Stash -> "Putting changes back on"
    }

@Composable
private fun SyncButtons(state: AppState, view: RepositoryView, isNarrow: Boolean) {
    val branches = state.branches
    val current = view.current
    val follows = current?.tracking?.takeIf { !it.isGone }
    val isFree = branches.busy == null && view.snapshot.operation == null

    Tool(
        Icons.Fetch, "Fetch", "Fetch now. LéGit also checks for new commits by itself every few minutes.", isNarrow,
        isBusy = branches.busy == Busy.Fetching,
        enabled = isFree && view.snapshot.remotes.isNotEmpty(),
    ) { branches.fetch() }
    Tool(
        Icons.Pull, "Pull", if (follows == null) "This branch isn't on a remote yet" else "Pull ${follows.path}", isNarrow,
        isBusy = branches.busy == Busy.Pulling,
        enabled = isFree && follows != null,
    ) { current?.let { branches.pull(it) } }
    Tool(
        Icons.Push, "Push", current?.push?.let { "Push to ${it.path}" } ?: "There's nowhere to push this to", isNarrow,
        isBusy = branches.busy == Busy.Pushing,
        enabled = isFree && current?.push != null,
    ) { current?.let { branches.push(it) } }
}

@Composable
private fun WorkButtons(state: AppState, view: RepositoryView, isNarrow: Boolean) {
    val isFree = state.branches.busy == null && view.snapshot.operation == null
    val stash = view.indexOf(state.selected)?.let { view.rows[it].commit }?.takeIf { it.isStash }

    Tool(Icons.Branch, "Branch", "Create a branch from where you are", isNarrow, enabled = isFree && view.snapshot.head.hash != null) {
        state.actions.askForBranch()
    }
    Tool(
        Icons.Stash, "Stash", "Put your unfinished changes away for later", isNarrow,
        enabled = isFree && view.snapshot.head.hash != null && view.snapshot.workingTree.fileCount > 0,
    ) { state.actions.askToStash() }
    Tool(
        Icons.Pop, "Pop",
        when {
            stash != null -> "Get back the selected stash: ${stash.subject.substringAfter(": ")}"
            view.stashes.isEmpty() -> "There's nothing stashed"
            else -> "Select a stash first"
        },
        isNarrow, enabled = isFree && stash != null,
    ) { stash?.let { state.actions.applyStash(it, isPop = true) } }
}

private val Tracking.path: String get() = "$remote/$branch"
private val PushTarget.path: String get() = "$remote/${ref.removePrefix("refs/heads/")}"

/** A button for something that can take a while, which turns while it does. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tool(
    icon: ImageVector,
    name: String,
    hint: String,
    isNarrow: Boolean,
    isBusy: Boolean = false,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colours = LegitTheme.colours
    val colour = if (enabled || isBusy) colours.text else colours.dim.copy(alpha = 0.55f)

    TooltipArea(tooltip = { Tip(hint) }) {
        Row(
            Modifier.height(40.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = name }.padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isBusy) {
                CircularProgressIndicator(Modifier.size(20.dp).padding(2.dp), color = colours.primary, strokeWidth = 2.dp)
            } else {
                Icon(icon, null, Modifier.size(20.dp), tint = colour)
            }
            if (!isNarrow) Text(name, color = colour, style = TextStyles.body, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun SearchBox(state: AppState, focus: FocusRequester, width: Dp) {
    val colours = LegitTheme.colours
    val matches = state.matches

    TextBox(
        value = state.query,
        onValueChange = { state.search(it) },
        hint = "Search message, author or SHA",
        modifier = Modifier.width(width).height(40.dp),
        fieldModifier = Modifier.focusRequester(focus).onPreviewKeyEvent { event ->
            when {
                event.type != KeyEventType.KeyDown -> false
                event.key == Key.Enter || event.key == Key.NumPadEnter -> {
                    state.moveMatch(if (event.isShiftPressed) -1 else 1)
                    true
                }
                event.key == Key.Escape && state.query.isNotEmpty() -> {
                    state.search("")
                    true
                }
                else -> false
            }
        },
        background = if (colours.isDark) colours.raised else colours.panel,
        leading = { Icon(Icons.Search, null, Modifier.padding(start = 14.dp, end = 8.dp).size(20.dp), tint = colours.dim) },
        trailing = {
            if (matches != null) {
                Text(
                    if (matches.isEmpty()) "None" else "${matches.size}",
                    Modifier.padding(horizontal = 6.dp),
                    color = colours.dim,
                    style = TextStyles.small,
                )
            }
            IconAction(Icons.ChevronUp, "Previous match", enabled = !matches.isNullOrEmpty()) { state.moveMatch(-1) }
            IconAction(Icons.ChevronDown, "Next match", Modifier.padding(end = 4.dp), enabled = !matches.isNullOrEmpty()) {
                state.moveMatch(1)
            }
        },
    )
}

@Composable
private fun SettingsMenu(state: AppState) {
    var isOpen by remember { mutableStateOf(false) }

    Box {
        IconAction(Icons.Settings, "Settings", size = 40.dp, iconSize = 22.dp) { isOpen = true }

        DropdownMenu(isOpen, onDismissRequest = { isOpen = false }, containerColor = LegitTheme.colours.raised) {
            Text(
                "Theme",
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                color = LegitTheme.colours.dim,
                style = TextStyles.small,
                fontWeight = FontWeight.Medium,
            )
            ThemeChoice.entries.forEach { theme ->
                DropdownMenuItem(
                    text = { Text(theme.label, style = TextStyles.body) },
                    leadingIcon = { RadioButton(selected = state.settings.theme == theme, onClick = null) },
                    onClick = { state.setTheme(theme) },
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp), color = LegitTheme.colours.outline.copy(alpha = 0.3f))
            Text(
                "LéGit $appVersion",
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                color = LegitTheme.colours.dim,
                style = TextStyles.small,
            )
        }
    }
}
