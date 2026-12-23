package legit.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import legit.app.state.AppState
import legit.app.state.ConflictState
import legit.app.state.ConflictView
import legit.app.state.abort
import legit.app.state.describe
import legit.app.state.files
import legit.app.state.finish
import legit.app.state.showText
import legit.app.state.title
import legit.app.theme.Colours
import legit.app.theme.Icons
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles
import legit.core.diff.Syntax
import legit.core.git.Choice
import legit.core.git.FileStatus
import legit.core.git.Operation
import legit.core.git.Part
import legit.core.git.Side
import legit.core.git.get

private val Gap = 8.dp
private val HeadHeight = 32.dp
private val MarkWidth = 24.dp

/** Both sides of a file with conflicts, and under them the file as it will be. */
@Composable
fun ConflictEditor(state: AppState, operation: Operation, modifier: Modifier) {
    val conflicts = state.conflicts

    Column(modifier, verticalArrangement = Arrangement.spacedBy(Gap)) {
        Panel {
            Column {
                OperationBanner(state, operation)
                HorizontalDivider(color = LegitTheme.colours.line)
                ConflictHeader(state)
            }
        }

        val view = conflicts.open

        when {
            // It's on its way.
            view == null -> Panel(Modifier.weight(1f).fillMaxWidth()) {}
            view.isWhole -> Panel(Modifier.weight(1f).fillMaxWidth()) {
                Column {
                    EditedElsewhere(conflicts, view)
                    WholeFile(conflicts, view, operation)
                }
            }
            else -> key(view) {
                val sides = rememberLazyListState()
                val result = rememberLazyListState()
                val jump = rememberJump(view, sides, result)

                Sides(conflicts, view, operation, sides, jump, Modifier.weight(1.15f))
                Panel(Modifier.weight(1f)) { Result(conflicts, view, result) }
            }
        }
    }
}

/** What's going on, and how to finish it or give up on it. */
@Composable
fun OperationBanner(state: AppState, operation: Operation) {
    val conflicts = state.conflicts
    val total = conflicts.all.size

    Row(
        Modifier.fillMaxWidth().height(52.dp).padding(start = 16.dp, end = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Warning, null, Modifier.size(20.dp), tint = LegitTheme.colours.warning)
        Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LineText(operation.title, Modifier.weight(1f, fill = false), TextStyles.title, fontWeight = FontWeight.Medium)
            Text(
                listOfNotNull(
                    operation.step?.let { "Commit $it of ${operation.stepCount}" },
                    if (total == 0) "No conflicts" else "${conflicts.resolved.size} of ${files(total)} resolved",
                ).joinToString(", "),
                color = LegitTheme.colours.dim,
                style = TextStyles.body,
                maxLines = 1,
            )
        }
        if (operation.canAbort) {
            SmallAction(operation.kind.abort, enabled = state.branches.busy == null) { conflicts.askToAbort() }
        }
        SmallAction(
            operation.finish,
            ActionStyle.Filled,
            enabled = conflicts.canFinish,
            hint = "Resolve every file first".takeIf { conflicts.unresolved.isNotEmpty() },
        ) { conflicts.finish() }
    }
}

@Composable
private fun ConflictBadge(isResolved: Boolean) {
    if (isResolved) Badge(Icons.Check, LegitTheme.colours.statusAdded, "Resolved") else StatusBadge(FileStatus.Conflicted)
}

@Composable
private fun ConflictHeader(state: AppState) {
    val colours = LegitTheme.colours
    val conflicts = state.conflicts
    val path = conflicts.openPath ?: return
    val files = conflicts.all

    Row(
        Modifier.fillMaxWidth().height(48.dp).padding(start = 16.dp, end = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ConflictBadge(path in conflicts.resolved)
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            val folder = path.substringBeforeLast('/', "")

            if (folder.isNotEmpty()) LineText("$folder/", Modifier.weight(1f, fill = false), color = colours.dim)
            LineText(path.substringAfterLast('/'), style = TextStyles.name, fontWeight = FontWeight.SemiBold)
        }
        Row(
            Modifier.height(32.dp).border(1.dp, colours.line, CircleShape).padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconAction(Icons.ChevronLeft, "Previous conflicted file", size = 28.dp, enabled = files.size > 1) { conflicts.step(-1) }
            Text(
                "File ${files.indexOf(path) + 1} of ${files.size}",
                Modifier.padding(horizontal = 2.dp),
                color = colours.dim,
                style = TextStyles.body,
            )
            IconAction(Icons.ChevronRight, "Next conflicted file", size = 28.dp, enabled = files.size > 1) { conflicts.step(1) }
        }
    }
}

/** The files, in place of the usual details. */
@Composable
fun ConflictLists(state: AppState) {
    val conflicts = state.conflicts

    Column {
        ConflictList(conflicts, "Conflicted", conflicts.unresolved, "All conflicts are resolved. You can finish now.", false, Modifier.weight(1f))
        HorizontalDivider(color = LegitTheme.colours.line)
        ConflictList(conflicts, "Resolved", conflicts.resolved, "Nothing yet", true, Modifier.weight(1f))
    }
}

@Composable
private fun ConflictList(
    conflicts: ConflictState,
    title: String,
    paths: List<String>,
    empty: String,
    isResolved: Boolean,
    modifier: Modifier,
) {
    val colours = LegitTheme.colours
    val list = rememberLazyListState()

    Column(modifier) {
        Row(
            Modifier.height(40.dp).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = TextStyles.body, fontWeight = FontWeight.Medium)
            Text("${paths.size}", color = colours.dim, style = TextStyles.body)
        }
        if (paths.isEmpty()) {
            Text(empty, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = colours.dim, style = TextStyles.body)
        }
        Box {
            LazyColumn(Modifier.fillMaxSize(), state = list) {
                items(paths, key = { it }) { path ->
                    Row(
                        Modifier.fillMaxWidth().height(32.dp)
                            .then(if (path == conflicts.openPath) Modifier.background(colours.selected) else Modifier)
                            .clickable { conflicts.open(path) }.padding(start = 16.dp, end = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ConflictBadge(isResolved)
                        LineText(path.substringAfterLast('/'))
                        LineText(
                            path.substringBeforeLast('/', ""), Modifier.weight(1f),
                            style = TextStyles.small, color = colours.faint,
                        )
                    }
                }
            }
            ListScrollbar(list)
        }
    }
}

/** Warns when marking the file as resolved here would replace something that was done to it in another program. */
@Composable
private fun EditedElsewhere(conflicts: ConflictState, view: ConflictView) {
    // Until something is chosen there's nothing to replace it with.
    if (!view.isEditedElsewhere && !(view.isResolvedElsewhere && view.isStarted)) return

    Row(
        Modifier.fillMaxWidth().background(LegitTheme.colours.band).padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (view.isEditedElsewhere) "This file has been changed in another program. Marking it resolved here replaces that."
            else "This file was already resolved. Marking it resolved here replaces that.",
            Modifier.weight(1f).padding(vertical = 6.dp),
            style = TextStyles.body,
        )
        if (!view.file.hasMarkers) SmallAction("Use it as it is") { conflicts.useAsIs() }
    }
}

/** For a file that can't be taken line by line. */
@Composable
private fun WholeFile(conflicts: ConflictState, view: ConflictView, operation: Operation) {
    val file = view.file

    @Composable
    fun Choose(side: Side) {
        val name = if (side == Side.Ours) operation.ours else operation.theirs
        val isThere = if (side == Side.Ours) file.hasOurs else file.hasTheirs
        val isChosen = view.side == side

        Option(
            if (isThere) "Use the file from $name" else "Delete the file, as $name did",
            operation.describe(side).replaceFirstChar { it.uppercase() },
            enabled = true,
            isChosen = isChosen,
        ) { conflicts.take(side) }
    }

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                if (file.hasOurs && file.hasTheirs) "This file can't be combined line by line, so choose one side."
                else "One side changed this file and the other deleted it.",
                color = LegitTheme.colours.dim,
                style = TextStyles.body,
            )
            Choose(Side.Ours)
            Choose(Side.Theirs)
            Row(Modifier.align(Alignment.End)) { ResolveButton(conflicts, view) }
        }
    }
}

@Composable
private fun ResolveButton(conflicts: ConflictState, view: ConflictView) {
    val isResolved = view.file.path in conflicts.resolved

    SmallAction(
        if (isResolved) "Resolved" else "Mark resolved",
        ActionStyle.Filled,
        enabled = conflicts.canResolve,
        hint = "Choose something for every conflict first".takeIf { !isResolved && !view.isReady },
    ) { conflicts.resolve() }
}

/** A row of the two sides. Numbers count from 1. */
private sealed interface SideRow {
    class Same(val text: String, val ours: Int, val theirs: Int) : SideRow
    class Head(val clash: Int) : SideRow
    class Line(val clash: Int, val index: Int, val ours: Int, val theirs: Int) : SideRow
}

private sealed interface ResultRow {
    val key: String

    /** Its line stays the same however many lines are taken above it, unlike its [number]. */
    class Same(val text: String, val number: Int, line: Int) : ResultRow {
        override val key = "line $line"
    }

    /** What's chosen for a conflict, in one box that can be typed in unless it [isLong]. [columns] is how wide that is. */
    class Region(val clash: Int, val number: Int, val isLong: Boolean, val columns: Int) : ResultRow {
        override val key = "clash $clash"
    }

    /** One line of what's chosen for a conflict that has too much for one box. */
    class Line(val text: String, val side: Side?, val number: Int, clash: Int, index: Int) : ResultRow {
        override val key = "clash $clash line $index"
    }
}

private fun sideRows(parts: List<Part>): List<SideRow> = buildList {
    var ours = 1
    var theirs = 1
    var clash = 0

    for (part in parts) when (part) {
        is Part.Same -> part.lines.forEach { add(SideRow.Same(showText(it), ours++, theirs++)) }
        is Part.Clash -> {
            add(SideRow.Head(clash))
            repeat(maxOf(part.ours.size, part.theirs.size)) { add(SideRow.Line(clash, it, ours + it, theirs + it)) }
            ours += part.ours.size
            theirs += part.theirs.size
            clash++
        }
    }
}

/** What the result will look like. Conflicts with more than [limit] lines chosen for them are listed line by line. */
private fun resultRows(parts: List<Part>, choices: List<Choice>, limit: Int): List<ResultRow> = buildList {
    var number = 1
    var line = 0
    var clash = 0

    for (part in parts) when (part) {
        is Part.Same -> part.lines.forEach { add(ResultRow.Same(showText(it), number++, line++)) }
        is Part.Clash -> {
            val lines = linesOf(choices[clash], part)
            val isLong = isTooLong(lines.map { it.second }, limit)

            add(ResultRow.Region(clash, number, isLong, if (isLong) 0 else lines.maxOfOrNull { widthOf(it.second) } ?: 0))
            if (isLong) {
                lines.forEachIndexed { index, (side, line) -> add(ResultRow.Line(showText(line), side, number + index, clash, index)) }
            }
            number += lines.size
            clash++
        }
    }
}

/** The lines chosen for a conflict, and the side each came from if it wasn't written by hand. */
private fun linesOf(choice: Choice, clash: Part.Clash): List<Pair<Side?, String>> =
    choice.text?.split('\n')?.map { null to it } ?: choice.picked(clash)

/** The most characters across that a box that's typed in can be, and the most there can be in it. */
private const val MAX_WIDTH = 10_000
private const val MAX_SIZE = 2_000_000

/** Whether [lines] are too much to lay out in one box, which has room for [limit] of them. */
private fun isTooLong(lines: List<String>, limit: Int): Boolean =
    lines.size > limit || lines.any { widthOf(it) > MAX_WIDTH } || lines.sumOf { widthOf(it) } > MAX_SIZE

/** About how many characters across a line is. Tabs take up more room than others, and so does Chinese, Japanese and Korean. */
private fun widthOf(line: String): Int = line.sumOf { char ->
    if (char == '\t') 4 else if (char in '\u2e80'..'\ud7ff' || char in '\uf900'..'\uffef') 2 else 1
}

/**
 * How many lines fit in one box that's typed in. Compose can't lay out anything over 32,766 pixels tall if it could be wide
 * as well, and the app stops if it has to.
 */
@Composable
private fun rememberLineLimit(): Int {
    val density = LocalDensity.current

    return remember(density) { with(density) { (30_000 / LineHeight.toPx()).toInt() } }
}

/** Brings a conflict into view on both sides and in the result. The first one is shown to begin with. */
@Composable
private fun rememberJump(view: ConflictView, sides: LazyListState, result: LazyListState): (Int) -> Unit {
    val scope = rememberCoroutineScope()
    val limit = rememberLineLimit()

    suspend fun go(clash: Int) {
        val parts = view.file.parts.orEmpty()
        val side = sideRows(parts).indexOfFirst { it is SideRow.Head && it.clash == clash }
        val region = resultRows(parts, view.choices, limit).indexOfFirst { it is ResultRow.Region && it.clash == clash }

        sides.scrollToItem(maxOf(0, side - 3))
        result.scrollToItem(maxOf(0, region - 3))
    }

    LaunchedEffect(view) { go(0) }

    return { clash -> scope.launch { go(clash) } }
}

/** How wide a character is, and so how much room line numbers and long lines need. */
@Composable
private fun rememberCharacter(): Dp {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()

    return remember(density) {
        with(density) { (measurer.measure("0".repeat(100), TextStyles.diff).size.width / 100f).toDp() }
    }
}

private fun columnsIn(parts: List<Part>): Int = parts.maxOfOrNull { part ->
    val lines = if (part is Part.Same) part.lines else (part as Part.Clash).ours + part.theirs

    lines.maxOfOrNull { showText(it).length } ?: 0
} ?: 0

private fun Colours.of(side: Side) = if (side == Side.Ours) ours else theirs

@Composable
private fun Sides(
    conflicts: ConflictState,
    view: ConflictView,
    operation: Operation,
    list: LazyListState,
    jump: (Int) -> Unit,
    modifier: Modifier,
) {
    val colours = LegitTheme.colours
    val parts = view.file.parts.orEmpty()
    val rows = remember(view) { sideRows(parts) }
    val columns = remember(view) { columnsIn(parts) }
    val character = rememberCharacter()
    val gutter = character * maxOf(3, "${rows.size}".length) + 22.dp
    val sideways = rememberScrollState()
    val shape = with(LocalDensity.current) { twoCards(Gap.toPx(), 12.dp.toPx()) }

    @Composable
    fun Both(modifier: Modifier = Modifier, content: @Composable RowScope.(Side) -> Unit) {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Gap)) {
            Side.entries.forEach { side -> Row(Modifier.weight(1f).clipToBounds()) { content(side) } }
        }
    }

    Column(modifier.clip(shape).background(colours.panel)) {
        Both { side ->
            Row(
                Modifier.fillMaxWidth().height(40.dp)
                    .drawBehind {
                        drawRect(if (side == Side.Ours) colours.oursStripe else colours.theirsStripe, size = size.copy(height = 3.dp.toPx()))
                    }
                    .padding(start = 16.dp, end = 8.dp, top = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LineText(
                        if (side == Side.Ours) operation.ours else operation.theirs,
                        fontWeight = FontWeight.Medium,
                    )
                    LineText(operation.describe(side), Modifier.weight(1f, fill = false), color = colours.dim)
                }
                if (side == Side.Theirs) ConflictStepper(view, jump)
            }
        }
        Box(Modifier.weight(1f)) {
            // Nothing is drawn by this. It's what gives the sideways scroll its length.
            Box(Modifier.fillMaxWidth(0.5f).padding(start = gutter + MarkWidth).horizontalScroll(sideways)) {
                Spacer(Modifier.width(character * columns + 32.dp).height(1.dp))
            }
            LazyColumn(
                Modifier.fillMaxSize().scrollable(sideways, Orientation.Horizontal, reverseDirection = true),
                state = list,
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(rows) { row ->
                    when (row) {
                        is SideRow.Same -> Both { side ->
                            CodeLine(row.text, view.syntax, if (side == Side.Ours) row.ours else row.theirs, gutter, sideways)
                        }
                        is SideRow.Head -> Both { side -> TakeAll(conflicts, view, row.clash, side) }
                        is SideRow.Line -> Both { side ->
                            val line = view.clashes[row.clash][side].getOrNull(row.index)

                            if (line == null) {
                                Spacer(Modifier.fillMaxWidth().height(LineHeight).background(colours.blank))
                            } else {
                                val number = if (side == Side.Ours) row.ours else row.theirs
                                val isPicked = row.index in view.choices[row.clash][side]

                                CodeLine(
                                    remember(line) { showText(line) }, view.syntax, number, gutter, sideways, isPicked,
                                    Modifier.background(colours.of(side))
                                        .clickable(role = Role.Checkbox) { conflicts.toggle(row.clash, side, row.index) }
                                        .semantics {
                                            contentDescription = "Take line $number of ${side.name.lowercase()}"
                                            toggleableState = ToggleableState(isPicked)
                                        },
                                )
                            }
                        }
                    }
                }
            }
            ListScrollbar(list)
        }
    }
}

/** Two cards that scroll as one. */
private fun twoCards(gap: Float, corner: Float) = GenericShape { size, _ ->
    val width = (size.width - gap) / 2

    for (left in listOf(0f, width + gap)) {
        addRoundRect(RoundRect(Rect(Offset(left, 0f), Size(width, size.height)), CornerRadius(corner)))
    }
}

/** Goes from one conflict in the file to the next. */
@Composable
private fun ConflictStepper(view: ConflictView, jump: (Int) -> Unit) {
    val count = view.clashes.size
    var current by remember(view) { mutableStateOf(0) }

    fun go(step: Int) {
        current = (current + step).mod(count)
        jump(current)
    }

    Text(
        if (count == 1) "1 conflict" else "Conflict ${current + 1} of $count",
        color = LegitTheme.colours.dim, style = TextStyles.body, maxLines = 1,
    )
    if (count > 1) {
        Row {
            IconAction(Icons.ChevronUp, "Previous conflict", size = 28.dp) { go(-1) }
            IconAction(Icons.ChevronDown, "Next conflict", size = 28.dp) { go(1) }
        }
    }
}

@Composable
private fun TakeAll(conflicts: ConflictState, view: ConflictView, clash: Int, side: Side) {
    val colours = LegitTheme.colours
    val count = view.clashes[clash][side].size
    val choice = view.choices[clash]
    val state = when {
        count == 0 -> ToggleableState(choice.isNeither)
        choice[side].size == count -> ToggleableState.On
        choice[side].isEmpty() -> ToggleableState.Off
        else -> ToggleableState.Indeterminate
    }
    val text = when (count) {
        0 -> "Take nothing, as this side has none of it"
        1 -> "Take this line"
        else -> "Take all $count lines"
    }

    Row(
        Modifier.fillMaxWidth().height(HeadHeight).background(colours.of(side))
            .clickable(role = Role.Checkbox) { conflicts.toggleAll(clash, side) }
            .semantics {
                contentDescription = "$text from ${side.name.lowercase()}"
                toggleableState = state
            }
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TriStateCheckbox(state, onClick = null, Modifier.size(18.dp))
        Text(text, style = TextStyles.body, maxLines = 1)
    }
}

@Composable
private fun RowScope.CodeLine(
    text: String,
    syntax: Syntax?,
    number: Int,
    gutter: Dp,
    sideways: ScrollState,
    /** Null for a line that isn't part of a conflict. */
    isPicked: Boolean? = null,
    modifier: Modifier = Modifier,
) {
    val colours = LegitTheme.colours
    val shown = remember(text, colours) {
        buildAnnotatedString {
            append(text)
            addTokens(text, syntax, colours)
        }
    }

    Row(modifier.weight(1f).height(LineHeight)) {
        Text(
            "$number", Modifier.width(gutter).padding(end = 12.dp),
            color = colours.faint, style = TextStyles.diff, textAlign = TextAlign.End, maxLines = 1,
        )
        Box(Modifier.width(MarkWidth).fillMaxHeight(), contentAlignment = Alignment.Center) {
            if (isPicked == true) Icon(Icons.Check, null, Modifier.size(14.dp), tint = colours.primary)
        }
        Sideways(sideways, Modifier.weight(1f)) {
            Text(
                shown, Modifier.alpha(if (isPicked == false) 0.62f else 1f),
                style = TextStyles.diff, softWrap = false, maxLines = 1,
            )
        }
    }
}

/** Moves with every other line when any of them is scrolled sideways. */
@Composable
private fun Sideways(scroll: ScrollState, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.clipToBounds().offset { IntOffset(-scroll.value, 0) }
            .wrapContentWidth(Alignment.Start, unbounded = true).padding(end = 24.dp),
    ) { content() }
}

@Composable
private fun Result(conflicts: ConflictState, view: ConflictView, list: LazyListState) {
    val colours = LegitTheme.colours
    val file = view.file
    val parts = file.parts.orEmpty()
    val choices = view.choices
    val limit = rememberLineLimit()
    val rows = remember(view, choices, limit) { resultRows(parts, choices, limit) }
    val columns = remember(rows) {
        maxOf(
            columnsIn(parts),
            rows.maxOfOrNull { if (it is ResultRow.Region) it.columns else if (it is ResultRow.Line) it.text.length else 0 } ?: 0,
        )
    }
    val character = rememberCharacter()
    val gutter = character * maxOf(3, "${rows.size}".length) + 22.dp
    val sideways = rememberScrollState()
    /** How wide each box has turned out, as some languages have far wider letters than others. */
    val widths = remember(view) { mutableStateMapOf<Int, Int>() }
    val widest = with(LocalDensity.current) {
        (rows.maxOfOrNull { if (it is ResultRow.Region && it.columns > 0) widths[it.clash] ?: 0 else 0 } ?: 0).toDp()
    }
    val isByHand = choices.any { it.text != null }

    Column {
        Row(
            Modifier.fillMaxWidth().height(44.dp).padding(start = 16.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Result", style = TextStyles.body, fontWeight = FontWeight.Medium)
            LineText(if (isByHand) "Edited by hand" else "Click in the result to edit it", Modifier.weight(1f), color = colours.dim)
            if (isByHand) SmallAction("Discard edits") { conflicts.discardEdits() }
            if (choices.any { it.hasBoth }) SmallAction("Swap order") { conflicts.swap() }
            SmallAction("Take neither") { conflicts.takeNeither() }
            SmallAction("Take both") { conflicts.takeBoth() }
            ResolveButton(conflicts, view)
        }
        HorizontalDivider(color = colours.line)

        EditedElsewhere(conflicts, view)

        Box(Modifier.weight(1f)) {
            Box(Modifier.fillMaxWidth().padding(start = gutter + MarkWidth).horizontalScroll(sideways)) {
                Spacer(Modifier.width(maxOf(character * columns, widest) + 32.dp).height(1.dp))
            }
            LazyColumn(
                Modifier.fillMaxSize().scrollable(sideways, Orientation.Horizontal, reverseDirection = true),
                state = list,
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(rows, key = { it.key }) { row ->
                    when (row) {
                        is ResultRow.Same -> Row { CodeLine(row.text, view.syntax, row.number, gutter, sideways) }
                        is ResultRow.Region -> Region(conflicts, view, row, limit, gutter, sideways) { widths[row.clash] = it }
                        is ResultRow.Line -> Row {
                            val background = row.side?.let { Modifier.background(colours.of(it)) } ?: Modifier

                            CodeLine(row.text, view.syntax, row.number, gutter, sideways, modifier = background)
                        }
                    }
                }
            }
            ListScrollbar(list)
        }
    }
}

/** What's been chosen for one conflict, which can be typed in. */
@Composable
private fun Region(
    conflicts: ConflictState,
    view: ConflictView,
    row: ResultRow.Region,
    limit: Int,
    gutter: Dp,
    sideways: ScrollState,
    onWidth: (Int) -> Unit,
) {
    val colours = LegitTheme.colours
    val clash = view.clashes[row.clash]
    val choice = view.choices[row.clash]
    val picked = if (choice.text == null) choice.picked(clash) else emptyList()

    if (!choice.isMade || (choice.text == null && picked.isEmpty()) || row.isLong) {
        val isResolved = view.file.path in conflicts.resolved

        Text(
            "Conflict ${row.clash + 1} of ${view.clashes.size}: " + when {
                row.isLong -> "this is too long to edit here"
                choice.isMade -> "neither side taken"
                isResolved -> "already resolved, but you can choose again"
                else -> "nothing chosen yet"
            },
            Modifier.fillMaxWidth().background(colours.blank).padding(start = gutter + MarkWidth, top = 7.dp, bottom = 7.dp),
            color = colours.warning,
            style = TextStyles.body,
        )
        return
    }

    val text = choice.shown(clash)
    var field by remember { mutableStateOf(TextFieldValue(text)) }
    val interactions = remember { MutableInteractionSource() }
    val isFocused by interactions.collectIsFocusedAsState()

    // Something other than typing changed it.
    if (field.text != text) field = TextFieldValue(text)

    val count = text.count { it == '\n' } + 1

    Row(
        Modifier.fillMaxWidth().height(LineHeight * count).drawBehind {
            val line = LineHeight.toPx()

            picked.forEachIndexed { index, (side, _) ->
                drawRect(colours.of(side), Offset(0f, index * line), Size(size.width, line))
            }
            if (isFocused) drawRect(colours.primary, size = size.copy(width = 3.dp.toPx()))
        },
    ) {
        Text(
            (row.number until row.number + count).joinToString("\n"),
            Modifier.width(gutter).padding(end = 12.dp),
            color = colours.faint, style = TextStyles.diff, textAlign = TextAlign.End,
        )
        Spacer(Modifier.width(MarkWidth))
        Sideways(sideways, Modifier.weight(1f)) {
            BasicTextField(
                value = field,
                onValueChange = {
                    val isTyped = it.text != field.text

                    if (isTyped && isTooLong(it.text.split('\n'), limit)) {
                        conflicts.turnDownEdit()
                    } else {
                        field = it
                        if (isTyped) conflicts.edit(row.clash, it.text)
                    }
                },
                modifier = Modifier.widthIn(min = 600.dp).onSizeChanged { onWidth(it.width) }
                    .semantics { contentDescription = "Result for conflict ${row.clash + 1}" },
                textStyle = TextStyles.diff.copy(color = colours.text),
                cursorBrush = SolidColor(colours.primary),
                visualTransformation = remember(view, colours) { CodeText(view.syntax, colours) },
                interactionSource = interactions,
            )
        }
    }
}

/** Colours code as it's typed, and shows tabs as wide as they are everywhere else. */
private class CodeText(private val syntax: Syntax?, private val colours: Colours) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val shown = StringBuilder()
        /** Where each character has ended up, and which one each place shown came from. */
        val places = IntArray(text.length + 1)
        val sources = ArrayList<Int>()
        var column = 0

        text.forEachIndexed { index, char ->
            places[index] = shown.length

            val width = if (char == '\t') TAB - column % TAB else 1

            repeat(width) {
                shown.append(if (char == '\t') ' ' else char)
                sources += index
            }
            column = if (char == '\n') 0 else column + width
        }
        places[text.length] = shown.length
        sources += text.length

        val coloured = buildAnnotatedString {
            var start = 0

            append(shown.toString())
            shown.lines().forEach { line ->
                addTokens(line, syntax, colours, start)
                start += line.length + 1
            }
        }

        return TransformedText(
            coloured,
            object : OffsetMapping {
                override fun originalToTransformed(offset: Int) = places[offset]
                override fun transformedToOriginal(offset: Int) = sources[offset]
            },
        )
    }

    private companion object {
        const val TAB = 4
    }
}
