package legit.app.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import legit.app.state.AppState
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import legit.core.github.Issue

@OptIn(ExperimentalTestApi::class)
class IssuesTest : UiTest() {

    private fun DesktopComposeUiTest.showGitHub() {
        mine.init().write("a.txt", "1\n").commit("#42: take gift cards")
        // Nothing here should really go to GitHub.
        mine.git("config", "protocol.allow", "never")
        mine.git("remote", "add", "origin", "https://github.com/octocat/hello.git")
        mine.git("switch", "--create", "12-it-breaks")
        mine.write("a.txt", "2\n")
        show { AppState(it, store, findGitHub = { fakeGitHub() }) }
        settle("GitHub is found") { state.gitHub.isAvailable && state.gitHub.name != null }
    }

    @Test
    fun picksAnIssueWhileTyping() = runDesktopComposeUiTest(1500, 900) {
        val afterEscape: String

        // 1. Setup
        run { showGitHub() }

        // 2. Test
        run {
            val summary = onNodeWithContentDescription("Summary")

            summary.performTextInput("Fix #")
            waitForText("This branch")
            summary.performKeyInput { pressKey(Key.Enter) }
            assertEquals("Fix #12 ", state.draft.summary)

            summary.performTextInput("and #gift")
            waitForText("Gift cards")
            onNodeWithText("It breaks").assertDoesNotExist()
            summary.performKeyInput { pressKey(Key.Tab) }
            assertEquals("Fix #12 and #42 ", state.draft.summary)

            summary.performTextInput("#")
            waitForText("More things")
            summary.performKeyInput { pressKey(Key.Escape) }
            summary.performTextInput("4")
            waitForIdle()
            onNodeWithText("Gift cards").assertDoesNotExist()
            afterEscape = state.draft.summary
        }

        // 3. Assert
        run { assertEquals("Fix #12 and #42 #4", afterEscape) }
    }

    @Test
    fun hoveringSaysWhatItIs() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run { showGitHub() }

        // 2. Test
        run {
            onAllNodesWithText("#42: take gift cards", useUnmergedTree = true)[0].performMouseInput { moveTo(Offset(10f, height / 2f)) }
            waitForText("Gift cards")
        }

        // 3. Assert
        run {
            onNodeWithText("Pull request #42").assertExists()
            onNodeWithText("Merged").assertExists()
        }
    }

    @Test
    fun menuOpensTheIssueOfABranch() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run { showGitHub() }

        // 2. Test
        run { menu("12-it-breaks", "Copy branch name", index = 1) }

        // 3. Assert
        run {
            onAllNodesWithText("12-it-breaks")[1].performMouseInput { press(androidx.compose.ui.test.MouseButton.Secondary) }
            onNodeWithText("Open #12 on GitHub").assertExists()
        }
    }

    /** The message the card opens over can be selected, but the card is in a layer of its own. */
    @Test
    fun clickingACardDoesNothing() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run { showGitHub() }

        // 2. Test
        run {
            // The message is in the details as well once its commit is selected.
            runOnIdle { state.select(state.view!!.snapshot.commits.single().hash) }
            waitUntil { onAllNodesWithText("#42: take gift cards").fetchSemanticsNodes().size == 2 }
            onAllNodesWithText("#42: take gift cards")[1].performMouseInput { moveTo(Offset(8f, 8f)) }
            waitForText("Gift cards")
            onNodeWithText("Gift cards").performMouseInput {
                moveTo(Offset(20f, 8f))
                press()
                release()
            }
            waitForIdle()
        }

        // 3. Assert
        run { onNodeWithText("Gift cards").assertExists() }
    }

    @Test
    fun wholeNumbersAreLeftAlone() = runDesktopComposeUiTest(1500, 900) {
        val afterTab: String
        val afterChoosing: String

        // 1. Setup
        run { showGitHub() }

        // 2. Test
        run {
            val summary = onNodeWithContentDescription("Summary")

            summary.performTextInput("Fixes #4")
            waitForText("Gift cards")
            summary.performKeyInput { pressKey(Key.Tab) }
            waitForIdle()
            afterTab = state.draft.summary

            summary.performClick()
            summary.performTextInput("2 and #1")
            waitForText("It breaks")
            summary.performKeyInput {
                pressKey(Key.DirectionDown)
                pressKey(Key.Enter)
            }
            afterChoosing = state.draft.summary
        }

        // 3. Assert
        run {
            assertEquals("Fixes #4", afterTab)
            assertEquals("Fixes #42 and #12 ", afterChoosing)
        }
    }

    /** The list is read again while it's open, and the one that was chosen may have been closed since. */
    @Test
    fun listCanEmptyWhileItsOpen() = runDesktopComposeUiTest(1500, 900) {
        val script = folder.resolve("gh.sh")

        // 1. Setup
        run {
            showGitHub()
            onNodeWithContentDescription("Summary").performTextInput("For #gift")
            waitForText("Gift cards")
        }

        // 2. Test
        run {
            script.writeText(script.readText().replace("42\\tGift cards\\n", ""))
            onNodeWithContentDescription("Summary").performKeyInput { pressKey(Key.DirectionDown) }
            runOnIdle { state.gitHub.readIssues(state.gitHub.name!!) }
            settle("it's read again") { state.gitHub.issuesOf(state.gitHub.name!!).size == 2 }
            waitForIdle()
        }

        // 3. Assert
        run {
            onNodeWithText("Gift cards").assertDoesNotExist()
            assertEquals("For #gift", state.draft.summary)
        }
    }

    @Test
    fun suggestsAnExactNumberFirst() {
        val numbers: List<List<Int>>

        // 1. Setup
        run {}

        // 2. Test
        run {
            val issues = listOf(42, 41, 4, 12).map { Issue(it, "Issue 4") }

            numbers = listOf("4", "", "issue").map { query -> suggestIssues(issues, query, branchIssue = 12).map { it.number } }
        }

        // 3. Assert
        run { assertEquals(listOf(listOf(4, 12, 42, 41), listOf(12, 42, 41, 4), listOf(12, 42, 41, 4)), numbers) }
    }
}
