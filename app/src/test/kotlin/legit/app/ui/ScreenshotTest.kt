package legit.app.ui

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import legit.app.state.AppState
import legit.app.state.Draft
import legit.app.state.Failure
import legit.app.state.HistoryRow
import legit.app.state.Settings
import legit.app.state.SettingsStore
import legit.app.theme.LegitTheme
import legit.core.diff.LineKind
import legit.core.git.ChangeSet
import legit.core.git.TestRepository

/**
 * Draws the app into LEGIT_SCREENSHOTS, showing the repository in LEGIT_SCREENSHOT_REPO. Does nothing without them.
 * LEGIT_SCREENSHOT_COMMIT picks the commit to show, by the start of its hash.
 */
@OptIn(ExperimentalTestApi::class)
class ScreenshotTest {
    private val output = System.getenv("LEGIT_SCREENSHOTS")?.takeIf { it.isNotEmpty() }?.let { Path.of(it) }
    private val repository = System.getenv("LEGIT_SCREENSHOT_REPO")?.takeIf { it.isNotEmpty() }?.let { Path.of(it) }

    @Test
    fun dark() = draw(isDark = true)

    @Test
    fun light() = draw(isDark = false)

    private fun draw(isDark: Boolean) {
        if (output == null || repository == null) return

        val store = SettingsStore(Files.createTempDirectory("legit-shot").resolve("settings.properties"))
        store.save(Settings(folders = listOf(repository.parent), lastRepository = repository))

        runDesktopComposeUiTest(1800, 960) {
            lateinit var state: AppState

            fun save(name: String) {
                waitForIdle()
                mainClock.advanceTimeBy(1_000)
                ImageIO.write(captureToImage().toAwtImage(), "png", output.resolve("$name-${if (isDark) "dark" else "light"}.png").toFile())
            }

            setContent {
                val scope = rememberCoroutineScope()
                state = remember { AppState(scope, store).apply { start() } }
                LegitTheme(isDark) { App(state) }
            }

            waitUntil(timeoutMillis = 10_000) { state.view != null }
            save("main")

            val view = state.view!!
            val file = view.snapshot.workingTree.unstaged.maxByOrNull { it.removed ?: 0 }

            if (file != null) {
                runOnIdle { state.open(file, ChangeSet.Unstaged) }
                waitUntil(timeoutMillis = 10_000) { state.diff != null }
                save("changes")
                runOnIdle {
                    state.diff!!.hunks.first().lines.map { it.line }.filter { it.kind != LineKind.Same }.take(3)
                        .forEach { state.toggle(it) }
                    state.draft = Draft("Work out the total with VAT", "Also covers orders with nothing in them.")
                }
                save("picked")
                runOnIdle { state.failure = Failure("The commit didn't go through", "Your message is as you left it.", "src/Order.kt:12: too long") }
                save("stopped")
                runOnIdle { state.failure = null }
            }

            val hash = System.getenv("LEGIT_SCREENSHOT_COMMIT").orEmpty()
            val commit = view.rows.mapNotNull { it.commit }.first { it.hash.startsWith(hash) }

            runOnIdle { state.select(commit.hash) }
            waitUntil(timeoutMillis = 10_000) { state.changes != null }
            save("commit")

            onAllNodesWithText("+1", useUnmergedTree = true).onFirst().performMouseInput { enter(center) }
            waitUntil(timeoutMillis = 10_000) { onAllNodes(isPopup()).fetchSemanticsNodes().isNotEmpty() }
            save("labels")
            onAllNodesWithText("+1", useUnmergedTree = true).onFirst().performMouseInput { exit() }

            val changed = state.changes!!.maxBy { (it.added ?: 0) + (it.removed ?: 0) }

            runOnIdle { state.open(changed, ChangeSet.Committed(commit)) }
            waitUntil(timeoutMillis = 10_000) { state.diff != null }
            save("diff")
            runOnIdle { state.close() }

            onNodeWithText("Repository").performClick()
            save("repositories")
        }
    }

    /** Switching and syncing change a repository, so these are drawn with a made-up one. */
    @Test
    fun drawBranches() {
        if (output == null) return

        val folder = Files.createTempDirectory("legit-shot")
        val remote = TestRepository(Files.createDirectories(folder.resolve("github.com/octocat/shop.git")))
        val shop = TestRepository(Files.createDirectories(folder.resolve("shop")))

        remote.git("init", "--bare", "--initial-branch=main")
        shop.init().write("Order.kt", "class Order\n").write("Line.kt", "class Line\n").commit("Start the shop")
        shop.git("remote", "add", "origin", remote.path.toString())
        shop.git("push", "--set-upstream", "origin", "main")
        shop.write("Order.kt", "class Order(val lines: List<Line>)\n").commit("Give orders some lines")
        shop.git("push", "origin", "main", "main:spring-sale", "main:remove-old-prices")
        shop.git("fetch")
        shop.git("reset", "--hard", "HEAD^")
        shop.write("Vat.kt", "class Vat\n").commit("Add VAT")
        shop.git("branch", "--track", "discounts", "origin/main")
        shop.git("switch", "--create", "feature/a-very-long-branch-name-for-gift-cards")
        shop.write("Order.kt", "class Order(val card: Card)\n").commit("Take gift cards")
        shop.write("Card.kt", "class Card\n").write("Vat.kt", "class Vat(val rate: Double)\n")
        shop.git("stash", "push", "--include-untracked", "--message", "Unfinished changes left on discounts")
        shop.write("Line.kt", "class Line(val price: Int)\n").write("Order.kt", "class Order(val all: Cards)\n")

        val store = SettingsStore(folder.resolve("settings.properties"))
        store.save(Settings(repositories = listOf(shop.path)))

        for ((width, isDark) in listOf(1500 to true, 1500 to false, 1000 to true)) runDesktopComposeUiTest(width, 760) {
            lateinit var state: AppState

            fun save(name: String) {
                waitForIdle()
                mainClock.advanceTimeBy(1_000)
                waitForIdle()

                val file = "$name-$width-${if (isDark) "dark" else "light"}.png"
                ImageIO.write(captureToImage().toAwtImage(), "png", output.resolve(file).toFile())
            }

            setContent {
                val scope = rememberCoroutineScope()
                state = remember { AppState(scope, store).apply { start() } }
                LegitTheme(isDark) { App(state) }
            }
            waitUntil(timeoutMillis = 10_000) { state.view != null }
            onNodeWithText("Current branch", substring = true).performClick()
            save("picker")
            onNodeWithContentDescription("Find a branch").performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            onAllNodesWithText("main").onFirst().performMouseInput { rightClick() }
            save("menu")
            onAllNodes(isRoot()).onLast().performMouseInput { click(bottomLeft + Offset(2f, -2f)) }
            waitForIdle()

            onAllNodesWithText("feature/", substring = true)[1].performMouseInput { rightClick() }
            save("pull-request")
            onAllNodes(isRoot()).onLast().performMouseInput { click(bottomLeft + Offset(2f, -2f)) }
            waitForIdle()

            onAllNodesWithText("Repository").onFirst().performMouseInput { rightClick() }
            save("repository-menu")
            onAllNodes(isRoot()).onLast().performMouseInput { click(bottomLeft + Offset(2f, -2f)) }
            waitForIdle()

            val rows = state.view!!.rows
            val (oldest, newest) = listOf("Add VAT", "Take gift cards").map { name -> rows.first { it.commit?.subject == name }.id }

            runOnIdle { state.select(oldest) }
            onNode(hasText("Add VAT") and hasText("14 Nov 2023")).performMouseInput { rightClick() }
            save("squash-hint")
            onAllNodes(isRoot()).onLast().performMouseInput { click(bottomLeft + Offset(2f, -2f)) }
            waitForIdle()
            runOnIdle { state.selectTo(newest) }
            onNodeWithContentDescription("Resize the details").performMouseInput { enter(center) }
            save("run")
            onNodeWithContentDescription("Resize the details").performMouseInput { exit() }
            runOnIdle { state.actions.askToSquash(state.run) }
            waitUntil(timeoutMillis = 10_000) { state.actions.ask != null }
            save("squash")
            runOnIdle {
                state.actions.ask = null
                state.select(HistoryRow.UNCOMMITTED)
            }

            runOnIdle { state.branches.switchTo(state.view!!.branch("main")!!) }
            waitUntil(timeoutMillis = 10_000) { state.branches.choice != null }
            save("switch")
        }
        folder.toFile().deleteRecursively()
    }

    /** The conflict editor, and the dialogs and menus that change things. */
    @Test
    fun drawActions() {
        if (output == null) return

        val order = { discount: String, total: String ->
            """
            package shop

            /** What somebody is buying. */
            class Order(val lines: List<Line>) {
                val count: Int get() = lines.size

            $discount
                val isEmpty: Boolean get() = lines.isEmpty()

                fun total(): Int {
            $total
                }

                fun describe(): String {
                    // Shown on the receipt as well as on the screen.
                    return "${'$'}count lines, ${'$'}{total()} in all"
                }
            }
            """.trimIndent() + "\n"
        }

        for ((width, isDark) in listOf(1500 to true, 1500 to false, 1000 to true)) {
            val folder = Files.createTempDirectory("legit-shot")
            val shop = TestRepository(Files.createDirectories(folder.resolve("shop")))

            shop.init().write("src/shop/Order.kt", order("    val discount = 0\n", "        return lines.sumOf { it.price }"))
                .write("src/shop/Card.kt", "class Card\n").write("logo.png", "1\u0000").commit("Start the shop")
            shop.git("switch", "--create", "gift-cards")
            shop.write(
                "src/shop/Order.kt",
                order(
                    "    /** Taken off by a gift card. */\n    val discount = 5\n",
                    "        val all = lines.sumOf { it.price }\n\n        return maxOf(0, all - discount)",
                ),
            ).write("logo.png", "2\u0000").git("rm", "src/shop/Card.kt")
            shop.commit("Take gift cards (#42)")
            shop.git("switch", "main")
            shop.write(
                "src/shop/Order.kt", order("    val discount = if (count > 10) 2 else 0\n", "        return lines.sumOf { it.price * it.count }"),
            ).write("src/shop/Card.kt", "class Card(val number: String)\n").write("logo.png", "3\u0000").commit("Give a discount on big orders")
            shop.git("tag", "v1.0")
            shop.write("notes.txt", "1\n")

            val store = SettingsStore(folder.resolve("settings.properties"))
            store.save(Settings(repositories = listOf(shop.path)))

            runDesktopComposeUiTest(width, 860) {
                lateinit var state: AppState

                fun save(name: String) {
                    waitForIdle()
                    mainClock.advanceTimeBy(1_000)
                    waitForIdle()

                    val file = "$name-$width-${if (isDark) "dark" else "light"}.png"
                    ImageIO.write(captureToImage().toAwtImage(), "png", output.resolve(file).toFile())
                }

                fun settle(isDone: () -> Boolean) = waitUntil(timeoutMillis = 10_000) { state.branches.busy == null && isDone() }

                setContent {
                    val scope = rememberCoroutineScope()
                    state = remember { AppState(scope, store).apply { start() } }
                    LegitTheme(isDark) { App(state) }
                }
                waitUntil(timeoutMillis = 10_000) { state.view != null }
                onAllNodesWithText("Take gift cards", substring = true).onFirst().performMouseInput { rightClick() }
                save("commit-menu")
                onAllNodes(isRoot()).onLast().performKeyInput { pressKey(Key.Escape) }
                runOnIdle { state.actions.askForBranch() }
                save("new-branch")
                runOnIdle { state.actions.askToDiscardAll() }
                save("discard")
                runOnIdle { state.actions.askToReset(state.view!!.snapshot.commits.last()) }
                settle { state.actions.ask is legit.app.state.Ask.Reset }
                save("reset")
                runOnIdle { state.actions.ask = null }

                runOnIdle { state.actions.merge(state.view!!.branch("gift-cards")!!) }
                settle { state.conflicts.open != null }
                runOnIdle { state.conflicts.open("src/shop/Order.kt") }
                settle { state.conflicts.open?.file?.path == "src/shop/Order.kt" }
                save("conflict")
                runOnIdle {
                    state.conflicts.toggleAll(0, legit.core.git.Side.Theirs)
                    state.conflicts.toggle(0, legit.core.git.Side.Ours, 0)
                }
                save("conflict-chosen")
                runOnIdle { state.conflicts.open("src/shop/Card.kt") }
                settle { state.conflicts.open?.isWhole == true }
                save("conflict-whole")
            }
            folder.toFile().deleteRecursively()
        }
    }

    /** Cloning and the GitHub extras, with a stand-in for the GitHub CLI. */
    @Test
    fun drawGitHub() {
        if (output == null) return

        for (isDark in listOf(true, false)) {
            val folder = Files.createTempDirectory("legit-shot")
            val shop = TestRepository(Files.createDirectories(folder.resolve("shop")))

            shop.init().write("a.txt", "1\n").commit("Start the shop")
            shop.write("a.txt", "2\n").commit("Take gift cards (#42)")
            shop.git("config", "protocol.allow", "never")
            shop.git("remote", "add", "origin", "https://github.com/octocat/shop.git")
            shop.git("switch", "--create", "12-round-prices")
            shop.write("a.txt", "3\n")

            val script = folder.resolve("gh.sh")
            script.toFile().writeText(
                """
                case "$*" in
                  "auth status"*) exit 0;;
                  "config get"*) echo https;;
                  *user/repos*) printf 'octocat\thello\tSays hello in many languages\ttrue\thttps://github.com/octocat/hello.git\n'
                                printf 'octocat\thelmet\t\tfalse\thttps://github.com/octocat/helmet.git\n';;
                  "issue list"*) printf '57\tShow the receipt before paying\n31\tKeep the basket for a week\n12\tPrices are rounded down\n';;
                  *issues/42*) printf 'Take gift cards at the checkout\tclosed\ttrue\t2026-01-02T03:04:05Z\tfalse\tada\t2026-01-01T00:00:00Z\n';;
                  *) exit 1;;
                esac
                """.trimIndent(),
            )

            val store = SettingsStore(folder.resolve("settings.properties"))
            store.save(Settings(repositories = listOf(shop.path)))

            runDesktopComposeUiTest(1500, 860) {
                lateinit var state: AppState

                fun save(name: String) {
                    waitForIdle()
                    mainClock.advanceTimeBy(1_000)
                    waitForIdle()

                    val file = "$name-${if (isDark) "dark" else "light"}.png"
                    ImageIO.write(captureToImage().toAwtImage(), "png", output.resolve(file).toFile())
                }

                setContent {
                    val scope = rememberCoroutineScope()
                    state = remember {
                        val find = suspend { legit.core.github.GitHub.find(listOf("sh", script.toString())) }

                        AppState(scope, store, find).apply { start() }
                    }
                    LegitTheme(isDark) { App(state) }
                }
                waitUntil(timeoutMillis = 10_000) { state.view != null && state.gitHub.name != null && state.gitHub.isAvailable }

                val link = onAllNodesWithText("Take gift cards (#42)", useUnmergedTree = true).onFirst()

                link.performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(width - 14f, height / 2f)) }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Pull request #42").fetchSemanticsNodes().isNotEmpty() }
                save("issue-card")
                link.performMouseInput { moveTo(androidx.compose.ui.geometry.Offset(4f, 400f)) }
                onNodeWithContentDescription("Summary").performTextInput("Round prices up, for #")
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("This branch").fetchSemanticsNodes().isNotEmpty() }
                save("issue-list")
                runOnIdle {
                    state.draft = state.draft.copy(summary = "")
                    state.cloning.ask()
                }
                waitUntil(timeoutMillis = 5_000) { state.gitHub.repositories.isNotEmpty() }
                onNodeWithContentDescription("Repository name or address").performTextInput("hel")
                save("clone")
                onNodeWithContentDescription("Repository name or address").performTextReplacement("https://github.com/octocat/shop.git")
                save("clone-taken")
                runOnIdle { state.cloning.close() }
                onNodeWithText("Repository").performClick()
                waitForIdle()
                onNodeWithContentDescription("Find a repository").performTextInput("hel")
                save("repositories")
            }
            folder.toFile().deleteRecursively()
        }
    }
}
