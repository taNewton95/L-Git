package legit.app.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ScrollWheel
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import legit.core.git.OperationKind
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ConflictsTest : UiTest() {

    /** `a.txt` conflicts twice, and `gone.txt` was changed on main but deleted on idea. */
    private fun clash() {
        val lines = (1..20).map { "line $it" }

        fun write(first: String, last: String) =
            mine.write("a.txt", (listOf(first) + lines.drop(1).dropLast(1) + last).joinToString("\n", postfix = "\n"))

        mine.init().write("gone.txt", "1\n")
        write("line 1", "line 20")
        mine.commit("First")
        mine.git("switch", "--create", "idea")
        write("theirs\n\tindented", "their end")
        mine.git("rm", "gone.txt")
        mine.commit("Idea")
        mine.git("switch", "main")
        write("ours", "our end")
        mine.write("gone.txt", "2\n").commit("Main")
    }

    private fun text(file: String) = mine.path.resolve(file).readText()

    @Test
    fun resolvesAMerge() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            clash()
            show()
        }

        // 2. Test
        run {
            menu("idea", "Merge into main")
            waitForText("Merging idea into main")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithText("Commit merge").assertIsNotEnabled()

            onNodeWithContentDescription("Take all 2 lines from theirs").performClick()
            onNodeWithContentDescription("Take line 1 of ours").performClick()
            onNodeWithText("Mark resolved").assertIsNotEnabled()
            onNodeWithContentDescription("Next conflict").performClick()
            waitForIdle()
            onNodeWithContentDescription("Take this line from ours").performClick()
            onNodeWithContentDescription("Result for conflict 2").performTextReplacement("by hand\n\tend")
            onNodeWithText("Edited by hand").assertExists()
            onNodeWithText("Mark resolved").performClick()

            settle("the next file is shown") { state.conflicts.open?.file?.path == "gone.txt" }
            onNodeWithContentDescription("Delete the file, as idea did").performClick()
            onNodeWithText("Mark resolved").performClick()
            settle("everything is resolved") { state.conflicts.canFinish }
            onNodeWithText("Commit merge").performClick()
            settle("it's merged") { state.view!!.snapshot.operation == null }
        }

        // 3. Assert
        run {
            waitForText("Merged idea into main")
            assertEquals("", mine.git("status", "--short"))
            assertEquals("Merge branch 'idea'", mine.git("log", "-1", "--format=%s"))
            assertEquals("theirs\n\tindented\nours\nline 2\n", text("a.txt").substringBefore("line 3\n"))
            assertEquals("line 19\nby hand\n\tend\n", text("a.txt").let { it.substring(it.indexOf("line 19")) })
            assertEquals("a.txt", mine.git("ls-files"))
        }
    }

    @Test
    fun changingAResolvedFileReopensIt() = runDesktopComposeUiTest(1500, 900) {
        val afterFirst: String
        val canFinish: Boolean

        // 1. Setup
        run {
            clash()
            show()
        }

        // 2. Test
        run {
            menu("idea", "Merge into main")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithText("Take both").performClick()
            onNodeWithText("Mark resolved").performClick()
            settle("it's resolved") { state.conflicts.resolved == listOf("a.txt") }
            afterFirst = text("a.txt").lines().first()

            onNodeWithContentDescription("Previous conflicted file").performClick()
            settle("it's open again") { state.conflicts.open?.file?.path == "a.txt" }
            onNodeWithText("Swap order").performClick()
            waitForIdle()
            canFinish = state.conflicts.resolved.isEmpty()
            onNodeWithText("Mark resolved").performClick()
            settle("it's resolved again") { state.conflicts.resolved == listOf("a.txt") }
        }

        // 3. Assert
        run {
            assertEquals("ours", afterFirst)
            assertEquals(true, canFinish)
            assertEquals("theirs", text("a.txt").lines().first())
        }
    }

    @Test
    fun abortsAfterAsking() = runDesktopComposeUiTest(1500, 900) {
        val head: String

        // 1. Setup
        run {
            clash()
            head = mine.git("rev-parse", "HEAD")
            show()
        }

        // 2. Test
        run {
            menu("idea", "Rebase main onto this")
            waitForText("Rebasing main onto idea")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithText("Take both").performClick()
            onNodeWithText("Abort rebase").performClick()
            onNodeWithText("Carry on").performClick()
            assertEquals(OperationKind.Rebase, state.view!!.snapshot.operation?.kind)
            onNodeWithText("Abort rebase").performClick()
            state.actions.ask.let { ask -> runOnIdle { (ask as legit.app.state.Ask.Confirm).onConfirm(); state.actions.ask = null } }
            settle("it's back") { state.view!!.snapshot.operation == null }
        }

        // 3. Assert
        run {
            assertEquals(head, mine.git("rev-parse", "main"))
            assertEquals("main", mine.git("branch", "--show-current"))
            assertNull(state.failure)
        }
    }

    @Test
    fun resolvesChangesLeftOnABranch() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("branch", "idea")
            mine.write("a.txt", "unfinished\n")
            show()
            onNodeWithContentDescription("Summary").performTextInput("Half written")
        }

        // 2. Test
        run {
            runOnIdle { state.branches.switchTo(state.view!!.branch("idea")!!) }
            waitForText("Leave them on main")
            onNodeWithText("Leave them on main").performClick()
            settle { state.view!!.snapshot.head.branch == "idea" }
            // Somebody else moves main on.
            mine.git("branch", "--force", "main", mine.git("commit-tree", "-p", "main", "-m", "Newer", newerTree()))
            runOnIdle { state.branches.switchTo(state.view!!.branch("main")!!) }
            waitForText("Your changes clash with newer commits")
            onNodeWithText("Resolve conflicts").performClick()
            waitForText("Putting stashed changes back on main")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithContentDescription("Take this line from theirs").performClick()
            onNodeWithText("Mark resolved").performClick()
            settle("it's resolved") { state.conflicts.canFinish }
            onNodeWithText("Finish").performClick()
            settle("it's finished") { state.view!!.snapshot.operation == null }
        }

        // 3. Assert
        run {
            assertEquals("unfinished\n", text("a.txt"))
            assertEquals("", mine.git("stash", "list"))
            assertEquals("Half written", state.draft.summary)
        }
    }

    private fun newerTree(): String {
        val file = folder.resolve("newer.txt").toFile().apply { writeText("newer\n") }
        val hash = mine.git("hash-object", "-w", file.path)

        mine.git("update-index", "--cacheinfo", "100644,$hash,a.txt")

        return mine.git("write-tree").also { mine.git("reset") }
    }

    /** Git can stop at a file with none of its lines clashing, when it's been told not to merge that kind itself. */
    @Test
    fun showsAFileWithNothingThatClashes() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            mine.init().write(".gitattributes", "*.lock -merge\n").write("a.lock", "1\n2\n3\n4\n5\n").commit("First")
            mine.git("switch", "--create", "idea")
            mine.write("a.lock", "theirs\n2\n3\n4\n5\n").commit("Idea")
            mine.git("switch", "main")
            mine.write("a.lock", "1\n2\n3\n4\nours\n").commit("Main")
            show()
        }

        // 2. Test
        run {
            menu("idea", "Merge into main")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithContentDescription("Use the file from idea").performClick()
            onNodeWithText("Mark resolved").performClick()
            settle("it's resolved") { state.conflicts.canFinish }
        }

        // 3. Assert
        run { assertEquals("theirs\n2\n3\n4\n5\n", text("a.lock")) }
    }

    /** A fetch in the background can move the branch that a side is called after. */
    @Test
    fun keepsChoicesWhenASideIsCalledSomethingElse() = runDesktopComposeUiTest(1500, 900) {
        val names = ArrayList<String?>()

        // 1. Setup
        run {
            clash()
            show()
        }

        // 2. Test
        run {
            menu("idea", "Rebase main onto this")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithText("Take both").performClick()
            names += state.view!!.snapshot.operation?.ours
            mine.git("update-ref", "refs/heads/idea", mine.git("rev-parse", "idea~1"))
            readAgain { state.view!!.snapshot.operation?.ours != "idea" }
            waitForIdle()
            names += state.view!!.snapshot.operation?.ours
        }

        // 3. Assert
        run {
            assertEquals(2, names.distinct().size, "$names")
            assertEquals(true, state.conflicts.open?.isReady)
        }
    }

    @Test
    fun neverReplacesWhatAnotherProgramDid() = runDesktopComposeUiTest(1500, 900) {
        val afterRefused: String
        val afterReplacing: String

        // 1. Setup
        run {
            clash()
            show()
        }

        // 2. Test
        run {
            menu("idea", "Merge into main")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithText("changed in another program", substring = true).assertDoesNotExist()
            onNodeWithText("Take both").performClick()
            // The markers are all still there, and nothing has said that the file is different now.
            mine.write("a.txt", text("a.txt").replace("line 5\n", "line five\n"))
            onNodeWithText("Mark resolved").performClick()
            waitForText("a.txt has changed since it was shown, so it wasn't saved. Have another look first.")
            settle("it's read again") { state.conflicts.open?.isEditedElsewhere == true }
            waitForIdle()
            onNodeWithText("changed in another program", substring = true).assertExists()
            afterRefused = text("a.txt")
            onNodeWithText("Mark resolved").performClick()
            settle("it's resolved") { state.conflicts.resolved == listOf("a.txt") }
            afterReplacing = text("a.txt")

            // It's read again whenever it's opened, so a change made after that is noticed as well.
            mine.write("a.txt", "by hand\n")
            onNodeWithContentDescription("Previous conflicted file").performClick()
            settle("the change is noticed") { state.conflicts.open?.let { it.file.path == "a.txt" && it.isEditedElsewhere } == true }
            waitForIdle()
            onNodeWithText("Use it as it is").performClick()
            settle("it's taken as it is") { mine.git("show", ":a.txt") == "by hand" }
        }

        // 3. Assert
        run {
            assertTrue("line five" in afterRefused && "<<<<<<<" in afterRefused)
            assertTrue("line 5\n" in afterReplacing && "<<<<<<<" !in afterReplacing)
            assertEquals("by hand\n", text("a.txt"))
        }
    }

    /** Once it's staged, Git has nothing to say that it wasn't resolved here. */
    @Test
    fun neverReplacesWhatAnotherProgramResolved() = runDesktopComposeUiTest(1500, 900) {
        val shown: Boolean

        // 1. Setup
        run {
            clash()
            show()
        }

        // 2. Test
        run {
            menu("idea", "Merge into main")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithText("Take both").performClick()
            mine.write("a.txt", "by hand\n").git("add", "a.txt")
            readAgain("it's resolved") { state.conflicts.resolved == listOf("a.txt") && state.conflicts.open?.isStarted == false }
            onNodeWithText("Conflict 1 of 2: already resolved, but you can choose again").assertExists()
            shown = onAllNodesWithText("This file was already resolved", substring = true).fetchSemanticsNodes().isNotEmpty()
            onNodeWithText("Take both").performClick()
            onNodeWithText("This file was already resolved", substring = true).assertExists()
            onNodeWithText("Use it as it is").performClick()
            settle("it's resolved again") { state.conflicts.resolved == listOf("a.txt") }
        }

        // 3. Assert
        run {
            assertFalse(shown)
            assertEquals("by hand\n", text("a.txt"))
        }
    }

    /** Staging everything doesn't resolve anything by itself, so there's nothing better than what was chosen here. */
    @Test
    fun keepsChoicesWhenEverythingIsStaged() = runDesktopComposeUiTest(1500, 900) {
        val chosen: List<String?>

        // 1. Setup
        run {
            clash()
            show()
        }

        // 2. Test
        run {
            menu("idea", "Merge into main")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithText("Take both").performClick()
            onNodeWithContentDescription("Result for conflict 1").performTextReplacement("written with care")
            mine.git("add", "--all")
            readAgain { state.view!!.snapshot.workingTree.unstaged.isEmpty() }
            waitForText("This file was already resolved. Marking it resolved here replaces that.")
            chosen = state.conflicts.open!!.choices.map { it.text }
            onNodeWithText("Mark resolved").performClick()
            settle("it's saved") { "written with care" in text("a.txt") }
        }

        // 3. Assert
        run {
            assertEquals("written with care", chosen.first())
            assertFalse("<<<<<<<" in text("a.txt"))
        }
    }

    /** Whatever another program resolved last is better than what was chosen here before that. */
    @Test
    fun forgetsChoicesOnceItsResolvedElsewhere() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            clash()
            show()
        }

        // 2. Test
        run {
            menu("idea", "Merge into main")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithText("Take both").performClick()
            onNodeWithContentDescription("Next conflicted file").performClick()
            settle("the next file is read") { state.conflicts.open?.file?.path == "gone.txt" }
            onNodeWithContentDescription("Delete the file, as idea did").performClick()
            // For a file that one side deleted, this is what keeps it.
            mine.git("add", "--all")
            readAgain("only one is resolved") {
                state.view!!.snapshot.workingTree.unstaged.isEmpty() && state.conflicts.unresolved == listOf("a.txt")
            }
            mine.write("a.txt", "by hand\n")
            readAgain { state.view!!.snapshot.workingTree.unstaged.size == 1 }
            mine.git("add", "a.txt")
            readAgain("it's resolved") { state.conflicts.canFinish }
            onNodeWithText("Commit merge").performClick()
            settle("it's merged") { state.view!!.snapshot.operation == null }
        }

        // 3. Assert
        run {
            assertEquals("by hand\n", text("a.txt"))
            assertEquals("2\n", text("gone.txt"))
        }
    }

    @Test
    fun asksBeforeForgettingEarlierCommits() = runDesktopComposeUiTest(1500, 900) {
        val firstAsk: Boolean
        val head: String

        // 1. Setup
        run {
            clash()
            mine.git("rm", "--quiet", "gone.txt")
            mine.git("commit", "--quiet", "--amend", "--no-edit")
            head = mine.write("a.txt", text("a.txt").replace("ours\n", "ours again\n")).commit("Main again")
            show()
        }

        // 2. Test
        run {
            // Nothing has been done yet, so there's nothing to ask about.
            menu("idea", "Rebase main onto this")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithText("Abort rebase").performClick()
            settle("it's back") { state.view!!.snapshot.operation == null }
            firstAsk = state.actions.ask != null

            menu("idea", "Rebase main onto this")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithText("Take both").performClick()
            onNodeWithText("Mark resolved").performClick()
            settle("it's resolved") { state.conflicts.canFinish }
            onNodeWithText("Continue rebase").performClick()
            settle("it stops again") { state.view!!.snapshot.operation?.step == 2 && state.conflicts.open != null }
            onNodeWithText("Abort rebase").performClick()
            waitForText("Abort rebase?")
        }

        // 3. Assert
        run {
            assertFalse(firstAsk)
            assertEquals(2, state.view!!.snapshot.operation?.step)
            assertEquals(head, mine.git("rev-parse", "main"))
        }
    }

    /** One text box can't be as tall as this, so the result is a list instead. */
    @Test
    fun takesAVeryLongSide() = runDesktopComposeUiTest(1500, 900) {
        fun lines(side: String) = (1..13_000).joinToString("") { "$side $it\n" }

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("switch", "--create", "idea")
            mine.write("big.txt", lines("theirs")).commit("Idea")
            mine.git("switch", "main")
            mine.write("big.txt", lines("ours")).commit("Main")
            show()
        }

        // 2. Test
        run {
            menu("idea", "Merge into main")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithContentDescription("Take all 13000 lines from ours").performClick()
            waitForText("Conflict 1 of 1: this is too long to edit here")
            onNodeWithText("Mark resolved").performClick()
            settle("it's resolved") { state.conflicts.canFinish }
        }

        // 3. Assert
        run { assertEquals(lines("ours"), text("big.txt")) }
    }

    /** Some letters are as wide as Latin ones, and others are far wider. */
    @Test
    fun scrollsToTheEndOfALine() = runDesktopComposeUiTest(1500, 900) {
        val ends = ArrayList<Float>()

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("switch", "--create", "idea")
            mine.write("a.txt", "ж".repeat(150) + "\n").commit("Idea")
            mine.git("switch", "main")
            mine.write("a.txt", "மொழி".repeat(40) + "\n").commit("Main")
            show()
        }

        // 2. Test
        run {
            menu("idea", "Merge into main")
            settle("the file is read") { state.conflicts.open != null }
            for (side in listOf("ours", "theirs")) {
                onNodeWithText("Take neither").performClick()
                onNodeWithContentDescription("Take this line from $side").performClick()
                onNodeWithContentDescription("Result for conflict 1").performMouseInput {
                    moveTo(centerLeft + Offset(20f, 0f))
                    repeat(100) { scroll(10f, ScrollWheel.Horizontal) }
                }
                waitForIdle()
                ends += onNodeWithContentDescription("Result for conflict 1").getUnclippedBoundsInRoot().right.value
            }
        }

        // 3. Assert
        run {
            // The files are to the right of where the result ends.
            assertTrue(ends.all { it in 1_000f..1_200f }, "$ends")
        }
    }

    /** Adding more than fits in the box can't make the box go away, as it holds what's been typed so far. */
    @Test
    fun turnsDownMoreThanFits() = runDesktopComposeUiTest(1500, 900) {
        val long = "x".repeat(3_000)
        val before: String?
        val after: String?

        // 1. Setup
        run {
            clash()
            show()
        }

        // 2. Test
        run {
            menu("idea", "Merge into main")
            settle("the file is read") { state.conflicts.open != null }
            onNodeWithContentDescription("Take line 1 of ours").performClick()

            val result = onNodeWithContentDescription("Result for conflict 1")

            result.performTextReplacement(long)
            waitForIdle()
            before = state.conflicts.open?.choices?.first()?.text
            result.performTextReplacement("line\n".repeat(5_000))
            result.performTextReplacement("x".repeat(50_000))
            waitForText("That's too long to edit here, so it wasn't added")
            result.assertExists()
            after = state.conflicts.open?.choices?.first()?.text
        }

        // 3. Assert
        run { assertEquals(listOf<String?>(long, long), listOf(before, after)) }
    }
}
