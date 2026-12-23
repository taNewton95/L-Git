package legit.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import legit.app.state.AppState
import legit.app.state.RepositoryView
import legit.app.state.SwitchChoice
import legit.app.state.describe
import legit.app.state.files
import legit.app.theme.Icons
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles
import legit.core.git.LeftChanges
import legit.core.git.Ref
import legit.core.git.Tracking
import legit.core.git.Unfinished

/** How far a branch is from its remote, and any changes waiting on it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BranchStatus(tracking: Tracking?, left: LeftChanges?) {
    val colours = LegitTheme.colours
    val summary = tracking?.takeIf { !it.isGone }?.describe()

    if (tracking != null && summary != null) {
        // Noto Sans has no arrows, so they're from the font for code.
        val arrow = SpanStyle(fontFamily = TextStyles.code.fontFamily)
        val counts = buildAnnotatedString {
            listOf("↑" to tracking.ahead, "↓" to tracking.behind).filter { (_, count) -> count > 0 }
                .forEachIndexed { index, (symbol, count) ->
                    if (index > 0) append(" ")
                    withStyle(arrow) { append(symbol) }
                    append("$count")
                }
        }

        TooltipArea(tooltip = { Tip(summary) }) {
            Text(counts, color = colours.dim, style = TextStyles.small, maxLines = 1)
        }
    }
    if (left != null) {
        TooltipArea(
            tooltip = { Tip("Unfinished changes in ${files(left.fileCount)}, waiting until you switch back") },
        ) {
            Text(
                files(left.fileCount),
                Modifier.background(colours.tonal, CircleShape).padding(horizontal = 7.dp, vertical = 1.dp),
                color = colours.onTonal,
                style = TextStyles.caption,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

/** Every branch, to switch to one. */
@Composable
fun BranchPickerMenu(state: AppState, view: RepositoryView, onDismiss: () -> Unit) {
    var filter by remember { mutableStateOf("") }

    fun List<Ref>.matching() = filter { it.name.contains(filter.trim(), ignoreCase = true) }

    val names = view.locals.map { it.name }.toSet()
    val locals = view.locals.matching()
    val remotes = view.remotes.mapValues { (_, refs) -> refs.filter { it.name !in names }.matching() }
        .filterValues { it.isNotEmpty() }

    fun choose(branch: Ref) {
        onDismiss()
        state.branches.switchTo(branch)
    }

    PickerMenu(
        hint = "Find a branch",
        filter = filter,
        onFilter = { filter = it },
        onEnter = { (locals + remotes.values.flatten()).firstOrNull()?.let { choose(it) } },
        onDismiss = onDismiss,
        empty = "No branch matches".takeIf { locals.isEmpty() && remotes.isEmpty() },
        list = {
            if (locals.isNotEmpty()) item { PickerHeader("On this computer") }
            items(locals, key = { it.fullName }) { branch ->
                PickerRow(branch, Icons.Branch, branch == view.current, view.snapshot.left[branch.name]) { choose(branch) }
            }
            remotes.forEach { (remote, refs) ->
                item { PickerHeader("Only on $remote") }
                items(refs, key = { it.fullName }) { PickerRow(it, Icons.Cloud, false, null) { choose(it) } }
            }
            item { Spacer(Modifier.height(8.dp)) }
        },
    )
}

@Composable
internal fun PickerHeader(title: String) {
    Text(
        title,
        Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 6.dp),
        color = LegitTheme.colours.dim,
        style = TextStyles.small,
        fontWeight = FontWeight.Medium,
    )
}

@Composable
private fun PickerRow(branch: Ref, icon: ImageVector, isCurrent: Boolean, left: LeftChanges?, onClick: () -> Unit) {
    val colours = LegitTheme.colours

    Row(
        Modifier.fillMaxWidth().height(32.dp).then(if (isCurrent) Modifier.background(colours.selected) else Modifier)
            .clickable(onClick = onClick).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = colours.dim)
        LineText(branch.name, Modifier.weight(1f), fontWeight = if (isCurrent) FontWeight.Bold else null)
        BranchStatus(branch.tracking, left)
    }
}

/** Asks what should happen to unfinished changes. */
@Composable
fun SwitchDialog(state: AppState, choice: SwitchChoice) {
    val branches = state.branches
    val target = choice.target.name

    LegitDialog("Switch to $target", onDismiss = { branches.cancelSwitch() }) {
        Paragraph("You have unfinished changes in ${files(choice.fileCount)}. What should happen to them?")
        Option(
            if (choice.from == null) "Leave them here" else "Leave them on ${choice.from}",
            if (choice.from == null) "Not possible, because you aren't on a branch."
            else "They'll be waiting when you switch back.",
            enabled = choice.from != null,
        ) { branches.choose(Unfinished.Leave) }
        Option(
            "Bring them to $target",
            when {
                choice.waitingCount > 0 ->
                    "Not possible, because that branch already has changes waiting in ${files(choice.waitingCount)}."
                choice.clashes.isNotEmpty() -> "Not possible, because they clash with that branch in ${choice.clashes.list()}."
                else -> "Carry on with them there."
            },
            enabled = choice.waitingCount == 0 && choice.clashes.isEmpty(),
        ) { branches.choose(Unfinished.Bring) }
    }
}

/** The first few files, and how many more there are. */
private fun List<String>.list(): String {
    val names = map { it.substringAfterLast('/') }

    return when {
        size == 1 -> names.single()
        size <= 4 -> names.dropLast(1).joinToString(", ") + " and " + names.last()
        else -> names.take(3).joinToString(", ") + " and ${size - 3} more files"
    }
}

/** One of the choices in a dialog, with what it would do. */
@Composable
internal fun Option(
    title: String,
    description: String,
    enabled: Boolean,
    isDangerous: Boolean = false,
    isChosen: Boolean = false,
    onClick: () -> Unit,
) {
    val colours = LegitTheme.colours
    val shape = RoundedCornerShape(12.dp)

    Column(
        Modifier.fillMaxWidth().clip(shape)
            .then(
                if (isChosen) Modifier.background(colours.selected).border(2.dp, colours.primary, shape)
                else Modifier.border(1.dp, colours.outline.copy(alpha = if (enabled) 1f else 0.4f), shape),
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = title }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            title,
            color = if (!enabled) colours.dim else if (isDangerous) colours.removed else colours.text,
            style = TextStyles.body,
            fontWeight = FontWeight.SemiBold,
        )
        Text(description, color = colours.dim, style = TextStyles.body)
    }
}
