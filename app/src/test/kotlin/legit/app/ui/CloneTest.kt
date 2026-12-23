package legit.app.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import legit.app.state.AppState
import legit.core.git.TestRepository
import java.nio.file.Files
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class CloneTest : UiTest() {
    private val source = TestRepository(Files.createDirectories(folder.resolve("elsewhere").resolve("tools")))

    /** Only the button, as the dialog's title can hold the same word. */
    private val clone = hasText("Clone") and hasClickAction() and hasAnyAncestor(isDialog())

    @Test
    fun clonesAnAddress() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            source.init().write("b.txt", "2\n").commit("Tools")
            show()
        }

        // 2. Test
        run {
            runOnIdle { state.cloning.ask() }
            onNode(clone).assertIsNotEnabled()
            onNodeWithContentDescription("Repository address").performTextInput("file://${source.path}")
            onNodeWithContentDescription("Folder name").assertTextContains("tools")
            onNodeWithContentDescription("Folder name").performTextReplacement("shop")
            waitForText("You already have a folder called shop there. Choose another name.")
            onNode(clone).assertIsNotEnabled()
            onNodeWithContentDescription("Folder name").performTextReplacement("tools")
            waitUntil(timeoutMillis = 8_000) { runCatching { onNode(clone).assertIsEnabled() }.isSuccess }
            onNode(clone).performClick()
            settle("it's open") { state.repository?.root?.fileName.toString() == "tools" }
        }

        // 3. Assert
        run {
            assertEquals("2\n", folder.resolve("tools/b.txt").readText())
            assertTrue(state.settings.repositories.any { it.endsWith("tools") })
            assertNull(state.cloning.form)
        }
    }

    @Test
    fun keepsTheFormWhenItFails() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            show()
        }

        // 2. Test
        run {
            runOnIdle { state.cloning.ask("file://${folder.resolve("elsewhere/nothing")}") }
            waitUntil(timeoutMillis = 8_000) { runCatching { onNode(clone).assertIsEnabled() }.isSuccess }
            onNode(clone).performClick()
            settle("it fails") { state.failure != null }
        }

        // 3. Assert
        run {
            assertEquals("The repository wasn't cloned", state.failure?.title)
            assertNotNull(state.cloning.form)
            assertTrue(Files.notExists(folder.resolve("nothing")))
        }
    }

    @Test
    fun suggestsFromGitHub() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            show { AppState(it, store, findGitHub = { fakeGitHub() }) }
            settle("GitHub is found") { state.gitHub.isAvailable }
        }

        // 2. Test
        run {
            runOnIdle { state.cloning.ask() }
            settle("repositories are listed") { state.gitHub.repositories.isNotEmpty() }
            onNodeWithContentDescription("Repository name or address").performTextInput("hel")
            waitForText("octocat/hello")
            onNodeWithContentDescription("Repository name or address").performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
        }

        // 3. Assert
        run {
            assertEquals("https://github.com/octocat/hello.git", state.cloning.form?.address)
            onNodeWithContentDescription("Folder name").assertTextContains("hello")
            onNodeWithText("octocat/hello").assertDoesNotExist()
        }
    }
}
