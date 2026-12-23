package legit.core.git

import kotlinx.coroutines.test.runTest
import kotlin.io.path.createDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OperationsTest {
    private val test = TestRepository()

    @AfterTest
    fun tearDown() = test.close()

    private suspend fun open() = assertNotNull(Repository.open(test.path))

    private suspend fun Repository.ref(name: String) = read().refs.single { it.name == name }

    private suspend fun Repository.find(hash: String) = read().commits.single { it.hash == hash }

    private fun text(file: String) = test.path.resolve(file).readText()

    private fun status() = test.git("status", "--porcelain")

    /** The same line changed on main and on other, with something else on other that fits. */
    private fun clash() {
        test.init().write("a.txt", "1\n2\n3\n4\n5\n").write("b.txt", "1\n").commit("First")
        test.git("switch", "--create", "other")
        test.write("a.txt", "1\n2\nother\nmore\n4\n5\n").write("b.txt", "other\n").commit("Other")
        test.git("switch", "main")
        test.write("a.txt", "1\n2\nmain\n4\n5\n").commit("Main")
    }

    @Test
    fun mergeWithConflicts() = runTest {
        val hasConflicts: Boolean
        val during: Snapshot
        val file: ConflictFile
        val early: Throwable?
        val resolved: Snapshot
        val after: Snapshot

        // 1. Setup
        run {
            clash()
        }

        // 2. Test
        run {
            val repository = open()

            hasConflicts = repository.operations.merge(repository.ref("other"))
            during = repository.read()
            file = repository.conflicts.read("a.txt")
            early = runCatching { repository.operations.finish() }.exceptionOrNull()
            repository.conflicts.resolve(file, listOf("1\n", "2\n", "main\n", "other\n", "4\n", "5\n"))
            resolved = repository.read()
            repository.operations.finish()
            after = repository.read()
        }

        // 3. Assert
        run {
            assertTrue(hasConflicts)
            assertEquals(Operation(OperationKind.Merge, "main", "main", "other", commit = test.git("rev-parse", "other")), during.operation)
            assertEquals(listOf("a.txt"), during.workingTree.unstaged.map { it.path })
            assertEquals(
                listOf(
                    Part.Same(listOf("1\n", "2\n")),
                    Part.Clash(listOf("main\n"), listOf("other\n", "more\n")),
                    Part.Same(listOf("4\n", "5\n")),
                ),
                file.parts,
            )
            assertFalse(file.isEditedElsewhere)
            assertIs<RefusedException>(early)
            assertEquals(listOf("a.txt"), resolved.resolved)
            assertNotNull(resolved.operation)
            assertNull(after.operation)
            assertTrue(after.resolved.isEmpty())
            assertEquals("Merge branch 'other'", after.commits.first().subject)
            assertEquals("", after.commits.first().body)
            assertEquals(2, after.commits.first().parents.size)
            assertEquals("1\n2\nmain\nother\n4\n5\n", text("a.txt"))
        }
    }

    @Test
    fun abortPutsEverythingBack() = runTest {
        val states = ArrayList<List<String>>()

        // 1. Setup
        run {
            clash()
            test.git("branch", "third", "other")
        }

        // 2. Test
        run {
            val repository = open()
            fun state() = listOf(test.git("rev-parse", "HEAD"), test.git("branch", "--show-current"), status(), text("a.txt"))

            states += state()
            repository.operations.merge(repository.ref("other"))
            repository.operations.abort()
            states += state()
            repository.operations.rebase(repository.ref("other"))
            repository.operations.abort()
            states += state()
            repository.operations.cherryPick(repository.find(test.git("rev-parse", "other")))
            repository.operations.abort()
            states += state()
        }

        // 3. Assert
        run {
            assertEquals(1, states.distinct().size, "$states")
        }
    }

    @Test
    fun rebaseStopsMoreThanOnce() = runTest {
        val operations = ArrayList<Operation?>()
        val stops = ArrayList<Boolean>()
        val main: String
        val log: String

        // 1. Setup
        run {
            clash()
            main = test.git("rev-parse", "HEAD")
            test.write("a.txt", "1\n2\nmain again\n4\n5\n").commit("Main again")
            test.write("c.txt", "fine\n").commit("Fits")
        }

        // 2. Test
        run {
            val repository = open()

            stops += repository.operations.rebase(repository.ref("other"))
            operations += repository.read().operation
            repository.conflicts.resolve("a.txt", Side.Theirs)
            stops += repository.operations.finish()
            operations += repository.read().operation

            // Taking the branch's own side again leaves nothing of the second commit, so it's left out.
            if (repository.read().operation != null) {
                repository.conflicts.read("a.txt").let { repository.conflicts.resolve(it.path, Side.Ours) }
                stops += repository.operations.finish()
                operations += repository.read().operation
            }
            log = test.git("log", "--format=%s", "main")
        }

        // 3. Assert
        run {
            assertEquals(Operation(OperationKind.Rebase, "main", "other", "Main", 1, 3, commit = main), operations.first())
            assertNull(operations.last())
            assertFalse(stops.last())
            assertEquals("main", test.git("branch", "--show-current"))
            assertEquals("Fits", log.lines().first())
            assertEquals("", status())
        }
    }

    @Test
    fun cherryPickAndRevert() = runTest {
        val texts = ArrayList<String>()
        val conflict: Operation?
        val again: Throwable?
        val log: String

        // 1. Setup
        run {
            clash()
            test.git("switch", "other")
            test.write("c.txt", "extra\n").commit("Extra")
            test.git("switch", "main")
        }

        // 2. Test
        run {
            val repository = open()
            val extra = repository.find(test.git("rev-parse", "other"))

            repository.operations.cherryPick(extra)
            texts += text("c.txt")
            // It's already here, so there's nothing to pick.
            again = runCatching { repository.operations.cherryPick(extra) }.exceptionOrNull()
            repository.operations.revert(repository.find(test.git("rev-parse", "HEAD")))
            texts += "${test.path.resolve("c.txt").exists()}"
            repository.operations.cherryPick(repository.find(test.git("rev-parse", "other~1")))
            conflict = repository.read().operation
            repository.conflicts.resolve("a.txt", Side.Theirs)
            repository.operations.finish()
            log = test.git("log", "--format=%s", "-4")
        }

        // 3. Assert
        run {
            assertEquals(listOf("extra\n", "false"), texts)
            assertIs<RefusedException>(again)
            assertEquals(Operation(OperationKind.CherryPick, "main", "main", "Other", commit = test.git("rev-parse", "other~1")), conflict)
            assertEquals("Other\nRevert \"Extra\"\nExtra\nMain", log)
            assertEquals("", status())
        }
    }

    @Test
    fun cherryPickAndRevertMerge() = runTest {
        val picked: String
        val reverted: Boolean

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").commit("First")
            test.git("branch", "elsewhere")
            test.git("switch", "--create", "other")
            test.write("b.txt", "other\n").commit("Other")
            test.git("switch", "main")
            test.write("c.txt", "main\n").commit("Main")
            test.git("merge", "--no-ff", "other")
            test.git("switch", "elsewhere")
        }

        // 2. Test
        run {
            val repository = open()

            repository.operations.cherryPick(repository.find(test.git("rev-parse", "main")))
            picked = text("b.txt") + test.path.resolve("c.txt").exists()
            test.git("switch", "main")
            repository.operations.revert(repository.find(test.git("rev-parse", "main")))
            reverted = !test.path.resolve("b.txt").exists() && test.path.resolve("c.txt").exists()
        }

        // 3. Assert
        run {
            assertEquals("other\nfalse", picked)
            assertTrue(reverted)
        }
    }

    @Test
    fun conflictsOfEveryKind() = runTest {
        val files: Map<String, ConflictFile>
        val status: String

        // 1. Setup
        run {
            test.init().write("deleted.txt", "1\n").write("kept.txt", "1\n").write("binary.bin", "1\u0000").commit("First")
            test.git("switch", "--create", "other")
            test.git("rm", "deleted.txt")
            test.write("kept.txt", "other\n").write("binary.bin", "2\u0000").write("both é.txt", "same\nother").commit("Other")
            test.git("switch", "main")
            test.git("rm", "kept.txt")
            test.write("deleted.txt", "main\n").write("binary.bin", "3\u0000").write("both é.txt", "same\nmain\n").commit("Main")
        }

        // 2. Test
        run {
            val repository = open()

            repository.operations.merge(repository.ref("other"))
            files = repository.read().workingTree.unstaged.associate { it.path to repository.conflicts.read(it.path) }
            repository.conflicts.resolve("deleted.txt", Side.Theirs)
            repository.conflicts.resolve("kept.txt", Side.Theirs)
            repository.conflicts.resolve("binary.bin", Side.Theirs)
            files.getValue("both é.txt").let { repository.conflicts.resolve(it, listOf("same\n", "main\n", "other")) }
            repository.operations.finish()
            status = status()
        }

        // 3. Assert
        run {
            assertEquals(setOf("binary.bin", "both é.txt", "deleted.txt", "kept.txt"), files.keys)
            assertEquals(
                listOf(true to true, true to true, true to false, false to true),
                files.values.map { it.hasOurs to it.hasTheirs },
            )
            assertEquals(listOf("both é.txt"), files.values.filter { it.parts != null }.map { it.path })
            // The side without a new line at its end still doesn't have one.
            assertEquals(Part.Clash(listOf("main\n"), listOf("other")), files.getValue("both é.txt").parts?.last())
            assertFalse(test.path.resolve("deleted.txt").exists())
            assertEquals("other\n", text("kept.txt"))
            assertEquals("2\u0000", text("binary.bin"))
            assertEquals("same\nmain\nother", text("both é.txt"))
            assertEquals("", status)
        }
    }

    /** Taking one side everywhere has to give exactly what Git itself does when told to prefer that side. */
    @Test
    fun matchesGit() = runTest {
        val expected: List<List<String>>
        val actual: List<List<String>>
        val clashes: Int
        val files = (1..60).map { "$it.txt" }
        val random = Random(7)

        // 1. Setup
        run {
            fun change(text: List<String>) = text.flatMap { line ->
                when (random.nextInt(8)) {
                    0 -> emptyList()
                    1 -> listOf("changed ${random.nextInt(3)}")
                    2 -> listOf(line, "added ${random.nextInt(3)}")
                    else -> listOf(line)
                }
            }
            fun join(lines: List<String>) = lines.joinToString("\n") + if (random.nextBoolean()) "\n" else ""

            val base = files.map { List(random.nextInt(1, 12)) { "line ${random.nextInt(4)}" } }

            fun write(folder: String, texts: List<List<String>>) =
                files.zip(texts) { file, text -> test.write("$folder$file", join(text)) }

            test.init()
            write("", base)
            test.commit("First")
            test.git("switch", "--create", "other")
            write("", base.map { change(it) })
            test.commit("Other")
            test.git("switch", "main")
            write("", base.map { change(it) })
            test.commit("Main")
        }

        // 2. Test
        run {
            val repository = open()

            repository.operations.merge(repository.ref("other"))

            val conflicts = repository.conflicts.readPaths().map { repository.conflicts.read(it) }

            clashes = conflicts.size
            actual = conflicts.map { file ->
                Side.entries.map { side ->
                    val lines = file.parts!!.flatMap {
                        when (it) {
                            is Part.Same -> it.lines
                            is Part.Clash -> if (side == Side.Ours) it.ours else it.theirs
                        }
                    }

                    repository.conflicts.resolve(file, lines)
                    text(file.path)
                }
            }
            expected = conflicts.map { file ->
                val sides = listOf("main", "main~1", "other").mapIndexed { index, commit ->
                    test.path.resolve(".git/side$index").also {
                        it.writeBytes(
                            ProcessBuilder("git", "show", "$commit:${file.path}").directory(test.path.toFile()).start()
                                .inputStream.readBytes(),
                        )
                    }.toString()
                }

                listOf("--ours", "--theirs").map { side ->
                    ProcessBuilder(listOf("git", "merge-file", "-p", "--diff-algorithm=histogram", side) + sides).directory(test.path.toFile()).start()
                        .inputStream.readBytes().decodeToString()
                }
            }
        }

        // 3. Assert
        run {
            assertTrue(clashes > 20, "$clashes")
            assertEquals(expected, actual)
        }
    }

    @Test
    fun keepsLineEndingsAndOldEncodings() = runTest {
        val file: ConflictFile
        val expected = "caf\u00e9\r\nmine\r\ntheirs\r\n".toByteArray(Charsets.ISO_8859_1)
        val saved: ByteArray

        // 1. Setup
        run {
            fun write(text: String) =
                test.path.resolve("a.txt").toFile().writeBytes(text.toByteArray(Charsets.ISO_8859_1))

            test.init()
            write("caf\u00e9\r\n1\r\n")
            test.commit("First")
            test.git("switch", "--create", "other")
            write("caf\u00e9\r\ntheirs\r\n")
            test.commit("Other")
            test.git("switch", "main")
            write("caf\u00e9\r\nmine\r\n")
            test.commit("Main")
        }

        // 2. Test
        run {
            val repository = open()

            repository.operations.merge(repository.ref("other"))
            file = repository.conflicts.read("a.txt")
            repository.conflicts.resolve(file, listOf("caf\u00e9\r\n", "mine\r\n", "theirs\r\n"))
            saved = test.path.resolve("a.txt").toFile().readBytes()
        }

        // 3. Assert
        run {
            assertEquals(Part.Same(listOf("caf\u00e9\r\n")), file.parts?.first())
            assertContentEquals(expected, saved)
        }
    }

    @Test
    fun resolvedElsewhere() = runTest {
        val file: ConflictFile
        val after: Snapshot

        // 1. Setup
        run {
            clash()
        }

        // 2. Test
        run {
            val repository = open()

            repository.operations.merge(repository.ref("other"))
            test.write("a.txt", "by hand\n")
            file = repository.conflicts.read("a.txt")
            repository.conflicts.resolveAsIs("a.txt")
            after = repository.read()
        }

        // 3. Assert
        run {
            assertTrue(file.isEditedElsewhere)
            assertEquals(listOf("a.txt"), after.resolved)
            assertEquals("by hand", test.git("show", ":a.txt"))
        }
    }

    @Test
    fun stashAndBringBack() = runTest {
        val away: String
        val stash: Commit
        val applied: String
        val counts = ArrayList<Int>()
        val nothing: String?

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").commit("First")
            test.write("a.txt", "2\n").write("new.txt", "new\n").git("add", "a.txt")
        }

        // 2. Test
        run {
            val repository = open()

            repository.stashes.push("Trying something")
            away = status()
            nothing = repository.stashes.push("")
            stash = repository.read().commits.single { it.isStash }
            repository.stashes.apply(stash.hash, isPop = false)
            applied = status()
            counts += repository.read().commits.count { it.isStash }
            repository.staging.discardAll(repository.readWorkingTree())
            repository.stashes.apply(stash.hash, isPop = true)
            counts += repository.read().commits.count { it.isStash }
        }

        // 3. Assert
        run {
            assertEquals("", away)
            assertNull(nothing)
            assertEquals("main" to "On main: Trying something", stash.stashedOn to stash.subject)
            assertEquals("M  a.txt\n?? new.txt", applied)
            assertEquals(applied, status())
            assertEquals(listOf(1, 0), counts)
        }
    }

    @Test
    fun stashThatConflicts() = runTest {
        val refused: Throwable?
        val stash: String
        val during: Operation?
        val aborted: Pair<String, Int>
        val finished: Pair<String, Int>
        val hasLeftovers: Boolean

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").write("b.txt", "1\n").commit("First")
            test.write("a.txt", "stashed\n").write("new.txt", "new\n")
        }

        // 2. Test
        run {
            val repository = open()
            fun stashes() = test.git("stash", "list").lines().count { it.isNotEmpty() }

            repository.stashes.push("Mine")
            test.write("a.txt", "newer\n").commit("Newer")

            stash = test.git("rev-parse", "stash@{0}")
            test.write("b.txt", "unfinished\n")
            refused = runCatching { repository.stashes.apply(stash, isPop = true) }.exceptionOrNull()
            test.git("checkout", "b.txt")
            repository.stashes.apply(stash, isPop = true)
            during = repository.read().operation
            repository.operations.abort()
            aborted = status() to stashes()
            repository.stashes.apply(stash, isPop = true)
            repository.conflicts.resolve("a.txt", Side.Theirs)
            repository.operations.finish()
            finished = status() to stashes()
            hasLeftovers = repository.read().operation != null
        }

        // 3. Assert
        run {
            assertEquals(listOf("a.txt"), assertIs<RefusedException>(refused).files)
            assertEquals(Operation(OperationKind.Stash, "main", "main", "Stashed changes", commit = stash), during)
            assertEquals("" to 1, aborted)
            assertEquals("M  a.txt\n?? new.txt" to 0, finished)
            assertEquals("stashed\n", text("a.txt"))
            assertFalse(hasLeftovers)
        }
    }

    @Test
    fun discard() = runTest {
        val some: String
        val all: String

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").write("gone.txt", "1\n").write("moved.txt", "1\n2\n3\n").commit("First")
            test.write("a.txt", "staged\n").git("add", "a.txt")
            test.write("a.txt", "not staged\n").write("folder/deep/new.txt", "new\n").write("keep.txt", "keep\n")
            test.write("told.txt", "told\n").git("add", "--intent-to-add", "told.txt")
            test.path.resolve("gone.txt").toFile().delete()
        }

        // 2. Test
        run {
            val repository = open()
            val files = repository.readWorkingTree().unstaged

            repository.staging.discard(files.filter { it.path != "keep.txt" })
            some = status() + text("a.txt") + test.path.resolve("folder").exists() + test.path.resolve("told.txt").exists()
            test.write("added.txt", "1\n").git("add", "added.txt")
            repository.staging.discardAll(repository.readWorkingTree())
            all = status() + text("a.txt") + test.path.resolve("added.txt").exists()
        }

        // 3. Assert
        run {
            assertEquals("M  a.txt\n?? keep.txtstaged\nfalsefalse", some)
            assertEquals("1\nfalse", all)
        }
    }

    @Test
    fun tagsAndReset() = runTest {
        val first: String
        val tags: String
        val count: Int
        val kept: String
        val lost: String

        // 1. Setup
        run {
            first = test.init().write("a.txt", "1\n").commit("First")
            test.write("a.txt", "2\n").commit("Second")
        }

        // 2. Test
        run {
            val repository = open()
            val commit = repository.find(first)

            repository.history.createTag("v1", commit, "")
            repository.history.createTag("v2", commit, "With a note")
            repository.history.createTag("v3", commit, "")
            repository.history.deleteTag("v3")
            tags = test.git("for-each-ref", "--format=%(refname:short) %(objecttype)", "refs/tags")
            count = repository.history.countSince(commit)
            repository.history.reset(commit, isDiscarding = false)
            kept = test.git("rev-parse", "HEAD") + status()
            repository.history.reset(commit, isDiscarding = true)
            lost = status()
        }

        // 3. Assert
        run {
            assertEquals("v1 commit\nv2 tag", tags)
            assertEquals(1, count)
            assertEquals("${first}M a.txt", kept)
            assertEquals("", lost)
        }
    }

    /** Files of every kind that stops a merge without a line of them clashing. */
    @Test
    fun conflictsWithNothingThatClashes() = runTest {
        val files: List<ConflictFile>
        val clashing: ConflictFile
        val edited: ConflictFile

        // 1. Setup
        run {
            test.init().write(".gitattributes", "*.lock -merge\n").write("a.lock", "1\n2\n3\n4\n5\n").write("b.lock", "1\n")
            test.commit("First")
            test.git("switch", "--create", "other")
            test.write("b.lock", "other\n")
            test.write("a.lock", "other\n2\n3\n4\n5\n").write("run.sh", "same\n").git("add", "run.sh")
            test.git("update-index", "--chmod=+x", "run.sh")
            test.git("commit", "--all", "--message", "Other")
            test.git("reset", "--hard")
            test.git("switch", "main")
            test.write("a.lock", "1\n2\n3\n4\nmain\n").write("b.lock", "main\n").write("run.sh", "same\n").commit("Main")
        }

        // 2. Test
        run {
            val repository = open()

            repository.operations.merge(repository.ref("other"))
            files = repository.conflicts.readPaths().filter { it != "b.lock" }.map { repository.conflicts.read(it) }
            repository.conflicts.resolve("a.lock", Side.Theirs)
            // The lines of this one do clash, but Git leaves it without any markers all the same.
            clashing = repository.conflicts.read("b.lock")
            test.write("b.lock", "by hand\n")
            edited = repository.conflicts.read("b.lock")
            repository.conflicts.resolveAsIs("b.lock")
            if ("run.sh" in files.map { it.path }) repository.conflicts.resolve("run.sh", Side.Ours)
            repository.operations.finish()
        }

        // 3. Assert
        run {
            assertTrue("a.lock" in files.map { it.path })
            assertTrue(files.all { it.parts == null && !it.isEditedElsewhere }, "$files")
            assertNotNull(clashing.parts)
            assertFalse(clashing.isEditedElsewhere)
            assertTrue(edited.isEditedElsewhere)
            assertEquals("other\n2\n3\n4\n5\n", text("a.lock"))
            assertEquals("", status())
        }
    }

    /** Older versions of Git don't always keep this, so it's worked out from the markers. */
    private fun forgetHowGitLeftThem() = test.path.resolve(".git/AUTO_MERGE").toFile().delete()

    /** Files that Git writes in ways that can't be told from what's in them. */
    @Test
    fun onlySaysAFileWasChangedWhenItWas() = runTest {
        val example = "<<<<<<< HEAD\nx\n=======\ny\n>>>>>>> other\n"
        val files: List<ConflictFile>
        val edited: List<ConflictFile>
        val resolved: ConflictFile

        fun wide(text: String) = text.replace("\n", "\r\n").toByteArray(Charsets.UTF_16LE)

        // 1. Setup
        run {
            val attributes = "*.rc text working-tree-encoding=UTF-16LE eol=crlf\n*.id ident\n*.md conflict-marker-size=32\n*.lock -merge\n"

            fun write(line: String) {
                test.write("a.id", "\$Id$\n$line\n").write("a.md", "$example$line\n").write("a.txt", "$example$line\n")
                test.write("a.lock", "$line\n").write("quote.txt", if (line == "other") ">>>>>>> $line\n" else "$line\n")
                test.path.resolve("a.rc").writeBytes(wide("1\n$line\n3\n"))
                test.path.resolve("ends.txt").writeBytes("1\n$line\n3\n".replace("\n", if (line == "other") "\r\n" else "\n").toByteArray())
            }

            test.init().git("config", "core.autocrlf", "false")
            test.write(".gitattributes", attributes)
            write("1")
            test.commit("First")
            test.git("switch", "--create", "other")
            write("other")
            test.commit("Other")
            test.git("switch", "main")
            write("main")
            test.commit("Main")
            test.git("config", "core.autocrlf", "true")
        }

        // 2. Test
        run {
            val repository = open()

            repository.operations.merge(repository.ref("other"))
            files = repository.conflicts.readPaths().map { repository.conflicts.read(it) }
            for (name in listOf("a.id", "a.md", "a.txt", "a.lock", "quote.txt", "ends.txt")) test.write(name, text(name) + "more\n")
            test.path.resolve("a.rc").let { it.writeBytes(it.readBytes() + wide("more\n")) }
            edited = repository.conflicts.readPaths().map { repository.conflicts.read(it) }
            repository.conflicts.resolve("a.rc", Side.Theirs)
            resolved = repository.conflicts.read("a.rc")
        }

        // 3. Assert
        run {
            assertEquals(listOf("a.id", "a.lock", "a.md", "a.rc", "a.txt", "ends.txt", "quote.txt"), files.map { it.path })
            assertEquals(emptyList(), files.filter { it.isEditedElsewhere }.map { it.path })
            assertEquals(emptyList(), edited.filter { !it.isEditedElsewhere }.map { it.path })
            assertEquals(listOf("a.lock"), files.filter { !it.hasMarkers }.map { it.path })
            assertFalse(resolved.isEditedElsewhere)
        }
    }

    /** Git cleans up its own note of how it left the files after two weeks, or when it's told to. */
    @Test
    fun showsConflictsFromLongAgo() = runTest {
        val file: ConflictFile
        val hasProgress: Boolean
        val edited: ConflictFile

        // 1. Setup
        run { clash() }

        // 2. Test
        run {
            val repository = open()

            repository.operations.merge(repository.ref("other"))
            test.git("gc", "--quiet", "--prune=now")
            file = repository.conflicts.read("a.txt")
            hasProgress = repository.operations.hasProgress()
            test.write("a.txt", text("a.txt") + "more\n")
            edited = repository.conflicts.read("a.txt")
            repository.operations.abort()
        }

        // 3. Assert
        run {
            assertFalse(file.isEditedElsewhere)
            // There's no telling who staged the file that fitted any more.
            assertTrue(hasProgress)
            assertTrue(edited.isEditedElsewhere)
            assertEquals("", status())
        }
    }

    /** Starting a conflict again gives the sides other names in the markers, but there's nothing of the user's in the file. */
    @Test
    fun aConflictStartedAgainIsntAnEdit() = runTest {
        val isEdited = ArrayList<Boolean>()

        // 1. Setup
        run { clash() }

        // 2. Test
        run {
            val repository = open()

            repository.operations.merge(repository.ref("other"))
            for (style in listOf("merge", "diff3")) {
                test.git("checkout", "--conflict=$style", "--", "a.txt")
                isEdited += repository.conflicts.read("a.txt").isEditedElsewhere
            }
            // What they both started from is in there now, and can be changed as well.
            for (edited in listOf("0\n" + text("a.txt"), text("a.txt").replace("\n3\n", "\nboth\n"))) {
                test.write("a.txt", edited)
                isEdited += repository.conflicts.read("a.txt").isEditedElsewhere
            }
        }

        // 3. Assert
        run { assertEquals(listOf(false, false, true, true), isEdited) }
    }

    @Test
    fun noticesTheEndOfAFileBeingResolved() = runTest {
        val isEdited = ArrayList<Boolean>()

        // 1. Setup
        run {
            test.init().write("a.txt", "1\nold\n").commit("First")
            test.git("switch", "--create", "other")
            test.write("a.txt", "1\nnew").commit("Other")
            test.git("switch", "main")
            test.write("a.txt", "1\nnew\n").commit("Main")
        }

        // 2. Test
        run {
            val repository = open()

            repository.operations.merge(repository.ref("other"))
            isEdited += repository.conflicts.read("a.txt").isEditedElsewhere
            for (text in listOf("1\nnew\n", "1\nnew")) {
                test.write("a.txt", text)
                isEdited += repository.conflicts.read("a.txt").isEditedElsewhere
            }
        }

        // 3. Assert
        run { assertEquals(listOf(false, true, true), isEdited) }
    }

    /** Without links, which is usual on Windows, Git has a small file with where a link goes in its place. */
    @Test
    fun aLinkStaysALinkWithoutLinks() = runTest {
        val before: ConflictFile
        val edited: ConflictFile

        // 1. Setup
        run {
            fun point(to: String) {
                val link = test.path.resolve("link")

                if (link.toFile().exists() || java.nio.file.Files.isSymbolicLink(link)) link.deleteExisting()
                link.createSymbolicLinkPointingTo(java.nio.file.Path.of(to))
                test.commit(to)
            }

            test.init()
            point("first")
            test.git("switch", "--create", "other")
            point("theirs")
            test.git("switch", "main")
            point("ours")
            test.git("config", "core.symlinks", "false")
            test.path.resolve("link").deleteExisting()
            test.git("reset", "--hard")
        }

        // 2. Test
        run {
            val repository = open()

            repository.operations.merge(repository.ref("other"))
            before = repository.conflicts.read("link")
            test.write("link", "third")
            edited = repository.conflicts.read("link")
            repository.conflicts.resolveAsIs("link")
        }

        // 3. Assert
        run {
            assertFalse(before.isEditedElsewhere)
            assertTrue(edited.isEditedElsewhere)
            assertEquals("120000", test.git("ls-files", "--stage", "link").substringBefore(' '))
            assertEquals("third", test.staged("link")?.decodeToString())
        }
    }

    /** Resolving one of these only chooses a commit. What's in its folder stays as it was. */
    @Test
    fun takingASideOfARepositoryInsideThisOne() = runTest {
        val before: ConflictFile
        val after: ConflictFile
        val staged: String

        // 1. Setup
        run {
            fun point(at: String) {
                test.git("update-index", "--add", "--cacheinfo", "160000,$at,lib")
                test.git("commit", "--message", at)
            }

            TestRepository(test.path.resolve("lib").createDirectories()).init().commit("Inner")
            test.init().git("commit", "--allow-empty", "--message", "First")
            test.git("switch", "--create", "other")
            point("1".repeat(40))
            test.git("switch", "main")
            point("2".repeat(40))
        }

        // 2. Test
        run {
            val repository = open()

            repository.operations.merge(repository.ref("other"))
            before = repository.conflicts.read("lib")
            repository.conflicts.resolve("lib", Side.Theirs)
            after = repository.conflicts.read("lib")
            // What's in the folder isn't what it was resolved to.
            repository.conflicts.resolveAsIs("lib")
            staged = test.git("ls-files", "--stage", "lib")
        }

        // 3. Assert
        run {
            assertFalse(before.isEditedElsewhere)
            assertFalse(after.isEditedElsewhere)
            assertEquals("160000 ${"1".repeat(40)} 0\tlib", staged)
        }
    }

    /** Every file Git has just left with conflicts has to look untouched, however it's set to write them. */
    @Test
    fun noticesEditsWithTheMarkersStillThere() = runTest {
        val untouched = ArrayList<Boolean>()
        val markers = ArrayList<Boolean>()
        val edits = ArrayList<Boolean>()
        val unchanged: Boolean
        val changed: Boolean
        val afterResolving: Boolean
        val afterChanging: Boolean

        // 1. Setup
        run {
            test.init().write("a.txt", (1..12).joinToString("\n")).write("b.txt", "=======\n1\n").commit("First")
            test.git("switch", "--create", "other")
            test.write("a.txt", (1..12).joinToString("\n") { if (it in listOf(2, 12)) "other $it" else "$it" })
            test.write("b.txt", "=======\nother\n=======\n").commit("Other")
            test.git("switch", "main")
            test.write("a.txt", (1..12).joinToString("\n") { if (it in listOf(2, 12)) "main $it" else "$it" })
            test.write("b.txt", "=======\nmain\n=======\nmore\n").commit("Main")
        }

        // 2. Test
        run {
            val repository = open()

            for (style in listOf("merge", "diff3", "zdiff3")) {
                test.git("config", "merge.conflictStyle", style)
                repository.operations.merge(repository.ref("other"))
                repeat(2) {
                    listOf("a.txt", "b.txt").map { repository.conflicts.read(it) }.forEach { file ->
                        untouched += file.isEditedElsewhere
                        markers += file.hasMarkers
                    }
                    forgetHowGitLeftThem()
                }
                repository.operations.abort()
            }

            repository.operations.merge(repository.ref("other"))

            val file = repository.conflicts.read("a.txt")
            val left = text("a.txt")

            unchanged = repository.conflicts.isUnchanged(file)
            repeat(2) {
                for (edit in listOf(left.replace("\n5\n", "\nfive\n"), "0\n$left", left.replace("other 2\n", "both 2\n"), left + "\n13")) {
                    test.write("a.txt", edit)
                    edits += repository.conflicts.read("a.txt").isEditedElsewhere
                }
                forgetHowGitLeftThem()
            }
            changed = !repository.conflicts.isUnchanged(file)
            repository.conflicts.resolve(file, listOf("resolved\n"))
            afterResolving = repository.conflicts.read("a.txt").isEditedElsewhere
            test.write("a.txt", "changed\n")
            afterChanging = repository.conflicts.read("a.txt").isEditedElsewhere
        }

        // 3. Assert
        run {
            assertEquals(List(12) { false }, untouched)
            assertEquals(List(12) { true }, markers)
            assertEquals(List(8) { true }, edits)
            assertTrue(unchanged)
            assertTrue(changed)
            assertFalse(afterResolving)
            assertTrue(afterChanging)
        }
    }

    /** A rebase that stops to let a commit be changed has nothing staged, which isn't the same as nothing left of it. */
    @Test
    fun continuingARebaseKeepsUnstagedChanges() = runTest {
        val refused: Throwable?
        val kept: String
        val log: String

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").commit("First")
            test.write("b.txt", "2\n").commit("Second")
            test.write("c.txt", "3\n").commit("Third")
            test.git("-c", "sequence.editor=sed -i 1s/^pick/edit/", "rebase", "--interactive", "HEAD~2")
            test.write("b.txt", "changed\n")
        }

        // 2. Test
        run {
            val repository = open()

            refused = runCatching { repository.operations.finish() }.exceptionOrNull()
            kept = text("b.txt")
            test.git("checkout", "b.txt")
            repository.operations.finish()
            log = test.git("log", "--format=%s")
        }

        // 3. Assert
        run {
            assertEquals(listOf("b.txt"), assertIs<RefusedException>(refused).files)
            assertEquals("changed\n", kept)
            assertEquals("Third\nSecond\nFirst", log)
            assertEquals("main", test.git("branch", "--show-current"))
        }
    }

    /** Git's older way of rebasing can't get past a commit that came to nothing by itself. */
    @Test
    fun rebaseLeavesOutACommitThatComesToNothing() = runTest {
        val logs = ArrayList<String>()

        // 1. Setup
        run {
            clash()
            test.write("c.txt", "fine\n").commit("Fits")
            test.git("branch", "again")
        }

        // 2. Test
        run {
            val repository = open()

            for (backend in listOf("merge", "apply")) {
                test.git("config", "rebase.backend", backend)
                if (backend == "apply") test.git("switch", "again")
                repository.operations.rebase(repository.ref("other"))
                repository.conflicts.resolve("a.txt", Side.Ours)
                repository.operations.finish()
                logs += test.git("log", "--format=%s") + status()
            }
        }

        // 3. Assert
        run {
            assertEquals(List(2) { "Fits\nOther\nFirst" }, logs)
        }
    }

    @Test
    fun keepsMessagesThatLookLikeComments() = runTest {
        val messages = ArrayList<String>()
        val message = "#12 Fix the total\n\n; and this\n# and that\n\nConflicts: none"

        // 1. Setup
        run {
            clash()
            test.git("commit", "--amend", "--cleanup=verbatim", "--message", message)
            test.git("branch", "again")
            test.git("branch", "merged")
            test.git("switch", "other")
        }

        // 2. Test
        run {
            val repository = open()
            fun last() = test.git("log", "-1", "--format=%B")

            repository.operations.cherryPick(repository.find(test.git("rev-parse", "main")))
            repository.conflicts.resolve("a.txt", Side.Theirs)
            repository.operations.finish()
            messages += last()
            test.git("reset", "--hard", "HEAD^")

            test.git("switch", "main")
            repository.operations.rebase(repository.ref("other"))
            repository.conflicts.resolve("a.txt", Side.Theirs)
            repository.operations.finish()
            messages += last()

            // The list of conflicts is cut off below a line of its own when Git is set to do that.
            test.git("switch", "again")
            test.git("config", "commit.cleanup", "scissors")
            repository.operations.rebase(repository.ref("other"))
            repository.conflicts.resolve("a.txt", Side.Theirs)
            repository.operations.finish()
            messages += last()

            test.git("switch", "merged")
            repository.operations.merge(repository.ref("other"))
            repository.conflicts.resolve("a.txt", Side.Theirs)
            repository.operations.finish()
            messages += last()
        }

        // 3. Assert
        run {
            assertEquals(listOf(message, message, message, "Merge branch 'other' into merged"), messages)
            assertEquals("", status())
        }
    }

    /** Git writes comments of its own in the next message as it carries on, with whichever mark it's been told to use. */
    @Test
    fun keepsMessagesOfEveryCommitInARebase() = runTest {
        val next: String
        val log: String

        // 1. Setup
        run {
            clash()
            test.git("config", "user.name", "Somebody else")
            test.git("commit", "--amend", "--cleanup=verbatim", "--author=O'Brien <o@example.com>", "--message", "#12 First\n\n#13 body")
            test.write("a.txt", "1\n2\nmain again\n4\n5\n").commit("Second")
        }

        // 2. Test
        run {
            val repository = open()

            repository.operations.rebase(repository.ref("other"))
            test.write("a.txt", "1\n2\nboth\n4\n5\n").git("add", "a.txt")
            repository.operations.finish()
            next = test.path.resolve(".git/MERGE_MSG").readText()
            repository.conflicts.resolve("a.txt", Side.Theirs)
            repository.operations.finish()
            log = test.git("log", "-2", "--format=%an: %B")
        }

        // 3. Assert
        run {
            assertEquals("Second\n\n# Conflicts:\n#\ta.txt\n", next)
            assertEquals("Ada: Second\n\nO'Brien: #12 First\n\n#13 body", log)
            assertEquals("", status())
        }
    }

    /** `edit`, `squash` and `fixup` are for rebases started somewhere else, but they can be finished here. */
    @Test
    fun keepsMessagesWhenCommitsAreCombined() = runTest {
        val logs = ArrayList<String>()

        // 1. Setup
        run {
            clash()
            test.git("switch", "--create", "work", "main~1")
            test.write("b.txt", "work\n").git("add", "b.txt")
            test.git("commit", "--cleanup=verbatim", "--message", "#12 First\n\n#13 body")
            test.write("a.txt", "1\n2\nwork\n4\n5\n").git("add", "a.txt")
            test.git("commit", "--cleanup=verbatim", "--message", "Second\n\n#14 more")
        }

        // 2. Test
        run {
            val repository = open()

            for (how in listOf("edit", "squash", "fixup")) {
                val at = if (how == "edit") 1 else 2

                test.git("switch", "--detach", "work")
                runCatching { test.git("-c", "sequence.editor=sed -i ${at}s/^pick/$how/", "rebase", "--interactive", "main") }
                if (how == "edit") {
                    test.write("c.txt", "added\n").git("add", "c.txt")
                    repository.operations.finish()
                }
                repository.conflicts.resolve("a.txt", Side.Theirs)
                repository.operations.finish()
                logs += test.git("log", "--format=%B", "main..").replace("\n\n", "\n")
            }
        }

        // 3. Assert
        run {
            assertEquals(
                listOf(
                    "Second\n#14 more\n#12 First\n#13 body",
                    "#12 First\n#13 body\nSecond\n#14 more",
                    "#12 First\n#13 body",
                ),
                logs.map { it.trim() },
            )
            assertNull(open().read().operation)
        }
    }

    /** Git goes over the message once more, even though there's nothing left to add to it. */
    @Test
    fun keepsMessagesWhenTheLastOfSeveralComesToNothing() = runTest {
        val messages = ArrayList<String>()

        // 1. Setup
        run {
            clash()
            test.git("switch", "--create", "work", "main~1")
            for ((name, message) in listOf("b.txt" to "#12 First\n\n#13 body", "c.txt" to "Second\n\n#14 more", "a.txt" to "#15 Third")) {
                test.write(name, "work\n").git("add", name)
                test.git("commit", "--cleanup=verbatim", "--message", message)
            }
        }

        // 2. Test
        run {
            val repository = open()

            for (how in listOf("squash", "fixup")) {
                test.git("switch", "--detach", "work")
                runCatching { test.git("-c", "sequence.editor=sed -i 2,3s/^pick/$how/", "rebase", "--interactive", "main") }
                repository.conflicts.resolve("a.txt", Side.Ours)
                repository.operations.finish()
                messages += test.git("log", "--format=%B", "main..").replace(Regex("\n+"), "\n")
            }
        }

        // 3. Assert
        run {
            assertEquals(listOf("#12 First\n#13 body\nSecond\n#14 more", "#12 First\n#13 body"), messages)
            assertNull(open().read().operation)
        }
    }

    @Test
    fun leavesOutTheMessageOfACommitThatComesToNothing() = runTest {
        val messages = ArrayList<String>()

        // 1. Setup
        run {
            clash()
            test.git("switch", "--create", "work", "main~1")
            for ((name, message) in listOf(
                "b.txt" to "First\n\n#13 body", "c.txt" to "Second", "a.txt" to "Third\n\n#14 more", "d.txt" to "Fourth",
                "e.txt" to "Fifth",
            )) {
                test.write(name, "work\n").git("add", name)
                test.git("commit", "--cleanup=verbatim", "--message", message)
            }
        }

        // 2. Test
        run {
            val repository = open()

            // The third is the one that conflicts. Git passes over the one that's dropped to find another to combine.
            for (steps in listOf(
                "2s/^pick/fixup/;3s/^pick/fixup -C/;4,5s/^pick/drop/", "2,3s/^pick/squash/;4s/^pick/drop/;5s/^pick/squash/",
            )) {
                test.git("switch", "--detach", "work")
                runCatching { test.git("-c", "sequence.editor=sed -i '$steps'", "rebase", "--interactive", "main") }
                repository.conflicts.resolve("a.txt", Side.Ours)
                repository.operations.finish()
                messages += test.git("log", "--format=%B", "main..").replace(Regex("\n+"), "\n")
            }
        }

        // 3. Assert
        run { assertEquals(listOf("First\n#13 body", "First\nSecond\nFifth"), messages) }
    }

    /** The last byte of an "à" looks like a space when it's read by itself. */
    @Test
    fun messagesSurviveASecondTry() = runTest {
        val failure: Throwable?
        val message: String

        // 1. Setup
        run {
            clash()
            test.git("switch", "other")
            test.git("commit", "--amend", "--cleanup=verbatim", "--message", "#12 Neu\n\nvoilà")
            // Changing your mind about squashing a branch can leave its message behind.
            test.git("switch", "--create", "old", "main~1")
            test.write("c.txt", "old\n").commit("Old work")
            test.git("switch", "main")
            test.git("merge", "--squash", "old")
            test.git("restore", "-SW", ".")
            test.write(".git/hooks/pre-commit", "#!/bin/sh\nrm .git/fail\n")
            test.path.resolve(".git/hooks/pre-commit").toFile().setExecutable(true)
        }

        // 2. Test
        run {
            val repository = open()

            repository.operations.cherryPick(repository.find(test.git("rev-parse", "other")))
            repository.conflicts.resolve("a.txt", Side.Theirs)
            failure = runCatching { repository.operations.finish() }.exceptionOrNull()
            test.write(".git/fail", "")
            repository.operations.finish()
            message = test.git("log", "-1", "--format=%B")
        }

        // 3. Assert
        run {
            assertIs<GitException>(failure)
            assertEquals("#12 Neu\n\nvoilà", message)
        }
    }

    /** A commit made here has to come out as Git would have made it with what the rebase was started with. */
    @Test
    fun keepsToHowARebaseWasStarted() = runTest {
        val commits = HashMap<String, List<String>>()
        var titleAfterEdit = ""

        // 1. Setup
        run {
            clash()
            test.git("commit", "--amend", "--cleanup=verbatim", "--message", "Main\n\n#13 body")
            // It only has to look like a signature.
            test.write(".git/sign.sh", "#!/bin/sh\ncat >/dev/null\nprintf '\\n[GNUPG:] SIG_CREATED \\n' >&2\necho signed\n")
            test.path.resolve(".git/sign.sh").toFile().setExecutable(true)
            test.git("config", "gpg.program", test.path.resolve(".git/sign.sh").toString())
            test.git("config", "gpg.format", "openpgp")
        }

        // 2. Test
        run {
            val repository = open()

            for (option in listOf("--no-gpg-sign", "--gpg-sign", "--committer-date-is-author-date", "--ignore-date")) {
                test.git("switch", "--detach", "main")
                runCatching { test.git("rebase", option, "other") }
                repository.conflicts.resolve("a.txt", Side.Theirs)
                repository.operations.finish()
                commits[option] = test.git("cat-file", "commit", "HEAD").lines()
            }

            test.git("config", "log.showSignature", "true")
            test.git("switch", "--detach", "main")
            test.git("commit", "--amend", "--no-edit", "--gpg-sign", "--cleanup=verbatim")
            test.git("-c", "sequence.editor=sed -i 1s/^pick/edit/", "rebase", "--interactive", "HEAD~1")
            test.write("b.txt", "more\n").git("add", "b.txt")
            repository.operations.finish()
            titleAfterEdit = test.git("log", "-1", "--no-show-signature", "--format=%s")
        }

        // 3. Assert
        run {
            fun date(option: String, who: String) =
                commits.getValue(option).first { it.startsWith("$who ") }.substringAfter("> ").substringBefore(' ').toLong()
            val written = test.git("log", "-1", "--no-show-signature", "--format=%at", "main").toLong()

            assertTrue(commits.values.all { "#13 body" in it }, "$commits")
            assertEquals(listOf("--gpg-sign"), commits.filterValues { lines -> lines.any { it.startsWith("gpgsig") } }.keys.toList())
            assertEquals(written, date("--gpg-sign", "author"))
            assertTrue(date("--gpg-sign", "committer") > written)
            assertEquals(written, date("--committer-date-is-author-date", "committer"))
            assertTrue(date("--ignore-date", "author") > written)
            assertEquals("Main", titleAfterEdit)
        }
    }

    /** Git writes down who a commit is by as it was, which isn't always in UTF-8. */
    @Test
    fun keepsMessagesByAnyone() = runTest {
        val commit: String

        // 1. Setup
        run {
            clash()
            test.git("config", "i18n.commitEncoding", "ISO-8859-1")

            val raw = test.git("cat-file", "commit", "main").lines().takeWhile { it.isNotEmpty() }
                .joinToString("\n") { it.replace("author Ada", "author André") } + "\nencoding ISO-8859-1\n\n#12 Café\n\n#13 body\n"

            test.path.resolve(".git/raw").writeBytes(raw.toByteArray(Charsets.ISO_8859_1))
            test.git("reset", "--hard", test.git("hash-object", "-t", "commit", "-w", ".git/raw"))
        }

        // 2. Test
        run {
            val repository = open()

            runCatching { test.git("rebase", "--signoff", "--committer-date-is-author-date", "other") }
            repository.conflicts.resolve("a.txt", Side.Theirs)
            repository.operations.finish()
            commit = test.git("log", "-1", "--encoding=UTF-8", "--format=%an %ct: %B")
        }

        // 3. Assert
        run {
            val date = test.git("log", "-1", "--format=%at", "main")

            assertEquals("André $date: #12 Café\n\n#13 body\n\nSigned-off-by: Ada <ada@example.com>", commit)
        }
    }

    /** Hooks that add something to new messages leave ones like these alone. */
    @Test
    fun hooksKnowAMessageIsntNew() = runTest {
        val message: String

        // 1. Setup
        run {
            clash()
            test.git("switch", "other")
            test.git("commit", "--amend", "--cleanup=verbatim", "--message", "Other\n\n#13 body")
            test.git("switch", "main")
            test.write(".git/hooks/prepare-commit-msg", "#!/bin/sh\n[ \"$2\" = merge ] || echo \"JIRA-9\" >> \"$1\"\n")
            test.path.resolve(".git/hooks/prepare-commit-msg").toFile().setExecutable(true)
        }

        // 2. Test
        run {
            val repository = open()

            repository.operations.cherryPick(repository.find(test.git("rev-parse", "other")))
            repository.conflicts.resolve("a.txt", Side.Theirs)
            repository.operations.finish()
            message = test.git("log", "-1", "--format=%B")
        }

        // 3. Assert
        run { assertEquals("Other\n\n#13 body", message) }
    }

    @Test
    fun leavesGitsOwnCommentsOutOfMessages() = runTest {
        val messages = ArrayList<String>()

        // 1. Setup
        run {
            clash()
            test.git("config", "merge.log", "true")
            test.git("config", "revert.reference", "true")
            test.git("config", "core.commentString", "REM ")
        }

        // 2. Test
        run {
            val repository = open()

            runCatching { test.git("merge", "--edit", "other") }
            repository.conflicts.resolve("a.txt", Side.Theirs)
            repository.operations.finish()
            messages += test.git("log", "-1", "--format=%B")
            test.git("reset", "--hard", "HEAD^")

            test.write("a.txt", "newer\n").commit("Newer")
            repository.operations.revert(repository.find(test.git("rev-parse", "HEAD^")))
            repository.conflicts.resolve("a.txt", Side.Theirs)
            repository.operations.finish()
            messages += test.git("log", "-1", "--format=%B")
        }

        // 3. Assert
        run {
            assertEquals("Merge branch 'other'\n\n* other:\n  Other", messages[0])
            assertTrue(messages[1].startsWith("This reverts commit "), messages[1])
            assertEquals(1, messages[1].lines().size)
        }
    }

    @Test
    fun takesOffOnlyGitsOwnListOfConflicts() {
        val results: List<String>

        // 1. Setup
        run {}

        // 2. Test
        run {
            results = listOf(
                "#" to "Fix\n\n# Conflicts:\n#\ta.txt\n#\tb.txt\n",
                ";" to "Fix\n\n; Conflicts:\n;\ta.txt\n",
                "REM " to "Fix\n\nREM  Conflicts:\nREM \ta.txt\n",
                "#" to "Fix\n\n# ------------------------ >8 ------------------------\n# Do not touch\n#\n# Conflicts:\n#\ta.txt\n",
                "#" to "Fix\n\n# Conflicts:\n#\ta.txt\n\nMore of the message\n",
                "#" to "Fix #12\n",
            ).map { (mark, message) -> withoutConflictList(message, mark) }
        }

        // 3. Assert
        run {
            assertEquals(
                List(4) { "Fix\n" } + listOf("Fix\n\n# Conflicts:\n#\ta.txt\n\nMore of the message\n", "Fix #12\n"),
                results,
            )
        }
    }

    @Test
    fun knowsWhenAbortingLosesSomething() = runTest {
        val merge = ArrayList<Boolean>()
        val rebase = ArrayList<Boolean>()

        // 1. Setup
        run {
            clash()
            test.write("a.txt", "1\n2\nmain again\n4\n5\n").commit("Main again")
        }

        // 2. Test
        run {
            val repository = open()

            merge += repository.operations.hasProgress()
            repository.operations.merge(repository.ref("other"))
            merge += repository.operations.hasProgress()
            test.write("a.txt", text("a.txt").replace("1\n", "one\n"))
            merge += repository.operations.hasProgress()
            repository.conflicts.resolve("a.txt", Side.Ours)
            merge += repository.operations.hasProgress()
            repository.operations.abort()

            repository.operations.rebase(repository.ref("other"))
            rebase += repository.operations.hasProgress()
            test.write("b.txt", "changed since\n")
            rebase += repository.operations.hasProgress()
            test.git("checkout", "b.txt")
            test.write("a.txt", "resolved\n").git("add", "a.txt")
            repository.operations.finish()
            rebase += repository.operations.hasProgress()
        }

        // 3. Assert
        run {
            assertEquals(listOf(false, false, true, true), merge)
            assertEquals(listOf(false, true, true), rebase)
        }
    }

    /** Work can be staged or committed in the middle of something, in another program or here. */
    @Test
    fun knowsWhenAbortingLosesOtherWork() = runTest {
        val staged = LinkedHashMap<String, List<Boolean>>()
        val several = ArrayList<Boolean>()
        val changed = ArrayList<Boolean>()

        // 1. Setup
        run {
            clash()
            test.write("a.txt", "1\n2\nother again\n4\n5\n")
            test.git("stash", "push", "--message", "Mine")
            test.write("a.txt", "1\n2\nmain again\n4\n5\n").commit("Main again")
        }

        // 2. Test
        run {
            val repository = open()
            val starts = mapOf<String, suspend () -> Any?>(
                "merge" to { repository.operations.merge(repository.ref("other")) },
                "rebase" to { repository.operations.rebase(repository.ref("other")) },
                "older rebase" to { runCatching { test.git("rebase", "--apply", "other") } },
                "cherry-pick" to { repository.operations.cherryPick(repository.find(test.git("rev-parse", "other"))) },
                "revert" to { repository.operations.revert(repository.find(test.git("rev-parse", "main~1"))) },
                "stash" to { repository.stashes.apply(test.git("rev-parse", "stash"), isPop = false) },
            )

            for ((name, start) in starts) {
                start()

                val before = repository.operations.hasProgress()

                test.write("mine.txt", "mine\n").git("add", "mine.txt")
                staged[name] = listOf(before, repository.operations.hasProgress())
                repository.operations.abort()
            }

            test.git("switch", "--create", "copy", "other")
            runCatching { test.git("cherry-pick", "main~2..main") }
            several += repository.operations.hasProgress()
            test.write("a.txt", "1\n2\nboth\n4\n5\n").git("add", "a.txt")
            repository.operations.finish()
            several += repository.operations.hasProgress()
            repository.operations.abort()

            test.git("-c", "sequence.editor=sed -i 1s/^pick/edit/", "rebase", "--interactive", "HEAD~1")
            changed += repository.operations.hasProgress()
            test.write("mine.txt", "mine\n").commit("Mine")
            changed += repository.operations.hasProgress()
        }

        // 3. Assert
        run {
            assertEquals(staged.keys.associateWith { listOf(false, true) }, staged)
            assertEquals(listOf(false, true), several)
            assertEquals(listOf(false, true), changed)
        }
    }

    /** Going back to the last commit file by file leaves everything else that says a stash is being put back. */
    @Test
    fun keepsAStashThatIsntThere() = runTest {
        val refusals = ArrayList<Throwable?>()
        val left = ArrayList<Operation>()
        val stashes: String

        // 1. Setup
        run {
            clash()
            test.write("a.txt", "stashed\n").write("new.txt", "new\n")
        }

        // 2. Test
        run {
            val repository = open()
            val stash = assertNotNull(repository.stashes.push("Mine"))

            test.write("a.txt", "newer\n").commit("Newer")
            for ((way, isEdited) in listOf("restore -SW ." to false, "checkout HEAD -- ." to false, "restore -SW ." to true)) {
                repository.stashes.apply(stash, isPop = true)
                test.git(*way.split(' ').toTypedArray())
                // Something new in the same file isn't what was stashed either.
                if (isEdited) test.write("a.txt", "something else\n")
                refusals += runCatching { repository.operations.finish() }.exceptionOrNull()
                left += listOfNotNull(repository.read().operation)
                test.git("clean", "--force", "--quiet")
            }
            stashes = test.git("stash", "list", "--format=%s")
        }

        // 3. Assert
        run {
            assertTrue(refusals.all { it is RefusedException }, "$refusals")
            assertEquals(emptyList(), left)
            assertEquals("On main: Mine", stashes)
        }
    }

    @Test
    fun finishesAStashOfAFileThatHasMoved() = runTest {
        val lines = (1..30).map { "line $it\n" }
        val stashes: String

        // 1. Setup
        run {
            test.init().write("big.txt", lines.joinToString("")).commit("First")
            test.write("big.txt", lines.joinToString("").replace("line 9\n", "stashed\n"))
        }

        // 2. Test
        run {
            val repository = open()
            val stash = assertNotNull(repository.stashes.push("Mine"))

            test.git("mv", "big.txt", "moved.txt")
            test.write("moved.txt", lines.joinToString("").replace("line 9\n", "newer\n")).commit("Move it")
            repository.stashes.apply(stash, isPop = true)
            repository.conflicts.resolve("moved.txt", Side.Theirs)
            repository.operations.finish()
            stashes = test.git("stash", "list")
        }

        // 3. Assert
        run {
            assertEquals("", stashes)
            assertTrue("stashed\n" in text("moved.txt"))
        }
    }

    /** Git can stop part way with conflicts in the files, but without having noted any. */
    @Test
    fun saysWhenAStashOnlyPartlyCameBack() = runTest {
        val failure: Throwable?

        // 1. Setup
        run {
            clash()
            test.write("a.txt", "1\n2\nstashed\n4\n5\n").write("b.txt", "stashed\n")
        }

        // 2. Test
        run {
            val repository = open()
            val stash = assertNotNull(repository.stashes.push("Mine"))

            test.write("a.txt", "1\n2\nnewer\n4\n5\n").commit("Newer")
            test.git("config", "filter.broken.clean", "cat")
            test.git("config", "filter.broken.smudge", "false")
            test.git("config", "filter.broken.required", "true")
            test.write(".git/info/attributes", "b.txt filter=broken\n")
            failure = runCatching { repository.stashes.apply(stash, isPop = true) }.exceptionOrNull()
        }

        // 3. Assert
        run { assertIs<GitException>(failure) }
    }

    /** With `rerere`, Git resolves the same conflicts by itself the next time, but still says that it failed. */
    @Test
    fun finishesAStashWithConflictsGitRemembers() = runTest {
        val during: Operation?
        val stashes: String

        // 1. Setup
        run {
            clash()
            test.git("config", "rerere.enabled", "true")
            test.git("config", "rerere.autoUpdate", "true")
            test.write("a.txt", "1\n2\nstashed\n4\n5\n")
        }

        // 2. Test
        run {
            val repository = open()
            val stash = assertNotNull(repository.stashes.push("Mine"))

            test.write("a.txt", "1\n2\nnewer\n4\n5\n").commit("Newer")
            repository.stashes.apply(stash, isPop = false)
            test.write("a.txt", "1\n2\nboth\n4\n5\n").git("add", "a.txt")
            test.git("rerere")
            test.git("reset", "--hard")
            repository.stashes.apply(stash, isPop = true)
            during = repository.read().operation
            repository.operations.finish()
            stashes = test.git("stash", "list")
        }

        // 3. Assert
        run {
            assertEquals(OperationKind.Stash, during?.kind)
            assertEquals("1\n2\nboth\n4\n5\n", text("a.txt"))
            assertEquals("", stashes)
        }
    }

    /** The note about which stash is being put back is still there when that's sorted out in another program. */
    @Test
    fun forgetsAStashThatWasGivenUpOn() = runTest {
        val during: Operation?
        val after: Operation?
        val later: Operation?
        val stashes: String

        // 1. Setup
        run {
            clash()
            test.write("a.txt", "stashed\n")
        }

        // 2. Test
        run {
            val repository = open()
            val stash = assertNotNull(repository.stashes.push("Mine"))

            test.write("a.txt", "newer\n").commit("Newer")
            repository.stashes.apply(stash, isPop = true)
            during = repository.read().operation
            test.git("reset", "--hard")
            after = repository.read().operation

            // Git still remembers how this was resolved after it's been committed.
            runCatching { test.git("merge", "other") }
            test.write("a.txt", "merged\n").git("add", "a.txt")
            test.git("commit", "--no-edit")
            later = repository.read().operation
            if (later != null) repository.operations.finish()
            stashes = test.git("stash", "list", "--format=%s")
        }

        // 3. Assert
        run {
            assertEquals(OperationKind.Stash, during?.kind)
            assertNull(after)
            assertNull(later)
            assertEquals("On main: Mine", stashes)
        }
    }

    @Test
    fun failedStashPutsEverythingBack() = runTest {
        val locked = test.path.resolve("locked")
        val before: String
        val failure: Throwable?
        val texts: List<String>

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").write("gone.txt", "1\n").write("staged.txt", "1\n")
            test.write("folder/a.txt", "1\n").write("file", "1\n").commit("First")
            test.path.resolve("folder").toFile().deleteRecursively()
            test.path.resolve("file").toFile().delete()
            test.write("folder", "a file now\n").write("file/a.txt", "a folder now\n").git("add", "--all")
            test.write("staged.txt", "2\n").git("add", "staged.txt")
            test.write("staged.txt", "3\n").write("a.txt", "2\n").write("notes.txt", "notes\n").write("locked/new.txt", "new\n")
            test.path.resolve("gone.txt").toFile().delete()
            before = status()
            // Nothing can be taken out of a folder that can't be written to.
            locked.toFile().setWritable(false)
        }

        // 2. Test
        run {
            failure = runCatching { open().stashes.push("Mine") }.exceptionOrNull()
            locked.toFile().setWritable(true)
            texts = listOf("a.txt", "staged.txt", "notes.txt", "locked/new.txt", "folder", "file/a.txt").map { text(it) }
        }

        // 3. Assert
        run {
            assertIs<GitException>(failure)
            assertEquals(before, status())
            assertEquals(listOf("2\n", "3\n", "notes\n", "new\n", "a file now\n", "a folder now\n"), texts)
            assertEquals("", test.git("stash", "list"))
        }
    }

    @Test
    fun discardWontDeleteWhatTookAFilesPlace() = runTest {
        val refusals = ArrayList<Throwable?>()
        val kept: List<String>
        val restored: String

        // 1. Setup
        run {
            test.init().write(".gitignore", "*.log\n").write("foo", "1\n").write("bar/deep/a.txt", "1\n").commit("First")
            test.path.resolve("foo").toFile().delete()
            test.write("foo/new.txt", "new\n").write("foo/a.log", "ignored\n")
            test.path.resolve("bar").toFile().deleteRecursively()
            test.write("bar", "a file now\n")
        }

        // 2. Test
        run {
            val repository = open()
            val files = repository.readWorkingTree().unstaged

            refusals += runCatching { repository.staging.discard(files.filter { it.path == "foo" }) }.exceptionOrNull()
            refusals += runCatching { repository.staging.discard(files.filter { it.path == "bar/deep/a.txt" }) }.exceptionOrNull()
            // The ignored file is still in the way when the new ones are meant to go.
            refusals += runCatching { repository.staging.discardAll(repository.readWorkingTree()) }.exceptionOrNull()
            kept = listOf("foo/new.txt", "foo/a.log", "bar").map { text(it) }
            test.path.resolve("foo/a.log").toFile().delete()
            repository.staging.discardAll(repository.readWorkingTree())
            restored = text("foo") + text("bar/deep/a.txt") + status()
        }

        // 3. Assert
        run {
            assertEquals(listOf(listOf("foo/"), listOf("bar"), listOf("foo/")), refusals.map { assertIs<RefusedException>(it).files })
            assertEquals(listOf("new\n", "ignored\n", "a file now\n"), kept)
            assertEquals("1\n1\n", restored)
        }
    }

    /** Staging another repository in the place of a file is all it takes for Git to delete it when it puts the file back. */
    @Test
    fun discardAllWontDeleteARepositoryInAFilesPlace() = runTest {
        val refused: Throwable?

        // 1. Setup
        run {
            test.init().write("lib", "1\n").commit("First")
            test.path.resolve("lib").toFile().delete()
            TestRepository(test.path.resolve("lib").createDirectories()).init().write("a.txt", "1\n").commit("Inner")
            test.write("lib/unsaved.txt", "unsaved\n").git("add", "--all")
        }

        // 2. Test
        run {
            val repository = open()

            refused = runCatching { repository.staging.discardAll(repository.readWorkingTree()) }.exceptionOrNull()
        }

        // 3. Assert
        run {
            assertEquals(listOf("lib/"), assertIs<RefusedException>(refused).files)
            assertEquals("unsaved\n", text("lib/unsaved.txt"))
        }
    }

    /** Another repository is meant to be a folder, but not one that's reached through a link. */
    @Test
    fun discardWontReplaceALinkAboveARepository() = runTest {
        val link = test.path.resolve("vendor")
        val refused: Throwable?

        // 1. Setup
        run {
            test.init()
            TestRepository(test.path.resolve("vendor/lib").createDirectories()).init().commit("Inner")
            test.commit("First")
            link.toFile().renameTo(test.path.resolve("elsewhere").toFile())
            link.createSymbolicLinkPointingTo(java.nio.file.Path.of("elsewhere"))
        }

        // 2. Test
        run {
            val repository = open()

            refused = runCatching {
                repository.staging.discard(repository.readWorkingTree().unstaged.filter { it.path == "vendor/lib" })
            }.exceptionOrNull()
        }

        // 3. Assert
        run {
            assertEquals(listOf("vendor"), assertIs<RefusedException>(refused).files)
            assertTrue(java.nio.file.Files.isSymbolicLink(link))
        }
    }

    /** Once a link is back, everything that was in the folder in its place would be deleted from where the link goes. */
    @Test
    fun discardAllDoesntFollowLinks() = runTest {
        val link = test.path.resolve("config")

        // 1. Setup
        run {
            test.init().write("shared/a.txt", "shared\n").write("shared/b.txt", "shared\n")
            link.createSymbolicLinkPointingTo(java.nio.file.Path.of("shared"))
            test.commit("First")
            link.deleteExisting()
            test.write("config/a.txt", "mine\n")
        }

        // 2. Test
        run {
            val repository = open()

            repository.staging.discardAll(repository.readWorkingTree())
        }

        // 3. Assert
        run {
            assertEquals("", status())
            assertEquals("shared\n", text("config/a.txt"))
        }
    }

    @Test
    fun discardAllLeavesFilesItWasntToldAbout() = runTest {
        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").commit("First")
            test.write("a.txt", "2\n").write("known.txt", "known\n").write("told.txt", "told\n").git("add", "--intent-to-add", "told.txt")
        }

        // 2. Test
        run {
            val repository = open()
            val tree = repository.readWorkingTree()

            test.write("notes.txt", "written since\n")
            repository.staging.discardAll(tree)
        }

        // 3. Assert
        run {
            assertEquals("?? notes.txt", status())
            assertEquals("1\nwritten since\n", text("a.txt") + text("notes.txt"))
        }
    }

    @Test
    fun newFilesInAStashAreShown() = runTest {
        val onlyNew: List<FileChange>
        val mixed: List<Pair<String, FileStatus>>
        val lines: List<String>

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").write("forgotten.txt", "1\n").commit("First")
        }

        // 2. Test
        run {
            val repository = open()
            suspend fun newest() = repository.read().commits.first { it.isStash }

            test.write("folder/new é.txt", "new\nfile\n")
            repository.stashes.push("New")

            val stash = newest()

            onlyNew = repository.readChanges(stash)
            lines = repository.readDiff(onlyNew.single(), ChangeSet.Committed(stash)).hunks.flatMap { it.lines }.map { it.text }

            // This is deleted as far as Git knows, and a new file as well.
            test.tick().git("rm", "--cached", "forgotten.txt")
            test.write("a.txt", "2\n").write("b.txt", "new\n")
            repository.stashes.push("Mixed")
            mixed = repository.readChanges(newest()).map { it.path to it.status }
        }

        // 3. Assert
        run {
            assertEquals(listOf("folder/new é.txt" to FileStatus.Added), onlyNew.map { it.path to it.status })
            assertEquals(listOf("new", "file"), lines)
            assertEquals(
                listOf("a.txt" to FileStatus.Changed, "b.txt" to FileStatus.Added, "forgotten.txt" to FileStatus.Added),
                mixed,
            )
        }
    }
}
