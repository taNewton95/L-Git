package legit.app.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import legit.core.git.TestRepository
import legit.core.git.Unfinished

@OptIn(ExperimentalTestApi::class)
class ActionsTest : UiTest() {

    private fun androidx.compose.ui.test.DesktopComposeUiTest.press(button: String) =
        onNode(hasText(button) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()

    @Test
    fun createsRenamesAndDeletesBranch() = runDesktopComposeUiTest(1500, 900) {
        val afterCreate: String
        val afterRename: String

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("branch", "taken")
            mine.write("a.txt", "unfinished\n")
            show()
        }

        // 2. Test
        run {
            onNodeWithContentDescription("Branch").performClick()
            onNodeWithContentDescription("Branch name").performTextInput("taken")
            waitForText("You already have a branch called taken")
            onNodeWithContentDescription("Branch name").performTextInput("too")
            onNodeWithContentDescription("Branch name").performTextInput(" far")
            waitForIdle()
            settle("the name is fine") { state.actions.ask != null }
            waitUntil { runCatching { press("Create") }.isSuccess && state.actions.ask == null }
            settle { state.view!!.snapshot.head.branch != "main" }
            afterCreate = mine.git("branch", "--show-current") + mine.git("status", "--short")

            menu("takentoo-far", "Rename…", index = 1)
            onNodeWithContentDescription("Branch name").performTextInput("better")
            waitUntil { onNodeWithContentDescription("Branch name").performKeyInput { pressKey(Key.Enter) }; state.actions.ask == null }
            settle { state.view!!.snapshot.head.branch == "better" }
            afterRename = mine.git("branch", "--show-current")

            menu("taken", "Delete…")
            waitForText("Delete taken?")
            press("Delete")
            settle { state.view!!.locals.none { it.name == "taken" } }
        }

        // 3. Assert
        run {
            assertEquals("takentoo-farM a.txt", afterCreate)
            assertEquals("better", afterRename)
            assertEquals("better\nmain", mine.git("branch", "--format=%(refname:short)"))
        }
    }

    @Test
    fun mergesAndRebases() = runDesktopComposeUiTest(1500, 900) {
        val merged: String
        val rebased: String

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("switch", "--create", "idea")
            mine.write("b.txt", "1\n").commit("Idea")
            mine.git("switch", "main")
            mine.write("c.txt", "1\n").commit("Main")
            show()
        }

        // 2. Test
        run {
            menu("idea", "Merge into main")
            waitForText("Merged idea into main")
            settle { state.view!!.snapshot.commits.first().isMerge }
            merged = mine.git("log", "-1", "--format=%s")

            mine.git("reset", "--hard", "HEAD^")
            runOnIdle { state.refresh() }
            settle { !state.view!!.snapshot.commits.first().isMerge }
            menu("idea", "Rebase main onto this")
            waitForText("Rebased main onto idea")
            rebased = mine.git("log", "--format=%s")
        }

        // 3. Assert
        run {
            assertEquals("Merge branch 'idea'", merged)
            assertEquals("Main\nIdea\nFirst", rebased)
        }
    }

    @Test
    fun stashesAndPops() = runDesktopComposeUiTest(1500, 900) {
        val away: Boolean

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.write("new.txt", "new\n")
            show()
        }

        // 2. Test
        run {
            onNodeWithContentDescription("Pop").assertIsNotEnabled()
            onNodeWithContentDescription("Stash").performClick()
            onNodeWithText("Name, if you want one").performTextInput("Try this")
            press("Stash")
            waitForText("Try this")
            away = mine.path.resolve("new.txt").exists()
            onNodeWithText("Stash on main").assertExists()
            // Only the one that's selected is put back.
            onNodeWithContentDescription("Pop").assertIsNotEnabled()
            onAllNodesWithText("Try this")[0].performClick()
            onNodeWithContentDescription("Pop").performClick()
            settle { state.view!!.stashes.isEmpty() }
        }

        // 3. Assert
        run {
            assertFalse(away)
            assertTrue(mine.path.resolve("new.txt").exists())
        }
    }

    @Test
    fun discardsOnlyAfterAsking() = runDesktopComposeUiTest(1500, 900) {
        val before: String

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").write("b.txt", "1\n").commit("First")
            mine.write("a.txt", "2\n").write("b.txt", "2\n").write("new.txt", "new\n")
            show()
        }

        // 2. Test
        run {
            menu("a.txt", "Discard changes…")
            press("Cancel")
            before = mine.path.resolve("a.txt").readText()
            menu("a.txt", "Discard changes…")
            press("Discard")
            settle { state.view!!.snapshot.workingTree.fileCount == 2 }
            menu("Uncommitted changes", "Discard all changes…")
            press("Discard all")
            settle { state.view!!.snapshot.workingTree.fileCount == 0 }
        }

        // 3. Assert
        run {
            assertEquals("2\n", before)
            assertEquals("", mine.git("status", "--short"))
            assertFalse(mine.path.resolve("new.txt").exists())
        }
    }

    @Test
    fun worksOnCommits() = runDesktopComposeUiTest(1500, 900) {
        val reset: String
        val tags: String

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.write("a.txt", "2\n").commit("Second")
            show()
        }

        // 2. Test
        run {
            menu("Second", "Revert commit")
            waitForText("Revert \"Second\"")

            menu("First", "Create tag here…")
            onNodeWithContentDescription("Tag name").performTextInput("v1")
            waitUntil { onNodeWithContentDescription("Tag name").performKeyInput { pressKey(Key.Enter) }; state.actions.ask == null }
            settle { state.view!!.tags.isNotEmpty() }
            tags = mine.git("tag", "--points-at", "HEAD~2")

            menu("First", "Reset main to here…")
            waitForText("Keep the changes")
            onNodeWithText("main will no longer have the 2 commits made since.").assertExists()
            onNodeWithContentDescription("Throw the changes away").performClick()
            settle { state.view!!.rows.size == 1 }
            reset = mine.git("log", "--format=%s")

            menu("v1", "Check out this tag")
            settle { state.view!!.snapshot.head.branch == null }
        }

        // 3. Assert
        run {
            assertEquals("v1", tags)
            assertEquals("First", reset)
            assertNull(state.failure)
            onNodeWithText("Not on a branch").assertExists()
        }
    }

    /** A question left on the screen must never be carried out on a repository it wasn't about. */
    @Test
    fun openingAnotherRepositoryForgetsTheQuestion() = runDesktopComposeUiTest(1500, 900) {
        val other = TestRepository(Files.createDirectories(folder.resolve("other")))

        // 1. Setup
        run {
            other.init().write("b.txt", "1\n").commit("Other")
            other.write("b.txt", "2\n").write("new.txt", "new\n")
            mine.init().write("a.txt", "1\n").commit("First")
            mine.write("a.txt", "2\n")
            show()
        }

        // 2. Test
        run {
            menu("Uncommitted changes", "Discard all changes…")
            waitForText("Discard all changes?")
            runOnIdle { state.open(other.path) }
            settle("the other one is open") { state.view!!.snapshot.commits.first().subject == "Other" }
        }

        // 3. Assert
        run {
            assertNull(state.actions.ask)
            onNodeWithText("Discard all changes?").assertDoesNotExist()
            assertEquals("M b.txt\n?? new.txt", other.git("status", "--short"))
        }
    }

    @Test
    fun discardingAsksAgainWhenMoreHasChanged() = runDesktopComposeUiTest(1500, 900) {
        val between: Boolean

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.write("a.txt", "2\n")
            show()
        }

        // 2. Test
        run {
            menu("Uncommitted changes", "Discard all changes…")
            onNodeWithText("Deletes", substring = true).assertDoesNotExist()
            mine.write("notes.txt", "written since\n")
            press("Discard all")
            settle("it asks again") { state.actions.ask != null }
            onNodeWithText("Deletes 1 file that Git doesn't have a copy of.", substring = true).assertExists()
            between = mine.path.resolve("notes.txt").exists()
            press("Discard all")
            settle { state.view!!.snapshot.workingTree.fileCount == 0 }
        }

        // 3. Assert
        run {
            assertTrue(between)
            assertEquals("", mine.git("status", "--short"))
        }
    }

    /** Git knows the name of a file added with `--intent-to-add`, but has nothing of what's in it. */
    @Test
    fun saysThatAFileGitHasNoCopyOfIsDeleted() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.write("notes.txt", "notes\n").git("add", "--intent-to-add", "notes.txt")
            show()
        }

        // 2. Test
        run {
            menu("notes.txt", "Delete…")
            waitForText("Delete notes.txt?")
            press("Delete")
            settle { state.view!!.snapshot.workingTree.fileCount == 0 }
        }

        // 3. Assert
        run { assertFalse(mine.path.resolve("notes.txt").exists()) }
    }

    /** With a name Git has been told about, a file that's been moved and changed is a rename, but Git still has no copy of it. */
    @Test
    fun saysWhatDiscardingARenameDoes() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            val text = (1..20).joinToString("\n")

            mine.init().write("old.txt", text).commit("First")
            mine.path.resolve("old.txt").deleteExisting()
            mine.write("new.txt", "$text\nmore").git("add", "--intent-to-add", "new.txt")
            show()
        }

        // 2. Test
        run {
            menu("new.txt", "Discard changes…")
            onNodeWithText("It's deleted, and old.txt comes back as it was.", substring = true).assertExists()
            press("Discard")
            settle { state.view!!.snapshot.workingTree.fileCount == 0 }
        }

        // 3. Assert
        run {
            waitForText("Deleted new.txt and put back old.txt")
            assertEquals("", mine.git("status", "--short"))
        }
    }

    @Test
    fun saysWhenNothingWasDiscarded() = runDesktopComposeUiTest(1500, 900) {
        val hasAsked: Boolean

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.write("notes.txt", "notes\n")
            show()
        }

        // 2. Test
        run {
            menu("notes.txt", "Delete…")
            waitForText("Delete notes.txt?")
            mine.git("add", "notes.txt")
            press("Delete")
            waitForText("notes.txt has changed since you were asked, so it was left alone")

            mine.git("rm", "--force", "notes.txt")
            mine.git("switch", "--create", "idea")
            mine.write("a.txt", "theirs\n").commit("Idea")
            mine.git("switch", "main")
            mine.write("a.txt", "ours\n").commit("Main")
            mine.write("a.txt", "unfinished\n")
            readAgain("the change is read") { state.view!!.snapshot.workingTree.unstaged.map { it.path } == listOf("a.txt") }
            menu("a.txt", "Discard changes…")
            waitForText("Discard changes to a.txt?")
            mine.git("stash")
            runCatching { mine.git("merge", "idea") }
            press("Discard")
            waitForText("a.txt has changed since you were asked, so it was left alone")
            mine.git("merge", "--abort")
            mine.git("stash", "drop")

            TestRepository(mine.path.resolve("inner").createDirectories()).init().commit("Inner")
            readAgain { state.view!!.snapshot.workingTree.unstaged.map { it.path } == listOf("inner/") }
            runOnIdle { state.actions.askToDiscardAll() }
            waitForText("The only changes are in other repositories inside this one, which are left alone")
            hasAsked = state.actions.ask != null
        }

        // 3. Assert
        run { assertFalse(hasAsked) }
    }

    @Test
    fun droppingAStashSaysWhatsInIt() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.write("a.txt", "2\n").write("b.txt", "new\n").write("c.txt", "new\n")
            mine.git("stash", "push", "--include-untracked", "--message", "Mine")
            show()
        }

        // 2. Test
        run {
            menu("Mine", "Drop stash…")
            waitForText("Drop this stash?")
            onNodeWithText("It has changes to 1 file and 2 new files in it.", substring = true).assertExists()
            press("Drop")
            settle { state.view!!.stashes.isEmpty() }
        }

        // 3. Assert
        run { assertEquals("", mine.git("stash", "list")) }
    }

    @Test
    fun labelsActOnTheirOwnBranch() = runDesktopComposeUiTest(1500, 900) {
        val names: List<String?>

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("branch", "feature")
            mine.git("remote", "add", "origin", "https://example.invalid/team/shop.git")
            mine.git("switch", "--detach")
            mine.git("update-ref", "refs/remotes/origin/feature", mine.write("b.txt", "1\n").commit("Newer"))
            mine.git("switch", "main")
            show()
        }

        // 2. Test
        run {
            val view = state.view!!

            names = view.rows.flatMap { row -> view.labels[row.id].orEmpty().filter { it.name == "feature" }.map { view.ref(it, row.id)?.fullName } }
            val row = hasClickAction() and hasAnyDescendant(hasText("Newer"))

            onAllNodesWithText("feature", useUnmergedTree = true).filterToOne(hasAnyAncestor(row))
                .performMouseInput { rightClick() }
            onNodeWithText("Merge into main").performClick()
            settle("it's merged") { state.message != null }
        }

        // 3. Assert
        run {
            assertEquals(listOf<String?>("refs/remotes/origin/feature", "refs/heads/feature"), names)
            assertEquals("Newer", mine.git("log", "-1", "--format=%s", "main"))
        }
    }

    @Test
    fun changesLeftOnADeletedBranchComeBackWithTheirMessage() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("switch", "--create", "idea")
            mine.write("a.txt", "unfinished\n")
            show()
            onNodeWithContentDescription("Summary").performTextInput("Half written")
        }

        // 2. Test
        run {
            runOnIdle { state.branches.switchTo(state.view!!.branch("main")!!) }
            settle("it asks") { state.branches.choice != null }
            runOnIdle { state.branches.choose(Unfinished.Leave) }
            settle { state.view!!.snapshot.head.branch == "main" }
            runOnIdle { state.actions.askToDelete(state.view!!.branch("idea")!!) }
            waitForText("Delete idea?")
            press("Delete")
            settle { state.view!!.branch("idea") == null }
            runOnIdle { state.actions.createBranch("idea", state.view!!.branch("main")!!, isSwitching = true) }
            settle { state.view!!.snapshot.head.branch == "idea" }
        }

        // 3. Assert
        run {
            onNodeWithText("Made idea and switched to it. Your changes in 1 file are back.").assertExists()
            assertEquals("unfinished\n", mine.path.resolve("a.txt").readText())
            assertEquals("Half written", state.draft.summary)
            assertEquals("", mine.git("stash", "list"))
        }
    }

    @Test
    fun poppingLeftChangesBringsTheirMessage() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("branch", "idea")
            mine.write("new.txt", "unfinished\n")
            show()
            onNodeWithContentDescription("Summary").performTextInput("Half written")
        }

        // 2. Test
        run {
            runOnIdle { state.branches.switchTo(state.view!!.branch("idea")!!) }
            settle("it asks") { state.branches.choice != null }
            runOnIdle { state.branches.choose(Unfinished.Leave) }
            settle { state.view!!.snapshot.head.branch == "idea" }
            runOnIdle { state.actions.applyStash(state.view!!.snapshot.commits.first { it.isStash }, isPop = true) }
            settle { state.view!!.stashes.isEmpty() }
        }

        // 3. Assert
        run {
            assertEquals("Half written", state.draft.summary)
            assertEquals("?? new.txt", mine.git("status", "--short"))
        }
    }

    /** Even one that could be taken for there being no message at all. */
    @Test
    fun anyMessageComesBack() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("branch", "idea")
            mine.write("new.txt", "unfinished\n")
            show()
            onNodeWithContentDescription("Summary").performTextInput("null")
        }

        // 2. Test
        run {
            runOnIdle { state.branches.switchTo(state.view!!.branch("idea")!!) }
            settle("it asks") { state.branches.choice != null }
            runOnIdle { state.branches.choose(Unfinished.Leave) }
            settle { state.view!!.snapshot.head.branch == "idea" }
            runOnIdle { state.branches.switchTo(state.view!!.branch("main")!!) }
            settle { state.view!!.snapshot.head.branch == "main" && state.view!!.stashes.isEmpty() }
        }

        // 3. Assert
        run { assertEquals("null", state.draft.summary) }
    }

    @Test
    fun aMessageOnlyComesBackOnce() = runDesktopComposeUiTest(1500, 900) {
        val afterApplying: String

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("branch", "idea")
            mine.write("new.txt", "unfinished\n")
            show()
            onNodeWithContentDescription("Summary").performTextInput("Half written")
        }

        // 2. Test
        run {
            runOnIdle { state.branches.switchTo(state.view!!.branch("idea")!!) }
            settle("it asks") { state.branches.choice != null }
            runOnIdle { state.branches.choose(Unfinished.Leave) }
            settle { state.view!!.snapshot.head.branch == "idea" }
            mine.write("b.txt", "other\n")
            readAgain { state.view!!.snapshot.workingTree.fileCount == 1 }
            onNodeWithText("Uncommitted changes").performClick()
            onNodeWithContentDescription("Summary").performTextInput("Something else")
            runOnIdle { state.actions.applyStash(state.view!!.snapshot.commits.first { it.isStash }, isPop = false) }
            settle { state.draft.description.isNotEmpty() }
            afterApplying = state.draft.description
            mine.path.resolve("new.txt").deleteExisting()
            runOnIdle { state.actions.applyStash(state.view!!.snapshot.commits.first { it.isStash }, isPop = true) }
            settle { state.view!!.stashes.isEmpty() }
        }

        // 3. Assert
        run {
            assertEquals("Half written", afterApplying)
            assertEquals("Something else" to "Half written", state.draft.summary to state.draft.description)
        }
    }
}
