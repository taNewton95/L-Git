package legit.app.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import legit.app.state.Ask
import legit.app.state.Draft
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@OptIn(ExperimentalTestApi::class)
class SquashingTest : UiTest() {

    /** Commits on main called First to Fourth, with one called Aside on a branch of its own. */
    private fun createHistory() {
        mine.init()
        for (name in listOf("First", "Second")) mine.write("$name.txt", "$name\n").commit(name)
        mine.git("switch", "--create", "other")
        mine.write("aside.txt", "1\n").commit("Aside")
        mine.git("switch", "main")
        mine.write("Third.txt", "1\n").commit("Third\n\nBecause of this")
        mine.write("Fourth.txt", "1\n").commit("Fourth")
    }

    /** A commit in the graph, which may be named beside it as well. */
    private fun DesktopComposeUiTest.row(subject: String) = onNode(hasText(subject) and hasClickAction() and hasText("Ada"))

    private fun DesktopComposeUiTest.shiftClick(text: String) {
        onRoot().performKeyInput { keyDown(Key.ShiftLeft) }
        row(text).performMouseInput { click() }
        onRoot().performKeyInput { keyUp(Key.ShiftLeft) }
        waitForIdle()
    }

    private fun chosen() = state.run.map { it.subject }

    @Test
    fun selectsRunOfCommits() = runDesktopComposeUiTest(1500, 900) {
        val runs = mutableListOf<List<String>>()
        val message: String?

        // 1. Setup
        run {
            createHistory()
            show()
        }

        // 2. Test
        run {
            row("Fourth").performClick()
            shiftClick("Second")
            runs += chosen()
            // Goes from the same place, and leaves out what's on the other branch.
            shiftClick("First")
            runs += chosen()
            row("Third").performClick()
            runs += chosen()
            shiftClick("Fourth")
            runs += chosen()
            shiftClick("Aside")
            runs += chosen()
            message = state.message
        }

        // 3. Assert
        run {
            assertEquals(
                listOf(
                    listOf("Fourth", "Third", "Second"), listOf("Fourth", "Third", "Second", "First"), emptyList(),
                    listOf("Fourth", "Third"), emptyList(),
                ),
                runs,
            )
            assertEquals("Those commits aren't on the same line, so only the last one is selected", message)
            assertEquals("Aside", state.view!!.let { view -> view.rows[view.indexOf(state.selected)!!].commit?.subject })
        }
    }

    @Test
    fun squashesFromMenu() = runDesktopComposeUiTest(1500, 900) {
        val suggested: Draft
        val stillSelected: Int

        // 1. Setup
        run {
            createHistory()
            mine.write("First.txt", "unfinished\n")
            show()
        }

        // 2. Test
        run {
            row("Second").performClick()
            shiftClick("Fourth")
            row("Third").performMouseInput { rightClick() }
            stillSelected = state.run.size
            onNode(hasText("Squash 3 commits…") and hasAnyAncestor(isPopup())).performClick()
            waitForText("Squash 3 commits into one")
            onNodeWithText("other has some of them too, and stays as it is.", substring = true).assertExists()
            suggested = (state.actions.ask as Ask.Squash).draft
            onNodeWithContentDescription("Summary").performTextReplacement("All three")
            onNode(hasText("Squash") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            settle { state.view!!.snapshot.commits.first().subject == "All three" }
            waitForIdle()
        }

        // 3. Assert
        run {
            assertEquals(3, stillSelected)
            assertEquals(Draft("Second", "Third\n\nBecause of this\n\nFourth"), suggested)
            assertEquals("All three\n\nThird\n\nBecause of this\n\nFourth", mine.git("log", "-1", "--format=%B"))
            assertEquals("All three\nFirst", mine.git("log", "--format=%s"))
            assertEquals("M First.txt", mine.git("status", "--short"))
            assertEquals(mine.git("rev-parse", "HEAD"), state.selected)
            assertEquals(emptyList<String>(), chosen())
            assertEquals("Squashed 3 commits into ${state.selected.take(9)}", state.message)
        }
    }

    /** A hook saying no brings the message back to have another go at. */
    @Test
    fun keepsMessageWhenStopped() = runDesktopComposeUiTest(1500, 900) {
        val before: String

        // 1. Setup
        run {
            createHistory()
            mine.write(".git/hooks/commit-msg", "#!/bin/sh\necho 'Say what kind it is' >&2\nexit 1\n")
            mine.path.resolve(".git/hooks/commit-msg").toFile().setExecutable(true)
            before = mine.git("rev-parse", "HEAD")
            show()
        }

        // 2. Test
        run {
            row("Fourth").performClick()
            shiftClick("Third")
            // From the button beside the graph this time.
            onNodeWithText("Squash 2 commits…").performClick()
            waitForText("Squash 2 commits into one")
            onNodeWithContentDescription("Summary").performTextReplacement("Typed by hand")
            onNode(hasText("Squash") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            waitForText("Say what kind it is")
        }

        // 3. Assert
        run {
            onNodeWithText("The commits weren't squashed").assertExists()
            assertEquals("Typed by hand", assertNotNull(state.actions.ask as? Ask.Squash).draft.summary)
            assertEquals(before, mine.git("rev-parse", "HEAD"))
        }
    }

    /** LéGit saying no is no different, and it's said where it can be seen. */
    @Test
    fun keepsMessageWhenRefused() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            mine.write(".git/hooks/commit-msg", "#!/bin/sh\n: > \"$1\"\n")
            mine.path.resolve(".git/hooks/commit-msg").toFile().setExecutable(true)
            show()
        }

        // 2. Test
        run {
            row("Fourth").performClick()
            shiftClick("Third")
            onNodeWithText("Squash 2 commits…").performClick()
            waitForText("Squash 2 commits into one")
            onNodeWithContentDescription("Summary").performTextReplacement("Typed by hand")
            onNode(hasText("Squash") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            waitForText("The commit needs a message")
        }

        // 3. Assert
        run {
            onNodeWithText("The commits weren't squashed").assertExists()
            assertEquals("Typed by hand", assertNotNull(state.actions.ask as? Ask.Squash).draft.summary)
        }
    }

    /** Nobody is asked for a message that can't be used. */
    @Test
    fun refusesBeforeAsking() = runDesktopComposeUiTest(1500, 900) {
        val message: String?

        // 1. Setup
        run {
            createHistory()
            mine.git("merge", "--no-commit", "--no-ff", "other")
            show()
        }

        // 2. Test
        run {
            row("Fourth").performClick()
            shiftClick("Third")
            onNodeWithText("Squash 2 commits…").performClick()
            settle { state.message != null }
            message = state.message
        }

        // 3. Assert
        run {
            assertEquals("Finish or abort what's already under way before squashing", message)
            assertNull(state.actions.ask)
        }
    }

    /** Both parts can change before the window is next drawn. */
    @Test
    fun keepsBothPartsOfMessage() = runDesktopComposeUiTest(1500, 900) {
        val draft: Draft

        // 1. Setup
        run {
            createHistory()
            mine.write("First.txt", "unfinished\n")
            show()
        }

        // 2. Test
        run {
            val (summary, description) = listOf("Summary", "Description").map { name ->
                onNodeWithContentDescription(name).fetchSemanticsNode().config[SemanticsActions.SetText].action!!
            }

            runOnUiThread {
                summary(AnnotatedString("Sum"))
                description(AnnotatedString("Desc"))
            }
            waitForIdle()
            draft = state.draft
        }

        // 3. Assert
        run { assertEquals(Draft("Sum", "Desc"), draft) }
    }

    @Test
    fun saysWhyItCant() = runDesktopComposeUiTest(1500, 900) {
        val problems = mutableMapOf<String, String?>()

        // 1. Setup
        run {
            createHistory()
            mine.git("merge", "other", "--message", "Merge other")
            mine.write("Fifth.txt", "1\n").commit("Fifth")
            mine.git("switch", "other")
            mine.write("aside.txt", "2\n").commit("Elsewhere")
            mine.git("switch", "main")
            mine.git("update-ref", "refs/remotes/origin/main", "main~3")
            show()
        }

        // 2. Test
        run {
            fun problem(from: String, to: String) {
                val view = state.view!!
                val (one, other) = listOf(from, to).map { name -> view.rows.first { it.commit?.subject == name }.id }

                problems["$from to $to"] = view.squashProblem(assertNotNull(view.run(one, other)))
            }

            problem("Fifth", "Fourth")
            problem("Fourth", "Third")
            problem("Third", "Second")
            problem("Elsewhere", "Aside")
            row("Fifth").performClick()
            shiftClick("Fourth")
            onNodeWithText("Can't be squashed: includes a merge").assertExists()
            onNodeWithText("Squash 3 commits…").assertIsNotEnabled()
            row("Second").performMouseInput { rightClick() }
            onNodeWithText("Squash…").assertIsNotEnabled()
        }

        // 3. Assert
        run {
            assertEquals(
                mapOf<String, String?>(
                    "Fifth to Fourth" to "Includes a merge",
                    "Fourth to Third" to "Some are already pushed",
                    "Third to Second" to "Already pushed",
                    "Elsewhere to Aside" to "Not on the current branch",
                ),
                problems,
            )
            assertNull(state.actions.ask)
        }
    }
}
