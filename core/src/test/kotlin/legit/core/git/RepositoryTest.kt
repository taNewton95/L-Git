package legit.core.git

import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.io.path.deleteExisting
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RepositoryTest {
    private val test = TestRepository()

    @AfterTest
    fun tearDown() = test.close()

    @Test
    fun openOutsideRepository() = runTest {
        val result: Repository?

        // 1. Setup
        run { }

        // 2. Test
        run {
            result = Repository.open(test.path)
        }

        // 3. Assert
        run {
            assertNull(result)
        }
    }

    @Test
    fun openFromSubfolder() = runTest {
        val result: Repository?

        // 1. Setup
        run {
            test.init().write("src/a.txt", "a")
        }

        // 2. Test
        run {
            result = Repository.open(test.path.resolve("src"))
        }

        // 3. Assert
        run {
            assertEquals(test.path.toRealPath(), result?.root?.toRealPath())
        }
    }

    @Test
    fun readBeforeFirstCommit() = runTest {
        val result: Snapshot

        // 1. Setup
        run {
            test.init().write("a.txt", "one\ntwo")
        }

        // 2. Test
        run {
            result = assertNotNull(Repository.open(test.path)).read()
        }

        // 3. Assert
        run {
            assertEquals(Head("main", null), result.head)
            assertEquals(emptyList(), result.commits)
            assertEquals(listOf(FileChange("a.txt", FileStatus.Added, 2, 0, isUntracked = true)), result.workingTree.unstaged)
        }
    }

    @Test
    fun readCommits() = runTest {
        val first: String
        val second: String
        val result: Snapshot

        // 1. Setup
        run {
            test.init()
            first = test.commit("First")
            second = test.commit("Second: \"quotes\" é\n\nA body\n\nover lines")
        }

        // 2. Test
        run {
            result = assertNotNull(Repository.open(test.path)).read()
        }

        // 3. Assert
        run {
            assertEquals(listOf(second, first), result.commits.map { it.hash })
            assertEquals(listOf(first), result.commits[0].parents)
            assertEquals("Second: \"quotes\" é", result.commits[0].subject)
            assertEquals("A body\n\nover lines", result.commits[0].body)
            assertEquals("Ada", result.commits[0].author)
            assertEquals(Head("main", second), result.head)
        }
    }

    @Test
    fun readDetachedHead() = runTest {
        val first: String
        val result: Snapshot

        // 1. Setup
        run {
            test.init()
            first = test.commit("First")
            test.commit("Second")
            test.git("checkout", "--detach", first)
        }

        // 2. Test
        run {
            result = assertNotNull(Repository.open(test.path)).read()
        }

        // 3. Assert
        run {
            assertEquals(Head(null, first), result.head)
            assertEquals(2, result.commits.size)
        }
    }

    @Test
    fun readRefs() = runTest {
        val shared: String
        val local: String
        val pushed: String
        val refs: List<Ref>
        val origin = TestRepository()

        // 1. Setup
        run {
            origin.git("init", "--bare", "--initial-branch=main")
            test.init()
            shared = test.commit("Shared")
            test.git("tag", "--annotate", "v1", "--message", "Release")
            test.git("remote", "add", "team/origin", origin.path.toString())
            pushed = test.commit("Only on the remote")
            test.git("push", "--set-upstream", "team/origin", "main")
            test.git("branch", "feature/one")
            test.git("reset", "--hard", shared)
            test.git("commit", "--allow-empty", "--message", "Local one")
            local = test.commit("Local two")
        }

        // 2. Test
        run {
            refs = assertNotNull(Repository.open(test.path)).read().refs
        }

        // 3. Assert
        run {
            val main = refs.single { it.kind == RefKind.Local && it.name == "main" }
            val remote = refs.single { it.kind == RefKind.Remote }
            val tag = refs.single { it.kind == RefKind.Tag }

            assertEquals(local, main.hash)
            assertEquals(Tracking("team/origin", "main", ahead = 2, behind = 1), main.tracking)
            assertNull(refs.single { it.name == "feature/one" }.tracking)
            assertEquals(listOf("main", "team/origin", pushed), listOf(remote.name, remote.remote, remote.hash))
            assertEquals(listOf("v1", shared), listOf(tag.name, tag.hash))
            origin.close()
        }
    }

    @Test
    fun readDeletedUpstream() = runTest {
        val result: Tracking?
        val origin = TestRepository()

        // 1. Setup
        run {
            origin.git("init", "--bare", "--initial-branch=main")
            test.init().commit("First")
            test.git("remote", "add", "origin", origin.path.toString())
            test.git("push", "--set-upstream", "origin", "main")
            test.git("update-ref", "-d", "refs/remotes/origin/main")
        }

        // 2. Test
        run {
            result = assertNotNull(Repository.open(test.path)).read().refs.single().tracking
        }

        // 3. Assert
        run {
            assertEquals(Tracking("origin", "main", ahead = 0, behind = 0, isGone = true), result)
            origin.close()
        }
    }

    @Test
    fun readStash() = runTest {
        val base: String
        val result: Snapshot

        // 1. Setup
        run {
            test.init().write("a.txt", "one")
            base = test.commit("First")
            test.write("a.txt", "two").tick().git("stash", "push", "--message", "Half done: really")
            test.commit("Second")
        }

        // 2. Test
        run {
            result = assertNotNull(Repository.open(test.path)).read()
        }

        // 3. Assert
        run {
            assertEquals(listOf("Second", "On main: Half done: really", "First"), result.commits.map { it.subject })
            assertEquals("main", result.commits[1].stashedOn)
            assertEquals(listOf(base), result.commits[1].parents)
        }
    }

    @Test
    fun givesPartStagedFilesOneStatus() = runTest {
        val result: Map<String, FileStatus>

        // 1. Setup
        run {
            test.init().write("both.txt", "1\n").write("gone.txt", "1\n").write("old name.txt", "same\n".repeat(9)).commit("First")
            test.git("mv", "old name.txt", "new name.txt")
            test.write("both.txt", "2\n").write("gone.txt", "2\n").write("new.txt", "1\n").git("add", ".")
            test.write("both.txt", "3\n").write("new.txt", "2\n").write("new name.txt", "same\n".repeat(10))
            test.path.resolve("gone.txt").deleteExisting()
            test.write("other.txt", "1\n")
        }

        // 2. Test
        run {
            result = assertNotNull(Repository.open(test.path)).read().workingTree.statuses()
        }

        // 3. Assert
        run {
            assertEquals(
                mapOf(
                    "both.txt" to FileStatus.Changed,
                    "gone.txt" to FileStatus.Deleted,
                    "new name.txt" to FileStatus.Renamed,
                    "new.txt" to FileStatus.Added,
                    "other.txt" to FileStatus.Added,
                ),
                result,
            )
        }
    }

    @Test
    fun readWorkingTree() = runTest {
        val result: WorkingTree

        // 1. Setup
        run {
            test.init().write("both.txt", "1\n").write("gone.txt", "1\n2\n").write("old name.txt", "same\n".repeat(9))
                .write(".gitignore", "ignored.txt\n").commit("First")
            test.write("both.txt", "2\n").git("add", "both.txt")
            test.write("both.txt", "2\n3\n").write("new.txt", "1\n2\n3\n").write("ignored.txt", "x")
            test.path.resolve("gone.txt").deleteExisting()
            test.git("mv", "old name.txt", "new name.txt")
            Files.write(test.path.resolve("image.bin"), byteArrayOf(1, 0, 2))
        }

        // 2. Test
        run {
            result = assertNotNull(Repository.open(test.path)).read().workingTree
        }

        // 3. Assert
        run {
            assertEquals(
                listOf(
                    FileChange("both.txt", FileStatus.Changed, 1, 0),
                    FileChange("gone.txt", FileStatus.Deleted, 0, 2),
                    FileChange("image.bin", FileStatus.Added, null, 0, isUntracked = true),
                    FileChange("new.txt", FileStatus.Added, 3, 0, isUntracked = true),
                ),
                result.unstaged,
            )
            assertEquals(
                listOf(
                    FileChange("both.txt", FileStatus.Changed, 1, 1),
                    FileChange("new name.txt", FileStatus.Renamed, 0, 0, oldPath = "old name.txt"),
                ),
                result.staged,
            )
            assertEquals(5, result.fileCount)
        }
    }

    @Test
    fun readConflict() = runTest {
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
            result = assertNotNull(Repository.open(test.path)).read().workingTree
        }

        // 3. Assert
        run {
            assertEquals(listOf("a.txt" to FileStatus.Conflicted), result.unstaged.map { it.path to it.status })
            assertTrue(result.staged.isEmpty())
        }
    }

    @Test
    fun readChanges() = runTest {
        val results: List<List<FileChange>>

        // 1. Setup
        run {
            test.init().write("src/a.txt", "1\n").write("b.txt", "1\n").commit("First")
            test.git("checkout", "-b", "other")
            test.write("src/a.txt", "1\n2\n").commit("Change")
            test.git("checkout", "main")
            test.write("c.txt", "c\n").commit("Main")
            test.tick().git("merge", "other", "--message", "Merge")
        }

        // 2. Test
        run {
            val repository = assertNotNull(Repository.open(test.path))
            results = repository.read().commits.map { repository.readChanges(it) }
        }

        // 3. Assert
        run {
            val change = FileChange("src/a.txt", FileStatus.Changed, 1, 0)

            assertEquals(listOf(change), results.first())
            assertEquals(
                listOf(FileChange("b.txt", FileStatus.Added, 1, 0), FileChange("src/a.txt", FileStatus.Added, 1, 0)),
                results.last(),
            )
            assertEquals("a.txt" to "src", change.name to change.folder)
        }
    }

    @Test
    fun runReportsGitError() = runTest {
        val result: Throwable?

        // 1. Setup
        run {
            test.init()
        }

        // 2. Test
        run {
            result = runCatching { Git(test.path).run("checkout", "nowhere") }.exceptionOrNull()
        }

        // 3. Assert
        run {
            assertTrue(result is GitException && "nowhere" in result.message.orEmpty())
        }
    }

    @Test
    fun knowsWhetherAnythingIsUncommitted() = runTest {
        val clean: Boolean
        val new: Boolean
        val staged: Boolean
        val edited: Boolean

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").write(".gitignore", "ignored\n").commit("First")
            test.write("ignored", "1\n")
        }

        // 2. Test
        run {
            val repository = Repository.open(test.path)!!

            clean = repository.hasChanges()
            test.write("new/b.txt", "1\n")
            new = repository.hasChanges()
            test.git("add", "--all")
            staged = repository.hasChanges()
            test.commit("Second")
            test.write("a.txt", "more\n")
            edited = repository.hasChanges()
        }

        // 3. Assert
        run {
            assertEquals(listOf(false, true, true, true), listOf(clean, new, staged, edited))
        }
    }
}
