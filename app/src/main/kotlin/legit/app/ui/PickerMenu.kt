package legit.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles

/** A list to choose from under a button, with a box to filter it. Enter chooses the first match and Escape closes it. */
@Composable
fun PickerMenu(
    hint: String,
    filter: String,
    onFilter: (String) -> Unit,
    onEnter: () -> Unit,
    onDismiss: () -> Unit,
    /** What to say when nothing is listed, or null when something is. */
    empty: String?,
    list: LazyListScope.() -> Unit,
    footer: @Composable () -> Unit = {},
) {
    val colours = LegitTheme.colours
    val scroll = rememberLazyListState()
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) { focus.requestFocus() }

    Popup(
        popupPositionProvider = remember { BelowAnchor(gap = 4) },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = colours.raised,
            contentColor = colours.text,
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.width(360.dp)) {
                TextBox(
                    value = filter,
                    onValueChange = onFilter,
                    hint = hint,
                    modifier = Modifier.padding(12.dp).fillMaxWidth().height(36.dp),
                    fieldModifier = Modifier.padding(horizontal = 14.dp).focusRequester(focus).onPreviewKeyEvent { event ->
                        when {
                            event.type != KeyEventType.KeyDown -> false
                            event.key == Key.Enter || event.key == Key.NumPadEnter -> {
                                onEnter()
                                true
                            }
                            event.key == Key.Escape -> {
                                onDismiss()
                                true
                            }
                            else -> false
                        }
                    },
                )
                Box(Modifier.heightIn(max = 420.dp)) {
                    LazyColumn(state = scroll, content = list)
                    // As tall as the list, rather than making a short one taller.
                    Box(Modifier.matchParentSize()) { ListScrollbar(scroll) }
                }
                if (empty != null) {
                    Text(
                        empty,
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = colours.dim,
                        style = TextStyles.body,
                    )
                }
                footer()
            }
        }
    }
}
