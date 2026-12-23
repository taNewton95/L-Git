package legit.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import legit.app.state.AppState
import legit.app.state.RepositoryView
import legit.app.state.commits
import legit.app.theme.Icons
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles
import legit.core.git.ChangeSet
import legit.core.git.Commit
import legit.core.git.FileChange
import legit.core.git.WorkingTree

/** The selected commit or commits, or the uncommitted changes. */
@Composable
fun DetailsPanel(state: AppState, view: RepositoryView) {
    val commit = view.indexOf(state.selected)?.let { view.rows[it].commit }

    when {
        commit == null -> WorkingTreeDetails(state, view.snapshot.workingTree)
        state.run.isNotEmpty() -> RunDetails(state, view, state.run)
        else -> key(commit.hash) { CommitDetails(state, commit, state.changes) }
    }
}

/** Several commits at once, and what can be done with them. */
@Composable
private fun RunDetails(state: AppState, view: RepositoryView, run: List<Commit>) {
    val colours = LegitTheme.colours
    val list = rememberLazyListState()
    val problem = view.squashProblem(run)

    Column {
        Text(
            "${commits(run.size)} selected",
            Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp),
            style = TextStyles.title,
            fontWeight = FontWeight.Medium,
        )
        HorizontalDivider(color = colours.line)
        Box(Modifier.weight(1f)) {
            LazyColumn(state = list) {
                items(run, key = { it.hash }) { commit ->
                    Row(
                        Modifier.fillMaxWidth().height(32.dp).padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LineText(commit.subject, Modifier.weight(1f))
                        Text(commit.shortHash, color = colours.dim, style = TextStyles.code)
                    }
                }
            }
            ListScrollbar(list)
        }
        HorizontalDivider(color = colours.line)
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (problem != null) Text("Can't be squashed: ${problem.replaceFirstChar { it.lowercase() }}", color = colours.dim, style = TextStyles.small)
            Button(
                onClick = { state.actions.askToSquash(run) },
                Modifier.fillMaxWidth().height(40.dp),
                enabled = problem == null && state.branches.busy == null,
            ) { Text("Squash ${commits(run.size)}…", fontWeight = FontWeight.Medium) }
        }
    }
}

@Composable
private fun WorkingTreeDetails(state: AppState, tree: WorkingTree) {
    Column {
        FileList(state, ChangeSet.Unstaged, "Unstaged", tree.unstaged, "Everything is staged", Modifier.weight(1f))
        HorizontalDivider(color = LegitTheme.colours.line)
        FileList(
            state, ChangeSet.Staged, "Staged", tree.staged,
            "Stage a file, hunk or line to include it in the commit", Modifier.weight(1f),
        )
        HorizontalDivider(color = LegitTheme.colours.line)
        CommitBox(state)
    }
}

@Composable
private fun CommitDetails(state: AppState, commit: Commit, changes: List<FileChange>?) {
    val colours = LegitTheme.colours

    Column {
        SelectionContainer {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp)) {
                MessageText(state.gitHub, commit.subject, style = TextStyles.title, fontWeight = FontWeight.Medium)

                if (commit.body.isNotEmpty()) {
                    MessageText(
                        state.gitHub,
                        commit.body,
                        Modifier.padding(top = 6.dp).heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                        color = colours.dim,
                        style = TextStyles.body,
                    )
                }

                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Detail(if (commit.isStash) "Stash" else "Commit") { Text(commit.shortHash, style = TextStyles.code) }
                    Detail("Author") { LineText(commit.author) }
                    Detail("Date") { Text(fullDate(commit.time), style = TextStyles.body) }

                    if (commit.parents.isNotEmpty()) {
                        Detail(if (commit.isMerge) "Parents" else "Parent") {
                            commit.parents.forEach { parent ->
                                Text(
                                    parent.take(Commit.SHORT_HASH_LENGTH),
                                    Modifier.clickable { state.select(parent, reveal = true) },
                                    color = colours.primary,
                                    style = TextStyles.code,
                                )
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = colours.line)

        // Reading the files takes a moment, and an empty list would say something untrue.
        if (changes != null) {
            FileList(
                state, ChangeSet.Committed(commit), null, changes, "This commit changes no files", Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun Detail(name: String, content: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.width(66.dp), color = LegitTheme.colours.dim, style = TextStyles.body)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

/** A list of files under [title], or under their number when there isn't one. */
@Composable
private fun FileList(
    state: AppState,
    changes: ChangeSet,
    title: String?,
    files: List<FileChange>,
    empty: String,
    modifier: Modifier,
) {
    val colours = LegitTheme.colours
    val list = rememberLazyListState()
    val open = state.openFile?.takeIf { it.changes == changes }?.file
    val focus = remember { FocusRequester() }

    // Stepping through the files can go past the ones in view, and staging moves the open one from list to list.
    LaunchedEffect(open?.path) {
        if (open != null) focus.requestFocus()

        val index = files.indexOfFirst { it.path == open?.path }
        val visible = list.layoutInfo.visibleItemsInfo
        val end = list.layoutInfo.viewportEndOffset

        if (index >= 0 && visible.none { it.index == index && it.offset >= 0 && it.offset + it.size <= end }) {
            list.scrollToItem(index)
        }
    }

    Column(
        modifier.focusRequester(focus).onKeyEvent { event ->
            val index = files.indexOfFirst { it.path == open?.path }
            val next = when (event.key) {
                Key.DirectionUp -> index - 1
                Key.DirectionDown -> index + 1
                Key.MoveHome -> 0
                Key.MoveEnd -> files.lastIndex
                else -> return@onKeyEvent false
            }

            if (event.type == KeyEventType.KeyDown && index >= 0) {
                state.open(files[next.coerceIn(files.indices)], changes)
            }
            true
        }.focusable(),
    ) {
        Row(
            Modifier.height(40.dp).padding(start = 16.dp, end = if (title == null) 16.dp else 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (title == null) {
                Text(
                    if (files.size == 1) "1 changed file" else "${files.size} changed files",
                    style = TextStyles.body,
                    fontWeight = FontWeight.Medium,
                )
            } else {
                Text(title, style = TextStyles.body, fontWeight = FontWeight.Medium)
                Text("${files.size}", Modifier.weight(1f), color = colours.dim, style = TextStyles.body)
                SmallAction(if (changes == ChangeSet.Staged) "Unstage all" else "Stage all", enabled = files.isNotEmpty()) {
                    state.move(files, changes)
                }
            }
        }

        if (files.isEmpty()) {
            Text(empty, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = colours.dim, style = TextStyles.body)
        } else {
            Box {
                LazyColumn(state = list) {
                    items(files, key = { it.path }) { file ->
                        val move = @Composable {
                            val name = if (changes == ChangeSet.Staged) "Unstage" else "Stage"
                            val icon = if (changes == ChangeSet.Staged) Icons.Unstage else Icons.Stage

                            IconAction(icon, "$name ${file.name}", size = 28.dp) { state.move(listOf(file), changes) }
                        }

                        MenuArea(menu = { FileMenu(state, file, changes) }) {
                            FileRow(file, file.path == open?.path, move.takeIf { changes !is ChangeSet.Committed }) {
                                // Kept here rather than in the file, so the arrow keys go on to the next one.
                                focus.requestFocus()
                                state.open(file, changes)
                            }
                        }
                    }
                }
                ListScrollbar(list)
            }
        }
    }
}

@Composable
private fun FileRow(file: FileChange, isOpen: Boolean, action: (@Composable () -> Unit)?, onClick: () -> Unit) {
    val colours = LegitTheme.colours

    Row(
        Modifier.fillMaxWidth().height(32.dp).then(if (isOpen) Modifier.background(colours.selected) else Modifier)
            .semantics { selected = isOpen }.clickable(onClick = onClick).padding(start = 16.dp, end = if (action == null) 14.dp else 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusBadge(file.status)
        Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The name comes first for room, and the folder has what's left.
            LineText(file.name)
            LineText(file.folder, Modifier.weight(1f), style = TextStyles.small, color = colours.faint)
        }

        LineCounts(file.added, file.removed, TextStyles.caption)
        action?.invoke()
    }
}

/** How many lines were added and removed, or that there aren't any to count when they're null. */
@Composable
fun LineCounts(added: Int?, removed: Int?, style: TextStyle) {
    val colours = LegitTheme.colours

    if (added != null && removed != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (added > 0) Text("+$added", color = colours.added, style = style)
            if (removed > 0) Text("−$removed", color = colours.removed, style = style)
        }
    } else {
        Text("Binary", color = colours.dim, style = style)
    }
}
