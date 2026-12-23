package legit.core.git

import kotlinx.coroutines.test.runTest
import legit.core.diff.DiffLine
import legit.core.diff.FileDiff
import legit.core.diff.LineKind
import java.nio.file.Files
import kotlin.io.path.deleteExisting
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DiffTest {
    private val test = TestRepository()

    @AfterTest
    fun tearDown() = test.close()

    /** Every changed file's diff, by path. */
    private suspend fun readAll(ignoreWhitespace: Boolean = false): Map<String, FileDiff> {
        val repository = assertNotNull(Repository.open(test.path))
        val tree = repository.read().workingTree

        return tree.unstaged.associate { it.path to repository.readDiff(it, ChangeSet.Unstaged, ignoreWhitespace) } +
            tree.staged.associate { "staged ${it.path}" to repository.readDiff(it, ChangeSet.Staged, ignoreWhitespace) }
    }

    private suspend fun readLastCommit(): Map<String, FileDiff> {
        val repository = assertNotNull(Repository.open(test.path))
        val commit = repository.read().commits.first()

        return repository.readChanges(commit).associate {
            it.path to repository.readDiff(it, ChangeSet.Committed(commit))
        }
    }

    /** The lines as Git writes them, to compare at a glance. */
    private fun FileDiff.show() = hunks.flatMap { it.lines }.map {
        when (it.kind) {
            LineKind.Same -> " "
            LineKind.Added -> "+"
            LineKind.Removed -> "-"
        } + it.text
    }

    @Test
    fun readChangedLines() = runTest {
        val result: FileDiff

        // 1. Setup
        run {
            test.init().write("a.txt", (1..20).joinToString("") { "line $it\n" }).commit("First")
            test.write("a.txt", (1..20).joinToString("") { if (it == 10) "line ten\n" else "line $it\n" })
        }

        // 2. Test
        run {
            result = readAll().getValue("a.txt")
        }

        // 3. Assert
        run {
            val hunk = result.hunks.single()

            assertEquals(7..13, hunk.range)
            assertEquals(DiffLine(LineKind.Same, "line 7", 7, 7), hunk.lines.first())
            assertEquals(DiffLine(LineKind.Removed, "line 10", 10, null, changed = 5..6), hunk.lines[3])
            assertEquals(DiffLine(LineKind.Added, "line ten", null, 10, changed = 5..7), hunk.lines[4])
            assertEquals(1 to 1, result.added to result.removed)
        }
    }

    @Test
    fun readStagedAndUnstagedApart() = runTest {
        val results: Map<String, FileDiff>

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").commit("First")
            test.write("a.txt", "2\n").git("add", "a.txt")
            test.write("a.txt", "3\n")
        }

        // 2. Test
        run {
            results = readAll()
        }

        // 3. Assert
        run {
            assertEquals(listOf("-2", "+3"), results.getValue("a.txt").show())
            assertEquals(listOf("-1", "+2"), results.getValue("staged a.txt").show())
        }
    }

    @Test
    fun readAwkwardFiles() = runTest {
        val results: Map<String, FileDiff>

        // 1. Setup
        run {
            test.init().write("gone.txt", "1\n2\n").write("[x] *.txt", "1\n").write("xx.txt", "1\n").commit("First")
            test.path.resolve("gone.txt").deleteExisting()
            // Named like a pattern that also matches the other file.
            test.write("[x] *.txt", "2\n").write("xx.txt", "2\n")
            test.write("new \"file\" é.txt", "a\nb").write("-w", "dash\n").write("empty.txt", "")
            Files.write(test.path.resolve("image.bin"), byteArrayOf(1, 0, 2))
            TestRepository(Files.createDirectories(test.path.resolve("nested"))).init().commit("Nested")
        }

        // 2. Test
        run {
            results = readAll()
        }

        // 3. Assert
        run {
            assertEquals(listOf("-1", "-2"), results.getValue("gone.txt").show())
            assertEquals(1..2, results.getValue("gone.txt").hunks.single().range)
            assertEquals(listOf("-1", "+2"), results.getValue("[x] *.txt").show())
            assertEquals(listOf("+a", "+b"), results.getValue("new \"file\" é.txt").show())
            assertEquals(listOf(false, true), results.getValue("new \"file\" é.txt").hunks[0].lines.map { it.isUnfinished })
            assertEquals(listOf("+dash"), results.getValue("-w").show())
            assertTrue(results.getValue("empty.txt").hunks.isEmpty())
            assertTrue(results.getValue("image.bin").isBinary)
            assertEquals(emptyList(), results.getValue("nested/").hunks)
        }
    }

    @Test
    fun readContentThatLooksLikeADiff() = runTest {
        val result: FileDiff
        val content = listOf("diff --git a/x b/x", "@@ -1 +1 @@", "-- a", "++ b", "\\ No newline", "", "a\u000bb")

        // 1. Setup
        run {
            test.init().write("a.txt", content.joinToString("\n") + "\n").commit("First")
            test.write("a.txt", (content + "end").joinToString("\n") + "\n").commit("Second")
            test.path.resolve("a.txt").deleteExisting()
        }

        // 2. Test
        run {
            result = readAll().getValue("a.txt")
        }

        // 3. Assert
        run {
            assertEquals((content + "end").map { "-$it" }, result.show())
        }
    }

    @Test
    fun ignoreWhitespace() = runTest {
        val results: Map<String, FileDiff>

        // 1. Setup
        run {
            test.init().write("spaced.txt", "if x\nreturn 1\n").write("both.txt", "if x\nreturn 1\n").commit("First")
            test.write("spaced.txt", "if x\n    return 1\n").write("both.txt", "if x\n    return 1\nend\n")
        }

        // 2. Test
        run {
            results = readAll(ignoreWhitespace = true)
        }

        // 3. Assert
        run {
            assertTrue(results.getValue("spaced.txt").hunks.isEmpty())
            assertEquals(listOf(" if x", "     return 1", "+end"), results.getValue("both.txt").show())
        }
    }

    @Test
    fun readConflict() = runTest {
        val result: FileDiff

        // 1. Setup
        run {
            test.init().write("a.txt", "base\n").commit("First")
            test.git("checkout", "-b", "other")
            test.write("a.txt", "theirs\n").commit("Theirs")
            test.git("checkout", "main")
            test.write("a.txt", "ours\n").commit("Ours")
            runCatching { test.git("merge", "other") }
        }

        // 2. Test
        run {
            result = readAll().getValue("a.txt")
        }

        // 3. Assert
        run {
            assertEquals(listOf("+<<<<<<< HEAD", " ours", "+=======", "+theirs", "+>>>>>>> other"), result.show())
        }
    }

    @Test
    fun readCommittedFiles() = runTest {
        val first: Map<String, FileDiff>
        val results: Map<String, FileDiff>

        // 1. Setup
        run {
            val text = (1..12).joinToString("") { "line $it\n" }

            test.init().write("old name.txt", text).write("run.sh", "echo\n").write("swap", "a file\n").write("crlf.txt", "1\r\n2\r\n")
            test.commit("First")
            first = readLastCommit()
            test.git("mv", "old name.txt", "new name.txt")
            test.write("new name.txt", text + "more\n").write("crlf.txt", "1\r\n3\r\n")
            test.path.resolve("run.sh").toFile().setExecutable(true)
            // A folder takes the place of a file, so the file's path matches both.
            test.path.resolve("swap").deleteExisting()
            test.write("swap/inside.txt", "nothing alike at all\n").commit("Second")
        }

        // 2. Test
        run {
            results = readLastCommit()
        }

        // 3. Assert
        run {
            assertEquals(12, first.getValue("old name.txt").added)
            assertEquals(1 to 0, results.getValue("new name.txt").let { it.added to it.removed })
            assertTrue(results.getValue("run.sh").isModeChanged && results.getValue("run.sh").hunks.isEmpty())
            assertEquals(listOf("-a file"), results.getValue("swap").show())
            assertEquals(listOf("+nothing alike at all"), results.getValue("swap/inside.txt").show())
            assertEquals(listOf(" 1\r", "-2\r", "+3\r"), results.getValue("crlf.txt").show())
        }
    }

    @Test
    fun readFileThatBecameALink() = runTest {
        val result: FileDiff

        // 1. Setup
        run {
            test.init().write("a.txt", "text\n").commit("First")
            test.path.resolve("a.txt").deleteExisting()
            Files.createSymbolicLink(test.path.resolve("a.txt"), java.nio.file.Path.of("elsewhere"))
            test.commit("Second")
        }

        // 2. Test
        run {
            result = readLastCommit().getValue("a.txt")
        }

        // 3. Assert
        run {
            assertEquals(listOf("-text", "+elsewhere"), result.show())
        }
    }

    @Test
    fun readHugeFile() = runTest {
        val result: FileDiff

        // 1. Setup
        run {
            test.init().write("a.txt", "x\n".repeat(60_000))
        }

        // 2. Test
        run {
            result = readAll().getValue("a.txt")
        }

        // 3. Assert
        run {
            assertTrue(result.isCut)
            assertEquals(50_000, result.added)
        }
    }

    @Test
    fun readDespiteUserSettings() = runTest {
        val result: FileDiff

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n\n2\n").commit("First")
            listOf(
                "color.ui" to "always", "diff.noprefix" to "true", "diff.external" to "false",
                "diff.suppressBlankEmpty" to "true", "diff.mnemonicPrefix" to "true",
            ).forEach { (name, value) -> test.git("config", name, value) }
            test.write("a.txt", "1\n\n3\n")
        }

        // 2. Test
        run {
            result = readAll().getValue("a.txt")
        }

        // 3. Assert
        run {
            assertEquals(listOf(" 1", " ", "-2", "+3"), result.show())
        }
    }
}
