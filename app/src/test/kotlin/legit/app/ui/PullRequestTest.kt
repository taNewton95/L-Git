package legit.app.ui

import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Making a pull request of a branch, from its menu. */
@OptIn(ExperimentalTestApi::class)
class PullRequestTest : UiTest() {
    // A folder on this computer whose address reads like one on GitHub, so that pushing never leaves it.
    private val gitHub = folder.resolve("github.com/octocat/shop.git")

    /** Has main pushed, and a branch called feature/gift#1 with a commit of its own that isn't. */
    private fun createBranch(remote: Path = gitHub) {
        Files.createDirectories(remote)
        mine.init().write("a.txt", "1\n").commit("First")
        mine.git("init", "--bare", "--initial-branch=main", remote.toString())
        mine.git("remote", "add", "origin", remote.toString())
        mine.git("push", "--set-upstream", "origin", "main")
        mine.git("switch", "--create", BRANCH)
        mine.write("b.txt", "1\n").commit("Second")
    }

    /** Right-clicks the current branch in the list on the left, as the first one is in the toolbar. */
    private fun DesktopComposeUiTest.openMenu(branch: String) {
        onAllNodesWithText(branch)[1].performMouseInput { rightClick() }
        waitForText("Copy branch name")
    }

    private fun DesktopComposeUiTest.choose(item: String) = onNode(hasText(item) and hasAnyAncestor(isPopup())).performClick()

    private fun pushed() = mine.git("ls-remote", "origin", "refs/heads/$BRANCH").substringBefore('\t')

    @Test
    fun pushesFirstWhenItNeedsTo() = runDesktopComposeUiTest(1500, 900) {
        val pages = mutableListOf<List<String>>()
        val tips = mutableListOf<Boolean>()

        // 1. Setup
        run {
            createBranch()
            show()
        }

        // 2. Test
        run {
            fun note() {
                pages += browsed.toList()
                tips += pushed() == mine.git("rev-parse", "HEAD")
            }

            openMenu(BRANCH)
            choose("Push and create pull request")
            settle { browsed.size == 1 && state.view!!.current?.tracking?.ahead == 0 }
            waitForIdle()
            note()
            // It's all there now.
            openMenu(BRANCH)
            choose("Create pull request")
            waitForIdle()
            note()
            mine.write("c.txt", "1\n").commit("Third")
            readAgain { state.view!!.current?.tracking?.ahead == 1 }
            waitForIdle()
            openMenu(BRANCH)
            choose("Push and create pull request")
            settle { browsed.size == 3 }
            note()
        }

        // 3. Assert
        run {
            val page = "https://github.com/octocat/shop/pull/new/feature/gift%231"

            assertEquals(listOf(listOf(page), listOf(page, page), listOf(page, page, page)), pages)
            assertEquals(listOf(true, true, true), tips)
        }
    }

    /** A single click must never put work straight onto main. */
    @Test
    fun notFromTheDefaultBranch() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createBranch()
            mine.git("switch", "main")
            mine.write("c.txt", "1\n").commit("By mistake")
            show()
        }

        // 2. Test
        run { openMenu("main") }

        // 3. Assert
        run {
            onNode(hasText("Create pull request") and hasText("Make a branch first")).assertIsNotEnabled()
            onNodeWithText("Push and create pull request").assertDoesNotExist()
        }
    }

    /** The project has renamed its main branch since, and nothing on this computer says so. */
    @Test
    fun asksRemoteForItsDefaultBranch() = runDesktopComposeUiTest(1500, 900) {
        val message: String?

        // 1. Setup
        run {
            createBranch()
            mine.git("symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/main")
            mine.git("push", "--set-upstream", "origin", "main:$BRANCH")
            mine.git("--git-dir", gitHub.toString(), "symbolic-ref", "HEAD", "refs/heads/$BRANCH")
            mine.git("branch", "--set-upstream-to", "origin/$BRANCH", BRANCH)
            show()
        }

        // 2. Test
        run {
            openMenu(BRANCH)
            choose("Push and create pull request")
            settle { state.message != null }
            message = state.message
        }

        // 3. Assert
        run {
            assertEquals("Make a branch first: $BRANCH is what pull requests are merged into", message)
            assertEquals(mine.git("rev-parse", "main"), pushed())
            assertEquals(emptyList(), browsed)
        }
    }

    /** Fetches from the project and pushes to a fork, so each has branches that the other doesn't. */
    @Test
    fun opensWhereTheBranchIs() = runDesktopComposeUiTest(1500, 900) {
        val fork = folder.resolve("github.com/ada/shop.git")
        val onFork: String

        // 1. Setup
        run {
            createBranch()
            mine.git("push", "--set-upstream", "origin", BRANCH, "main:theirs")
            mine.git("init", "--bare", "--initial-branch=main", Files.createDirectories(fork).toString())
            mine.git("config", "remote.origin.pushurl", fork.toString())
            show()
        }

        // 2. Test
        run {
            onNodeWithText("theirs").performMouseInput { rightClick() }
            waitForText("Copy branch name")
            choose("Create pull request")
            waitForIdle()
            openMenu(BRANCH)
            choose("Push and create pull request")
            settle { browsed.size == 2 }
            onFork = mine.git("--git-dir", fork.toString(), "for-each-ref", "--format=%(refname)")
        }

        // 3. Assert
        run {
            assertEquals(
                listOf(
                    "https://github.com/octocat/shop/pull/new/theirs",
                    "https://github.com/ada/shop/pull/new/feature/gift%231",
                ),
                browsed,
            )
            assertEquals("refs/heads/$BRANCH", onFork)
        }
    }

    @Test
    fun pullsFirstWhenBothHaveCommits() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createBranch()
            mine.git("push", "--set-upstream", "origin", BRANCH)
            mine.git("reset", "--hard", "HEAD~1")
            mine.write("c.txt", "1\n").commit("Instead")
            show()
        }

        // 2. Test
        run { openMenu(BRANCH) }

        // 3. Assert
        run { onNode(hasText("Create pull request") and hasText("Pull first")).assertIsNotEnabled() }
    }

    /** The page would have nothing to show if the push didn't work. */
    @Test
    fun staysPutWhenPushFails() = runDesktopComposeUiTest(1500, 900) {
        val failure: String?

        // 1. Setup
        run {
            createBranch()
            gitHub.resolve("hooks/pre-receive").toFile().apply {
                parentFile.mkdirs()
                writeText("#!/bin/sh\necho 'Not today'\nexit 1\n")
                setExecutable(true)
            }
            show()
        }

        // 2. Test
        run {
            openMenu(BRANCH)
            choose("Push and create pull request")
            settle { state.failure != null }
            failure = state.failure?.title
        }

        // 3. Assert
        run {
            assertEquals("The push didn't go through", failure)
            assertEquals(emptyList(), browsed)
        }
    }

    @Test
    fun onlyForGitHub() = runDesktopComposeUiTest(1500, 900) {
        // 1. Setup
        run {
            createBranch(folder.resolve("elsewhere.git"))
            show()
        }

        // 2. Test
        run { openMenu(BRANCH) }

        // 3. Assert
        run {
            onNodeWithText("pull request", substring = true).assertDoesNotExist()
            assertNull(state.gitHub.name)
        }
    }

    private companion object {
        const val BRANCH = "feature/gift#1"
    }
}
