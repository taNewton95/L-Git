package legit.core.diff

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SyntaxTest {

    private fun tokens(path: String, line: String) =
        assertNotNull(Syntax.of(path)).tokens(line).map { it.kind to line.substring(it.range) }

    @Test
    fun tokens() {
        val results: List<List<Pair<TokenKind, String>>>

        // 1. Setup
        run { }

        // 2. Test
        run {
            results = listOf(
                tokens("src/A.cs", "return \"a // \\\" b\" + 12; // if done"),
                tokens("a.kt", "     * for each of them"),
                tokens("a.yml", "name: 'x' # true"),
                tokens("a.sh", "echo \$#"),
                tokens("a.csproj", "  <Version Id=\"2\">1.5</Version> <!-- no -->"),
                tokens("a.sql", "SELECT id FROM users -- all"),
                tokens("a.cs", "int integer = value1;"),
            )
        }

        // 3. Assert
        run {
            assertEquals(
                listOf(
                    listOf(
                        TokenKind.Keyword to "return", TokenKind.Text to "\"a // \\\" b\"", TokenKind.Number to "12",
                        TokenKind.Comment to "// if done",
                    ),
                    listOf(TokenKind.Comment to "     * for each of them"),
                    listOf(TokenKind.Text to "'x'", TokenKind.Comment to "# true"),
                    emptyList(),
                    listOf(
                        TokenKind.Keyword to "Version", TokenKind.Text to "\"2\"", TokenKind.Number to "1.5",
                        TokenKind.Keyword to "Version", TokenKind.Comment to "<!-- no -->",
                    ),
                    listOf(TokenKind.Keyword to "SELECT", TokenKind.Keyword to "FROM", TokenKind.Comment to "-- all"),
                    listOf(TokenKind.Keyword to "int"),
                ),
                results,
            )
        }
    }

    @Test
    fun longLines() {
        val results: List<Int>

        // 1. Setup
        run { }

        // 2. Test
        run {
            results = listOf("\"${"a".repeat(200_000)}\"", "\"${"\\n".repeat(1_000)}\"", "\"${"b".repeat(200_000)}")
                .map { tokens("a.js", it).size }
        }

        // 3. Assert
        run {
            assertEquals(listOf(1, 1, 0), results)
        }
    }

    @Test
    fun plainFiles() {
        val results: List<Syntax?>

        // 1. Setup
        run { }

        // 2. Test
        run {
            results = listOf("README.md", "LICENSE", "a.txt").map { Syntax.of(it) }
        }

        // 3. Assert
        run {
            results.forEach { assertNull(it) }
        }
    }
}
