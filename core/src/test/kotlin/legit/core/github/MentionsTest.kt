package legit.core.github

import kotlin.test.Test
import kotlin.test.assertEquals

class MentionsTest {
    private val home = GitHubName("octocat", "hello")

    @Test
    fun finds() {
        val text = "Fix #12, (#3) and ada/tools#45. Not &#39; or a#6, #7b, x/y/z#8 or #fff"
        val found: List<Pair<String, String>>

        // 1. Setup
        run {}

        // 2. Test
        run { found = findMentions(text, home).map { "${it.repository}#${it.number}" to text.substring(it.range) } }

        // 3. Assert
        run {
            assertEquals(
                listOf("octocat/hello#12" to "#12", "octocat/hello#3" to "#3", "ada/tools#45" to "ada/tools#45"), found,
            )
        }
    }

    @Test
    fun startsWhileTyping() {
        val found: List<MentionStart?>

        // 1. Setup
        run {}

        // 2. Test
        run { found = listOf("#", "Fix #gift-c", "See ada/tools#4", "a#", "#12 ", "&#3").map { findMentionStart(it, home) } }

        // 3. Assert
        run {
            assertEquals(
                listOf(
                    MentionStart(home, "", 0), MentionStart(home, "gift-c", 4),
                    MentionStart(GitHubName("ada", "tools"), "4", 13), null, null, null,
                ),
                found,
            )
        }
    }

    @Test
    fun branches() {
        val found: List<Int?>

        // 1. Setup
        run {}

        // 2. Test
        run { found = listOf("42-gift-cards", "feature/7-more", "gift-42-cards", "main", "42").map { issueOfBranch(it) } }

        // 3. Assert
        run { assertEquals(listOf(42, 7, null, null, null), found) }
    }
}
