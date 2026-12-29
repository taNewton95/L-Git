package legit.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.dialogs.openDirectoryPicker
import io.github.vinceglb.filekit.path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import legit.app.state.AppState
import legit.app.state.FolderContents
import legit.app.state.display
import legit.app.state.lookInside
import legit.app.state.parseFolder
import legit.app.theme.Icons
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles
import legit.core.git.parseCloneAddress
import java.nio.file.Path

/** Every listed repository, grouped by the folder it's in. */
@Composable
fun RepositoryMenu(state: AppState, onAdd: () -> Unit, onDismiss: () -> Unit) {
    val colours = LegitTheme.colours
    var filter by remember { mutableStateOf("") }
    val shown = state.listed.mapValues { (_, all) -> all.filter { it.name.contains(filter.trim(), ignoreCase = true) } }
        .filterValues { it.isNotEmpty() }
    // Searching finds them in the full list.
    val recent = if (filter.isBlank()) state.recent else emptyList()

    fun choose(repository: Path) {
        state.open(repository)
        onDismiss()
    }

    val names = state.listed.values.flatten().map { it.name.lowercase() }.toSet()
    val isAddress = parseCloneAddress(filter) != null
    // Only once something's been typed, as there can be hundreds.
    val suggested = if (filter.isBlank() || isAddress) emptyList() else {
        state.gitHub.suggest(filter) { it.lowercase() in names }.take(30)
    }

    fun clone(address: String) {
        onDismiss()
        state.cloning.ask(address)
    }

    LaunchedEffect(Unit) {
        state.gitHub.readRepositories()
        state.list()
        state.findChanges()
    }

    PickerMenu(
        hint = "Find a repository",
        filter = filter,
        onFilter = { filter = it },
        onEnter = {
            val first = recent.firstOrNull() ?: shown.values.firstOrNull()?.firstOrNull()

            when {
                first != null -> choose(first)
                isAddress -> clone(filter)
                else -> suggested.firstOrNull()?.let { clone(it.address) }
            }
        },
        onDismiss = onDismiss,
        empty = when {
            shown.isNotEmpty() || suggested.isNotEmpty() -> null
            isAddress -> "Not on this computer yet. You can clone it."
            state.listed.isEmpty() -> "No repositories yet"
            else -> "No repository matches"
        },
        list = {
            if (recent.isNotEmpty()) {
                item(key = "recent") { PickerHeader("Recent") }
                items(recent, key = { "recent $it" }) { path ->
                    MenuArea(menu = { RepositoryItems(state, path) }) {
                        val isShared = state.listed.values.flatten().count { it.name == path.name } > 1

                        // The rest are under the folder they're in.
                        RepositoryRow(path, state.hasChanges(path), note = path.parent?.display()?.takeIf { isShared }) { choose(path) }
                    }
                }
            }
            shown.forEach { (folder, repositories) ->
                item(key = "folder $folder") { FolderHeader(folder) { state.remove(folder) } }
                items(repositories, key = { it.toString() }) { path ->
                    MenuArea(menu = { RepositoryItems(state, path) }) {
                        RepositoryRow(path, state.hasChanges(path), isOpen = path == state.repository?.root) { choose(path) }
                    }
                }
            }
            if (suggested.isNotEmpty()) {
                item(key = "github") { PickerHeader("On GitHub, not on this computer") }
                items(suggested, key = { "github ${it.name}" }) { found ->
                    PickerItem(Icons.Cloud, "${found.name}") { clone(found.address) }
                }
            }
        },
    ) {
        HorizontalDivider(Modifier.padding(top = 6.dp), color = colours.outline.copy(alpha = 0.3f))
        PickerFooter("Clone a repository…") { clone(filter.takeIf { isAddress }.orEmpty()) }
        PickerFooter("Add a folder…") {
            onDismiss()
            onAdd()
        }
    }
}

@Composable
private fun PickerFooter(text: String, onClick: () -> Unit) {
    Text(
        text,
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp),
        style = TextStyles.body,
    )
}

private val Path.name: String get() = fileName?.toString() ?: toString()

@Composable
private fun FolderHeader(folder: Path, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(32.dp).padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LineText(
            folder.display(),
            Modifier.weight(1f),
            style = TextStyles.small,
            color = LegitTheme.colours.dim,
            fontWeight = FontWeight.Medium,
        )
        IconAction(Icons.Close, "Take off the list", size = 26.dp, iconSize = 16.dp, onClick = onRemove)
    }
}

@Composable
private fun RepositoryRow(path: Path, hasChanges: Boolean, isOpen: Boolean = false, note: String? = null, onClick: () -> Unit) =
    PickerItem(Icons.Folder, path.name, isOpen, note, hasChanges, onClick)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PickerItem(
    icon: ImageVector,
    name: String,
    isOpen: Boolean = false,
    note: String? = null,
    hasChanges: Boolean = false,
    onClick: () -> Unit,
) {
    val colours = LegitTheme.colours

    Row(
        Modifier.fillMaxWidth().height(32.dp).then(if (isOpen) Modifier.background(colours.selected) else Modifier)
            .clickable(onClick = onClick).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = colours.dim)
        LineText(name, Modifier.weight(1f), fontWeight = if (isOpen) FontWeight.Bold else null)
        if (note != null) LineText(note, Modifier.weight(1f, fill = false), style = TextStyles.small, color = colours.dim)
        if (hasChanges) {
            TooltipArea(tooltip = { Tip("Uncommitted changes") }) {
                Box(
                    Modifier.size(18.dp).semantics { contentDescription = "Uncommitted changes in $name" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(8.dp).background(colours.primary, CircleShape))
                }
            }
        }
    }
}

/** Adds a repository, or a folder of them. It says what it found before anything is added. */
@Composable
fun AddFolderDialog(state: AppState, onDismiss: () -> Unit) {
    val colours = LegitTheme.colours
    val scope = rememberCoroutineScope()
    var typed by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<FolderContents?>(null) }

    LaunchedEffect(typed) {
        found = null
        found = parseFolder(typed)?.let { folder -> withContext(Dispatchers.IO) { lookInside(folder) } }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colours.panel,
        title = { Text("Add a folder", style = TextStyles.heading) },
        text = {
            Column(Modifier.width(460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Choose a repository, or a folder that has several in it. New ones put in that folder show up by themselves.",
                    color = colours.dim,
                    style = TextStyles.body,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("~/git", style = TextStyles.body) },
                        singleLine = true,
                        textStyle = TextStyles.body,
                    )
                    OutlinedButton(
                        onClick = {
                            scope.launch { FileKit.openDirectoryPicker()?.let { typed = it.path } }
                        },
                    ) { Text("Browse…") }
                }
                Text(
                    when (val contents = found) {
                        null -> ""
                        is FolderContents.Single -> "Adds ${contents.repository.name}"
                        is FolderContents.Several -> when (contents.repositories.size) {
                            1 -> "Adds the 1 repository in this folder"
                            else -> "Adds the ${contents.repositories.size} repositories in this folder"
                        }
                        FolderContents.Nothing -> "There's no Git repository here"
                    },
                    color = if (found == FolderContents.Nothing) colours.removed else colours.text,
                    style = TextStyles.body,
                )
            }
        },
        confirmButton = {
            Button(
                enabled = found is FolderContents.Single || found is FolderContents.Several,
                onClick = {
                    found?.let { state.add(it) }
                    onDismiss()
                },
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
