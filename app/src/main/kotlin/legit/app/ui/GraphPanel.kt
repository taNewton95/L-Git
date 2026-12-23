package legit.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import legit.app.state.AppState
import legit.app.state.HistoryRow
import kotlinx.coroutines.delay
import legit.app.state.Label
import legit.app.state.LabelMove
import legit.app.state.RepositoryView
import legit.app.state.findLabelMoves
import legit.app.state.without
import legit.app.theme.LegitTheme
import legit.app.theme.LocalReducedMotion
import legit.app.theme.TextStyles
import legit.core.git.FileStatus
import legit.core.graph.GraphRow
import legit.core.graph.Level
import legit.core.graph.Trace
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val RowHeight = 30.dp
private val LaneWidth = 16.dp
private val GraphStart = 12.dp

/** Where the graph is scrolled to and how wide its columns are, kept while a file is shown in its place. */
class GraphState(laneCount: Int) {
    val list = LazyListState()

    var labelsWidth by mutableStateOf(200.dp)
    var graphWidth by mutableStateOf((GraphStart * 2 + LaneWidth * (laneCount - 1)).coerceIn(72.dp, 124.dp))

    /** The last [AppState.reveal] that was acted on. */
    var revealed = 0

    /** What was shown last, to see which labels have moved since. */
    var shown: RepositoryView? = null
    var moves by mutableStateOf(emptyList<LabelMove>())
    /** The commit each of those rows had. */
    var goingTo = emptyMap<Int, String>()
    val slide = Animatable(0f)
    /** The rows that labels have just arrived at. */
    var arrived by mutableStateOf(emptySet<Int>())
    val pop = Animatable(1f)

    /** The line under the pointer, and the row that says so. */
    var hovered by mutableStateOf<Pair<String, Int>?>(null)
        private set
    /** The line that's picked out. It's kept while it fades back. */
    var trace by mutableStateOf<Trace?>(null)
    val traced = Animatable(0f)

    /** Moving between rows can say the new one was entered before the old one was left, so a row only clears its own. */
    fun hover(row: String, line: Int?) {
        if (line != null) hovered = row to line else if (hovered?.first == row) hovered = null
    }
}

/** The commit graph, with any uncommitted changes at the top. */
@Composable
fun GraphPanel(state: AppState, view: RepositoryView, graph: GraphState) {
    val list = graph.list
    val focus = remember { FocusRequester() }
    val matches = remember(state.matches) { state.matches?.toSet() }
    val run = remember(state.run) { state.run.map { it.hash }.toSet() }

    // The list holds its place when rows are added above it, which would hide a new row at the very top.
    remember(view) {
        if (Snapshot.withoutReadObservation { !list.canScrollBackward }) list.requestScrollToItem(0)
    }

    LaunchedEffect(state.repository) { focus.requestFocus() }

    Trace(view, graph)
    MoveLabels(view, graph)

    LaunchedEffect(state.reveal) {
        if (state.reveal == graph.revealed) return@LaunchedEffect

        graph.revealed = state.reveal

        val index = view.indexOf(state.selected) ?: return@LaunchedEffect
        val visible = list.layoutInfo.visibleItemsInfo
        val end = list.layoutInfo.viewportEndOffset
        val isShown = visible.any { it.index == index && it.offset >= 0 && it.offset + it.size <= end }

        if (!isShown) list.scrollToItem(max(0, index - visible.size / 2))
    }

    BoxWithConstraints {
        // The least useful columns go first when there isn't room.
        val showHash = maxWidth > 860.dp
        val showAuthor = maxWidth > 680.dp

        Column {
            Header(graph, showAuthor, showHash)
            HorizontalDivider(color = LegitTheme.colours.line)

            Box(
                Modifier.weight(1f).focusRequester(focus).onKeyEvent { event ->
                    val page = max(1, list.layoutInfo.visibleItemsInfo.size - 2)
                    val step = when (event.key) {
                        Key.DirectionUp -> -1
                        Key.DirectionDown -> 1
                        Key.PageUp -> -page
                        Key.PageDown -> page
                        Key.MoveHome -> -view.rows.size
                        Key.MoveEnd -> view.rows.size
                        else -> return@onKeyEvent false
                    }

                    if (event.type == KeyEventType.KeyDown) state.move(step)
                    true
                }.focusable(),
            ) {
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    itemsIndexed(view.rows, key = { _, row -> row.id }) { index, row ->
                        HistoryRowItem(
                            state = state,
                            row = row,
                            graph = view.graph.rows[index],
                            labels = view.labels[row.id].orEmpty().without(graph.moves, index),
                            index = index,
                            view = view,
                            columns = graph,
                            showAuthor = showAuthor,
                            showHash = showHash,
                            isSelected = row.id == state.selected || row.id in run,
                            isFaded = matches != null && index !in matches,
                            onClick = { isShifted ->
                                focus.requestFocus()
                                if (isShifted) state.selectTo(row.id) else state.select(row.id)
                            },
                        )
                    }
                }
                MovingLabels(state, view, graph)
                ListScrollbar(list)

                if (view.rows.isEmpty()) {
                    Text(
                        "No commits yet",
                        Modifier.align(Alignment.Center),
                        color = LegitTheme.colours.dim,
                        style = TextStyles.body,
                    )
                }
            }
        }
    }
}

/** Picks out the line under the pointer. The waits are so that passing over the graph doesn't make it flicker. */
@Composable
private fun Trace(view: RepositoryView, graph: GraphState) {
    val isReduced = LocalReducedMotion.current
    val line = graph.hovered?.second

    // Lines are numbered afresh in every view.
    LaunchedEffect(view) {
        graph.trace = null
        graph.traced.snapTo(0f)
    }

    LaunchedEffect(view, line) {
        val isTracing = graph.trace != null && graph.traced.targetValue == 1f

        delay(if (line == null) 140 else if (isTracing) 40 else 110)
        if (line != null) graph.trace = view.graph.trace(line)

        val target = if (line != null) 1f else 0f

        if (isReduced) graph.traced.snapTo(target) else graph.traced.animateTo(target, tween(160))
        if (line == null) graph.trace = null
    }
}

/** Notices labels that have moved since the last view, and slides them there. */
@Composable
private fun MoveLabels(view: RepositoryView, graph: GraphState) {
    val isReduced = LocalReducedMotion.current

    // Worked out before anything's drawn, so a label is never seen at its new place first.
    remember(view) {
        val moves = graph.shown?.takeIf { it !== view && !isReduced }?.let { findLabelMoves(it, view) }.orEmpty()

        graph.shown = view
        // Reading everything again part way through leaves labels to finish, if they're still going to the same place.
        if (moves.isNotEmpty() || graph.moves.any { move -> view.rows.getOrNull(move.to)?.id != graph.goingTo[move.to] }) {
            graph.moves = moves
            graph.goingTo = moves.associate { it.to to view.rows[it.to].id }
        }
    }

    LaunchedEffect(graph.moves) {
        val moves = graph.moves.ifEmpty { return@LaunchedEffect }
        val furthest = moves.maxOf { abs(it.from - it.to) }

        graph.slide.snapTo(0f)
        graph.slide.animateTo(1f, tween((210 + 30 * furthest).coerceAtMost(460), easing = FastOutSlowInEasing))
        graph.arrived = moves.map { it.to }.toSet()
        graph.moves = emptyList()
    }

    LaunchedEffect(graph.arrived) {
        if (graph.arrived.isEmpty()) return@LaunchedEffect

        graph.pop.animateTo(1.07f, tween(80))
        graph.pop.animateTo(1f, tween(120))
        graph.arrived = emptySet()
    }
}

/** The labels on their way from one commit to another, over the top of the graph. */
@Composable
private fun MovingLabels(state: AppState, view: RepositoryView, graph: GraphState) {
    val height = with(LocalDensity.current) { RowHeight.toPx() }

    if (graph.moves.isEmpty()) return

    Box(Modifier.fillMaxSize().clipToBounds()) {
        graph.moves.forEach { move ->
            val row = view.graph.rows.getOrNull(move.to) ?: return@forEach

            Box(
                Modifier.height(RowHeight).width(graph.labelsWidth).graphicsLayer {
                    val at = move.from + (move.to - move.from) * graph.slide.value

                    translationY = (at - graph.list.firstVisibleItemIndex) * height - graph.list.firstVisibleItemScrollOffset
                },
            ) {
                LabelCell(state, view.rows[move.to].id, listOf(move.label), LegitTheme.colours.graph[row.colour], LegitTheme.colours.panel)
            }
        }
    }
}

/** The labels beside a commit, joined to the graph by a line. */
@Composable
private fun LabelCell(
    state: AppState,
    commit: String,
    labels: List<Label>,
    colour: Color,
    background: Color,
    modifier: Modifier = Modifier,
    listModifier: Modifier = Modifier,
) {
    Row(
        Modifier.fillMaxSize().padding(start = 12.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (labels.isNotEmpty()) {
            RefLabels(state, commit, labels, colour, background, modifier.weight(1f, fill = false), listModifier)
            Spacer(Modifier.width(10.dp).height(2.dp).background(colour.copy(alpha = 0.55f)))
        }
    }
}

@Composable
private fun Header(columns: GraphState, showAuthor: Boolean, showHash: Boolean) {
    @Composable
    fun Title(text: String, modifier: Modifier) {
        Text(text, modifier, color = LegitTheme.colours.dim, style = TextStyles.small, fontWeight = FontWeight.Medium)
    }

    Row(Modifier.height(36.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(columns.labelsWidth), verticalAlignment = Alignment.CenterVertically) {
            Title("Branch / tag", Modifier.weight(1f).padding(start = 16.dp))
            Grip { columns.labelsWidth = (columns.labelsWidth + it).coerceIn(90.dp, 420.dp) }
        }
        Row(Modifier.width(columns.graphWidth), verticalAlignment = Alignment.CenterVertically) {
            Title("Graph", Modifier.weight(1f).padding(start = 8.dp))
            Grip { columns.graphWidth = (columns.graphWidth + it).coerceIn(60.dp, 600.dp) }
        }
        Title("Message", Modifier.weight(1f).padding(horizontal = 8.dp))
        if (showAuthor) Title("Author", Modifier.width(AuthorWidth).padding(horizontal = 8.dp))
        Title("Date", Modifier.width(DateWidth).padding(horizontal = 8.dp))
        if (showHash) Title("Commit", Modifier.width(HashWidth).padding(horizontal = 8.dp))
    }
}

private val AuthorWidth = 140.dp
private val DateWidth = 104.dp
private val HashWidth = 88.dp

/** Dragging this changes the width of the column to its left. */
@Composable
private fun Grip(onDrag: (Dp) -> Unit) {
    val density = LocalDensity.current
    val interactions = remember { MutableInteractionSource() }
    val isHovered by interactions.collectIsHoveredAsState()
    val colours = LegitTheme.colours

    Box(
        Modifier.width(9.dp).height(24.dp).hoverable(interactions)
            .pointerHoverIcon(PointerIcon(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.E_RESIZE_CURSOR)))
            .pointerInput(density) {
                detectHorizontalDragGestures { change, amount ->
                    change.consume()
                    onDrag(with(density) { amount.toDp() })
                }
            },
        contentAlignment = Alignment.CenterEnd,
    ) {
        Box(Modifier.width(2.dp).height(20.dp).background(if (isHovered) colours.primary else colours.line))
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun HistoryRowItem(
    state: AppState,
    row: HistoryRow,
    index: Int,
    graph: GraphRow,
    labels: List<Label>,
    view: RepositoryView,
    columns: GraphState,
    showAuthor: Boolean,
    showHash: Boolean,
    isSelected: Boolean,
    isFaded: Boolean,
    onClick: (isShifted: Boolean) -> Unit,
) {
    val colours = LegitTheme.colours
    val isInRun = isSelected && state.run.isNotEmpty()
    // Kept from when the mouse was pressed, as a click doesn't say.
    var isShifted by remember { mutableStateOf(false) }
    val background = if (isSelected) colours.selected else colours.panel
    val commit = row.commit
    // Read only while drawing, so tracing doesn't lay every row out again on each frame.
    val fade = Modifier.graphicsLayer {
        val trace = columns.trace

        alpha = if (trace == null || graph in trace) 1f else 1f - 0.66f * columns.traced.value
    }

    DisposableEffect(row.id) { onDispose { columns.hover(row.id, null) } }

    MenuArea(
        menu = {
            when {
                commit == null -> UncommittedMenu(state)
                commit.isStash -> StashMenu(state, commit)
                isInRun -> RunMenu(state)
                else -> CommitMenu(state, commit)
            }
        },
        onOpen = { if (!isInRun) onClick(false) },
    ) {
        Row(
            Modifier.fillMaxWidth().height(RowHeight).background(background).semantics { selected = isSelected }
                .onPointerEvent(PointerEventType.Press) { isShifted = it.keyboardModifiers.isShiftPressed }
                .clickable {
                    onClick(isShifted)
                    isShifted = false
                }
                .padding(end = 12.dp).alpha(if (isFaded) 0.32f else 1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val hover = Modifier.onPointerEvent(PointerEventType.Enter) { columns.hover(row.id, graph.line) }
                .onPointerEvent(PointerEventType.Exit) { columns.hover(row.id, null) }

            Box(Modifier.width(columns.labelsWidth).then(fade)) {
                LabelCell(
                    state, row.id, labels, colours.graph[graph.colour], background,
                    hover.graphicsLayer {
                        if (index in columns.arrived) {
                            scaleX = columns.pop.value
                            scaleY = columns.pop.value
                        }
                    },
                    listModifier = hover,
                )
            }

            GraphCell(row, index, graph, columns, labels.isNotEmpty(), background, Modifier.width(columns.graphWidth).fillMaxHeight())

            Row(Modifier.weight(1f).then(fade), verticalAlignment = Alignment.CenterVertically) {
                if (commit == null) {
                    UncommittedText(view, Modifier.weight(1f).padding(horizontal = 8.dp))
                } else {
                    MessageText(
                        state.gitHub,
                        commit.stashedOn?.let { "Stash on $it" } ?: commit.subject,
                        Modifier.weight(1f).padding(horizontal = 8.dp),
                        color = if (commit.isMerge || commit.isStash) colours.dim else colours.text,
                        isOneLine = true,
                    )
                    if (showAuthor) LineText(commit.author, Modifier.width(AuthorWidth).padding(horizontal = 8.dp))
                    LineText(shortDate(commit.time), Modifier.width(DateWidth).padding(horizontal = 8.dp), color = colours.dim)
                    if (showHash) {
                        Text(
                            commit.shortHash,
                            Modifier.width(HashWidth).padding(horizontal = 8.dp),
                            color = colours.dim,
                            style = TextStyles.code,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** What's uncommitted, in place of a message. The least useful parts go first when there isn't room. */
@Composable
private fun UncommittedText(view: RepositoryView, modifier: Modifier) {
    val colours = LegitTheme.colours

    BoxWithConstraints(modifier) {
        val showStaged = maxWidth > 460.dp

        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            // The counts are left out when they'd need a second line.
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
                maxLines = 1,
            ) {
                LineText("Uncommitted changes")
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatusOrder.forEach { status ->
                        view.uncommitted[status]?.let { count ->
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                                StatusBadge(status)
                                Text("$count", color = colours.dim, style = TextStyles.body, maxLines = 1)
                            }
                        }
                    }
                }
            }
            if (showStaged) {
                Text(
                    "${view.snapshot.workingTree.staged.size} of ${view.uncommitted.values.sum()} staged",
                    color = colours.dim,
                    style = TextStyles.body,
                    maxLines = 1,
                )
            }
        }
    }
}

private val StatusOrder =
    listOf(FileStatus.Conflicted, FileStatus.Added, FileStatus.Changed, FileStatus.Renamed, FileStatus.Deleted)

/** The lines passing through a row, and its dot: hollow for a merge, square for a stash, dashed when uncommitted. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun GraphCell(
    row: HistoryRow,
    index: Int,
    graph: GraphRow,
    columns: GraphState,
    hasLabel: Boolean,
    background: Color,
    modifier: Modifier,
) {
    val palette = LegitTheme.colours.graph

    fun AwaitPointerEventScope.follow(event: PointerEvent) {
        columns.hover(row.id, lineAt(graph, event.changes.first().position))
    }

    Canvas(
        modifier.clipToBounds().onPointerEvent(PointerEventType.Enter) { follow(it) }
            .onPointerEvent(PointerEventType.Move) { follow(it) }
            .onPointerEvent(PointerEventType.Exit) { columns.hover(row.id, null) },
    ) {
        val lane = LaneWidth.toPx()
        val trace = columns.trace
        val amount = if (trace == null) 0f else columns.traced.value

        fun faded(colour: Color) = colour.copy(alpha = 1f - 0.84f * amount).compositeOver(background)

        val colour = palette[graph.colour].let { if (trace == null || graph in trace) it else faded(it) }
        val dot = Offset(GraphStart.toPx() + graph.lane * lane, size.height / 2)

        if (hasLabel) drawLine(colour.copy(alpha = 0.55f), Offset(0f, dot.y), dot, strokeWidth = 2.dp.toPx())

        // The one that's picked out goes over the others.
        val segments = if (trace == null) graph.segments else graph.segments.sortedBy { trace.contains(it, index) }

        segments.forEach { segment ->
            val isTraced = trace?.contains(segment, index) == true

            drawPath(
                path = linePath(
                    from = Offset(GraphStart.toPx() + segment.fromLane * lane, heightOf(segment.from)),
                    to = Offset(GraphStart.toPx() + segment.toLane * lane, heightOf(segment.to)),
                    leavesDot = segment.from == Level.Dot,
                    radius = 8.dp.toPx(),
                ),
                color = palette[segment.colour].let { if (trace == null || isTraced) it else faded(it) },
                style = Stroke(
                    width = (if (isTraced) 2.4f + 0.8f * amount else 2.4f).dp.toPx(),
                    pathEffect = if (segment.isDashed) dashes(3f, 2f) else null,
                ),
            )
        }

        val commit = row.commit

        when {
            commit == null -> ring(colour, background, dot, radius = 5f, width = 1.6f, dashes(2.5f, 2f))
            commit.isStash -> {
                val side = 9.dp.toPx()
                val corner = Offset(dot.x - side / 2, dot.y - side / 2)
                val round = CornerRadius(2.dp.toPx())

                drawRoundRect(background, corner, Size(side, side), round, Fill)
                drawRoundRect(colour, corner, Size(side, side), round, Stroke(1.6.dp.toPx()))
            }
            commit.isMerge -> ring(colour, background, dot, radius = 4f, width = 2.2f)
            else -> drawCircle(colour, 5.dp.toPx(), dot)
        }
    }
}

/** Finds the line at a place within a row, allowing for a pointer that's a little off it. */
private fun Density.lineAt(graph: GraphRow, at: Offset): Int? {
    val near = 6.dp.toPx()
    val middle = RowHeight.toPx() / 2

    fun x(lane: Int) = (GraphStart + LaneWidth * lane).toPx()

    if (abs(at.x - x(graph.lane)) <= near && abs(at.y - middle) <= near) return graph.line

    return graph.segments.find { segment ->
        // The sideways part is always level with the dot, and the rest is above or below it.
        val upright = if (segment.from == Level.Dot) segment.toLane else segment.fromLane
        val heights = (if (segment.from == Level.Top) 0f else middle)..(if (segment.to == Level.Bottom) middle * 2 else middle)
        val across = minOf(x(segment.fromLane), x(segment.toLane))..maxOf(x(segment.fromLane), x(segment.toLane))

        (abs(at.x - x(upright)) <= near && at.y in heights) ||
            (segment.fromLane != segment.toLane && abs(at.y - middle) <= near && at.x in across)
    }?.line
}

private fun DrawScope.heightOf(level: Level): Float = when (level) {
    Level.Top -> 0f
    Level.Dot -> size.height / 2
    Level.Bottom -> size.height
}

private fun DrawScope.dashes(on: Float, off: Float) =
    PathEffect.dashPathEffect(floatArrayOf(on.dp.toPx(), off.dp.toPx()))

private fun DrawScope.ring(
    colour: Color,
    background: Color,
    centre: Offset,
    radius: Float,
    width: Float,
    effect: PathEffect? = null,
) {
    drawCircle(background, radius.dp.toPx(), centre)
    drawCircle(colour, radius.dp.toPx(), centre, style = Stroke(width.dp.toPx(), pathEffect = effect))
}

/** A straight drop, or a sideways run with one rounded corner. The run is always level with the dot. */
private fun linePath(from: Offset, to: Offset, leavesDot: Boolean, radius: Float) = Path().apply {
    val side = if (to.x > from.x) radius else -radius
    val bend = min(radius, to.y - from.y)

    moveTo(from.x, from.y)

    when {
        from.x == to.x -> lineTo(to.x, to.y)
        leavesDot -> {
            lineTo(to.x - side, from.y)
            quadraticTo(to.x, from.y, to.x, from.y + bend)
            lineTo(to.x, to.y)
        }
        else -> {
            lineTo(from.x, to.y - bend)
            quadraticTo(from.x, to.y, from.x + side, to.y)
            lineTo(to.x, to.y)
        }
    }
}
