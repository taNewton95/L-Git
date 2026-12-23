package legit.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import legit.app.state.AppState
import legit.app.state.SettingsStore
import legit.app.state.ThemeChoice
import legit.app.theme.LegitTheme
import legit.app.theme.LocalReducedMotion
import legit.app.theme.isComputerDark
import legit.app.theme.isMotionReduced
import legit.app.ui.App
import legit.core.github.GitHub
import org.jetbrains.compose.resources.painterResource
import java.awt.Dimension

fun main() = application {
    val scope = rememberCoroutineScope()
    val state = remember { AppState(scope, SettingsStore(), findGitHub = { GitHub.find() }).apply { start() } }

    Window(
        onCloseRequest = ::exitApplication,
        state = rememberWindowState(
            position = WindowPosition(Alignment.Center),
            size = DpSize(1500.dp, 920.dp),
        ),
        icon = painterResource(Res.drawable.logo),
        title = state.repository?.let { "${it.name} - LéGit" } ?: "LéGit",
    ) {
        val isFocused = LocalWindowInfo.current.isWindowFocused

        LaunchedEffect(Unit) {
            window.minimumSize = Dimension(1000, 600)
        }

        // Things may have changed while another program was in front.
        LaunchedEffect(isFocused) {
            if (isFocused) state.refresh()
        }

        LaunchedEffect(state.repository) { state.branches.keepFetching() }

        LegitTheme(
            isDark = when (state.settings.theme) {
                ThemeChoice.System -> isComputerDark(isFocused)
                ThemeChoice.Light -> false
                ThemeChoice.Dark -> true
            },
        ) {
            CompositionLocalProvider(LocalReducedMotion provides isMotionReduced(isFocused)) { App(state) }
        }
    }
}
