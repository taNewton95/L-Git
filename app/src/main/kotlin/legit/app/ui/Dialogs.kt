package legit.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import legit.app.state.ActionState
import legit.app.state.AppState
import legit.app.state.Ask
import legit.app.state.commits
import legit.app.state.files
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles

/** The look every dialog shares. Leave out [action] when choosing something inside is what closes it. */
@Composable
fun LegitDialog(
    title: String,
    onDismiss: () -> Unit,
    action: String? = null,
    cancel: String? = "Cancel",
    canAct: Boolean = true,
    isDangerous: Boolean = false,
    onAct: () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val colours = LegitTheme.colours

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colours.panel,
        title = { Text(title, style = TextStyles.heading) },
        text = { Column(Modifier.width(460.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content) },
        confirmButton = {
            if (action != null) {
                Button(
                    onClick = onAct,
                    enabled = canAct,
                    colors = if (isDangerous) ButtonDefaults.buttonColors(colours.removed, colours.panel)
                    else ButtonDefaults.buttonColors(),
                ) { Text(action) }
            }
        },
        dismissButton = { if (cancel != null) TextButton(onClick = onDismiss) { Text(cancel) } },
    )
}

/** Runs [action] on Enter, as a form would. */
internal fun Modifier.onEnter(action: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    if (event.key == Key.Enter || event.key == Key.NumPadEnter) {
        if (event.type == KeyEventType.KeyDown) action()
        true
    } else {
        false
    }
}

@Composable
fun AskDialog(state: AppState, ask: Ask) {
    val actions = state.actions
    val dismiss = { actions.ask = null }

    when (ask) {
        is Ask.NewBranch -> NewBranchDialog(state, ask, dismiss)
        is Ask.RenameBranch -> RenameDialog(state, ask, dismiss)
        is Ask.NewTag -> NewTagDialog(state, ask, dismiss)
        is Ask.NewStash -> NewStashDialog(actions, ask, dismiss)
        is Ask.Reset -> ResetDialog(actions, ask, dismiss)
        is Ask.Squash -> SquashDialog(state, ask, dismiss)
        is Ask.Confirm -> LegitDialog(
            title = ask.title,
            onDismiss = dismiss,
            action = ask.action,
            cancel = ask.cancel,
            isDangerous = ask.isDangerous,
            onAct = {
                dismiss()
                ask.onConfirm()
            },
        ) {
            Paragraph(ask.text)
            if (ask.files.isNotEmpty()) {
                Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                    ask.files.forEach { LineText(it, style = TextStyles.code) }
                }
            }
        }
    }
}

@Composable
internal fun Paragraph(text: String) = Text(text, color = LegitTheme.colours.dim, style = TextStyles.body)

/** Why a name can't be used, once [isKnown] says it's been checked. */
private data class NameCheck(val name: String, val problem: String?)

/** Checks a branch or tag name as it's typed. */
@Composable
private fun checkName(state: AppState, name: String, kind: String, taken: Collection<String>): NameCheck? {
    val check by produceState<NameCheck?>(null, name) {
        value = when {
            name.isEmpty() -> null
            name in taken -> NameCheck(name, "You already have a $kind called $name")
            !state.actions.isValidName(name) -> NameCheck(name, "A $kind can't be called that")
            else -> NameCheck(name, null)
        }
    }

    return check?.takeIf { it.name == name }
}

/** Names can't have spaces in them, so typing one gives a dash. */
@Composable
private fun NameField(label: String, value: TextFieldValue, problem: String?, onEnter: () -> Unit, onChange: (TextFieldValue) -> Unit) {
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) { focus.requestFocus() }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = { onChange(it.copy(text = it.text.replace(' ', '-'))) },
            modifier = Modifier.fillMaxWidth().focusRequester(focus).onEnter(onEnter).semantics { contentDescription = label },
            label = { Text(label) },
            singleLine = true,
            isError = problem != null,
            textStyle = TextStyles.body,
        )
        Text(
            problem.orEmpty(), Modifier.padding(horizontal = 16.dp).height(16.dp),
            color = LegitTheme.colours.removed, style = TextStyles.small,
        )
    }
}

@Composable
private fun NewBranchDialog(state: AppState, ask: Ask.NewBranch, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(TextFieldValue()) }
    var isSwitching by remember { mutableStateOf(true) }
    val check = checkName(state, name.text, "branch", state.view?.locals.orEmpty().map { it.name })
    val canAct = check != null && check.problem == null
    val create = { if (canAct) state.actions.createBranch(name.text, ask.start, isSwitching) }

    LegitDialog("Create a branch", onDismiss, "Create", canAct = canAct, onAct = create) {
        Paragraph("It starts from ${ask.from}.")
        NameField("Branch name", name, check?.problem, create) { name = it }
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Checkbox) { isSwitching = !isSwitching }
                .padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(isSwitching, onCheckedChange = { isSwitching = it })
            Text("Switch to it", style = TextStyles.body)
        }
    }
}

@Composable
private fun RenameDialog(state: AppState, ask: Ask.RenameBranch, onDismiss: () -> Unit) {
    val old = ask.branch.name
    var name by remember { mutableStateOf(TextFieldValue(old, TextRange(0, old.length))) }
    val check = checkName(state, name.text, "branch", state.view?.locals.orEmpty().map { it.name } - old)
    val canAct = check != null && check.problem == null && name.text != old
    val rename = { if (canAct) state.actions.rename(ask.branch, name.text) }

    LegitDialog("Rename $old", onDismiss, "Rename", canAct = canAct, onAct = rename) {
        ask.branch.tracking?.takeIf { !it.isGone }?.let {
            Paragraph("Only the name on this computer changes. On ${it.remote} it stays ${it.branch}.")
        }
        NameField("Branch name", name, check?.problem, rename) { name = it }
    }
}

@Composable
private fun NewTagDialog(state: AppState, ask: Ask.NewTag, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(TextFieldValue()) }
    var message by remember { mutableStateOf("") }
    val check = checkName(state, name.text, "tag", state.view?.tags.orEmpty().map { it.name })
    val canAct = check != null && check.problem == null
    val create = { if (canAct) state.actions.createTag(name.text, ask.commit, message) }

    LegitDialog("Create a tag", onDismiss, "Create", canAct = canAct, onAct = create) {
        LineText("On ${ask.commit.shortHash}, ${ask.commit.subject}", color = LegitTheme.colours.dim)
        NameField("Tag name", name, check?.problem, create) { name = it }
        OutlinedTextField(
            value = message,
            onValueChange = { message = it },
            modifier = Modifier.fillMaxWidth().onEnter(create),
            label = { Text("Message, if you want one") },
            singleLine = true,
            textStyle = TextStyles.body,
        )
    }
}

@Composable
private fun NewStashDialog(actions: ActionState, ask: Ask.NewStash, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) { focus.requestFocus() }

    LegitDialog("Stash your changes", onDismiss, "Stash", onAct = { actions.stash(name) }) {
        Paragraph("This puts away your unfinished changes in ${files(ask.fileCount)}, new files included, until you want them back.")
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            modifier = Modifier.fillMaxWidth().focusRequester(focus).onEnter { actions.stash(name) },
            label = { Text("Name, if you want one") },
            singleLine = true,
            textStyle = TextStyles.body,
        )
    }
}

@Composable
private fun ResetDialog(actions: ActionState, ask: Ask.Reset, onDismiss: () -> Unit) {
    LegitDialog("Reset ${ask.branch} to ${ask.commit.shortHash}", onDismiss) {
        LineText(ask.commit.subject)
        if (ask.commitCount > 0) Paragraph("${ask.branch} will no longer have ${if (ask.commitCount == 1) "the commit" else "the ${commits(ask.commitCount)}"} made since.")
        Option("Keep the changes", "They become unfinished changes, ready to commit again.", enabled = true) {
            actions.reset(ask.commit, isDiscarding = false)
        }
        Option(
            "Throw the changes away",
            if (ask.fileCount == 0) "There's no getting them back from here."
            else "Your unfinished changes go too, and there's no getting them back.",
            enabled = true,
            isDangerous = true,
        ) { actions.reset(ask.commit, isDiscarding = true) }
    }
}

@Composable
private fun SquashDialog(state: AppState, ask: Ask.Squash, onDismiss: () -> Unit) {
    var draft by remember { mutableStateOf(ask.draft) }
    val canAct = draft.summary.isNotBlank()
    val squash = { if (canAct) state.actions.squash(ask, draft) }

    LegitDialog("Squash ${commits(ask.commits.size)} into one", onDismiss, "Squash", canAct = canAct, onAct = squash) {
        Paragraph(
            listOfNotNull(
                "${ask.branch} gets one commit with everything they changed. Your files and unfinished changes stay as they are.",
                describeOthers(ask.others),
            ).joinToString(" "),
        )
        Column(Modifier.onCtrlEnter(squash), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MessageFields(state, draft, descriptionHeight = 180.dp) { change -> draft = change(draft) }
        }
    }
}

/** Says which other branches and tags have some of the old commits, naming a few of them. */
private fun describeOthers(names: List<String>): String? {
    val named = if (names.size > 3) names.take(2) + "${names.size - 2} others" else names

    return when (named.size) {
        0 -> null
        1 -> "${named.single()} has some of them too, and stays as it is."
        else -> "${named.dropLast(1).joinToString(", ")} and ${named.last()} have some of them too, and stay as they are."
    }
}
