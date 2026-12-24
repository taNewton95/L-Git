package legit.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles
import legit.core.git.FileStatus
import legit.app.theme.Icons as AppIcons

/** One line of text. If it doesn't fit it's cut short, and hovering shows all of it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LineText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyles.body,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
) {
    var isCut by remember { mutableStateOf(false) }

    TooltipArea(
        tooltip = { if (isCut) Tip(text) },
        modifier = modifier,
        tooltipPlacement = TooltipPlacement.CursorPoint(offset = DpOffset(0.dp, 18.dp)),
    ) {
        Text(
            text = text,
            color = color,
            fontWeight = fontWeight,
            style = style,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { isCut = it.hasVisualOverflow },
        )
    }
}

@Composable
fun Tip(text: String) {
    val colours = LegitTheme.colours

    // It opens in a layer of its own, which a selection in the text it's about can't reach into.
    DisableSelection {
        Surface(shape = RoundedCornerShape(4.dp), color = colours.inverse, contentColor = colours.onInverse) {
            Text(text, Modifier.widthIn(max = 520.dp).padding(horizontal = 9.dp, vertical = 5.dp), style = TextStyles.small)
        }
    }
}

/** A round button with only an icon, named when hovered. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun IconAction(
    icon: ImageVector,
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
    iconSize: Dp = 18.dp,
    enabled: Boolean = true,
    tint: Color = LegitTheme.colours.dim,
    onClick: () -> Unit,
) {
    TooltipArea(tooltip = { Tip(name) }, modifier = modifier) {
        Box(
            Modifier.size(size).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = name },
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(iconSize), tint = if (enabled) tint else tint.copy(alpha = 0.38f))
        }
    }
}

enum class ActionStyle { Plain, Tonal, Filled }

/** A button small enough for a header. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SmallAction(
    text: String,
    style: ActionStyle = ActionStyle.Plain,
    enabled: Boolean = true,
    hint: String? = null,
    onClick: () -> Unit,
) {
    val colours = LegitTheme.colours
    val (background, colour) = when (style) {
        ActionStyle.Plain -> Color.Transparent to colours.primary
        ActionStyle.Tonal -> colours.tonal to colours.onTonal
        ActionStyle.Filled -> colours.primary to colours.onPrimary
    }

    TooltipArea(tooltip = { if (hint != null) Tip(hint) }) {
        Box(
            Modifier.height(if (style == ActionStyle.Plain) 28.dp else 32.dp).clip(CircleShape)
                .background(if (enabled || style == ActionStyle.Plain) background else colours.outline.copy(alpha = 0.18f))
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = if (style == ActionStyle.Plain) 10.dp else 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text,
                color = if (enabled) colour else colours.dim.copy(alpha = 0.55f),
                style = TextStyles.body,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

/** A single-line text box, outlined unless a [background] is given. */
@Composable
fun TextBox(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    background: Color? = null,
    leading: @Composable RowScope.() -> Unit = {},
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val colours = LegitTheme.colours
    val shape = CircleShape
    val interactions = remember { MutableInteractionSource() }
    val isFocused by interactions.collectIsFocusedAsState()

    Row(
        modifier.clip(shape)
            .then(if (background != null) Modifier.background(background) else Modifier)
            .then(
                when {
                    isFocused -> Modifier.border(2.dp, colours.primary, shape)
                    background == null -> Modifier.border(1.dp, colours.outline, shape)
                    else -> Modifier
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = fieldModifier.weight(1f).semantics { contentDescription = hint },
            singleLine = true,
            textStyle = TextStyles.body.copy(color = colours.text),
            cursorBrush = SolidColor(colours.primary),
            interactionSource = interactions,
            decorationBox = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(hint, color = colours.dim, style = TextStyles.body, maxLines = 1)
                    field()
                }
            },
        )
        trailing()
    }
}

/** What happened to a file, as a symbol on a solid colour. */
@Composable
fun StatusBadge(status: FileStatus, modifier: Modifier = Modifier) {
    val colours = LegitTheme.colours
    val (icon, colour) = when (status) {
        FileStatus.Added -> AppIcons.Added to colours.statusAdded
        FileStatus.Deleted -> AppIcons.Deleted to colours.statusDeleted
        FileStatus.Changed -> AppIcons.Changed to colours.statusChanged
        FileStatus.Renamed -> AppIcons.Renamed to colours.statusRenamed
        FileStatus.Conflicted -> AppIcons.Conflicted to colours.statusDeleted
    }

    Badge(icon, colour, status.name, modifier)
}

@Composable
fun Badge(icon: ImageVector, colour: Color, name: String, modifier: Modifier = Modifier) {
    Box(
        modifier.size(18.dp).background(colour, RoundedCornerShape(4.dp)).semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(14.dp), tint = LegitTheme.colours.onStatus)
    }
}

/** A small rounded label, for a count. They're all the same height, and wide enough that single digits line up. */
@Composable
fun Pill(colour: Color, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.height(18.dp).widthIn(min = 24.dp).background(colour, CircleShape).padding(horizontal = 7.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
fun PillText(text: String, colour: Color) =
    Text(text, color = colour, style = TextStyles.caption, fontWeight = FontWeight.Medium, maxLines = 1)

@Composable
fun BoxScope.ListScrollbar(state: LazyListState) {
    val colours = LegitTheme.colours

    VerticalScrollbar(
        adapter = rememberScrollbarAdapter(state),
        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 2.dp),
        style = defaultScrollbarStyle().copy(
            unhoverColor = colours.outline.copy(alpha = 0.45f),
            hoverColor = colours.outline,
        ),
    )
}
