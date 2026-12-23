package legit.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.asAwtTransferable
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import legit.app.state.AppState
import legit.app.state.Settings
import legit.app.state.SettingsStore
import legit.app.theme.LegitTheme
import legit.core.git.TestRepository
import legit.core.github.GitHub
import java.awt.datatransfer.DataFlavor
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.AfterTest

/** The whole window, showing a throwaway repository. */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalTestApi::class)
abstract class UiTest {
    protected val folder: Path = Files.createTempDirectory("legit-app-test")
    protected val store = SettingsStore(folder.resolve("settings.properties"))
    protected val mine = TestRepository(Files.createDirectories(folder.resolve("shop")))
    protected lateinit var state: AppState

    /** What was copied last, and the pages that were opened. */
    protected var copied: String? = null
    protected val browsed = mutableListOf<String>()

    private val clipboard = object : Clipboard {
        @Suppress("OVERRIDE_DEPRECATION")
        override val nativeClipboard get() = error("Not used")
        override suspend fun getClipEntry(): ClipEntry? = null
        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            copied = clipEntry?.asAwtTransferable?.getTransferData(DataFlavor.stringFlavor) as String?
        }
    }
    private val browser = object : UriHandler {
        override fun openUri(uri: String) {
            browsed += uri
        }
    }

    @AfterTest
    fun tearDown() {
        folder.toFile().deleteRecursively()
    }

    /** Shows the app with stand-ins for the clipboard and browser, so nothing opens on this computer. */
    protected fun DesktopComposeUiTest.show(
        settings: Settings = Settings(repositories = listOf(mine.path)),
        create: (kotlinx.coroutines.CoroutineScope) -> AppState = { AppState(it, store) },
    ) {
        store.save(settings)
        setContent {
            val scope = rememberCoroutineScope()

            state = remember { create(scope) }
            // Once it's been drawn, as here the repository is read on another thread and could be missed while that's going on.
            LaunchedEffect(Unit) { state.start() }
            CompositionLocalProvider(LocalClipboard provides clipboard, LocalUriHandler provides browser) {
                LegitTheme(isDark = true) { App(state) }
            }
        }
        waitUntil(timeoutMillis = 8_000) { state.view != null }
        waitForIdle()
    }

    protected fun DesktopComposeUiTest.waitForText(text: String) =
        waitUntil("“$text” is shown", 8_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    /** Waits for whatever was started to finish, and for the screen to catch up. */
    protected fun DesktopComposeUiTest.settle(what: String = "it's done", isDone: () -> Boolean) =
        waitUntil(what, 8_000) { state.branches.busy == null && isDone() }

    /** Reads the repository again after something else has changed it, however many times it takes to be shown. */
    protected fun DesktopComposeUiTest.readAgain(what: String = "it's read again", isDone: () -> Boolean) = settle(what) {
        // What it was changed by may not have finished the first time.
        runOnIdle { state.refresh() }
        isDone()
    }

    /** A stand-in for the GitHub CLI, which knows two repositories and three issues. */
    protected suspend fun fakeGitHub(): GitHub? {
        val script = folder.resolve("gh.sh")

        script.writeText(
            """
            case "$*" in
              "auth status"*) exit 0;;
              "config get"*) echo https;;
              *user/repos*) printf 'octocat\thello\tSays hello\ttrue\thttps://github.com/octocat/hello.git\n'
                            printf 'octocat\tplain\t\tfalse\thttps://github.com/octocat/plain.git\n';;
              "issue list"*) printf '42\tGift cards\n12\tIt breaks\n7\tMore things\n';;
              *issues/42*) printf 'Gift cards\tclosed\ttrue\t2026-01-02T03:04:05Z\tfalse\tada\t2026-01-01T00:00:00Z\n';;
              *) exit 1;;
            esac
            """.trimIndent(),
        )

        return GitHub.find(listOf("sh", script.toString()))
    }

    protected fun DesktopComposeUiTest.menu(on: String, item: String, index: Int = 0) {
        onAllNodesWithText(on)[index].performMouseInput { rightClick() }
        onNodeWithText(item).performClick()
    }
}
