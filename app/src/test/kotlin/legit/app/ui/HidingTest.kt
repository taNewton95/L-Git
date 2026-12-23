package legit.app.ui

import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import legit.app.state.Hidden
import legit.core.git.Head
import legit.core.git.Ref
import legit.core.git.RefKind
import legit.core.git.TestRepository
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class HidingTest : UiTest() {

    private val subjects: List<String?> get() = state.view!!.rows.map { it.commit?.subject }

    private val hidden: Set<String> get() = state.view!!.let { view -> view.snapshot.refs.filter { it in view.hidden } }
        .map { it.fullName }.toSet()

    /** `main` and `idea`, both pushed, `old`, which isn't, and a tag on a commit that isn't on any branch. */
    private fun share() {
        TestRepository(Files.createDirectories(folder.resolve("remote.git"))).git("init", "--bare", "--initial-branch=main")
        mine.init().write("a.txt", "1\n").commit("First")
        mine.git("remote", "add", "origin", folder.resolve("remote.git").toString())
        mine.git("switch", "-c", "idea")
        mine.write("b.txt", "1\n").commit("An idea")
        mine.git("switch", "--detach", "main")
        mine.write("c.txt", "1\n").commit("Released")
        mine.git("tag", "v1")
        mine.git("switch", "-c", "old", "main")
        mine.write("d.txt", "1\n").commit("Old work")
        mine.git("switch", "main")
        mine.write("a.txt", "2\n").commit("Second")
        mine.git("push", "--set-upstream", "origin", "main", "idea")
    }

    /** Clicks an eye, which only shows with the mouse over its row. */
    private fun DesktopComposeUiTest.clickEye(row: String, name: String) {
        waitForText(row)
        onAllNodesWithText(row)[0].performMouseInput { moveTo(center) }
        onNodeWithContentDescription(name).performClick()
    }

    @Test
    fun hidesABranchAndRemembersIt() = runDesktopComposeUiTest(1500, 900) {
        val branch = "refs/heads/idea"
        val copy = "refs/remotes/origin/idea"
        val before: List<String?>
        val after: List<String?>
        val hiddenThen: Set<String>
        val saved: Hidden?

        // 1. Setup
        run {
            share()
            show()
            before = subjects
        }

        // 2. Test
        run {
            clickEye("idea", "Hide idea")
            settle { hidden.isNotEmpty() }
            after = subjects
            hiddenThen = hidden
            saved = store.load().hidden[state.repository!!.root]

            // Clicking it in the tree can't go anywhere.
            onAllNodesWithText("idea")[0].performClick()
            waitForText("That's hidden from the graph")

            menu(on = "old", item = "Show all")
            settle { hidden.isEmpty() }
        }

        // 3. Assert
        run {
            assertTrue("An idea" in before)
            assertEquals(before - "An idea", after)
            assertEquals(setOf(branch, copy), hiddenThen)
            assertEquals(Hidden(exceptions = setOf(branch, copy)), saved)
            assertEquals(before, subjects)
            assertTrue(store.load().hidden.isEmpty())
        }
    }

    @Test
    fun showsOnlyOneBranchWithTheMainOne() = runDesktopComposeUiTest(1500, 900) {
        val only: List<String?>
        val afterSwitching: List<String?>

        // 1. Setup
        run {
            share()
            show()
        }

        // 2. Test
        run {
            menu(on = "old", item = "Show only this")
            settle { hidden.isNotEmpty() }
            only = subjects

            // Switching to a hidden one brings it back.
            mine.git("switch", "idea")
            readAgain { state.view!!.current?.name == "idea" }
            afterSwitching = subjects
        }

        // 3. Assert
        run {
            assertEquals(setOf("Second", "Old work", "First"), only.toSet())
            assertEquals(setOf("Second", "Old work", "An idea", "First"), afterSwitching.toSet())
            assertEquals(setOf("refs/tags/v1"), hidden)
        }
    }

    @Test
    fun hidesAWholeList() = runDesktopComposeUiTest(1500, 900) {
        val names = setOf("refs/heads/idea", "refs/heads/old")

        // 1. Setup
        run {
            share()
            show()
        }

        // 2. Test
        run {
            clickEye("Local", "Hide Local")
            settle { hidden == names }
            clickEye("Tags", "Hide Tags")
            settle { "refs/tags/v1" in hidden }
            clickEye("Remote: origin", "Hide Remote: origin")
            settle { "refs/remotes/origin/main" in hidden }
        }

        // 3. Assert
        run {
            assertEquals(listOf<String?>("Second", "First"), subjects)
            // What's been pushed is still known, or it could be squashed.
            assertEquals("Already pushed", state.view!!.let { it.squashProblem(it.rows.mapNotNull { row -> row.commit }) })
        }
    }

    @Test
    fun collapsedListsAreRemembered() = runDesktopComposeUiTest(1500, 900) {
        val whenOpen: Int
        val whenCollapsed: Int
        val saved: Set<String>?

        // 1. Setup
        run {
            share()
            show()
            waitForText("Tags")
            whenOpen = onAllNodesWithText("v1").fetchSemanticsNodes().size
        }

        // 2. Test
        run {
            onNodeWithText("Tags").performClick()
            waitForIdle()
            whenCollapsed = onAllNodesWithText("v1").fetchSemanticsNodes().size
            // This is what's read the next time it starts.
            saved = store.load().collapsed[state.repository!!.root]
            onNodeWithText("Tags").performClick()
            waitForIdle()
        }

        // 3. Assert
        run {
            assertEquals(whenOpen - 1, whenCollapsed)
            assertEquals(setOf("Tags"), saved)
            assertEquals(whenOpen, onAllNodesWithText("v1").fetchSemanticsNodes().size)
            assertTrue(store.load().collapsed.isEmpty())
        }
    }

    @Test
    fun currentBranchCantBeHidden() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            share()
            show()
            waitForText("Local")
        }

        // 2. Test
        run {
            onAllNodesWithText("main").let { it[it.fetchSemanticsNodes().indexOfFirst { node -> node.positionInRoot.y > 100 }] }
                .performMouseInput { rightClick() }
        }

        // 3. Assert
        run { onNodeWithText("Hide from graph").assertIsNotEnabled() }
    }

    @Test
    fun namesAreMatchedCarefully() {
        fun ref(kind: RefKind, name: String, remote: String? = null) = Ref(kind, name, "1", Instant.EPOCH, remote)

        val feature = ref(RefKind.Local, "feature")
        val trunk = ref(RefKind.Remote, "development", "origin")
        val added = ref(RefKind.Remote, "added", "origin")
        val inFork = ref(RefKind.Remote, "development", "origin2")
        val head = Head("main", "1")
        val one: Hidden
        val group: Hidden

        // 1. Setup
        run {}

        // 2. Test
        run {
            one = Hidden().with(feature, listOf(feature, trunk), isHidden = true)
            group = Hidden().withGroup(listOf(trunk), head, isHidden = true)
        }

        // 3. Assert
        run {
            assertTrue(feature in one)
            assertFalse(trunk in one)
            // Anything that turns up later in a hidden list is hidden too.
            assertTrue(added in group)
            assertFalse(inFork in group)
            assertFalse(trunk in group.with(trunk, listOf(trunk), isHidden = false))
            // A new branch with the name of one that was deleted shows.
            assertFalse(feature in one.tidy(listOf(trunk), head))
            assertEquals(group, Hidden.parse(group.save()))
        }
    }
}
