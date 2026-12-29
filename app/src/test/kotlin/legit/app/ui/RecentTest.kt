package legit.app.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import legit.app.state.Settings
import legit.core.git.TestRepository
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class RecentTest : UiTest() {

    @Test
    fun lastFiveAreAtTheTop() = runDesktopComposeUiTest(1500, 1000) {
        val names = (1..7).map { "repo$it" }
        val paths: List<Path>
        val recent: List<String>
        val shownTwice: List<String>
        val saved: List<String>
        val afterRemoving: List<String>

        // 1. Setup
        run {
            paths = names.map { name ->
                TestRepository(Files.createDirectories(folder.resolve("all/$name"))).init().write("a.txt", "1\n")
                    .also { it.commit("In $name") }.path
            }
            show(Settings(folders = listOf(folder.resolve("all"))))
        }

        // 2. Test
        run {
            paths.plusElement(paths[3]).forEach { path ->
                runOnIdle { state.open(path) }
                settle { state.settings.recent.firstOrNull() == path }
            }
            recent = state.recent.map { "${it.fileName}" }
            saved = store.load().recent.map { "${it.fileName}" }

            onNodeWithText("Repository").performClick()
            waitForText("Recent")
            shownTwice = names.filter { onAllNodesWithText(it).fetchSemanticsNodes().size == 2 }

            // Searching only lists each one once.
            onNodeWithContentDescription("Find a repository").performTextInput("repo7")
            waitForIdle()
            onNodeWithText("Recent").assertDoesNotExist()

            runOnIdle { state.remove(folder.resolve("all")) }
            settle { state.listed.isEmpty() }
            afterRemoving = state.recent.map { "${it.fileName}" }
        }

        // 3. Assert
        run {
            assertEquals(listOf("repo7", "repo6", "repo5", "repo3", "repo2"), recent)
            assertEquals(listOf("repo4") + recent, saved)
            // The open one is in the bar at the top as well as the full list.
            assertEquals((recent + "repo4").sorted(), shownTwice)
            assertEquals(emptyList(), afterRemoving)
        }
    }

    private fun DesktopComposeUiTest.isMarked(name: String) =
        onAllNodesWithContentDescription("Uncommitted changes in $name", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun saysWhichHaveUncommittedChanges() = runDesktopComposeUiTest(1500, 1000) {
        val made: Map<String, TestRepository>
        val before: List<Boolean>

        // 1. Setup
        run {
            made = listOf("clean", "edited", "open").associateWith { name ->
                TestRepository(Files.createDirectories(folder.resolve("all/$name"))).init().write("a.txt", "1\n")
                    .also { it.commit("In $name") }
            }
            made.getValue("edited").write("a.txt", "2\n").write("b.txt", "1\n")
            made.getValue("open").write("a.txt", "2\n")
            show(Settings(folders = listOf(folder.resolve("all")), lastRepository = made.getValue("open").path))
        }

        // 2. Test
        run {
            onNodeWithText("Repository").performClick()
            settle("they've been looked at") { state.hasChanges(made.getValue("edited").path) }
            waitForIdle()
            before = made.keys.map { isMarked(it) }

            // They're looked at again each time it's opened.
            onNodeWithContentDescription("Find a repository").performKeyInput { pressKey(Key.Escape) }
            settle("the list has closed") { onAllNodesWithText("Clone a repository…").fetchSemanticsNodes().isEmpty() }
            made.getValue("edited").commit("Finished")
            onNodeWithText("Repository").performClick()
            settle { !state.hasChanges(made.getValue("edited").path) }
            waitForIdle()
        }

        // 3. Assert
        run {
            assertEquals(listOf(false, true, true), before)
            assertEquals(listOf(false, false, true), made.keys.map { isMarked(it) })
        }
    }
}
