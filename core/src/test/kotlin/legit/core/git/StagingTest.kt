package legit.core.git

import kotlinx.coroutines.test.runTest
import legit.core.diff.DiffLine
import legit.core.diff.FileDiff
import legit.core.diff.LineKind
import legit.core.diff.OutOfDateException
import legit.core.diff.Pick
import java.nio.file.Files
import kotlin.io.path.deleteExisting
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StagingTest {
    private val test = TestRepository()

    @AfterTest
    fun tearDown() = test.close()

    private suspend fun open() = assertNotNull(Repository.open(test.path))

    private suspend fun Repository.tree() = read().workingTree

    /** The lines of [diff] that [isPicked] chooses. */
    private fun pick(diff: FileDiff, isPicked: (DiffLine) -> Boolean): Pick =
        diff.hunks.flatMap { it.lines }.filter(isPicked).fold(Pick()) { pick, line -> pick.toggle(line) }

    private suspend fun Repository.stageLines(path: String, hide: Boolean = false, isPicked: (DiffLine) -> Boolean) {
        val file = tree().unstaged.single { it.path == path }
        val diff = readDiff(file, ChangeSet.Unstaged, hide)

        staging.stage(file, diff, pick(diff, isPicked), hide)
    }

    private suspend fun Repository.unstageLines(path: String, isPicked: (DiffLine) -> Boolean) {
        val file = tree().staged.single { it.path == path }
        val diff = readDiff(file, ChangeSet.Staged)

        staging.unstage(file, diff, pick(diff, isPicked), ignoreWhitespace = false)
    }

    private fun staged(file: String) = test.staged(file)?.decodeToString()

    @Test
    fun stageAndUnstageFiles() = runTest {
        val staged: String
        val unstaged: String

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").write("gone.txt", "1\n").write("[a].txt", "1\n").write("swap", "a file\n")
            test.write("other.txt", "1\n").commit("First")
            test.write("a.txt", "2\n").write("[a].txt", "2\n").write("new é.txt", "new\n").write("other.txt", "2\n")
            test.path.resolve("gone.txt").deleteExisting()
            test.path.resolve("swap").deleteExisting()
            test.write("swap/inside.txt", "inside\n")
        }

        // 2. Test
        run {
            val repository = open()

            repository.staging.stage(repository.tree().unstaged.filter { it.path != "other.txt" })
            staged = test.git("-c", "core.quotePath=false", "status", "--short", "--no-renames")
            repository.staging.unstage(repository.tree().staged)
            // Git's own status leaves out a folder that has taken a file's place.
            unstaged = test.git("-c", "core.quotePath=false", "status", "--short", "--no-renames")
        }

        // 3. Assert
        run {
            assertEquals(
                listOf("A  \"new é.txt\"", "A  swap/inside.txt", "D  gone.txt", "D  swap", "M  [a].txt", "M  a.txt", "M other.txt"),
                staged.lines().map { it.trim() }.sorted(),
            )
            assertEquals(
                listOf("?? \"new é.txt\"", "D gone.txt", "D swap", "M [a].txt", "M a.txt", "M other.txt"),
                unstaged.lines().map { it.trim() }.sorted(),
            )
        }
    }

    @Test
    fun stageOnlyTheFileAFolderReplaced() = runTest {
        val result: WorkingTree

        // 1. Setup
        run {
            test.init().write("swap", "a file\n").commit("First")
            test.path.resolve("swap").deleteExisting()
            test.write("swap/inside.txt", "inside\n")
        }

        // 2. Test
        run {
            val repository = open()

            repository.staging.stage(repository.tree().unstaged.filter { it.path == "swap" })
            result = repository.tree()
        }

        // 3. Assert
        run {
            assertEquals(listOf("swap"), result.staged.map { it.path })
            assertEquals(listOf("swap/inside.txt"), result.unstaged.map { it.path })
        }
    }

    @Test
    fun unstageBeforeFirstCommit() = runTest {
        val result: WorkingTree

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").write("b.txt", "1\n").git("add", "--all")
        }

        // 2. Test
        run {
            val repository = open()

            repository.staging.unstage(repository.tree().staged.take(1))
            result = repository.tree()
        }

        // 3. Assert
        run {
            assertEquals(listOf("a.txt"), result.unstaged.map { it.path })
            assertEquals(listOf("b.txt"), result.staged.map { it.path })
        }
    }

    @Test
    fun unstageRename() = runTest {
        val before: List<FileChange>
        val after: WorkingTree

        // 1. Setup
        run {
            test.init().write("old.txt", "same\n".repeat(9)).commit("First")
            test.git("mv", "old.txt", "new.txt")
        }

        // 2. Test
        run {
            val repository = open()

            before = repository.tree().staged
            repository.staging.unstage(before)
            after = repository.tree()
        }

        // 3. Assert
        run {
            assertEquals(FileStatus.Renamed, before.single().status)
            assertTrue(after.staged.isEmpty())
            assertEquals(listOf("new.txt", "old.txt"), after.unstaged.map { it.path })
        }
    }

    @Test
    fun stageConflictOnlyOnceResolved() = runTest {
        val first: List<FileChange>
        val second: List<FileChange>
        val result: WorkingTree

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
            val repository = open()

            first = repository.staging.stage(repository.tree().unstaged)
            test.write("a.txt", "both\n")
            second = repository.staging.stage(repository.tree().unstaged)
            result = repository.tree()
        }

        // 3. Assert
        run {
            assertEquals(listOf("a.txt"), first.map { it.path })
            assertTrue(second.isEmpty())
            assertEquals(listOf("a.txt" to FileStatus.Changed), result.staged.map { it.path to it.status })
            assertTrue(Files.exists(test.path.resolve(".git/MERGE_HEAD")), "The merge should still be under way")
        }
    }

    @Test
    fun stageLines() = runTest {
        val replaced: String?
        val added: String?
        val hidden: String?

        // 1. Setup
        run {
            test.init().write("a.txt", "one\ntwo\nthree\nfour\n").write("b.txt", "if\nx\nend\n").commit("First")
            test.write("a.txt", "ONE\nTWO\nthree\nfour\nfive\n").write("b.txt", "if\n    x\nelse\nend\n")
        }

        // 2. Test
        run {
            val repository = open()

            repository.stageLines("a.txt") { it.text == "two" || it.text == "TWO" }
            replaced = staged("a.txt")
            repository.stageLines("a.txt") { it.text == "ONE" }
            added = staged("a.txt")
            repository.stageLines("b.txt", hide = true) { it.text == "else" }
            hidden = staged("b.txt")
        }

        // 3. Assert
        run {
            assertEquals("one\nTWO\nthree\nfour\n", replaced)
            assertEquals("one\nONE\nTWO\nthree\nfour\n", added)
            assertEquals("if\nx\nelse\nend\n", hidden)
        }
    }

    @Test
    fun stageHunkIncludesHiddenSpacing() = runTest {
        val result: String?

        // 1. Setup
        run {
            val lines = (1..30).map { "line $it" }

            test.init().write("a.txt", lines.joinToString("\n", postfix = "\n")).commit("First")
            test.write(
                "a.txt",
                lines.map { if (it == "line 5" || it == "line 25") "    $it" else if (it == "line 6") "SIX" else it }
                    .joinToString("\n", postfix = "\n"),
            )
        }

        // 2. Test
        run {
            val repository = open()
            val file = repository.tree().unstaged.single()
            val diff = repository.readDiff(file, ChangeSet.Unstaged, ignoreWhitespace = true)

            repository.staging.stage(file, diff, Pick.of(diff.hunks.single()), ignoreWhitespace = true)
            result = staged("a.txt")
        }

        // 3. Assert
        run {
            assertEquals(
                (1..30).joinToString("\n", postfix = "\n") { if (it == 5) "    line 5" else if (it == 6) "SIX" else "line $it" },
                result,
            )
        }
    }

    @Test
    fun stageLinesOfNewFile() = runTest {
        val partly: Pair<String?, WorkingTree>
        val undone: WorkingTree

        // 1. Setup
        run {
            test.init().commit("First")
            test.write("new.sh", "one\ntwo\nthree")
            test.path.resolve("new.sh").toFile().setExecutable(true)
        }

        // 2. Test
        run {
            val repository = open()

            repository.stageLines("new.sh") { it.text != "two" }
            partly = staged("new.sh") to repository.tree()
            repository.unstageLines("new.sh") { it.kind == LineKind.Added }
            undone = repository.tree()
        }

        // 3. Assert
        run {
            assertEquals("one\nthree", partly.first)
            assertEquals(1 to 0, partly.second.unstaged.single().let { it.added to it.removed })
            assertEquals(FileStatus.Added, partly.second.staged.single().status)
            assertTrue(undone.staged.isEmpty())
            assertTrue(undone.unstaged.single().isUntracked)
        }
    }

    @Test
    fun stageLinesOfDeletedFile() = runTest {
        val partly: String?
        val whole: List<FileChange>
        val undone: String?

        // 1. Setup
        run {
            test.init().write("a.txt", "one\ntwo\nthree\n").commit("First")
            test.path.resolve("a.txt").deleteExisting()
        }

        // 2. Test
        run {
            val repository = open()

            repository.stageLines("a.txt") { it.text == "two" }
            partly = staged("a.txt")
            repository.stageLines("a.txt") { true }
            whole = repository.tree().staged
            repository.unstageLines("a.txt") { it.text == "three" }
            undone = staged("a.txt")
        }

        // 3. Assert
        run {
            assertEquals("one\nthree\n", partly)
            assertEquals(FileStatus.Deleted, whole.single().status)
            assertEquals("three\n", undone)
        }
    }

    @Test
    fun unstageLinesOfRenamedFile() = runTest {
        val result: FileChange

        // 1. Setup
        run {
            test.init().write("old.txt", "same\n".repeat(9)).commit("First")
            test.git("mv", "old.txt", "new.txt")
            test.write("new.txt", "same\n".repeat(9) + "more\n").git("add", "new.txt")
        }

        // 2. Test
        run {
            val repository = open()

            repository.unstageLines("new.txt") { it.text == "more" }
            result = repository.tree().staged.single()
        }

        // 3. Assert
        run {
            assertEquals(FileChange("new.txt", FileStatus.Renamed, 0, 0, oldPath = "old.txt"), result)
        }
    }

    @Test
    fun refuseLinesOfFileThatChanged() = runTest {
        val result: Throwable?

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n2\n").commit("First")
            test.write("a.txt", "1\n2\n3\n")
        }

        // 2. Test
        run {
            val repository = open()
            val file = repository.tree().unstaged.single()
            val shown = repository.readDiff(file, ChangeSet.Unstaged)

            test.write("a.txt", "0\n1\n2\n3\n")
            result = runCatching { repository.staging.stage(file, shown, Pick(new = setOf(3)), false) }.exceptionOrNull()
        }

        // 3. Assert
        run {
            assertTrue(result is OutOfDateException)
            assertEquals("1\n2\n", staged("a.txt"))
        }
    }

    @Test
    fun stageLinesWithLineEndingSettings() = runTest {
        val changed: String?
        val new: String?

        // 1. Setup
        run {
            test.init().git("config", "core.autocrlf", "true")
            test.write("a.txt", "1\r\n2\r\n").commit("First")
            test.write("a.txt", "1\r\ntwo\r\n3\r\n").write("new.txt", "a\r\nb\r\n")
        }

        // 2. Test
        run {
            val repository = open()

            repository.stageLines("a.txt") { it.text.startsWith("3") }
            changed = staged("a.txt")
            repository.stageLines("new.txt") { it.text.startsWith("a") }
            new = staged("new.txt")
        }

        // 3. Assert
        run {
            assertEquals("1\n2\n3\n", changed)
            assertEquals("a\n", new)
        }
    }

    @Test
    fun commit() = runTest {
        val results: List<String>

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").write("b.txt", "1\n").git("add", "a.txt")
        }

        // 2. Test
        run {
            open().commit("Add \"a\" é\n\n#12 is kept\n  - and spaces\n\n\n")
            results = listOf(test.git("log", "--format=%B"), test.git("show", "--name-only", "--format="))
        }

        // 3. Assert
        run {
            assertEquals(listOf("Add \"a\" é\n\n#12 is kept\n  - and spaces", "a.txt"), results)
        }
    }

    @Test
    fun commitStoppedByHook() = runTest {
        val result: Throwable?

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").git("add", "a.txt")
            test.write(".git/hooks/pre-commit", "#!/bin/sh\necho 'Line 3 is too long'\nexit 1\n")
            test.path.resolve(".git/hooks/pre-commit").toFile().setExecutable(true)
        }

        // 2. Test
        run {
            result = runCatching { open().commit("Try") }.exceptionOrNull()
        }

        // 3. Assert
        run {
            assertEquals("Line 3 is too long", result?.message)
            assertEquals("1\n", staged("a.txt"))
        }
    }

    /** Read a byte at a time, some letters hold what Java takes for the end of a line. */
    @Test
    fun stagesOnlyOneHunkUnderAnyHeading() = runTest {
        val results = ArrayList<String?>()
        fun file(first: Int, second: Int, name: String) =
            "def $name():\n" + "    same\n".repeat(8) + "    $first\n" + "def plain():\n" + "    same\n".repeat(8) + "    $second\n"

        // 1. Setup
        run {
            test.init()
        }

        // 2. Test
        run {
            val repository = open()

            for (name in listOf("za\u017c\u0105", "\u00c5ngstr\u00f6m", "\u0445")) {
                test.write("a.py", file(1, 1, name)).commit(name)
                test.write("a.py", file(2, 2, name))
                repository.stageLines("a.py") { it.oldNumber == 20 || it.newNumber == 20 }
                results += staged("a.py")?.replace(name, "")
            }
        }

        // 3. Assert
        run {
            assertEquals(List<String?>(3) { file(1, 2, "") }, results)
        }
    }

    /** Hiding the changes to spacing lines a diff up in another way, and it's what's shown that has to be staged. */
    @Test
    fun stagesWhatIsShownWhenSpacingIsHidden() = runTest {
        val steps = (1..10).map { "step$it()" }
        val old = steps.joinToString("\n", postfix = "\n")
        val new = "if (ready) {\n" + steps.joinToString("") { "    $it\n" } + "}\n"
        val first: String?
        val line: String?
        val undone: String?

        // 1. Setup
        run {
            test.init().write("a.kt", old).commit("First")
            test.write("a.kt", new)
        }

        // 2. Test
        run {
            val repository = open()
            val file = repository.tree().unstaged.single()
            val shown = repository.readDiff(file, ChangeSet.Unstaged, ignoreWhitespace = true)

            repository.staging.stage(file, shown, Pick.of(shown.hunks.first()), ignoreWhitespace = true)
            first = staged("a.kt")
            test.git("reset")
            repository.stageLines("a.kt", hide = true) { it.kind == LineKind.Added && it.text == "}" }
            line = staged("a.kt")

            test.git("add", "a.kt")

            val all = repository.tree().staged.single()
            val again = repository.readDiff(all, ChangeSet.Staged, ignoreWhitespace = true)

            repository.staging.unstage(all, again, Pick.of(again.hunks.first()), ignoreWhitespace = true)
            undone = staged("a.kt")
        }

        // 3. Assert
        run {
            // The unchanged lines that belong to the hunk are staged as they are now, spacing and all.
            assertEquals("if (ready) {\n" + steps.withIndex().joinToString("") { (i, it) -> if (i < 3) "    $it\n" else "$it\n" }, first)
            assertEquals("$old}\n", line)
            assertEquals(steps.withIndex().joinToString("") { (i, it) -> if (i < 3) "$it\n" else "    $it\n" } + "}\n", undone)
        }
    }
}
