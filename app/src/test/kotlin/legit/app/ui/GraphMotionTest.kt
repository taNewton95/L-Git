package legit.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.onRoot
import legit.app.state.AppState
import legit.app.state.Label
import legit.app.state.LabelMove
import legit.app.state.RepositoryView
import legit.app.state.findLabelMoves
import legit.app.state.without
import legit.app.theme.LegitTheme
import legit.app.theme.LocalReducedMotion
import legit.core.git.Repository
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class GraphMotionTest : UiTest() {
    private lateinit var graph: GraphState

    /** Only the graph, so that its own state can be looked at. */
    private fun DesktopComposeUiTest.showGraph(isReduced: Boolean = false) {
        store.save(legit.app.state.Settings(repositories = listOf(mine.path)))
        setContent {
            val scope = rememberCoroutineScope()

            state = remember { AppState(scope, store).apply { start() } }
            LegitTheme(isDark = true) {
                CompositionLocalProvider(LocalReducedMotion provides isReduced) {
                    Box(Modifier.fillMaxSize()) {
                        state.view?.let { view ->
                            graph = remember { GraphState(view.graph.laneCount) }
                            GraphPanel(state, view, graph)
                        }
                    }
                }
            }
        }
        waitUntil(timeoutMillis = 8_000) { state.view != null }
        waitForIdle()
    }

    private fun picture(test: DesktopComposeUiTest, name: String) {
        val output = System.getenv("LEGIT_SCREENSHOTS") ?: return

        ImageIO.write(test.onRoot().captureToImage().toAwtImage(), "png", Path.of(output).resolve("$name.png").toFile())
    }

    @Test
    fun hoveringALabelTracesItsBranch() = runDesktopComposeUiTest(1000, 500) {
        val isOnBranch: List<Boolean>

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("switch", "--create", "idea")
            mine.write("b.txt", "1\n").commit("Idea")
            mine.git("switch", "main")
            mine.write("a.txt", "2\n").commit("Main")
            showGraph()
        }

        // 2. Test
        run {
            onAllNodesWithText("idea", useUnmergedTree = true)[0].performMouseInput { moveTo(center) }
            waitUntil(timeoutMillis = 5_000) { graph.trace != null && graph.traced.value == 1f }
            isOnBranch = state.view!!.graph.rows.map { it in graph.trace!! }
            picture(this, "trace")
            onNodeWithText("Date").performMouseInput { moveTo(Offset(2f, 2f)) }
            waitUntil(timeoutMillis = 5_000) { graph.trace == null }
        }

        // 3. Assert
        run {
            assertEquals(1, state.view!!.rows.indices.count { isOnBranch[it] && state.view!!.rows[it].commit?.subject == "Idea" })
            assertEquals(false, isOnBranch[state.view!!.rows.indexOfFirst { it.commit?.subject == "Main" }])
        }
    }

    @Test
    fun slidesALabelToItsNewCommit() = runDesktopComposeUiTest(1000, 500) {
        val moves: List<LabelMove>

        // 1. Setup
        run {
            mine.init()
            (1..6).forEach { mine.write("a.txt", "$it\n").commit("Commit $it") }
            showGraph()
        }

        // 2. Test
        run {
            mainClock.autoAdvance = false
            mine.git("branch", "keep")
            mine.git("reset", "--hard", "HEAD~4")
            state.refresh()
            waitUntil(timeoutMillis = 8_000) {
                mainClock.advanceTimeByFrame()
                graph.slide.value > 0.4f && graph.moves.isNotEmpty()
            }
            moves = graph.moves
            picture(this, "slide")
            mainClock.autoAdvance = true
            waitUntil(timeoutMillis = 5_000) { graph.moves.isEmpty() && graph.arrived.isEmpty() }
        }

        // 3. Assert
        run {
            assertEquals(listOf(LabelMove(Label("main", isLocal = true, isCurrent = true), from = 0, to = 4)), moves)
            onNodeWithText("main", useUnmergedTree = true).assertExists()
            assertEquals(1f, graph.pop.value)
        }
    }

    @Test
    fun nothingSlidesWithReducedMotion() = runDesktopComposeUiTest(1000, 500) {
        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            showGraph(isReduced = true)
        }

        // 2. Test
        run {
            mine.write("a.txt", "2\n").commit("Second")
            state.refresh()
            waitUntil(timeoutMillis = 8_000) { graph.shown?.snapshot?.commits?.size == 2 }
        }

        // 3. Assert
        run {
            assertTrue(graph.moves.isEmpty())
            assertNull(graph.trace)
        }
    }

    @Test
    fun aPushMovesOnlyTheRemotesCopy() {
        val moves: List<LabelMove>
        val shown: List<Label>

        // 1. Setup
        run {
            val other = legit.core.git.TestRepository(java.nio.file.Files.createDirectories(folder.resolve("remote.git")))

            other.git("init", "--quiet", "--bare", "--initial-branch=main")
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("remote", "add", "origin", other.path.toString())
            mine.git("push", "--quiet", "--set-upstream", "origin", "main")
            mine.write("a.txt", "2\n").commit("Second")
        }

        // 2. Test
        run {
            fun read() = runBlocking { RepositoryView(assertNotNull(Repository.open(mine.path)).read()) }

            val old = read()

            mine.git("push", "--quiet")

            val new = read()

            moves = findLabelMoves(old, new)
            shown = new.labels.getValue(new.rows[0].id).without(moves, 0)
        }

        // 3. Assert
        run {
            assertEquals(listOf(LabelMove(Label("main", isRemote = true), from = 1, to = 0)), moves)
            assertEquals(listOf(Label("main", isLocal = true, isCurrent = true)), shown)
        }
    }
}
