package legit.app.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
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
}
