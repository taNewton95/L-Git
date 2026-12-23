package legit.core.git

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import legit.core.diff.DiffLine
import legit.core.diff.FileDiff
import legit.core.diff.LineKind
import legit.core.diff.Pick
import legit.core.diff.applyPick
import java.io.File
import java.nio.file.Path
import java.util.Collections
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class RandomStagingTest {
    private val test = TestRepository()

    @AfterTest
    fun tearDown() = test.close()

    private fun pick(diff: FileDiff, isPicked: (DiffLine) -> Boolean): Pick =
        diff.hunks.flatMap { it.lines }.filter(isPicked).fold(Pick()) { pick, line -> pick.toggle(line) }

    /**
     * Stages random lines of random files a few at a time until nothing is left, then takes them all back out the same
     * way. At every step the staged file has to hold exactly the lines it should, and the real file must not change.
     */
    @Test
    fun stageRandomLines() = runTest(timeout = 2.minutes) {
        val problems = ArrayList<String>()
        var steps = 0

        // 1. Setup
        run {
            test.init()
        }

        // 2. Test
        run {
            val repository = assertNotNull(Repository.open(test.path))

            repeat(12) { round ->
                val random = Random(round)
                val ending = if (round % 3 == 1) "\r\n" else "\n"
                // Few different lines, so that many are alike, and bytes that aren't valid in UTF-8.
                val words = listOf("", "{", "}", "a", "b", "\tc", "caf\u00e9", "+x", "-y", "\\ No newline", "@@ -1 +1 @@")
                fun file(lines: List<String>) = (lines.joinToString(ending) + if (random.nextBoolean()) ending else "")
                    .toByteArray(Charsets.ISO_8859_1)

                val before = List(random.nextInt(0, 60)) { words.random(random) }
                val after = before.flatMap {
                    when (random.nextInt(6)) {
                        0 -> emptyList()
                        1 -> listOf(it, words.random(random))
                        2 -> listOf(words.random(random))
                        else -> listOf(it)
                    }
                } + "end"
                val path: Path = test.path.resolve("file.txt")
                val old = file(before)
                val new = file(after)

                path.writeBytes(old)
                test.commit("Round $round")
                path.writeBytes(new)

                for (isUndo in listOf(false, true)) {
                    var turns = 0

                    while (turns++ < 60) {
                        val tree = repository.read().workingTree
                        val file = (if (isUndo) tree.staged else tree.unstaged).singleOrNull() ?: break
                        val set = if (isUndo) ChangeSet.Staged else ChangeSet.Unstaged
                        val diff = repository.readDiff(file, set)
                        val all = diff.hunks.flatMap { it.lines }.filter { it.kind != LineKind.Same }
                        val pick = pick(diff) { it.kind != LineKind.Same && (turns > 8 || random.nextInt(3) == 0) }
                        val was = lines(assertNotNull(test.staged("file.txt")))

                        if (isUndo) repository.staging.unstage(file, diff, pick, false)
                        else repository.staging.stage(file, diff, pick, false)
                        steps++

                        val chosen = all.filter { it in pick }.groupBy({ it.kind }, { it.text.removeSuffix("\r") })
                        val (goes, comes) = listOf(LineKind.Removed, LineKind.Added).map { chosen[it].orEmpty() }
                            .let { if (isUndo) it.reversed() else it }
                        val expected = (was + comes).sorted().toMutableList().apply { goes.forEach { remove(it) } }
                        val now = lines(assertNotNull(test.staged("file.txt"))).sorted()

                        if (expected != now) problems += "Round $round, undo $isUndo: expected $expected, was $now"
                    }

                    assertContentEquals(if (isUndo) old else new, test.staged("file.txt"), "Round $round, undo $isUndo")
                    assertContentEquals(new, path.readBytes(), "The file itself changed")
                }
            }
            println("Staged and unstaged $steps times")
        }

        // 3. Assert
        run {
            assertEquals(emptyList(), problems)
        }
    }

    /**
     * Does the same with changes to spacing hidden. Apart from the spacing, the result has to be what comes of picking the
     * same lines in files that have none, and every line has to be one from before or after.
     */
    @Test
    fun stageRandomLinesWithSpacingHidden() = runTest(timeout = 2.minutes) {
        val problems = ArrayList<String>()
        var steps = 0

        // 1. Setup
        run {
            test.init()
        }

        // 2. Test
        run {
            val repository = assertNotNull(Repository.open(test.path))

            fun strip(text: String) = text.filter { it != ' ' && it != '\t' }

            repeat(40) { round ->
                val random = Random(round)
                val words = listOf("", "{", "}", "a", "b", "c d", "caf\u00e9")
                fun indent(line: String) = " ".repeat(random.nextInt(0, 3)) + line

                val before = List(random.nextInt(1, 40)) { indent(words.random(random)) }
                val after = before.flatMap {
                    when (random.nextInt(8)) {
                        0 -> emptyList()
                        1 -> listOf(it, indent(words.random(random)))
                        2 -> listOf(indent(words.random(random)))
                        3, 4 -> listOf(indent(it.trim()))
                        else -> listOf(it)
                    }
                } + "end"
                val path = test.path.resolve("file.txt")

                test.write("file.txt", before.joinToString("") { "$it\n" }).commit("Round $round")
                test.write("file.txt", after.joinToString("") { "$it\n" })

                for (isUndo in listOf(false, true)) {
                    if (isUndo) test.git("add", "file.txt")

                    for (turn in 1..4) {
                        val tree = repository.readWorkingTree()
                        val file = (if (isUndo) tree.staged else tree.unstaged).singleOrNull() ?: break
                        val diff = repository.readDiff(file, if (isUndo) ChangeSet.Staged else ChangeSet.Unstaged, ignoreWhitespace = true)
                        val isWhole = random.nextBoolean()
                        val pick = when {
                            diff.hunks.isEmpty() -> break
                            isWhole -> Pick.of(diff.hunks.random(random))
                            else -> pick(diff) { it.kind != LineKind.Same && random.nextInt(3) == 0 }
                        }
                        val was = assertNotNull(test.staged("file.txt")).decodeToString()
                        val stripped = diff.hunks.map { hunk ->
                            hunk.copy(lines = hunk.lines.map { it.copy(text = String(strip(it.text).toByteArray(), Charsets.ISO_8859_1)) })
                        }
                        val expected = applyPick(String(strip(was).toByteArray(), Charsets.ISO_8859_1), stripped, pick, isUndo)

                        if (isUndo) repository.staging.unstage(file, diff, pick, true)
                        else repository.staging.stage(file, diff, pick, true)
                        steps++

                        val now = assertNotNull(test.staged("file.txt"))
                        val real = lines(now)

                        if (String(strip(now.decodeToString()).toByteArray(), Charsets.ISO_8859_1) != expected) {
                            problems += "Round $round, turn $turn, undo $isUndo: expected $expected, was ${now.decodeToString()}"
                        }
                        if (!(before + after).containsAll(real)) problems += "Round $round, turn $turn, undo $isUndo: made up $real"
                    }
                }
                assertEquals(after, lines(path.readBytes()), "The file itself changed")
            }
            println("Staged and unstaged $steps times with spacing hidden")
        }

        // 3. Assert
        run {
            assertEquals(emptyList(), problems)
        }
    }

    /** The lines of a file without their endings, as the characters LéGit shows for them. */
    private fun lines(bytes: ByteArray): List<String> {
        val text = String(bytes, Charsets.UTF_8)

        return if (text.isEmpty()) emptyList() else text.removeSuffix("\n").split('\n').map { it.removeSuffix("\r") }
    }

    /**
     * Rebuilds real commits by staging them a hunk at a time, then takes them back out the same way. Git has to agree
     * that each one is exact. It works on a copy, so the real repositories are only read. Set `LEGIT_TEST_REPOS` to run it.
     */
    @Test
    fun stageRealCommits() = runTest(timeout = 2.minutes) {
        val problems = Collections.synchronizedList(ArrayList<String>())
        val repositories = System.getenv("LEGIT_TEST_REPOS").orEmpty().split(File.pathSeparator).filter { it.isNotEmpty() }

        // 1. Setup
        run { }

        // 2. Test
        run {
            repositories.map { source ->
                async(Dispatchers.IO) {
                    TestRepository().use { copy ->
                        copy.git("clone", "--quiet", "--shared", "--no-checkout", source, ".")

                        val repository = assertNotNull(Repository.open(copy.path))
                        val end = TimeSource.Monotonic.markNow() + 30.seconds
                        val commits = copy.git("log", "--no-merges", "--min-parents=1", "--max-count=300", "--format=%H").lines()
                            .filter { it.isNotEmpty() }
                        var commitCount = 0
                        var hunkCount = 0

                        suspend fun moveAll(isUndo: Boolean) {
                            val set = if (isUndo) ChangeSet.Staged else ChangeSet.Unstaged

                            while (true) {
                                val tree = repository.read().workingTree
                                val file = (if (isUndo) tree.staged else tree.unstaged).firstOrNull() ?: return
                                val diff = repository.readDiff(file, set)

                                if (diff.hunks.isEmpty() || diff.isCut || file.status == FileStatus.Renamed) {
                                    if (isUndo) repository.staging.unstage(listOf(file)) else repository.staging.stage(listOf(file))
                                } else {
                                    val pick = Pick.of(diff.hunks.last())

                                    if (isUndo) repository.staging.unstage(file, diff, pick, false)
                                    else repository.staging.stage(file, diff, pick, false)
                                    hunkCount++
                                }
                            }
                        }

                        for (commit in commits) {
                            if (end.hasPassedNow()) break
                            if (copy.git("diff-tree", "-r", "--name-only", "--no-commit-id", commit).lines().size > 12) continue

                            copy.git("checkout", "--quiet", "--force", "--detach", commit)
                            copy.git("reset", "--quiet", "--mixed", "$commit^")

                            // Without this, a file its own settings would convert differently now can never look unchanged.
                            if (copy.git("rev-parse", "$commit^{tree}") != copy.treeOfEverything()) continue

                            moveAll(isUndo = false)
                            if (copy.git("write-tree") != copy.git("rev-parse", "$commit^{tree}")) problems += "$commit staged"
                            moveAll(isUndo = true)
                            if (copy.git("write-tree") != copy.git("rev-parse", "$commit^^{tree}")) problems += "$commit unstaged"
                            commitCount++
                        }

                        println("Rebuilt $commitCount commits from $hunkCount hunks")
                    }
                }
            }.awaitAll()
        }

        // 3. Assert
        run {
            assertEquals(emptyList(), problems)
        }
    }

    /** What Git would commit if everything was staged by Git itself, leaving nothing staged afterwards. */
    private fun TestRepository.treeOfEverything(): String {
        git("add", "--all", "--force")

        return git("write-tree").also { git("reset", "--quiet", "--mixed") }
    }
}
