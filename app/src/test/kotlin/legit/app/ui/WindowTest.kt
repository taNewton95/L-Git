package legit.app.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlinx.coroutines.runBlocking
import legit.app.state.AppState
import legit.app.state.PanelWidths
import legit.app.state.Settings
import legit.core.git.ChangeSet
import legit.core.git.TestRepository
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

/** The parts of the window that aren't about what's in the repository. */
@OptIn(ExperimentalTestApi::class)
class WindowTest : UiTest() {
    private val shown = mutableListOf<Path>()

    private fun DesktopComposeUiTest.showAlone(settings: Settings) =
        show(settings) { scope -> AppState(scope, store, openFolder = { shown.add(it) }) }

    private fun DesktopComposeUiTest.width(side: String) =
        onNodeWithContentDescription("Resize the $side").fetchSemanticsNode().boundsInRoot

    private fun DesktopComposeUiTest.drag(side: String, by: Float) {
        onNodeWithContentDescription("Resize the $side").performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(Offset(by / 10, 0f)) }
            release()
        }
        waitForIdle()
    }

    @Test
    fun menuForRepositories() = runDesktopComposeUiTest(1500, 900) {
        val other = folder.resolve("Other shop")

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("remote", "add", "origin", "git@github.com:octocat/shop.git")
            TestRepository(Files.createDirectories(other)).init().git("remote", "add", "elsewhere", "https://example.com/other.git")
            showAlone(Settings(repositories = listOf(mine.path, other), lastRepository = mine.path))
        }

        // 2. Test
        run {
            onNodeWithText("Repository").performMouseInput { rightClick() }
            onNodeWithText("Copy repo path").performClick()
            waitUntil(timeoutMillis = 5_000) { copied != null }
            onNodeWithText("Repository").performMouseInput { rightClick() }
            onNodeWithText("View on GitHub").performClick()

            onNodeWithText("Repository").performClick()
            waitForText("Other shop")
            onNode(hasText("Other shop") and hasAnyAncestor(isPopup())).performMouseInput { rightClick() }
            waitForText("Show in file manager")
            onNodeWithText("View on GitHub").assertDoesNotExist()
            onNodeWithText("Show in file manager").performClick()
            waitUntil(timeoutMillis = 5_000) { shown.isNotEmpty() }
        }

        // 3. Assert
        run {
            assertEquals(state.repository!!.root.toString(), copied)
            assertEquals(listOf("https://github.com/octocat/shop"), browsed)
            assertEquals(listOf(other), shown)
        }
    }

    /**
     * A repository that isn't open is looked up when its menu is. Its items aren't clicked here, as a menu in a list that
     * has opened uses the computer's real browser and clipboard.
     */
    @Test
    fun menuForRepositoryThatIsntOpen() = runDesktopComposeUiTest(1500, 900) {
        val other = folder.resolve("other")
        val name: String

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            TestRepository(Files.createDirectories(other)).init().git("remote", "add", "origin", "https://github.com/octocat/other.git")
            showAlone(Settings(repositories = listOf(mine.path, other), lastRepository = mine.path))
        }

        // 2. Test
        run {
            name = runBlocking { state.gitHub.nameOf(other).toString() }
            onNodeWithText("Repository").performClick()
            waitForText("other")
            onNodeWithText("other").performMouseInput { rightClick() }
            waitForText("View on GitHub")
        }

        // 3. Assert
        run {
            assertEquals("octocat/other", name)
            assertEquals("shop", state.repository!!.name)
        }
    }

    /** Whatever changes while it's being read is shown as well, without anyone having to ask again. */
    @Test
    fun keepsUpWithChanges() = runDesktopComposeUiTest(1500, 900) {
        val shown = mutableListOf<String?>()

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            // Each is looked up after the commits are shown, which leaves time to change something meanwhile.
            for (number in 1..60) mine.git("remote", "add", "remote$number", "https://example.com/$number.git")
            showAlone(Settings(repositories = listOf(mine.path)))
        }

        // 2. Test
        run {
            for (name in listOf("Second", "Third")) {
                val before = state.view

                runOnIdle { state.refresh() }
                // The new view is there, but the rest of the reading may still be going on.
                waitUntil(timeoutMillis = 8_000) { state.view !== before }
                mine.write("a.txt", "$name\n").commit(name)
                runOnUiThread { state.refresh() }
                waitUntil(timeoutMillis = 8_000) { state.view!!.snapshot.commits.first().subject == name }
                shown += state.view!!.snapshot.commits.first().subject
            }
        }

        // 3. Assert
        run { assertEquals(listOf<String?>("Second", "Third"), shown) }
    }

    @Test
    fun resizesPanels() = runDesktopComposeUiTest(1500, 900) {
        val before: PanelWidths
        val dragged: PanelWidths
        val left: Float
        val right: Float
        val narrowest: PanelWidths
        val widest: PanelWidths

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            showAlone(Settings(repositories = listOf(mine.path)))
        }

        // 2. Test
        run {
            before = state.panels
            drag("branches", 60f)
            drag("details", -40f)
            dragged = store.load().panels
            left = width("branches").left
            right = width("details").right
            drag("branches", -900f)
            drag("details", 900f)
            narrowest = state.panels
            drag("branches", 1400f)
            widest = state.panels
        }

        // 3. Assert
        run {
            assertEquals(PanelWidths(256, 360), before)
            assertEquals(PanelWidths(316, 400), dragged)
            assertEquals(8f + 316, left)
            assertEquals(1500f - 8 - 400, right)
            assertEquals(PanelWidths(180, 280), narrowest)
            // The graph always has some room.
            assertEquals(PanelWidths(1500 - 32 - 352 - 280, 280), widest)
        }
    }

    /** Pulling on a panel that's as wide as it can be there doesn't forget what was chosen in a bigger window. */
    @Test
    fun keepsPanelsAtTheirLimit() = runDesktopComposeUiTest(1000, 700) {
        val same: PanelWidths
        val changed: PanelWidths

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            showAlone(Settings(repositories = listOf(mine.path), panels = PanelWidths(500, 700)))
        }

        // 2. Test
        run {
            drag("branches", 60f)
            same = store.load().panels
            drag("details", 60f)
            changed = store.load().panels
        }

        // 3. Assert
        run {
            assertEquals(PanelWidths(500, 700), same)
            assertEquals(PanelWidths(180, 376), changed)
        }
    }

    /** Even with the middle as narrow as it goes. */
    @Test
    fun keepsCloseButtonOnFiles() = runDesktopComposeUiTest(1000, 700) {
        val button: Rect

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.write("a.txt", "2\n").git("add", "a.txt")
            showAlone(Settings(repositories = listOf(mine.path)))
        }

        // 2. Test
        run {
            runOnIdle { state.open(state.view!!.snapshot.workingTree.staged.single(), ChangeSet.Staged) }
            waitForIdle()
            button = onNodeWithContentDescription("Close (Esc)").fetchSemanticsNode().boundsInRoot
        }

        // 3. Assert
        run { assertEquals(36f, button.width) }
    }

    /** What was chosen in a big window comes back when there's room again. */
    @Test
    fun fitsPanelsInSmallWindow() {
        val chosen = PanelWidths(500, 700)
        val small: PanelWidths
        val big: PanelWidths

        // 1. Setup
        run { }

        // 2. Test
        run {
            small = chosen.fit(968)
            big = chosen.fit(1800)
        }

        // 3. Assert
        run {
            assertEquals(PanelWidths(180, 436), small)
            assertEquals(chosen, big)
        }
    }
}
