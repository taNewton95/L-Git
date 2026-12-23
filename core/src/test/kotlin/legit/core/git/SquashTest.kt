package legit.core.git

import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SquashTest {
    private val test = TestRepository()

    @AfterTest
    fun tearDown() = test.close()

    private suspend fun open() = assertNotNull(Repository.open(test.path))

    /** The commits with these subjects, in the order they're given. */
    private suspend fun Repository.find(vararg subjects: String): List<Commit> {
        val all = read().commits

        return subjects.map { subject -> all.single { it.subject == subject } }
    }

    private suspend fun Repository.refusal(vararg subjects: String): String {
        val commits = find(*subjects)

        return assertIs<RefusedException>(runCatching { history.squash(commits, "One") }.exceptionOrNull()).message.orEmpty()
    }

    private fun log(format: String = "%s") = test.git("log", "--format=$format")

    /** Commits called First to Fifth, each with a file of its own. */
    private fun five() {
        test.init()
        for (name in listOf("First", "Second", "Third", "Fourth", "Fifth")) test.write("$name.txt", "$name\n").commit(name)
    }

    private fun script(path: String, text: String) {
        test.write(path, "#!/bin/sh\n$text\n").path.resolve(path).toFile().setExecutable(true)
    }

    @Test
    fun squashesLatestAndLeavesFilesAlone() = runTest {
        val before: String
        val made: String

        // 1. Setup
        run {
            five()
            test.write("Fifth.txt", "staged\n").git("add", "Fifth.txt")
            test.write("Fifth.txt", "unstaged\n").write("new.txt", "new\n")
            before = test.git("status", "--porcelain") + test.git("diff") + test.git("diff", "--cached")
        }

        // 2. Test
        run {
            val repository = open()

            made = repository.history.squash(repository.find("Fifth", "Fourth", "Third"), "One\n\n#12 is why  \n\n\n\nThe end")
        }

        // 3. Assert
        run {
            assertEquals("One\nSecond\nFirst", log())
            assertEquals("One\n\n#12 is why\n\nThe end", test.git("log", "-1", "--format=%B"))
            assertEquals(made, test.git("rev-parse", "main"))
            assertEquals(before, test.git("status", "--porcelain") + test.git("diff") + test.git("diff", "--cached"))
            assertEquals("Third.txt\nFourth.txt\nFifth.txt".lines().sorted(), test.git("diff", "--name-only", "HEAD^", "HEAD").lines().sorted())
            assertContains(test.git("reflog", "-1"), "squash: 3 commits into one")
            assertEquals("", test.git("fsck", "--strict").lines().filterNot { it.startsWith("dangling") }.joinToString("\n"))
        }
    }

    /** From the very first commit, with others since that have to be kept as they were written. */
    @Test
    fun squashesFirstAndKeepsLater() = runTest {
        val written: String
        val files: String

        // 1. Setup
        run {
            five()
            test.write("m.txt", "\n  Odd  \n\n\n# kept\n\n")
            test.git("commit", "--amend", "--cleanup=verbatim", "--file=m.txt", "--author=Zoë Ångström 張 <zoe@example.com>", "--date=1600000000 +0530")
            written = log("%an|%ae|%ad|%B|%T").substringBefore("Third")
            files = test.git("rev-parse", "HEAD^{tree}")
        }

        // 2. Test
        run {
            val repository = open()

            repository.history.squash(repository.find("Second", "First"), "One")
        }

        // 3. Assert
        run {
            assertEquals("Odd\nFourth\nThird\nOne", log())
            assertEquals(written, log("%an|%ae|%ad|%B|%T").substringBefore("Third"))
            assertEquals(files, test.git("rev-parse", "HEAD^{tree}"))
            assertEquals("One", test.git("log", "--max-parents=0", "--format=%s"))
        }
    }

    /** The first one's author and date are kept, as Git does. */
    @Test
    fun keepsFirstAuthor() = runTest {
        // 1. Setup
        run {
            five()
            test.git("commit", "--amend", "--no-edit", "--author=Someone Else <else@example.com>")
        }

        // 2. Test
        run {
            val repository = open()

            repository.history.squash(repository.find("Fifth", "Fourth"), "One")
        }

        // 3. Assert
        run {
            assertEquals("Ada <ada@example.com> 1700000240", test.git("log", "-1", "--format=%an <%ae> %at"))
            assertTrue(test.git("log", "-1", "--format=%ct").toLong() > 1_700_000_240)
        }
    }

    @Test
    fun keepsLaterMerges() = runTest {
        val before: String

        // 1. Setup
        run {
            test.init().write("a.txt", "1\n").commit("First")
            test.git("branch", "old")
            test.write("a.txt", "2\n").commit("Second")
            test.write("a.txt", "3\n").commit("Third")
            test.git("switch", "--create", "side")
            test.write("side.txt", "1\n").commit("Side")
            test.git("switch", "old")
            test.write("old.txt", "1\n").commit("Old")
            test.git("switch", "main")
            test.write("b.txt", "1\n").commit("Fourth")
            test.git("merge", "--no-ff", "side", "--message", "Merge side")
            test.git("merge", "--no-ff", "old", "--message", "Merge old")
            before = test.git("rev-parse", "HEAD^{tree}")
        }

        // 2. Test
        run {
            val repository = open()

            repository.history.squash(repository.find("Third", "Second"), "One")
        }

        // 3. Assert
        run {
            assertEquals(before, test.git("rev-parse", "HEAD^{tree}"))
            assertEquals("Merge old", test.git("log", "-1", "--format=%s"))
            // What the branch that was merged had before is still the very same commit.
            assertEquals(test.git("rev-parse", "old"), test.git("rev-parse", "HEAD^2"))
            assertEquals("Side", test.git("log", "-1", "--format=%s", "HEAD^^2"))
            assertEquals("One", test.git("log", "-1", "--format=%s", "HEAD^^2^"))
            assertEquals(setOf("First", "Fourth", "Merge old", "Merge side", "Old", "One", "Side"), log().lines().toSet())
            assertEquals(7, log().lines().size)
        }
    }

    @Test
    fun refusesWhatCantBeSquashed() = runTest {
        val refusals = mutableListOf<String>()
        val before: String

        // 1. Setup
        run {
            five()
            test.git("switch", "--create", "side", "HEAD^")
            test.write("side.txt", "1\n").commit("Side")
            test.git("switch", "main")
            test.git("merge", "side", "--message", "Merge side")
            test.write("last.txt", "1\n").commit("Last")
            test.git("branch", "other", "main~3")
            test.git("switch", "other")
            test.write("other.txt", "1\n").commit("Elsewhere")
            test.git("switch", "main")
            test.git("update-ref", "refs/remotes/origin/main", "main~4")
            before = test.git("rev-parse", "main")
        }

        // 2. Test
        run {
            val repository = open()

            refusals += repository.refusal("Last", "Merge side")
            // Side starts from Fourth, so that one would stay.
            refusals += repository.refusal("Fifth", "Fourth")
            refusals += repository.refusal("Third", "Second")
            refusals += repository.refusal("Fifth", "Third")
            refusals += repository.refusal("Elsewhere", "Third")
            test.write("last.txt", "2\n").git("stash")
            test.write("last.txt", "3\n").commit("Clash")
            runCatching { test.git("stash", "apply") }
            test.git("reset", "--hard", before)
            runCatching { test.git("merge", "--no-commit", "--no-ff", "other") }
            refusals += repository.refusal("Fifth", "Fourth")
        }

        // 3. Assert
        run {
            assertEquals(
                listOf(
                    "A merge can't be squashed",
                    "A branch that was merged later starts part way through these commits",
                    "These commits have been pushed, and LéGit doesn't force a push to replace them",
                    "The branch has changed since these commits were shown, so nothing was squashed",
                    "The branch has changed since these commits were shown, so nothing was squashed",
                    "Finish or abort what's already under way before squashing",
                ),
                refusals,
            )
            assertEquals(before, test.git("rev-parse", "main"))
        }
    }

    @Test
    fun runsMessageHook() = runTest {
        val failure: Throwable?
        val during: String

        // 1. Setup
        run {
            five()
            script(".git/hooks/commit-msg", "grep -q '^feat' \"\$1\" || { echo 'Say what kind it is' >&2; exit 1; }\necho 'Checked: yes' >> \"\$1\"")
        }

        // 2. Test
        run {
            val repository = open()
            val commits = repository.find("Fifth", "Fourth")

            failure = runCatching { repository.history.squash(commits, "One") }.exceptionOrNull()
            during = log()
            repository.history.squash(commits, "feat: one\n")
        }

        // 3. Assert
        run {
            assertEquals("Say what kind it is", assertIs<GitException>(failure).message)
            assertEquals("Fifth\nFourth\nThird\nSecond\nFirst", during)
            assertEquals("feat: one\nChecked: yes", test.git("log", "-1", "--format=%B"))
        }
    }

    @Test
    fun signsWhenAskedTo() = runTest {
        // 1. Setup
        run {
            five()
            // It only has to look like a signature.
            script(".git/sign.sh", "cat >/dev/null\nprintf '\\n[GNUPG:] SIG_CREATED \\n' >&2\necho signed")
            test.git("config", "gpg.program", test.path.resolve(".git/sign.sh").toString())
            test.git("config", "gpg.format", "openpgp")
            test.git("config", "commit.gpgsign", "true")
        }

        // 2. Test
        run {
            val repository = open()

            repository.history.squash(repository.find("Fourth", "Third"), "One")
        }

        // 3. Assert
        run {
            assertEquals("Fifth\nOne\nSecond\nFirst", log())
            for (commit in listOf("HEAD", "HEAD^")) assertContains(test.git("cat-file", "commit", commit), "gpgsig signed")
            assertTrue("gpgsig" !in test.git("cat-file", "commit", "HEAD^^"))
        }
    }

    @Test
    fun namesOthersWithCommit() = runTest {
        val result: List<String>

        // 1. Setup
        run {
            five()
            test.git("branch", "old", "main~4")
            test.git("branch", "kept/here", "main~1")
            test.git("tag", "v1", "main~2")
        }

        // 2. Test
        run {
            val repository = open()

            result = repository.history.othersWith(repository.find("Third").single())
        }

        // 3. Assert
        run {
            assertEquals(listOf("kept/here", "v1"), result)
        }
    }

    /** A clone of one branch has no note of what's been pushed to any other. */
    @Test
    fun asksRemoteWhatWasPushed() = runTest {
        val folder = Files.createTempDirectory("legit-remote")
        val clone = TestRepository(folder.resolve("clone"))
        val refusal: String
        val gone: String
        val local: String

        // 1. Setup
        run {
            five()
            test.git("clone", "--single-branch", "file://${test.path}", clone.path.toString())
            clone.git("config", "commit.gpgSign", "false")
            clone.git("config", "user.name", "Ada")
            clone.git("config", "user.email", "ada@example.com")
            clone.git("switch", "--create", "feature")
            for (name in listOf("Sixth", "Seventh", "Eighth", "Ninth")) clone.write("$name.txt", "1\n").commit(name)
            clone.git("push", "--set-upstream", "origin", "HEAD~2:refs/heads/feature")
            clone.git("config", "branch.feature.remote", "origin")
            clone.git("config", "branch.feature.merge", "refs/heads/feature")
        }

        // 2. Test
        run {
            val repository = assertNotNull(Repository.open(clone.path))

            refusal = repository.refusal("Eighth", "Seventh")
            repository.history.squash(repository.find("Ninth", "Eighth"), "Not pushed yet")
            local = clone.git("log", "-2", "--format=%s")
            // Once it's gone from there nothing is being replaced.
            test.git("branch", "--delete", "--force", "feature")
            repository.history.squash(repository.find("Seventh", "Sixth"), "No longer pushed")
            gone = clone.git("log", "-2", "--format=%s")
        }

        // 3. Assert
        run {
            assertContains(refusal, "have been pushed")
            assertEquals("Not pushed yet\nSeventh", local)
            assertEquals("Not pushed yet\nNo longer pushed", gone)
            folder.toFile().deleteRecursively()
        }
    }

    /** Every commit left is newer than the stash, whose own commit has gone. */
    @Test
    fun keepsShowingStashes() = runTest {
        val shown: List<String>

        // 1. Setup
        run {
            five()
            test.write("First.txt", "unfinished\n").git("stash", "push", "--message", "Put away")
        }

        // 2. Test
        run {
            val repository = open()

            repository.history.squash(repository.find("Fifth", "Fourth", "Third", "Second", "First"), "All")
            shown = repository.read().commits.map { if (it.isStash) "Stash" else it.subject }
        }

        // 3. Assert
        run { assertEquals(listOf("All", "Stash"), shown) }
    }

    /** A hook can write anything, and Git takes what isn't UTF-8 to be Latin-1. */
    @Test
    fun takesWhateverHookWrites() = runTest {
        // 1. Setup
        run {
            five()
            script(".git/hooks/commit-msg", "printf 'caf\\351\\n' > \"$1\"")
        }

        // 2. Test
        run {
            val repository = open()

            repository.history.squash(repository.find("Fifth", "Fourth"), "One")
        }

        // 3. Assert
        run { assertEquals("café", log().lines().first()) }
    }
}
