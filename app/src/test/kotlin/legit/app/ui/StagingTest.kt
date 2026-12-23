package legit.app.ui

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import legit.app.state.AppState
import legit.app.state.Settings
import legit.app.state.SettingsStore
import legit.app.theme.LegitTheme
import legit.core.git.ChangeSet
import legit.core.git.TestRepository
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class StagingTest {
    private val folder = Files.createTempDirectory("legit-app-test")
    private val store = SettingsStore(folder.resolve("settings.properties"))
    private val test = TestRepository(Files.createDirectories(folder.resolve("shop")))
    private lateinit var state: AppState

    @AfterTest
    fun tearDown() {
        folder.toFile().deleteRecursively()
    }

    /** Two changed files, one of them in two separate places. */
    private fun DesktopComposeUiTest.showChanges() {
        val lines = (1..30).map { "line $it" }

        test.init().write("a.txt", lines.joinToString("\n", postfix = "\n")).write("b.txt", "1\n").commit("First")
        test.write("a.txt", lines.map { if (it == "line 3" || it == "line 25") "$it changed" else it }.joinToString("\n", postfix = "\n"))
        test.write("b.txt", "2\n")
        store.save(Settings(repositories = listOf(test.path)))
        setContent {
            val scope = rememberCoroutineScope()

            state = remember { AppState(scope, store).apply { start() } }
            LegitTheme(isDark = true) { App(state) }
        }
        waitForText("a.txt")
    }

    private fun DesktopComposeUiTest.waitForText(text: String) =
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun DesktopComposeUiTest.waitForStaged(count: Int) =
        waitUntil(timeoutMillis = 5_000) { state.view!!.snapshot.workingTree.staged.size == count }

    private fun staged() = test.git("diff", "--cached", "--unified=0", "--no-color").lines()
        .filter { (it.startsWith("+") || it.startsWith("-")) && !it.startsWith("+++") && !it.startsWith("---") }

    @Test
    fun stagesFilesFromTheList() = runDesktopComposeUiTest(1500, 900) {
        val one: String
        val all: String
        val none: String

        // 1. Setup
        run {
            showChanges()
        }

        // 2. Test
        run {
            onNodeWithContentDescription("Stage b.txt").performClick()
            waitForStaged(1)
            one = test.git("diff", "--cached", "--name-only")
            onNodeWithText("Stage all").performClick()
            waitForStaged(2)
            all = test.git("diff", "--cached", "--name-only")
            onNodeWithText("Unstage all").performClick()
            waitForStaged(0)
            none = test.git("diff", "--cached", "--name-only")
        }

        // 3. Assert
        run {
            assertEquals(listOf("b.txt", "a.txt\nb.txt", ""), listOf(one, all, none))
        }
    }

    @Test
    fun stagesPickedLines() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            showChanges()
            onNodeWithText("a.txt").performClick()
            waitForText("Lines 1 to 6")
        }

        // 2. Test
        run {
            onNodeWithText("Stage file").assertExists()
            // The removed line and the added one that replaced it are both number 3.
            onAllNodesWithContentDescription("Pick line 3")[1].performClick()
            onNodeWithText("Stage 1 line").performClick()
            waitForStaged(1)
        }

        // 3. Assert
        run {
            assertEquals(listOf("+line 3 changed"), staged())
            assertEquals(ChangeSet.Unstaged, state.openFile?.changes)
            assertEquals(0, state.pick.size)
        }
    }

    @Test
    fun stagesHunkThenFollowsFileToStaged() = runDesktopComposeUiTest(1500, 900) {
        val first: List<String>
        val both: List<String>
        val places = ArrayList<ChangeSet?>()

        // 1. Setup
        run {
            showChanges()
            onNodeWithText("a.txt").performClick()
            waitForText("Lines 1 to 6")
        }

        // 2. Test
        run {
            // Twice, as an impatient click must not do anything more.
            onAllNodesWithText("Stage hunk").let { nodes ->
                val top = nodes.fetchSemanticsNodes().withIndex().minBy { it.value.positionInRoot.y }.index

                nodes[top].performMouseInput { doubleClick() }
            }
            waitForStaged(1)
            waitUntil { state.diff?.hunks?.size == 1 }
            first = staged()
            places += state.openFile?.changes
            onNodeWithText("Stage hunk").performClick()
            waitForText("Unstage file")
            both = staged()
            places += state.openFile?.changes
            onNodeWithText("Unstage file").performClick()
            waitForText("Stage file")
            places += state.openFile?.changes
            // The list it moved to has the keyboard.
            onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            waitForIdle()
        }

        // 3. Assert
        run {
            assertEquals(null, state.message)
            assertEquals(listOf("-line 3", "+line 3 changed"), first)
            assertEquals(4, both.size)
            assertEquals(listOf<ChangeSet?>(ChangeSet.Unstaged, ChangeSet.Staged, ChangeSet.Unstaged), places)
            assertEquals("b.txt", state.openFile?.file?.name)
        }
    }

    @Test
    fun commitsWhatIsStaged() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            showChanges()
            onNodeWithContentDescription("Stage b.txt").performClick()
            waitForText("Commit 1 file to main")
        }

        // 2. Test
        run {
            onNode(hasText("Commit 1 file to main") and hasClickAction()).assertIsNotEnabled()
            onNodeWithContentDescription("Summary").performTextInput("Change b")
            onNodeWithContentDescription("Description").performTextInput("The reason")

            // Looking at something else keeps the message.
            onNodeWithText("First").performClick()
            waitForIdle()
            onNodeWithText("Uncommitted changes").performClick()
            onNodeWithContentDescription("Summary").assertTextContains("Change b")
            onNode(hasText("Commit 1 file to main") and hasClickAction()).assertIsEnabled().performClick()
            waitForText("Change b")
            waitForStaged(0)
        }

        // 3. Assert
        run {
            assertEquals("Change b\n\nThe reason", test.git("log", "-1", "--format=%B"))
            assertEquals("b.txt", test.git("show", "--name-only", "--format="))
            assertEquals("", state.draft.summary)
            assertEquals(listOf("a.txt"), state.view!!.snapshot.workingTree.unstaged.map { it.path })
        }
    }

    @Test
    fun commitsWithTheKeyboard() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            showChanges()
            onNodeWithText("Stage all").performClick()
            waitForStaged(2)
        }

        // 2. Test
        run {
            onNodeWithContentDescription("Summary").performTextInput("Everything")
            onNodeWithContentDescription("Summary").performKeyInput {
                withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) }
            }
            waitUntil(timeoutMillis = 5_000) { state.view!!.rows.size == 2 && state.view!!.rows[0].commit != null }
        }

        // 3. Assert
        run {
            assertEquals("Everything", test.git("log", "-1", "--format=%s"))
            assertEquals(test.git("rev-parse", "HEAD"), state.selected)
        }
    }

    @Test
    fun keepsMessageWhenHookStopsCommit() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            showChanges()
            test.write(".git/hooks/pre-commit", "#!/bin/sh\necho 'Line 3 is too long' >&2\nexit 1\n")
            test.path.resolve(".git/hooks/pre-commit").toFile().setExecutable(true)
            onNodeWithText("Stage all").performClick()
            waitForStaged(2)
        }

        // 2. Test
        run {
            onNodeWithContentDescription("Summary").performTextInput("Everything")
            onNodeWithText("Commit 2 files to main").performClick()
            waitForText("Line 3 is too long")
            onNodeWithText("Close").performClick()
            waitForIdle()
        }

        // 3. Assert
        run {
            onNodeWithContentDescription("Summary").assertTextContains("Everything")
            onNode(hasText("Commit 2 files to main") and hasClickAction()).assertIsEnabled()
            assertEquals("First", test.git("log", "-1", "--format=%s"))
        }
    }
}
