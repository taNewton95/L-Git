package legit.core.github

import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GitHubTest {
    private val folder: Path = Files.createTempDirectory("legit-gh")

    @AfterTest
    fun tearDown() {
        folder.toFile().deleteRecursively()
    }

    /** A stand-in for the GitHub CLI that answers with what it would. */
    private fun fake(script: String): List<String> {
        val file = folder.resolve("gh.sh").apply { writeText(script) }

        return listOf("sh", file.toString())
    }

    @Test
    fun names() {
        val found: List<String?>

        // 1. Setup
        run {}

        // 2. Test
        run {
            found = listOf(
                "https://github.com/octocat/hello.git", "git@github.com:octocat/Hello.World.git", "https://github.com/octocat/hello/",
                "ssh://git@github.com:22/octocat/hello", "https://x@github.com/octocat/hello", "https://example.com/octocat/hello",
                "https://notgithub.com/octocat/hello", "/home/me/hello",
            ).map { GitHubName.parse(it)?.toString() }
        }

        // 3. Assert
        run {
            assertEquals(
                listOf(
                    "octocat/hello", "octocat/Hello.World", "octocat/hello", "octocat/hello", "octocat/hello", null, null, null,
                ),
                found,
            )
        }
    }

    /** Slashes are part of a branch's name, and anything else that means something in an address isn't. */
    @Test
    fun addressesPullRequests() {
        val addresses: List<String>

        // 1. Setup
        run {}

        // 2. Test
        run {
            addresses = listOf("fix", "feature/gift-cards", "fix/#12+a&b=100%", "café")
                .map { GitHubName("octocat", "hello").pullRequestAddress(it).removePrefix("https://github.com/octocat/hello/") }
        }

        // 3. Assert
        run {
            assertEquals(
                listOf("pull/new/fix", "pull/new/feature/gift-cards", "pull/new/fix/%2312%2Ba%26b%3D100%25", "pull/new/caf%C3%A9"),
                addresses,
            )
        }
    }

    @Test
    fun read() = runTest {
        val repositories: List<GitHubRepository>
        val issues: List<Issue>
        val merged: IssueDetails?
        val missing: IssueDetails?
        val name = GitHubName("octocat", "hello")

        // 1. Setup
        run {}

        // 2. Test
        run {
            val github = assertNotNull(
                GitHub.find(
                    fake(
                        """
                        case "$*" in
                          "auth status"*) exit 0;;
                          "config get"*) echo https;;
                          *user/repos*) printf 'octocat\thello\tSays\\thello\ttrue\thttps://github.com/octocat/hello.git\n'
                                        printf 'octocat\tplain\t\tfalse\thttps://github.com/octocat/plain.git\n';;
                          "issue list"*) printf '12\tIt breaks\n7\tMore \\\\ things\n';;
                          *issues/5*) printf 'Fix it\tclosed\ttrue\t2026-01-02T03:04:05Z\tfalse\tada\t2026-01-01T00:00:00Z\n';;
                          *) exit 1;;
                        esac
                        """.trimIndent(),
                    ),
                ),
            )

            repositories = github.readRepositories()
            issues = github.readIssues(name)
            merged = github.readIssue(name, 5)
            missing = github.readIssue(name, 6)
        }

        // 3. Assert
        run {
            assertEquals(
                listOf(
                    GitHubRepository(name, "Says\thello", true, "https://github.com/octocat/hello.git"),
                    GitHubRepository(GitHubName("octocat", "plain"), "", false, "https://github.com/octocat/plain.git"),
                ),
                repositories,
            )
            assertEquals(listOf(Issue(12, "It breaks"), Issue(7, "More \\ things")), issues)
            assertEquals(
                IssueDetails(5, "Fix it", IssueState.Merged, true, "ada", Instant.parse("2026-01-01T00:00:00Z")), merged,
            )
            assertNull(missing)
        }
    }

    @Test
    fun absent() = runTest {
        val notInstalled: GitHub?
        val notSignedIn: GitHub?

        // 1. Setup
        run {}

        // 2. Test
        run {
            notInstalled = GitHub.find(listOf(folder.resolve("nothing").toString()))
            notSignedIn = GitHub.find(fake("exit 1"))
        }

        // 3. Assert
        run {
            assertNull(notInstalled)
            assertNull(notSignedIn)
        }
    }
}
