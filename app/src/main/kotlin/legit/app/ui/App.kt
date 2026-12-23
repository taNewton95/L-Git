package legit.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import legit.app.Res
import legit.app.logo
import legit.app.state.AppState
import legit.app.theme.Icons
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles
import org.jetbrains.compose.resources.painterResource
import java.awt.Cursor
import kotlin.math.roundToInt

@Composable
fun App(state: AppState) {
    val colours = LegitTheme.colours
    val search = remember { FocusRequester() }
    var isAdding by remember { mutableStateOf(false) }

    CompositionLocalProvider(LocalContentColor provides colours.text) {
        Box(
            Modifier.fillMaxSize().background(colours.back).onKeyEvent { event ->
                // Only once nothing else has used it, such as the search box.
                if (event.type == KeyEventType.KeyDown && event.key == Key.Escape && state.openFile != null) {
                    state.close()
                    true
                } else {
                    false
                }
            }.onPreviewKeyEvent { event ->
                when {
                    event.type != KeyEventType.KeyDown -> false
                    event.key == Key.F5 -> {
                        state.refresh()
                        true
                    }
                    event.key == Key.F && (event.isCtrlPressed || event.isMetaPressed) && state.view != null -> {
                        search.requestFocus()
                        true
                    }
                    else -> false
                }
            },
        ) {
            Column {
                TopBar(state, search, onAdd = { isAdding = true })

                val view = state.view

                if (view == null) {
                    // Nothing flashes up while the last repository is being opened.
                    if (!state.isOpening) Welcome(
                        state.listed.isNotEmpty(),
                        onAdd = { isAdding = true },
                        onClone = { state.cloning.ask() },
                    )
                } else {
                    val graph = remember(state.repository) { GraphState(view.graph.laneCount) }
                    val file = state.openFile
                    // Every file starts at its top.
                    val fileList = remember(file?.changes, file?.file?.path) { LazyListState() }

                    BoxWithConstraints(
                        Modifier.weight(1f).then(if (file != null) Modifier.pageKeys(fileList) else Modifier)
                            .padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                    ) {
                        val operation = view.snapshot.operation
                        val room = (maxWidth - PanelGap * 2).value.toInt()
                        val widths = state.panels.fit(room)

                        if (operation != null && state.conflicts.isActive) {
                            Row(horizontalArrangement = Arrangement.spacedBy(PanelGap)) {
                                ConflictEditor(state, operation, Modifier.weight(1f))
                                Panel(Modifier.width(290.dp).fillMaxHeight()) { ConflictLists(state) }
                            }
                            return@BoxWithConstraints
                        }

                        Row {
                            Panel(Modifier.width(widths.left.dp).fillMaxHeight()) { BranchTree(state, view) }
                            PanelGrip("Resize the branches", widths.left, onDone = { state.savePanels() }) {
                                state.panels = state.panels.withLeft(it, room)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PanelGap)) {
                                // Something Git stopped for without there being any conflicts.
                                if (operation != null) Panel { OperationBanner(state, operation) }
                                Panel(Modifier.weight(1f)) {
                                    if (file == null) GraphPanel(state, view, graph) else DiffPanel(state, file, fileList)
                                }
                            }
                            PanelGrip("Resize the details", widths.right, isBefore = true, onDone = { state.savePanels() }) {
                                state.panels = state.panels.withRight(it, room)
                            }
                            Panel(Modifier.width(widths.right.dp).fillMaxHeight()) { DetailsPanel(state, view) }
                        }
                    }
                }
            }

            Message(state, Modifier.align(Alignment.BottomCenter))
        }

        state.cloning.form?.let { CloneDialog(state, it) }
        state.cloning.target?.let { CloningDialog(state, it) }
        if (isAdding) AddFolderDialog(state, onDismiss = { isAdding = false })
        state.actions.ask?.let { AskDialog(state, it) }
        state.branches.choice?.let { SwitchDialog(state, it) }
        state.failure?.let { FailureDialog(it, onDismiss = { state.failure = null }) }
    }
}

@Composable
internal fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = LegitTheme.colours.panel,
        contentColor = LegitTheme.colours.text,
        content = content,
    )
}

private val PanelGap = 8.dp

/** The gap beside a panel, which can be dragged to change its [width]. [isBefore] is when the gap is to its left. */
@Composable
private fun PanelGrip(name: String, width: Int, isBefore: Boolean = false, onDone: () -> Unit, onResize: (Int) -> Unit) {
    val density = LocalDensity.current
    val interactions = remember { MutableInteractionSource() }
    val isHovered by interactions.collectIsHoveredAsState()
    var isDragging by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(width)
    val resize by rememberUpdatedState(onResize)
    val done by rememberUpdatedState(onDone)

    Box(
        Modifier.width(PanelGap).fillMaxHeight().hoverable(interactions).semantics { contentDescription = name }
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))
            .pointerInput(density, isBefore) {
                // Counted from where it started, so the edge stays under the pointer after going past how far it can go.
                var start = 0
                var moved = 0f
                val stop = {
                    isDragging = false
                    done()
                }

                try {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            start = current
                            moved = 0f
                            isDragging = true
                        },
                        onDragEnd = stop,
                        onDragCancel = stop,
                    ) { change, amount ->
                        change.consume()
                        moved += amount.toDp().value
                        resize((start + if (isBefore) -moved else moved).roundToInt())
                    }
                } finally {
                    // Neither is called if the display's scaling changes part way.
                    if (isDragging) stop()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (isHovered || isDragging) {
            Box(Modifier.width(4.dp).height(48.dp).background(LegitTheme.colours.primary, RoundedCornerShape(2.dp)))
        }
    }
}

@Composable
private fun Welcome(hasRepositories: Boolean, onAdd: () -> Unit, onClone: () -> Unit) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(painterResource(Res.drawable.logo), null, Modifier.size(88.dp))
        Text(
            "Welcome to LéGit",
            Modifier.padding(top = 20.dp, bottom = 6.dp),
            style = TextStyles.heading,
            fontWeight = FontWeight.Medium,
        )
        Text(
            if (hasRepositories) "Choose a repository at the top, or add another folder."
            else "Add the folder you keep your repositories in, or a single repository.",
            Modifier.widthIn(max = 380.dp).padding(bottom = 20.dp),
            color = LegitTheme.colours.dim,
            textAlign = TextAlign.Center,
            style = TextStyles.body,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onClone) { Text("Clone a repository…") }
            Button(onClick = onAdd) { Text("Add a folder…") }
        }
    }
}

/** Something that went wrong, shown until it's closed or has been up long enough to read. */
@Composable
private fun Message(state: AppState, modifier: Modifier) {
    val message = state.message ?: return
    val colours = LegitTheme.colours

    LaunchedEffect(message) {
        delay(maxOf(6_000L, message.length * 80L))
        state.message = null
    }

    Surface(
        modifier = modifier.padding(24.dp).widthIn(max = 640.dp),
        shape = RoundedCornerShape(4.dp),
        color = colours.inverse,
        contentColor = colours.onInverse,
        shadowElevation = 6.dp,
    ) {
        Row(Modifier.padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, Modifier.weight(1f, fill = false).padding(vertical = 14.dp), style = TextStyles.body)
            IconAction(Icons.Close, "Close", tint = colours.onInverse) { state.message = null }
        }
    }
}
