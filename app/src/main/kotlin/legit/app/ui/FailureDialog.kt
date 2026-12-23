package legit.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import legit.app.state.Failure
import legit.app.theme.LegitTheme
import legit.app.theme.TextStyles

/** What went wrong, which can be a long report from a hook. */
@Composable
fun FailureDialog(failure: Failure, onDismiss: () -> Unit) {
    val colours = LegitTheme.colours

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colours.panel,
        title = { Text(failure.title, style = TextStyles.heading) },
        text = {
            Column(Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (failure.note != null) Text(failure.note, color = colours.dim, style = TextStyles.body)
                if (failure.details.isNotEmpty()) SelectionContainer(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    Text(failure.details, color = colours.text, style = TextStyles.code)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
