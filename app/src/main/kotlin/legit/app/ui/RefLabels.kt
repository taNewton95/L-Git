package legit.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import kotlinx.coroutines.delay
import legit.app.state.AppState
import legit.app.state.Label
import legit.app.theme.Icons
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles

/**
 * The first branch or tag at a commit, with a count of any others. Hovering lists them all over the top, or shows the whole
 * name when there's only one and it's cut short. Double-clicking a branch switches to it.
 */
@Composable
fun RefLabels(
    state: AppState,
    /** The commit they're beside. */
    commit: String,
    labels: List<Label>,
    colour: Color,
    background: Color,
    modifier: Modifier = Modifier,
    /** For the list, which covers the labels and so has to notice the pointer in their place. */
    listModifier: Modifier = Modifier,
) {
    val edge = lerp(LegitTheme.colours.text, colour, 0.78f)
    val first = labels.first()
    val hasMore = labels.size > 1
    val shape = if (hasMore) RoundedCornerShape(topStart = 5.dp, bottomStart = 5.dp) else RoundedCornerShape(5.dp)
    val here = remember { MutableInteractionSource() }
    val list = remember { MutableInteractionSource() }
    val isOverHere by here.collectIsHoveredAsState()
    val isOverList by list.collectIsHoveredAsState()
    var isOpen by remember { mutableStateOf(false) }
    var isMenuOpen by remember { mutableStateOf(false) }
    var isCut by remember { mutableStateOf(false) }
    var width by remember { mutableStateOf(0) }
    val isWanted = isOverHere || isOverList || isMenuOpen
    // Kept here because the list can open over the label between one click and the next.
    val clicks = remember { DoubleClicks() }

    @Composable
    fun switching(label: Label) = Modifier.onDoubleClick(clicks, label) {
        state.view?.ref(label, commit)?.takeIf { it.isBranch }?.let {
            isOpen = false
            state.branches.switchTo(it)
        }
    }

    // The waits are so that passing over the labels doesn't make it flicker.
    LaunchedEffect(isWanted) {
        delay(if (isWanted) 120 else 180)
        isOpen = isWanted
    }

    Box(modifier.hoverable(here).onSizeChanged { width = it.width }) {
        // They overlap by the width of their border, so there's a single line between them.
        Row(horizontalArrangement = Arrangement.spacedBy((-1).dp), verticalAlignment = Alignment.CenterVertically) {
            MenuArea(menuFor(state, first, commit), Modifier.weight(1f, fill = false)) {
                RefLabel(first, colour, background, edge, shape, switching(first)) {
                    Text(
                        first.name,
                        it,
                        color = nameColour(first),
                        fontWeight = nameWeight(first),
                        style = TextStyles.small,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { layout -> isCut = layout.hasVisualOverflow },
                    )
                }
            }
            if (hasMore) MoreLabels(labels.size - 1, colour, background, edge)
        }

        if (isOpen && (hasMore || isCut)) {
            val density = LocalDensity.current

            Popup(popupPositionProvider = remember(density) { with(density) { OverAnchor(ListPadding.roundToPx(), 8.dp.roundToPx()) } }) {
                LabelList(
                    state, commit, labels, colour, edge,
                    listModifier.hoverable(list).widthIn(min = with(density) { width.toDp() } + ListPadding * 2, max = 520.dp),
                    switching = { switching(it) },
                    onMenu = { isMenuOpen = it },
                )
            }
        }
    }
}

private val ListPadding = 4.dp

/** The last click on any of the labels at a commit. */
private class DoubleClicks {
    private var last: Pair<Label, Long>? = null

    /** Whether a click on [label] is the second of two. */
    fun add(label: Label, time: Long, within: Long): Boolean {
        val isSecond = last?.let { (clicked, at) -> clicked == label && time - at < within } == true

        last = if (isSecond) null else label to time
        return isSecond
    }
}

/** Notices double clicks without using them up, so each click still selects the commit, straight away. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Modifier.onDoubleClick(clicks: DoubleClicks, label: Label, action: () -> Unit): Modifier {
    val within = LocalViewConfiguration.current.doubleTapTimeoutMillis

    return onPointerEvent(PointerEventType.Release) { event ->
        val isClick = event.button == PointerButton.Primary && !event.keyboardModifiers.isShiftPressed

        if (isClick && clicks.add(label, event.changes.first().uptimeMillis, within)) action()
    }
}

private fun menuFor(state: AppState, label: Label, commit: String): (@Composable MenuScope.() -> Unit)? =
    state.view?.ref(label, commit)?.let { { RefMenu(state, it) } }

@Composable
private fun nameColour(label: Label): Color = if (label.isCurrent) LegitTheme.colours.onGraph else LegitTheme.colours.text

private fun nameWeight(label: Label): FontWeight = if (label.isCurrent) FontWeight.Bold else FontWeight.Medium

@Composable
private fun RefLabel(
    label: Label,
    colour: Color,
    background: Color,
    edge: Color,
    shape: Shape,
    modifier: Modifier = Modifier,
    edgeWidth: Dp = 1.dp,
    name: @Composable (Modifier) -> Unit,
) {
    val fill = if (label.isCurrent) colour else colour.copy(alpha = 0.2f).compositeOver(background)

    Row(
        modifier.height(22.dp).clip(shape).background(fill).border(edgeWidth, edge, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.fillMaxHeight().background(colour).padding(start = 5.dp, end = if (label.isCurrent) 0.dp else 5.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            iconsOf(label).forEach { Icon(it, null, Modifier.size(14.dp), tint = LegitTheme.colours.onGraph) }
        }
        name(Modifier.weight(1f, fill = false).padding(start = 7.dp, end = 8.dp))
    }
}

private fun iconsOf(label: Label): List<ImageVector> = listOfNotNull(
    Icons.Computer.takeIf { label.isLocal },
    Icons.Cloud.takeIf { label.isRemote },
    Icons.Tag.takeIf { label.isTag },
)

/** How many labels there are besides the one that's shown. */
@Composable
private fun MoreLabels(count: Int, colour: Color, background: Color, edge: Color) {
    val shape = RoundedCornerShape(topEnd = 5.dp, bottomEnd = 5.dp)

    Box(
        Modifier.height(22.dp).clip(shape).background(colour.copy(alpha = 0.32f).compositeOver(background))
            .border(1.dp, edge, shape).padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "+$count",
            color = LegitTheme.colours.text,
            style = TextStyles.caption,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** Every label at a commit, one under another. Each works as it does in the graph. */
@Composable
private fun LabelList(
    state: AppState,
    commit: String,
    labels: List<Label>,
    colour: Color,
    edge: Color,
    modifier: Modifier,
    /** Makes double-clicking a label switch to it. */
    switching: @Composable (Label) -> Modifier,
    onMenu: (Boolean) -> Unit,
) {
    val background = LegitTheme.colours.raised

    Surface(modifier, shape = RoundedCornerShape(8.dp), color = background, shadowElevation = 6.dp) {
        Column(
            Modifier.width(IntrinsicSize.Max).heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(ListPadding),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            labels.forEach { label ->
                val interactions = remember { MutableInteractionSource() }
                val isHovered by interactions.collectIsHoveredAsState()
                val menu = menuFor(state, label, commit)

                MenuArea(
                    menu = menu?.let {
                        {
                            // The menu belongs to the list, so it would go as well if the list closed.
                            DisposableEffect(Unit) {
                                onMenu(true)
                                onDispose { onMenu(false) }
                            }
                            it()
                        }
                    },
                ) {
                    RefLabel(
                        label, colour, background, if (isHovered) colour else edge, RoundedCornerShape(5.dp),
                        Modifier.fillMaxWidth().then(switching(label)).hoverable(interactions).pointerHoverIcon(PointerIcon.Hand)
                            .clickable(interactionSource = null, indication = null) { state.select(commit) },
                        edgeWidth = if (isHovered) 2.dp else 1.dp,
                    ) {
                        LineText(label.name, it, TextStyles.small, nameColour(label), nameWeight(label))
                    }
                }
            }
        }
    }
}

/** Puts a popup over its anchor, sticking out by [padding] and growing to the left, but [margin] inside the window. */
private class OverAnchor(private val padding: Int, private val margin: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ) = IntOffset(
        x = maxOf(margin, anchorBounds.right + padding - popupContentSize.width),
        y = maxOf(margin, minOf(anchorBounds.top - padding, windowSize.height - popupContentSize.height - margin)),
    )
}

/** Puts a popup under its anchor, or above it when there's no room, and keeps it inside the window. */
internal class BelowAnchor(private val gap: Int, private val isAbove: Boolean = false) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val below = anchorBounds.bottom + gap
        val above = anchorBounds.top - gap - popupContentSize.height

        return IntOffset(
            x = anchorBounds.left.coerceIn(0, maxOf(0, windowSize.width - popupContentSize.width)),
            y = when {
                isAbove && above >= 0 -> above
                below + popupContentSize.height <= windowSize.height || above < 0 -> below
                else -> above
            },
        )
    }
}
