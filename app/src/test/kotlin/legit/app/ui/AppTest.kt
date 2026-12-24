package legit.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.asAwtTransferable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ScrollWheel
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import legit.app.appVersion
import legit.app.state.AppState
import legit.app.state.OpenFile
import legit.app.state.Settings
import legit.app.state.SettingsStore
import legit.app.state.ThemeChoice
import legit.app.theme.LegitTheme
import legit.core.git.TestRepository
import java.awt.datatransfer.DataFlavor
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, ExperimentalTestApi::class)
class AppTest {
    private val folder = Files.createTempDirectory("legit-app-test")
    private val store = SettingsStore(folder.resolve("settings.properties"))
    private val test = TestRepository(Files.createDirectories(folder.resolve("repos/shop")))
    private lateinit var state: AppState
    private var copied: String? = null
    private val clipboard = object : Clipboard {
        @Suppress("OVERRIDE_DEPRECATION")
        override val nativeClipboard get() = error("Not used")
        override suspend fun getClipEntry(): ClipEntry? = null
        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            copied = clipEntry?.asAwtTransferable?.getTransferData(DataFlavor.stringFlavor) as String?
        }
    }

    @AfterTest
    fun tearDown() {
        folder.toFile().deleteRecursively()
    }

    private fun createHistory() {
        test.init().write("a.txt", "1\n").commit("First")
        test.git("branch", "old-work")
        test.git("tag", "v1")
        test.write("src/b.txt", "1\n2\n").commit("Add b\n\nThe reason why")
        test.write("a.txt", "2\n3\n")
    }

    private fun DesktopComposeUiTest.showApp(settings: Settings) {
        store.save(settings)
        setContent {
            val scope = rememberCoroutineScope()

            state = remember { AppState(scope, store).apply { start() } }
            // A stand-in, so the real clipboard is left alone.
            CompositionLocalProvider(LocalClipboard provides clipboard) {
                LegitTheme(isDark = state.settings.theme != ThemeChoice.Light) { App(state) }
            }
        }
    }

    private fun DesktopComposeUiTest.waitForPopup(text: String) =
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText(text) and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isNotEmpty() }

    private fun DesktopComposeUiTest.waitForText(text: String) =
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    /** Everything the row for uncommitted changes says, with the names of its symbols first. */
    private fun DesktopComposeUiTest.uncommittedRow(): List<String> {
        val row = onNodeWithText("Uncommitted changes").fetchSemanticsNode().config

        return row.getOrElseNullable(SemanticsProperties.ContentDescription) { null }.orEmpty() +
            row[SemanticsProperties.Text].map { it.text }
    }

    @Test
    fun countsUncommittedChangesByKind() = runDesktopComposeUiTest(1500, 900) {
        val result: List<String>

        // 1. Setup
        run {
            createHistory()
            test.git("add", "a.txt")
            test.write("a.txt", "4\n").write("new 1.txt", "1\n").write("new 2.txt", "1\n")
            Files.delete(test.path.resolve("src/b.txt"))
        }

        // 2. Test
        run {
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("Uncommitted changes")
            result = uncommittedRow()
        }

        // 3. Assert
        run {
            assertEquals(listOf("Added", "Changed", "Deleted", "Uncommitted changes", "2", "1", "1", "1 of 4 staged"), result)
        }
    }

    @Test
    fun leavesOutUncommittedCountsWithoutRoom() {
        val shown = mutableMapOf<Int, Boolean>()

        // 1. Setup
        run {
            createHistory()
        }

        // 2. Test
        run {
            for (width in listOf(1500, 1000)) runDesktopComposeUiTest(width, 600) {
                val row = hasAnyAncestor(isSelected() and hasAnyDescendant(hasText("Uncommitted changes")))

                showApp(Settings(repositories = listOf(test.path)))
                waitForText("Uncommitted changes")
                shown[width] = onNode(hasContentDescription("Changed") and row, useUnmergedTree = true).isDisplayed()
            }
        }

        // 3. Assert
        run {
            assertEquals(mapOf(1500 to true, 1000 to false), shown)
        }
    }

    @Test
    fun showsUncommittedChangesFirst() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
        }

        // 2. Test
        run {
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("Uncommitted changes")
        }

        // 3. Assert
        run {
            onNode(hasText("Uncommitted changes")).assertExists()
            onNodeWithText("0 of 1 staged").assertExists()
            onNodeWithText("Unstaged").assertExists()
            onNodeWithText("a.txt").assertExists()
            assertEquals(test.path.toRealPath(), store.load().lastRepository?.toRealPath())
        }
    }

    @Test
    fun startsAtCurrentCommitWithoutChanges() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            test.git("checkout", "--force", "old-work")
        }

        // 2. Test
        run {
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("1 changed file")
        }

        // 3. Assert
        run {
            onNodeWithText("Uncommitted changes").assertDoesNotExist()
            assertEquals(test.git("rev-parse", "HEAD"), state.selected)
        }
    }

    @Test
    fun uncommittedChangesComeAndGo() = runDesktopComposeUiTest(1500, 900) {
        val whileChanged: Boolean

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n")
            repeat(60) { test.commit("Commit $it") }
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("Commit 59")
        }

        // 2. Test
        run {
            test.write("a.txt", "2\n")
            runOnIdle { state.refresh() }
            waitForText("Uncommitted changes")
            whileChanged = onNodeWithText("Uncommitted changes").isDisplayed()
            onNodeWithText("Uncommitted changes").performClick()

            test.git("checkout", "a.txt")
            runOnIdle { state.refresh() }
            waitUntil(timeoutMillis = 5_000) { state.view!!.rows.size == 60 }
            waitForIdle()
        }

        // 3. Assert
        run {
            assertTrue(whileChanged)
            onNodeWithText("Uncommitted changes").assertDoesNotExist()
            assertEquals(test.git("rev-parse", "HEAD"), state.selected)
        }
    }

    @Test
    fun showsRepositoryWithNothingInIt() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            test.init()
        }

        // 2. Test
        run {
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("No commits yet")
            runOnIdle { state.move(1) }
        }

        // 3. Assert
        run {
            onNodeWithText("Uncommitted changes").assertDoesNotExist()
            assertEquals(null, state.message)
        }
    }

    @Test
    fun clickingCommitShowsIt() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("Add b")
        }

        // 2. Test
        run {
            onNodeWithText("Add b").performClick()
            waitForText("1 changed file")
        }

        // 3. Assert
        run {
            onNodeWithText("The reason why").assertExists()
            onNodeWithText("b.txt").assertExists()
            onNodeWithText("src").assertExists()
            onNodeWithText("+2").assertExists()
        }
    }

    @Test
    fun openingFileShowsWhatChanged() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("a.txt")
        }

        // 2. Test
        run {
            onNodeWithText("a.txt").performClick()
            waitForText("Lines 1 to 2")
        }

        // 3. Assert
        run {
            onNodeWithText("File 1 of 1").assertExists()
            onNodeWithText("Message").assertDoesNotExist()
            assertEquals(2 to 1, state.diff?.let { it.added to it.removed })
        }
    }

    @Test
    fun steppingGoesRoundTheFiles() = runDesktopComposeUiTest(1500, 900) {
        val names = ArrayList<String?>()

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").write("b.txt", "1\n").write("c.txt", "1\n").commit("First")
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("a.txt")
        }

        // 2. Test
        run {
            onNodeWithText("a.txt").performClick()
            names += state.openFile?.file?.name
            repeat(3) {
                onNodeWithContentDescription("Next file").performClick()
                names += state.openFile?.file?.name
            }
            onNodeWithContentDescription("Previous file").performClick()
            names += state.openFile?.file?.name
        }

        // 3. Assert
        run {
            assertEquals(listOf<String?>("a.txt", "b.txt", "c.txt", "a.txt", "c.txt"), names)
        }
    }

    @Test
    fun arrowKeysMoveThroughFiles() = runDesktopComposeUiTest(1500, 900) {
        val names = ArrayList<String?>()

        // 1. Setup
        run {
            test.init().write("a.txt", "line\n".repeat(200)).write("b.txt", "1\n").write("c.txt", "1\n").commit("First")
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("a.txt")
        }

        // 2. Test
        run {
            fun press(key: Key) {
                onRoot().performKeyInput { pressKey(key) }
                waitForIdle()
                names += state.openFile?.file?.name
            }

            onNodeWithText("a.txt").performClick()
            listOf(Key.DirectionDown, Key.DirectionDown, Key.DirectionDown, Key.DirectionUp, Key.MoveHome).forEach { press(it) }

            // The list still has the arrows after scrolling the file, until the file itself is clicked.
            waitForText("New file, 200 lines")
            press(Key.PageDown)
            press(Key.DirectionDown)
            press(Key.DirectionUp)
            waitForText("New file, 200 lines")
            onAllNodesWithText("line").onFirst().performClick()
            press(Key.DirectionDown)
            press(Key.Escape)
        }

        // 3. Assert
        run {
            assertEquals(
                listOf("b.txt", "c.txt", "c.txt", "b.txt", "a.txt", "a.txt", "b.txt", "a.txt", "a.txt", null),
                names,
            )
        }
    }

    @Test
    fun pageKeysScrollFileFromList() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            test.init().write("a.txt", List(200) { "line $it" }.joinToString("\n")).commit("First")
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("a.txt")
            onNodeWithText("a.txt").performClick()
            waitForText("line 0")
        }

        // 2. Test
        run {
            onRoot().performKeyInput { pressKey(Key.PageDown) }
            waitForIdle()
        }

        // 3. Assert
        run {
            onNodeWithText("line 0").assertDoesNotExist()
            onNodeWithText("line 40").assertExists()
        }
    }

    @Test
    fun closingFileReturnsToSamePlaceInGraph() = runDesktopComposeUiTest(1500, 900) {
        val afterEscape: OpenFile?

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n")
            repeat(100) { test.commit("Commit $it") }
            test.write("a.txt", "2\n")
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("a.txt")
            onAllNodesWithText("Commit 90").onFirst().performMouseInput {
                moveTo(center)
                scroll(100f)
            }
            waitUntil { onAllNodesWithText("Uncommitted changes").fetchSemanticsNodes().isEmpty() }
        }

        // 2. Test
        run {
            onNodeWithText("a.txt").performClick()
            waitForText("Line 1")
            onRoot().performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            afterEscape = state.openFile
        }

        // 3. Assert
        run {
            assertEquals(null, afterEscape)
            onNodeWithText("Message").assertExists()
            onNodeWithText("Uncommitted changes").assertDoesNotExist()
        }
    }

    @Test
    fun hidingWhitespaceIsRemembered() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            test.init().write("a.txt", "if x\nreturn\n").commit("First")
            test.write("a.txt", "if x\n    return\n")
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("a.txt")
        }

        // 2. Test
        run {
            onNodeWithText("a.txt").performClick()
            waitForText("Lines 1 to 2")
            onNodeWithContentDescription("Hide whitespace").performClick()
            waitForText("Only the spacing changed")
        }

        // 3. Assert
        run {
            onNodeWithText("Lines 1 to 2").assertDoesNotExist()
            assertTrue(store.load().hideWhitespace)
        }
    }

    @Test
    fun openFileFollowsChanges() = runDesktopComposeUiTest(1500, 900) {
        val edited: Int?

        // 1. Setup
        run {
            createHistory()
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("a.txt")
            onNodeWithText("a.txt").performClick()
            waitForText("Lines 1 to 2")
        }

        // 2. Test
        run {
            test.write("a.txt", "2\n3\n4\n")
            runOnIdle { state.refresh() }
            waitForText("Lines 1 to 3")
            edited = state.diff?.added
            test.git("checkout", "a.txt")
            runOnIdle { state.refresh() }
            waitUntil(timeoutMillis = 5_000) { state.openFile == null }
        }

        // 3. Assert
        run {
            assertEquals(3, edited)
            onNodeWithText("Message").assertExists()
        }
    }

    @Test
    fun scrollingSidewaysKeepsLineNumbers() = runDesktopComposeUiTest(1500, 900) {
        val code: List<Float>
        val numbers: List<Float>

        // 1. Setup
        run {
            test.init().write("a.txt", "start\n").commit("First")
            test.write("a.txt", "begin\n${"word ".repeat(400)}\n")
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("a.txt")
            onNodeWithText("a.txt").performClick()
            waitForText("begin")
        }

        // 2. Test
        run {
            fun left(text: String) = onAllNodesWithText(text).onLast().getUnclippedBoundsInRoot().left.value
            val before = listOf(left("begin"), left("2"))

            onNodeWithText("begin").performMouseInput {
                moveTo(center)
                scroll(3f, ScrollWheel.Horizontal)
            }
            waitForIdle()
            code = listOf(before[0], left("begin"))
            numbers = listOf(before[1], left("2"))
        }

        // 3. Assert
        run {
            assertTrue(code[1] < code[0], "$code")
            assertEquals(numbers[0], numbers[1])
        }
    }

    @Test
    fun copiesCodeWithoutLineNumbers() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            test.init().write("a.txt", "start\n").commit("First")
            test.write("a.txt", "alpha\nbravo\ncharlie\n")
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("a.txt")
            onNodeWithText("a.txt").performClick()
            waitForText("bravo")
        }

        // 2. Test
        run {
            onNodeWithText("alpha").performMouseInput {
                moveTo(centerLeft)
                press()
                moveTo(centerLeft + Offset(200f, 21f))
                moveTo(centerLeft + Offset(200f, 42f))
                release()
            }
            onNodeWithText("alpha").performKeyInput {
                withKeyDown(Key.CtrlLeft) { pressKey(Key.C) }
            }
            waitForIdle()
        }

        // 3. Assert
        run {
            assertEquals("alpha\nbravo\ncharlie", copied?.trimEnd())
        }
    }

    @Test
    fun arrowKeysMoveThroughGraph() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("Add b")
        }

        // 2. Test
        run {
            onNodeWithText("Uncommitted changes").performClick()
            onAllNodesWithText("Add b").onFirst().performKeyInput {
                pressKey(Key.DirectionDown)
                pressKey(Key.DirectionDown)
                pressKey(Key.DirectionDown)
            }
            waitForIdle()
        }

        // 3. Assert
        run {
            assertEquals("First", state.view!!.let { it.rows[it.indexOf(state.selected)!!].commit?.subject })
        }
    }

    @Test
    fun clickingBranchFindsItInGraph() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("Add b")
        }

        // 2. Test
        run {
            onAllNodesWithText("old-work").onFirst().performClick()
            waitForText("1 changed file")
        }

        // 3. Assert
        run {
            onNode(isSelected()).assertExists()
            assertEquals("First", state.view!!.let { it.rows[it.indexOf(state.selected)!!].commit?.subject })
        }
    }

    @Test
    fun hoveringCountListsEveryLabel() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("+1")
        }

        // 2. Test
        run {
            onNodeWithText("+1", useUnmergedTree = true).performMouseInput { enter(center) }
            waitForPopup("v1")
        }

        // 3. Assert
        run {
            onNode(hasText("old-work") and hasAnyAncestor(isPopup())).assertExists()
            onNode(hasText("v1") and hasAnyAncestor(isPopup())).assertExists()
        }
    }

    /** The list covers the label it's for, and each name in it works as it does in the graph. */
    @Test
    fun labelsInTheListHaveTheirOwnMenus() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("+1")
        }

        // 2. Test
        run {
            onAllNodesWithText("old-work", useUnmergedTree = true).onLast().performMouseInput { enter(center) }
            waitForPopup("v1")

            val tag = onNode(hasText("v1") and hasAnyAncestor(isPopup()))

            tag.performClick()
            waitUntil { state.view!!.let { it.rows[it.indexOf(state.selected)!!].commit?.subject } == "First" }
            tag.performMouseInput { rightClick() }
            waitForText("Delete tag…")
            // Long enough for the list to have closed, if the menu didn't keep it open.
            mainClock.advanceTimeBy(1_000)
        }

        // 3. Assert
        run { onNodeWithText("Delete tag…").assertExists() }
    }

    @Test
    fun hoveringALabelThatsCutShortShowsAllOfIt() = runDesktopComposeUiTest(1500, 900) {
        val name = "a-branch-with-a-name-that-is-much-too-long-for-the-column"

        // 1. Setup
        run {
            createHistory()
            test.git("branch", name)
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("Add b")
        }

        // 2. Test
        run {
            test.git("switch", name)
            test.git("branch", "--delete", "main")
            runOnIdle { state.refresh() }
            waitUntil(timeoutMillis = 5_000) { state.view!!.snapshot.head.branch == name }
            onAllNodesWithText(name, useUnmergedTree = true).onLast().performMouseInput { enter(center) }
            waitForPopup(name)
        }

        // 3. Assert
        run { onNode(hasText(name) and hasAnyAncestor(isPopup())).assertExists() }
    }

    @Test
    fun searchFindsCommit() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("Add b")
        }

        // 2. Test
        run {
            onNodeWithContentDescription("Search message, author or SHA").performTextInput("add")
            onNodeWithContentDescription("Next match").performClick()
            waitForText("1 changed file")
        }

        // 3. Assert
        run {
            assertEquals("Add b", state.view!!.let { it.rows[it.indexOf(state.selected)!!].commit?.subject })
        }
    }

    @Test
    fun refreshKeepsSelection() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            showApp(Settings(repositories = listOf(test.path)))
            waitForText("Add b")
            onNodeWithText("Add b").performClick()
        }

        // 2. Test
        run {
            test.commit("Third")
            runOnIdle { state.refresh() }
            waitForText("Third")
        }

        // 3. Assert
        run {
            assertEquals("Add b", state.view!!.let { it.rows[it.indexOf(state.selected)!!].commit?.subject })
        }
    }

    @Test
    fun addsFolderOfRepositories() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            showApp(Settings())
        }

        // 2. Test
        run {
            onNodeWithText("Add a folder…").performClick()
            onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(folder.resolve("repos").toString())
            waitForText("Adds the 1 repository in this folder")
            onNodeWithText("Add").performClick()
            waitForText("Uncommitted changes")
        }

        // 3. Assert
        run {
            assertEquals(listOf(folder.resolve("repos")), store.load().folders)
            onNodeWithText("shop").assertExists()
        }
    }

    @Test
    fun takesFolderOffList() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            showApp(Settings(folders = listOf(folder.resolve("repos")), repositories = listOf(test.path)))
            waitForText("Uncommitted changes")
        }

        // 2. Test
        run {
            onNodeWithText("Repository").performClick()
            onNodeWithContentDescription("Take off the list").performClick()
            waitForText("No repositories yet")
        }

        // 3. Assert
        run {
            assertEquals(emptyList(), store.load().folders + store.load().repositories)
            assertTrue(Files.exists(test.path.resolve("a.txt")))
        }
    }

    @Test
    fun choosesTheme() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            showApp(Settings(repositories = listOf(test.path)))
        }

        // 2. Test
        run {
            onNodeWithContentDescription("Settings").performClick()
            onNodeWithText("Light").performClick()
            waitForIdle()
        }

        // 3. Assert
        run {
            assertEquals(ThemeChoice.Light, store.load().theme)
        }
    }

    @Test
    fun showsVersion() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createHistory()
            showApp(Settings(repositories = listOf(test.path)))
        }

        // 2. Test
        run {
            onNodeWithContentDescription("Settings").performClick()
            waitForIdle()
        }

        // 3. Assert
        run {
            assertTrue(Regex("""\d+\.\d+\.\d+""").matches(appVersion))
            onNodeWithText("LéGit $appVersion").assertIsDisplayed()
        }
    }

    @Test
    fun saysWhenRepositoryHasGone() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run { }

        // 2. Test
        run {
            showApp(Settings(lastRepository = folder.resolve("missing")))
            waitUntil(timeoutMillis = 5_000) { state.message != null }
        }

        // 3. Assert
        run {
            assertTrue(state.message!!.endsWith("isn't a Git repository any more"))
            onNodeWithText("Welcome to LéGit").assertExists()
        }
    }
}
