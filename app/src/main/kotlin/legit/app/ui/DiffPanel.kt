package legit.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import legit.app.state.AppState
import legit.app.state.DiffView
import legit.app.state.OpenFile
import legit.app.state.ShownHunk
import legit.app.state.ShownLine
import legit.app.theme.Colours
import legit.app.theme.Icons
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles
import legit.core.diff.LineKind
import legit.core.diff.Pick
import legit.core.diff.Syntax
import legit.core.diff.TokenKind
import legit.core.git.ChangeSet

internal val LineHeight = 19.dp
private val SignWidth = 24.dp

/** What changed in one file, in the place of the graph. */
@Composable
fun DiffPanel(state: AppState, open: OpenFile, list: LazyListState) {
    Column {
        DiffHeader(state, open)
        HorizontalDivider(color = LegitTheme.colours.line)
        key(open.changes, open.file.path) { DiffContent(state, open, state.diff, list) }
    }
}

/** Scrolls the open file by a screenful, which works wherever the focus is. */
fun Modifier.pageKeys(list: LazyListState): Modifier = onKeyEvent { event ->
    val page = list.layoutInfo.viewportSize.height * 0.9f
    val distance = when (event.key) {
        Key.PageUp -> -page
        Key.PageDown -> page
        else -> return@onKeyEvent false
    }

    if (event.type == KeyEventType.KeyDown) list.dispatchRawDelta(distance)
    true
}

@Composable
private fun DiffHeader(state: AppState, open: OpenFile) {
    val file = open.file
    val diff = state.diff

    BoxWithConstraints {
        val isNarrow = maxWidth < 760.dp
        // Only just enough room to say which file it is.
        val isTight = maxWidth < 420.dp

        Row(
            Modifier.fillMaxWidth().height(48.dp).padding(start = 16.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusBadge(file.status)
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                if (file.folder.isNotEmpty()) {
                    // The folder gives way first, and shows in full when hovered.
                    LineText("${file.folder}/", Modifier.weight(1f, fill = false), color = LegitTheme.colours.dim)
                }
                LineText(file.name, style = TextStyles.name, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(10.dp))
                LineCounts(
                    added = if (diff == null) file.added else diff.added,
                    removed = if (diff == null) file.removed else diff.removed,
                    style = TextStyles.small,
                )
            }
            WhitespaceToggle(state.settings.hideWhitespace, isNarrow) { state.toggleWhitespace() }
            FileStepper(state, open, isTight)
            if (open.changes !is ChangeSet.Committed) StageButton(state, open)
            IconAction(Icons.Close, "Close (Esc)", size = 36.dp, iconSize = 20.dp) { state.close() }
        }
    }
}

private val OpenFile.verb: String get() = if (changes == ChangeSet.Staged) "Unstage" else "Stage"

/** Stages or unstages the picked lines, or the whole file when none are. */
@Composable
private fun StageButton(state: AppState, open: OpenFile) {
    val count = state.pick.size

    if (count > 0) {
        SmallAction("${open.verb} ${if (count == 1) "1 line" else "$count lines"}", ActionStyle.Filled) {
            state.movePart(state.pick)
        }
    } else {
        SmallAction(
            "${open.verb} file",
            ActionStyle.Tonal,
            hint = "Or click line numbers to pick single lines".takeIf { state.diff?.isPickable == true },
        ) { state.move(listOf(open.file), open.changes) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WhitespaceToggle(isOn: Boolean, isNarrow: Boolean, onClick: () -> Unit) {
    val colours = LegitTheme.colours
    val colour = if (isOn) colours.onTonal else colours.dim

    TooltipArea(
        tooltip = {
            Tip(
                if (isOn) "Lines where only the spacing changed are hidden"
                else "Hide lines where only the spacing changed",
            )
        },
    ) {
        Row(
            Modifier.height(32.dp).clip(CircleShape)
                .then(if (isOn) Modifier.background(colours.tonal) else Modifier.border(1.dp, colours.line, CircleShape))
                .clickable(role = Role.Switch, onClick = onClick)
                .semantics {
                    contentDescription = "Hide whitespace"
                    toggleableState = if (isOn) ToggleableState.On else ToggleableState.Off
                }
                .padding(horizontal = if (isNarrow) 11.dp else 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("¶", color = colour, style = TextStyles.name, fontWeight = FontWeight.Bold)
            if (!isNarrow) Text("Hide whitespace", color = colour, style = TextStyles.body, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun FileStepper(state: AppState, open: OpenFile, isTight: Boolean) {
    val colours = LegitTheme.colours
    val files = state.siblings
    val index = files.indexOfFirst { it.path == open.file.path }

    Row(
        Modifier.height(32.dp).border(1.dp, colours.line, CircleShape).padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconAction(Icons.ChevronLeft, "Previous file", size = 28.dp, enabled = files.size > 1) { state.stepFile(-1) }
        if (!isTight) Text(
            "File ${index + 1} of ${files.size}",
            Modifier.padding(horizontal = 2.dp),
            color = colours.dim,
            style = TextStyles.body,
        )
        IconAction(Icons.ChevronRight, "Next file", size = 28.dp, enabled = files.size > 1) { state.stepFile(1) }
    }
}

/**
 * The changed lines. The numbers stay put while the code beside them scrolls sideways, so every line shares one
 * sideways scroll position rather than having its own.
 */
@Composable
private fun DiffContent(state: AppState, open: OpenFile, diff: DiffView?, list: LazyListState) {
    val sideways = rememberScrollState()
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val lines = with(LocalDensity.current) { (LineHeight * 3).toPx() }

    Box(
        Modifier.fillMaxSize().focusRequester(focus).onKeyEvent { event ->
            val isDown = event.type == KeyEventType.KeyDown

            when (event.key) {
                Key.DirectionUp -> if (isDown) list.dispatchRawDelta(-lines)
                Key.DirectionDown -> if (isDown) list.dispatchRawDelta(lines)
                Key.MoveHome -> if (isDown) scope.launch { list.scrollToItem(0) }
                Key.MoveEnd -> if (isDown) scope.launch { list.scrollToItem(maxOf(0, list.layoutInfo.totalItemsCount - 1)) }
                else -> return@onKeyEvent false
            }
            true
        }.focusable().pointerInput(Unit) {
            // Clicking in the file gives it the keys that the list of files has until then.
            awaitPointerEventScope {
                while (true) {
                    if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) focus.requestFocus()
                }
            }
        },
    ) {
        if (diff == null) return@Box

        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val character = remember(density) {
            with(density) { (measurer.measure("0".repeat(100), TextStyles.diff).size.width / 100f).toDp() }
        }
        val gutter = character * maxOf(3, diff.lastNumber.toString().length) + 22.dp

        // Nothing is drawn by this. It's what gives the sideways scroll its length.
        Box(Modifier.fillMaxSize().padding(start = gutter * 2 + SignWidth).horizontalScroll(sideways)) {
            Spacer(Modifier.width(character * diff.columns + 32.dp).height(1.dp))
        }

        SelectionContainer {
            LazyColumn(
                Modifier.fillMaxSize().scrollable(sideways, Orientation.Horizontal, reverseDirection = true),
                state = list,
                contentPadding = PaddingValues(bottom = 32.dp),
            ) {
                if (diff.note != null) item { Note(diff.note) }

                diff.hunks.forEachIndexed { index, hunk ->
                    stickyHeader {
                        HunkHeader(hunk) {
                            if (diff.hasSeparateHunks) {
                                SmallAction("${open.verb} hunk") { state.movePart(Pick.of(hunk.hunk)) }
                            }
                        }
                    }
                    items(hunk.lines) { shown ->
                        val onPick = { state.toggle(shown.line) }.takeIf {
                            diff.isPickable && shown.line.kind != LineKind.Same
                        }

                        LineRow(shown, diff.syntax, gutter, sideways, shown.line in state.pick, onPick)
                    }
                    if (index < diff.hunks.lastIndex) item { Spacer(Modifier.height(12.dp)) }
                }

                if (diff.diff.isCut) item { Note("The rest of this file is too long to show") }
            }
        }

        ListScrollbar(list)

        if (sideways.maxValue in 1 until Int.MAX_VALUE) {
            val colours = LegitTheme.colours

            HorizontalScrollbar(
                adapter = rememberScrollbarAdapter(sideways),
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .padding(start = gutter * 2 + SignWidth, end = 12.dp, bottom = 2.dp),
                style = defaultScrollbarStyle().copy(
                    unhoverColor = colours.outline.copy(alpha = 0.45f),
                    hoverColor = colours.outline,
                ),
            )
        }
    }
}

@Composable
private fun Note(text: String) {
    DisableSelection {
        Text(
            text,
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            color = LegitTheme.colours.dim,
            style = TextStyles.body,
        )
    }
}

@Composable
private fun HunkHeader(hunk: ShownHunk, action: @Composable () -> Unit) {
    val colours = LegitTheme.colours

    DisableSelection {
        Column(Modifier.background(colours.band)) {
            Row(
                Modifier.fillMaxWidth().height(35.dp).padding(start = 16.dp, end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(hunk.title, style = TextStyles.body, fontWeight = FontWeight.Medium, maxLines = 1)
                LineText(hunk.context, Modifier.weight(1f), style = TextStyles.code, color = colours.dim)
                action()
            }
            HorizontalDivider(color = colours.line)
        }
    }
}

@Composable
private fun LineRow(
    shown: ShownLine,
    syntax: Syntax?,
    gutter: Dp,
    sideways: ScrollState,
    isPicked: Boolean,
    onPick: (() -> Unit)?,
) {
    val colours = LegitTheme.colours
    val code = colours.code
    val line = shown.line
    val text = remember(shown, colours) { colour(shown, syntax, colours) }
    val (background, numbers) = when (line.kind) {
        LineKind.Same -> Color.Transparent to code.gutter
        LineKind.Added -> code.addedLine to code.addedGutter
        LineKind.Removed -> code.removedLine to code.removedGutter
    }

    val interactions = remember { MutableInteractionSource() }
    val isHovered by interactions.collectIsHoveredAsState()
    val pickable = if (onPick == null) Modifier else {
        Modifier.hoverable(interactions).clickable(interactions, indication = null, role = Role.Checkbox, onClick = onPick)
            .semantics {
                contentDescription = "Pick line ${line.newNumber ?: line.oldNumber}"
                toggleableState = if (isPicked) ToggleableState.On else ToggleableState.Off
            }
    }
    val gutterColour = when {
        isPicked -> colours.primary
        isHovered -> colours.primary.copy(alpha = 0.3f).compositeOver(colours.panel)
        else -> numbers
    }
    val numberColour = when {
        isPicked -> colours.onPrimary
        isHovered -> colours.text
        line.kind == LineKind.Same -> colours.faint
        else -> colours.dim
    }

    Row(
        Modifier.fillMaxWidth().height(LineHeight).background(background)
            .then(if (isPicked) Modifier.background(colours.primary.copy(alpha = 0.12f)) else Modifier),
    ) {
        DisableSelection {
            Row(pickable.fillMaxHeight().background(gutterColour)) {
                LineNumber(line.oldNumber, gutter, numberColour)
                LineNumber(line.newNumber, gutter, numberColour)
                Text(
                    when (line.kind) {
                        LineKind.Same -> ""
                        LineKind.Added -> "+"
                        LineKind.Removed -> "−"
                    },
                    Modifier.fillMaxHeight().background(if (isPicked) colours.primary else background).width(SignWidth),
                    color = if (isPicked) colours.onPrimary else if (line.kind == LineKind.Added) colours.added else colours.removed,
                    style = TextStyles.diff,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
            }
        }
        Row(
            Modifier.weight(1f).clipToBounds().offset { IntOffset(-sideways.value, 0) }
                .wrapContentWidth(Alignment.Start, unbounded = true).padding(start = 4.dp),
        ) {
            Text(text, style = TextStyles.diff, softWrap = false, maxLines = 1)

            if (line.isUnfinished && line.kind != LineKind.Same) {
                DisableSelection {
                    Text(
                        "No new line at the end",
                        Modifier.padding(start = 16.dp),
                        color = colours.dim,
                        style = TextStyles.small.copy(lineHeight = TextStyles.diff.lineHeight),
                    )
                }
            }
        }
    }
}

@Composable
private fun LineNumber(number: Int?, width: Dp, colour: Color) {
    Text(
        number?.toString().orEmpty(),
        Modifier.width(width).padding(end = 12.dp),
        color = colour,
        style = TextStyles.diff,
        textAlign = TextAlign.End,
        maxLines = 1,
    )
}

private fun colour(shown: ShownLine, syntax: Syntax?, colours: Colours): AnnotatedString = buildAnnotatedString {
    append(shown.text)
    addTokens(shown.text, syntax, colours)

    shown.changed?.let {
        val back = if (shown.line.kind == LineKind.Added) colours.code.addedWord else colours.code.removedWord

        addStyle(SpanStyle(background = back), it.first, it.last + 1)
    }
}

/** Colours [text] as code, from [start] onwards. */
internal fun AnnotatedString.Builder.addTokens(text: String, syntax: Syntax?, colours: Colours, start: Int = 0) {
    syntax?.tokens(text)?.forEach { token ->
        val colour = when (token.kind) {
            TokenKind.Comment -> colours.code.comment
            TokenKind.Text -> colours.code.text
            TokenKind.Number -> colours.code.number
            TokenKind.Keyword -> colours.code.keyword
        }

        addStyle(SpanStyle(color = colour), start + token.range.first, start + token.range.last + 1)
    }
}
