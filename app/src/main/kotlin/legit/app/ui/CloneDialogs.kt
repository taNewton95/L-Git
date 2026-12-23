package legit.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.dialogs.openDirectoryPicker
import io.github.vinceglb.filekit.path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import legit.app.state.AppState
import legit.app.state.CloneForm
import legit.app.state.display
import legit.app.state.parseFolder
import legit.app.theme.Icons
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles
import legit.core.git.parseCloneAddress
import legit.core.github.GitHubRepository
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

@Composable
fun CloneDialog(state: AppState, form: CloneForm) {
    val cloning = state.cloning
    val hasGitHub = state.gitHub.isAvailable
    val scope = rememberCoroutineScope()
    val address = parseCloneAddress(form.address)
    val name = form.name.trim().ifEmpty { address?.name.orEmpty() }
    val folder = parseFolder(form.folder)
    val isNameFine = name.none { it == '/' || it == '\\' } && name.any { it != '.' }
    val target = if (folder == null || name.isEmpty() || !isNameFine) null else {
        try {
            folder.resolve(name)
        } catch (_: InvalidPathException) {
            null
        }
    }
    // Null until it's been looked for.
    val isTaken by produceState<Pair<Path, Boolean>?>(null, target) {
        value = target?.let { it to withContext(Dispatchers.IO) { Files.exists(it) } }
    }
    val isFree = target != null && isTaken == target to false
    var hasLeft by remember { mutableStateOf(form.address.isNotEmpty()) }

    fun start() {
        if (address != null && target != null && isFree) cloning.start(address.address, target)
    }

    LaunchedEffect(Unit) { state.gitHub.readRepositories() }

    LegitDialog("Clone a repository", { cloning.close() }, "Clone", canAct = address != null && isFree, onAct = { start() }) {
        val isBad = hasLeft && form.address.isNotBlank() && address == null

        Hinted(
            when {
                isBad && hasGitHub -> "That isn't an address, or a GitHub repository you can open."
                isBad -> "That doesn't look like a repository address."
                hasGitHub -> "Type to search your GitHub repositories, or paste any https:// or git@ address."
                else -> "Paste the https:// or git@ address from the repository's page."
            },
            isBad,
        ) {
            AddressField(
                state, form.address, isBad,
                onChange = {
                    hasLeft = false
                    cloning.change(form.copy(address = it))
                },
                onLeave = { hasLeft = true },
                onEnter = { start() },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Field("Save in", form.folder, Modifier.weight(1f), onEnter = { start() }) { cloning.change(form.copy(folder = it)) }
            // The field has room above it for its name.
            OutlinedButton(
                modifier = Modifier.padding(top = 8.dp),
                onClick = {
                    scope.launch {
                        FileKit.openDirectoryPicker()?.let { picked ->
                            cloning.form?.let { cloning.change(it.copy(folder = picked.path)) }
                        }
                    }
                },
            ) { Text("Browse…") }
        }

        val problem = when {
            name.isEmpty() -> null
            !isNameFine -> "A folder name can't contain a slash or be only dots."
            isTaken?.second == true -> "You already have a folder called $name there. Choose another name."
            else -> null
        }

        Hinted(problem ?: target?.let { "Creates ${it.display()}" }.orEmpty(), problem != null) {
            Field("Folder name", form.name.ifEmpty { address?.name.orEmpty() }, isError = problem != null, onEnter = { start() }) {
                cloning.change(form.copy(name = it))
            }
        }
    }
}

/** A field with something to say underneath it, which is never empty of height so nothing jumps. */
@Composable
private fun Hinted(hint: String, isProblem: Boolean, field: @Composable () -> Unit) {
    val colours = LegitTheme.colours

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        field()
        Text(
            hint, Modifier.padding(horizontal = 14.dp).heightIn(min = 16.dp),
            color = if (isProblem) colours.removed else colours.dim, style = TextStyles.small,
        )
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    onEnter: () -> Unit,
    onChange: (String) -> Unit,
) = OutlinedTextField(
    value = value,
    onValueChange = onChange,
    modifier = modifier.fillMaxWidth().onEnter(onEnter).semantics { contentDescription = label },
    label = { Text(label) },
    singleLine = true,
    isError = isError,
    textStyle = TextStyles.body,
)

/** Takes an address, and with the GitHub CLI also a search for one. */
@Composable
private fun AddressField(
    state: AppState,
    value: String,
    isError: Boolean,
    onChange: (String) -> Unit,
    onLeave: () -> Unit,
    onEnter: () -> Unit,
) {
    val label = if (state.gitHub.isAvailable) "Repository name or address" else "Repository address"
    val focus = remember { FocusRequester() }
    var isFocused by remember { mutableStateOf(false) }
    var isOpen by remember { mutableStateOf(false) }
    var index by remember { mutableStateOf(0) }
    val found = if (parseCloneAddress(value) != null) emptyList() else {
        state.gitHub.suggest(value) { false }.take(50)
    }
    val isShown = isOpen && isFocused && found.isNotEmpty()

    LaunchedEffect(Unit) { focus.requestFocus() }

    fun take(repository: GitHubRepository) {
        isOpen = false
        onChange(repository.address)
    }

    Box {
        OutlinedTextField(
            value = value,
            onValueChange = {
                isOpen = true
                index = 0
                onChange(it)
            },
            modifier = Modifier.fillMaxWidth().focusRequester(focus)
                .onFocusChanged {
                    if (isFocused && !it.isFocused) onLeave()
                    isFocused = it.isFocused
                }
                .onPreviewKeyEvent { event ->
                    val isDown = event.type == KeyEventType.KeyDown

                    when (event.key) {
                        Key.DirectionDown, Key.DirectionUp -> {
                            if (isDown && found.isNotEmpty()) {
                                if (isShown) index = (index + if (event.key == Key.DirectionDown) 1 else -1).mod(found.size)
                                isOpen = true
                            }
                            true
                        }
                        Key.Enter, Key.NumPadEnter -> {
                            if (isDown) if (isShown) take(found[index]) else onEnter()
                            true
                        }
                        Key.Tab -> isShown.also { if (it && isDown) take(found[index]) }
                        Key.Escape -> isShown.also { if (it && isDown) isOpen = false }
                        else -> false
                    }
                }
                .semantics { contentDescription = label },
            label = { Text(label) },
            singleLine = true,
            isError = isError,
            textStyle = TextStyles.body,
        )

        if (isShown) {
            Popup(popupPositionProvider = remember { BelowAnchor(gap = 4) }) {
                Suggestions(found, index.coerceIn(found.indices)) { take(it) }
            }
        }
    }
}

@Composable
private fun Suggestions(found: List<GitHubRepository>, index: Int, onTake: (GitHubRepository) -> Unit) {
    val colours = LegitTheme.colours
    val list = rememberLazyListState()

    LaunchedEffect(index) {
        val visible = list.layoutInfo.visibleItemsInfo

        if (visible.none { it.index == index && it.offset >= 0 && it.offset + it.size <= list.layoutInfo.viewportEndOffset }) {
            list.scrollToItem(maxOf(0, index - 2))
        }
    }

    Surface(
        Modifier.width(460.dp).border(1.dp, colours.line, RoundedCornerShape(8.dp)),
        shape = RoundedCornerShape(8.dp), color = colours.raised, contentColor = colours.text, shadowElevation = 6.dp,
    ) {
        Box(Modifier.heightIn(max = 260.dp).padding(vertical = 6.dp)) {
            LazyColumn(state = list) {
                itemsIndexed(found, key = { _, it -> "${it.name}" }) { at, repository ->
                    Row(
                        Modifier.fillMaxWidth().height(44.dp)
                            .then(if (at == index) Modifier.background(colours.selected) else Modifier)
                            .clickable { onTake(repository) }.padding(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Folder, null, Modifier.size(18.dp), tint = colours.dim)
                        Column(Modifier.weight(1f)) {
                            LineText("${repository.name}", fontWeight = FontWeight.Medium)
                            if (repository.description.isNotEmpty()) {
                                LineText(repository.description, style = TextStyles.small, color = colours.dim)
                            }
                        }
                        if (repository.isPrivate) {
                            Text(
                                "Private",
                                Modifier.border(1.dp, colours.outline.copy(alpha = 0.5f), RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
                                color = colours.dim, style = TextStyles.caption,
                            )
                        }
                    }
                }
            }
            Box(Modifier.matchParentSize()) { ListScrollbar(list) }
        }
    }
}

/** How a clone is getting on. */
@Composable
fun CloningDialog(state: AppState, target: Path) {
    val progress = state.cloning.progress
    val fraction = progress?.fraction

    // Only its button closes it, so a stray click doesn't throw away a long download.
    LegitDialog("Cloning ${target.fileName}", onDismiss = {}, action = "Cancel", cancel = null, onAct = { state.cloning.cancel() }) {
        val bar = Modifier.fillMaxWidth()

        if (fraction == null) LinearProgressIndicator(bar) else LinearProgressIndicator({ fraction }, bar)
        Paragraph(if (progress == null || fraction == null) "Connecting" else "${progress.step}, ${(fraction * 100).toInt()}%")
    }
}
