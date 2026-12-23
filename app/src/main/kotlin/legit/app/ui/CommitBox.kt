package legit.app.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import legit.app.state.AppState
import legit.app.state.Draft
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles
import legit.core.github.Issue
import legit.core.github.findMentionStart
import legit.core.github.issueOfBranch

/** The message for the next commit, and a button that says what it will hold. */
@Composable
fun CommitBox(state: AppState) {
    val snapshot = state.view?.snapshot ?: return
    val branch = snapshot.head.branch

    Column(
        Modifier.padding(12.dp).onCtrlEnter { state.commit() },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MessageFields(state, state.draft, descriptionHeight = 84.dp) { change -> state.draft = change(state.draft) }

        if (branch == null) {
            Text(
                "You aren't on a branch, so this commit would be easy to lose.",
                color = LegitTheme.colours.dim,
                style = TextStyles.small,
            )
        }

        Button(onClick = { state.commit() }, Modifier.fillMaxWidth().height(40.dp), enabled = state.canCommit) {
            val count = snapshot.workingTree.staged.size
            val files = when (count) {
                0 -> ""
                1 -> " 1 file"
                else -> " $count files"
            }

            LineText(
                if (state.isCommitting) "Committing…" else "Commit$files${branch?.let { " to $it" }.orEmpty()}",
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

/** Runs [action] on Ctrl and Enter, as Enter alone starts a new line. */
internal fun Modifier.onCtrlEnter(action: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    val isEnter = event.key == Key.Enter || event.key == Key.NumPadEnter

    if (isEnter && (event.isCtrlPressed || event.isMetaPressed)) {
        if (event.type == KeyEventType.KeyDown) action()
        true
    } else {
        false
    }
}

/** Both parts of a commit message. [onChange] is given what to change, as both can change before they're next drawn. */
@Composable
internal fun MessageFields(state: AppState, draft: Draft, descriptionHeight: Dp, onChange: ((Draft) -> Draft) -> Unit) {
    Field(state, draft.summary, "Summary", isSingleLine = true, Modifier.height(48.dp)) { text ->
        onChange { it.copy(summary = text) }
    }
    Field(state, draft.description, "Description", isSingleLine = false, Modifier.height(descriptionHeight)) { text ->
        onChange { it.copy(description = text) }
    }
}

/**
 * A text box with its name on its outline, as Material has them but short enough to fit here. Typing `#` in one lists the
 * issues to link to, when there are any to list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Field(
    state: AppState,
    text: String,
    name: String,
    isSingleLine: Boolean,
    modifier: Modifier,
    onChange: (String) -> Unit,
) {
    val colours = LegitTheme.colours
    val gitHub = state.gitHub
    val interactions = remember { MutableInteractionSource() }
    val isFocused by interactions.collectIsFocusedAsState()
    var field by remember { mutableStateOf(TextFieldValue(text)) }

    // Something other than typing changed it, such as committing.
    if (field.text != text) field = TextFieldValue(text, TextRange(text.length))

    val home = gitHub.name?.takeIf { gitHub.isAvailable && isFocused && field.selection.collapsed }
    val start = home?.let { findMentionStart(field.text.take(field.selection.start), it) }
    val branchIssue = state.view?.snapshot?.head?.branch?.let { issueOfBranch(it) }?.takeIf { start?.repository == home }
    val issues = start?.let { suggestIssues(gitHub.issuesOf(it.repository), it.query, branchIssue) }.orEmpty()
    // A whole number that isn't on the list may well be a closed issue, so nothing takes its place unless it's chosen.
    val isOther = start != null && start.query.toIntOrNull()?.let { number -> issues.none { it.number == number } } == true
    var moved by remember(start) { mutableStateOf<Int?>(null) }
    // There may be fewer of them once they've been read again.
    val index = moved?.takeIf { issues.isNotEmpty() }?.coerceIn(issues.indices) ?: if (isOther) -1 else 0
    /** The `#` whose list was closed, which stays closed. */
    var closed by remember { mutableStateOf<Int?>(null) }
    val isOpen = start != null && start.at != closed && issues.isNotEmpty()

    LaunchedEffect(start?.repository) { start?.let { gitHub.readIssues(it.repository) } }
    LaunchedEffect(start?.at) { if (start == null) closed = null }

    fun change(value: TextFieldValue) {
        val isTyped = value.text != field.text

        field = value
        if (isTyped) onChange(value.text)
    }

    fun pick(issue: Issue) {
        val before = field.text.take((start ?: return).at) + "#${issue.number} "
        val after = field.text.drop(field.selection.start).removePrefix(" ")

        change(TextFieldValue(before + after, TextRange(before.length)))
    }

    Box {
        BasicTextField(
            value = field,
            onValueChange = { change(it) },
            modifier = modifier.fillMaxWidth().semantics { contentDescription = name }.onPreviewKeyEvent { event ->
                if (!isOpen) return@onPreviewKeyEvent false

                val act: () -> Unit = when (event.key) {
                    Key.DirectionDown -> { { moved = (index + 1) % issues.size } }
                    Key.DirectionUp -> { { moved = (maxOf(index, 0) - 1).mod(issues.size) } }
                    Key.Enter, Key.NumPadEnter, Key.Tab ->
                        if (index < 0) return@onPreviewKeyEvent false else { { pick(issues[index]) } }
                    Key.Escape -> { { closed = start.at } }
                    else -> return@onPreviewKeyEvent false
                }

                if (event.type == KeyEventType.KeyDown) act()
                true
            },
            textStyle = TextStyles.body.copy(color = colours.text),
            singleLine = isSingleLine,
            cursorBrush = SolidColor(colours.primary),
            interactionSource = interactions,
        ) { inner ->
            OutlinedTextFieldDefaults.DecorationBox(
                value = field.text,
                innerTextField = inner,
                enabled = true,
                singleLine = isSingleLine,
                visualTransformation = VisualTransformation.None,
                interactionSource = interactions,
                label = { Text(name) },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            )
        }

        if (isOpen) {
            Popup(popupPositionProvider = remember { BelowAnchor(gap = 4, isAbove = true) }) {
                IssueList(issues, index, branchIssue) { pick(it) }
            }
        }
    }
}
