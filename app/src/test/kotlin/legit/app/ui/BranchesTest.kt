package legit.app.ui

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlinx.coroutines.runBlocking
import legit.app.state.AppState
import legit.app.state.HistoryRow
import legit.app.state.Settings
import legit.app.state.SettingsStore
import legit.app.theme.LegitTheme
import legit.core.git.TestRepository
import java.nio.file.Files
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class BranchesTest {
    private val folder = Files.createTempDirectory("legit-app-test")
    private val store = SettingsStore(folder.resolve("settings.properties"))
    private val remote = TestRepository(Files.createDirectories(folder.resolve("remote.git")))
    private val mine = TestRepository(Files.createDirectories(folder.resolve("shop")))
    private val theirs = TestRepository(Files.createDirectories(folder.resolve("theirs")))
    private lateinit var state: AppState

    @AfterTest
    fun tearDown() {
        folder.toFile().deleteRecursively()
    }

    /** `main`, pushed, and `idea`, which is only on this computer. */
    private fun share() {
        remote.git("init", "--bare", "--initial-branch=main")
        mine.init().write("a.txt", "1\n").write("b.txt", "1\n").commit("First")
        mine.git("remote", "add", "origin", remote.path.toString())
        mine.git("push", "--set-upstream", "origin", "main")
        mine.git("branch", "idea")
        theirs.git("clone", remote.path.toString(), ".")
    }

    private fun pushTheirs(file: String) {
        theirs.write(file, "theirs\n").commit("Change $file")
        theirs.git("push", "origin", "HEAD")
    }

    private fun DesktopComposeUiTest.show() {
        store.save(Settings(repositories = listOf(mine.path)))
        setContent {
            val scope = rememberCoroutineScope()

            state = remember { AppState(scope, store).apply { start() } }
            LegitTheme(isDark = true) { App(state) }
        }
        waitForText("First")
    }

    private fun DesktopComposeUiTest.waitForText(text: String) =
        waitUntil(timeoutMillis = 8_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun DesktopComposeUiTest.waitForBranch(name: String) =
        waitUntil(timeoutMillis = 8_000) { state.branches.busy == null && state.view!!.snapshot.head.branch == name }

    private fun DesktopComposeUiTest.pickBranch(name: String) {
        onNodeWithText("Current branch", substring = true).performClick()
        onNodeWithContentDescription("Find a branch").performTextInput(name)
        onNodeWithContentDescription("Find a branch").performKeyInput { pressKey(Key.Enter) }
    }

    @Test
    fun switchesBranch() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            share()
            show()
        }

        // 2. Test
        run {
            // Escape closes the list without choosing.
            onNodeWithText("Current branch", substring = true).performClick()
            onNodeWithContentDescription("Find a branch").performKeyInput { pressKey(Key.Escape) }
            onNodeWithContentDescription("Find a branch").assertDoesNotExist()
            pickBranch("idea")
            waitForBranch("idea")
        }

        // 3. Assert
        run {
            onNodeWithText("Switched to idea").assertExists()
            assertEquals("idea", mine.git("branch", "--show-current"))
        }
    }

    @Test
    fun leavesChangesAndBringsThemBack() = runDesktopComposeUiTest(1500, 900) {
        val away: String

        // 1. Setup
        run {
            share()
            mine.write("a.txt", "mine\n").write("b.txt", "mine\n").git("add", "a.txt")
            show()
            onNodeWithContentDescription("Summary").performTextInput("Half written")
        }

        // 2. Test
        run {
            pickBranch("idea")
            waitForText("Leave them on main")
            onNodeWithText("Leave them on main").performClick()
            waitForBranch("idea")
            away = mine.path.resolve("a.txt").readText()
            // Beside main, until it's switched back to.
            onNodeWithText("2 files").assertExists()
            assertEquals("", state.draft.summary)

            pickBranch("main")
            waitForBranch("main")
        }

        // 3. Assert
        run {
            assertEquals("1\n", away)
            onNodeWithText("Switched to main. Your changes in 2 files are back.").assertExists()
            onNodeWithContentDescription("Summary").assertTextContains("Half written")
            assertEquals(HistoryRow.UNCOMMITTED, state.selected)
            assertEquals(listOf("a.txt"), state.view!!.snapshot.workingTree.staged.map { it.path })
            assertEquals(listOf("b.txt"), state.view!!.snapshot.workingTree.unstaged.map { it.path })
        }
    }

    @Test
    fun namesFilesThatClash() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            share()
            mine.git("switch", "idea")
            mine.write("a.txt", "idea\n").commit("Idea")
            mine.git("switch", "main")
            mine.write("a.txt", "mine\n")
            show()
        }

        // 2. Test
        run {
            pickBranch("idea")
            waitForText("Bring them to idea")
        }

        // 3. Assert
        run {
            onNodeWithText("clash with that branch in a.txt", substring = true).assertExists()
            onNodeWithContentDescription("Bring them to idea").assertIsNotEnabled()
            onNodeWithContentDescription("Leave them on main").assertIsEnabled()
            onNodeWithText("Cancel").performClick()
            waitForIdle()
            assertEquals("main", mine.git("branch", "--show-current"))
        }
    }

    @Test
    fun fetchesPullsAndPushes() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            share()
            show()
            pushTheirs("c.txt")
        }

        // 2. Test
        run {
            onNodeWithContentDescription("Fetch").performClick()
            waitForText("Current branch, 1 to pull")
            onNodeWithContentDescription("Pull").performClick()
            waitForText("Pulled 1 commit")
            waitForText("Current branch, up to date")
            mine.write("d.txt", "mine\n").commit("Mine")
            runOnIdle { state.refresh() }
            waitForText("Current branch, 1 to push")
            onNodeWithContentDescription("Push").performClick()
            waitForText("Pushed 1 commit")
            waitForText("Current branch, up to date")
        }

        // 3. Assert
        run {
            assertEquals("Mine\nChange c.txt\nFirst", remote.git("log", "--format=%s", "main"))
        }
    }

    @Test
    fun syncsAnotherBranchFromItsMenu() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            share()
            mine.git("switch", "idea")
            show()
            pushTheirs("c.txt")
            runBlocking { state.branches.fetchQuietly(state.repository!!) }
            waitUntil(timeoutMillis = 8_000) { onAllNodesWithContentDescription("1 to pull").fetchSemanticsNodes().isNotEmpty() }
        }

        // 2. Test
        run {
            onAllNodesWithText("main").onFirst().performMouseInput { rightClick() }
            onNodeWithText("Pull 1 commit").performClick()
            waitForText("Pulled 1 commit into main. You're still on idea.")
            // The first is at the top of the window.
            onAllNodesWithText("idea")[1].performMouseInput { rightClick() }
            onNodeWithText("Push to origin").performClick()
            waitForText("Pushed idea to origin")
        }

        // 3. Assert
        run {
            assertEquals("idea", mine.git("branch", "--show-current"))
            assertEquals("Change c.txt", mine.git("log", "-1", "--format=%s", "main"))
            assertEquals(remote.git("rev-parse", "idea"), mine.git("rev-parse", "idea"))
        }
    }

    @Test
    fun pullThatConflictsOpensTheEditor() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            share()
            mine.write("a.txt", "mine\n").commit("Mine")
            pushTheirs("a.txt")
            show()
        }

        // 2. Test
        run {
            onNodeWithContentDescription("Pull").performClick()
            waitForText("Merging origin/main into main")
        }

        // 3. Assert
        run {
            assertEquals(listOf("a.txt"), state.conflicts.unresolved)
            assertEquals("Mine", mine.git("log", "-1", "--format=%s"))
        }
    }

    @Test
    fun choosesByDoubleClicking() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            share()
            theirs.git("switch", "--create", "remote-idea")
            pushTheirs("c.txt")
            mine.git("fetch")
            show()
        }

        // 2. Test
        run {
            onAllNodesWithText("remote-idea").onFirst().performMouseInput {
                click()
                click()
            }
            waitForBranch("remote-idea")
        }

        // 3. Assert
        run {
            assertEquals("origin/remote-idea", mine.git("rev-parse", "--abbrev-ref", "@{upstream}"))
        }
    }
}
