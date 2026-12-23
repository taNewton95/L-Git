package legit.core.git

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class BranchesTest {
    private val folder: Path = Files.createTempDirectory("legit-branches")
    private val remote = TestRepository(Files.createDirectories(folder.resolve("remote.git")))
    private val mine = TestRepository(Files.createDirectories(folder.resolve("mine")))
    private val theirs = TestRepository(Files.createDirectories(folder.resolve("theirs")))

    @AfterTest
    fun tearDown() {
        folder.toFile().deleteRecursively()
    }

    private suspend fun open() = assertNotNull(Repository.open(mine.path))

    private suspend fun Repository.local(name: String) = read().refs.single { it.kind == RefKind.Local && it.name == name }

    /** One commit on main, pushed, and somebody else with a copy of it. */
    private fun share() {
        remote.git("init", "--bare", "--initial-branch=main")
        mine.init().write("a.txt", "1\n2\n3\n").write("b.txt", "1\n").commit("First")
        mine.git("remote", "add", "origin", remote.path.toString())
        mine.git("push", "--set-upstream", "origin", "main")
        theirs.git("clone", remote.path.toString(), ".")
    }

    private fun TestRepository.push(file: String, text: String, message: String = "Change $file") {
        write(file, text).commit(message)
        git("push", "origin", "HEAD")
    }

    private fun status() = mine.git("status", "--porcelain").lines().map { it.trim() }.filter { it.isNotEmpty() }

    @Test
    fun fetch() = runTest {
        val first: Boolean
        val second: Boolean
        val tracking: Tracking?

        // 1. Setup
        run {
            share()
            theirs.push("a.txt", "new\n")
        }

        // 2. Test
        run {
            val repository = open()

            first = repository.branches.fetch(isQuiet = true)
            second = repository.branches.fetch()
            tracking = repository.local("main").tracking
        }

        // 3. Assert
        run {
            assertTrue(first)
            assertFalse(second)
            assertEquals(0 to 1, tracking?.let { it.ahead to it.behind })
        }
    }

    @Test
    fun pullCurrentBranch() = runTest {
        val count: Int

        // 1. Setup
        run {
            share()
            theirs.push("a.txt", "new\n")
            theirs.push("c.txt", "new\n")
            mine.write("b.txt", "unfinished\n")
        }

        // 2. Test
        run {
            val repository = open()

            count = repository.branches.pull(repository.local("main")).commitCount
        }

        // 3. Assert
        run {
            assertEquals(2, count)
            assertEquals(theirs.git("rev-parse", "HEAD"), mine.git("rev-parse", "HEAD"))
            assertEquals(listOf("M b.txt"), status())
        }
    }

    @Test
    fun pullMergesWhenBothHaveCommits() = runTest {
        val merged: String
        val rebased: String

        // 1. Setup
        run {
            share()
            theirs.push("a.txt", "new\n")
            mine.write("b.txt", "mine\n").commit("Mine")
        }

        // 2. Test
        run {
            val repository = open()

            repository.branches.pull(repository.local("main"))
            merged = mine.git("rev-list", "--parents", "--max-count=1", "HEAD")
            mine.git("reset", "--hard", "HEAD^1")
            mine.git("config", "pull.rebase", "true")
            repository.branches.pull(repository.local("main"))
            rebased = mine.git("log", "--format=%s")
        }

        // 3. Assert
        run {
            assertEquals(3, merged.split(' ').size)
            assertEquals("Mine\nChange a.txt\nFirst", rebased)
        }
    }

    @Test
    fun pullThatConflicts() = runTest {
        val results = ArrayList<Pulled>()
        val operations = ArrayList<OperationKind?>()
        val states = ArrayList<String>()

        // 1. Setup
        run {
            share()
            theirs.push("a.txt", "theirs\n")
            mine.write("a.txt", "mine\n").commit("Mine")
            mine.write("b.txt", "unfinished\n")
        }

        // 2. Test
        run {
            val repository = open()

            fun state() = listOf(
                mine.git("rev-parse", "HEAD"), status(), mine.path.resolve("a.txt").readText(),
                mine.path.resolve("b.txt").readText(),
            ).toString()

            states += state()
            results += repository.branches.pull(repository.local("main"))
            operations += repository.read().operation?.kind
            repository.operations.abort()
            states += state()
            mine.git("config", "pull.rebase", "true")
            mine.git("config", "rebase.autoStash", "true")
            results += repository.branches.pull(repository.local("main"))
            operations += repository.read().operation?.kind
            repository.operations.abort()
            states += state()
        }

        // 3. Assert
        run {
            assertEquals(List(2) { Pulled(1, hasConflicts = true) }, results)
            assertEquals(listOf<OperationKind?>(OperationKind.Merge, OperationKind.Rebase), operations)
            assertEquals(1, states.distinct().size, "$states")
        }
    }

    @Test
    fun pullAnotherBranch() = runTest {
        val count: Int
        val problem: Throwable?

        // 1. Setup
        run {
            share()
            theirs.push("a.txt", "new\n")
            mine.git("switch", "--create", "other")
            mine.write("b.txt", "unfinished\n")
        }

        // 2. Test
        run {
            val repository = open()

            count = repository.branches.pull(repository.local("main")).commitCount
            // Once both sides have commits, there's nothing safe to do without switching.
            mine.git("branch", "--force", "main", mine.git("commit-tree", "main~1^{tree}", "-p", "main~1", "-m", "Mine"))
            problem = runCatching { repository.branches.pull(repository.local("main")) }.exceptionOrNull()
        }

        // 3. Assert
        run {
            assertEquals(1, count)
            assertIs<GitException>(problem)
            assertEquals("Mine", mine.git("log", "-1", "--format=%s", "main"))
            assertEquals("other", mine.git("branch", "--show-current"))
            assertEquals(listOf("M b.txt"), status())
        }
    }

    @Test
    fun push() = runTest {
        val targets: List<PushTarget?>

        // 1. Setup
        run {
            share()
            mine.write("a.txt", "mine\n").commit("Mine")
            // It follows main to begin with, but must never be pushed there.
            mine.git("switch", "--create", "feature", "--track", "origin/main")
            mine.write("c.txt", "feature\n").commit("Feature")
        }

        // 2. Test
        run {
            val repository = open()

            targets = listOf(repository.local("main").push, repository.local("feature").push)
            repository.branches.push(repository.local("main"))
            repository.branches.push(repository.local("feature"))
        }

        // 3. Assert
        run {
            assertEquals(
                listOf<PushTarget?>(
                    PushTarget("origin", "refs/heads/main", isNew = false),
                    PushTarget("origin", "refs/heads/feature", isNew = true),
                ),
                targets,
            )
            assertEquals("Mine", remote.git("log", "-1", "--format=%s", "main"))
            assertEquals("Feature", remote.git("log", "-1", "--format=%s", "feature"))
            assertEquals("origin/feature", mine.git("rev-parse", "--abbrev-ref", "feature@{upstream}"))
        }
    }

    @Test
    fun choosesWhereToPush() = runTest {
        val targets: Map<String, PushTarget?>
        val upstream: PushTarget?
        val alone: PushTarget?

        // 1. Setup
        run {
            share()
            mine.git("remote", "add", "fork", folder.resolve("fork.git").toString())
            mine.git("branch", "--no-track", "new")
            mine.git("branch", "--track", "forked", "origin/main")
            mine.git("config", "branch.forked.pushRemote", "fork")
            mine.git("branch", "--track", "local", "main")
        }

        // 2. Test
        run {
            targets = open().read().refs.filter { it.kind == RefKind.Local }.associate { it.name to it.push }
            mine.git("config", "push.default", "upstream")
            mine.git("branch", "--track", "renamed", "origin/main")
            upstream = open().local("renamed").push
            mine.git("remote", "remove", "origin")
            mine.git("remote", "remove", "fork")
            alone = open().local("new").push
        }

        // 3. Assert
        run {
            assertEquals(PushTarget("origin", "refs/heads/new", isNew = true), targets["new"])
            assertEquals(PushTarget("fork", "refs/heads/forked", isNew = false), targets["forked"])
            assertNull(targets["local"])
            assertEquals(PushTarget("origin", "refs/heads/main", isNew = false), upstream)
            assertNull(alone)
        }
    }

    @Test
    fun knowsTheDefaultBranch() = runTest {
        val before: List<String>
        val after: List<String>
        val address: String?
        val missing: String?

        // 1. Setup
        run {
            share()
            mine.git("push", "origin", "main:refs/heads/trunk")
        }

        // 2. Test
        run {
            suspend fun defaults() = open().read().refs.filter { it.isDefault }.map { "${it.kind} ${it.remote} ${it.name}" }

            before = defaults()
            mine.git("symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/trunk")
            after = defaults()
            mine.git("config", "remote.origin.pushurl", "git@github.com:me/fork.git")
            address = open().readPushAddress("origin")
            missing = open().readPushAddress("nowhere")
        }

        // 3. Assert
        run {
            assertEquals(emptyList(), before)
            assertEquals(listOf("Remote origin trunk"), after)
            assertEquals("git@github.com:me/fork.git", address)
            assertNull(missing)
        }
    }

    @Test
    fun pushWhenBehind() = runTest {
        val problem: Throwable?
        val tracking: Tracking?

        // 1. Setup
        run {
            share()
            theirs.push("a.txt", "theirs\n")
            mine.write("b.txt", "mine\n").commit("Mine")
        }

        // 2. Test
        run {
            val repository = open()

            problem = runCatching { repository.branches.push(repository.local("main")) }.exceptionOrNull()
            tracking = repository.local("main").tracking
        }

        // 3. Assert
        run {
            assertEquals("Pull first: origin has commits you don't have", assertIs<RefusedException>(problem).message)
            assertEquals(1 to 1, tracking?.let { it.ahead to it.behind })
            assertEquals("Change a.txt", remote.git("log", "-1", "--format=%s", "main"))
        }
    }

    @Test
    fun leaveChangesAndComeBack() = runTest {
        val away: Pair<List<String>, Snapshot>
        val left: Switched
        val back: Switched
        val before: List<Any?>
        val after: List<Any?>
        val stashes: String

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n2\n3\n").write("gone.txt", "1\n").write("same.txt", "1\n").commit("First")
            mine.git("branch", "other")
            // Part staged, deleted, new, and new with only some of it staged.
            mine.write("a.txt", "1\nstaged\n3\n").git("add", "a.txt")
            mine.write("a.txt", "1\nstaged\nnot staged\n").write("dir/new é.txt", "new\n").write("part.txt", "1\n")
            mine.git("add", "part.txt")
            mine.write("part.txt", "1\n2\n").git("rm", "gone.txt")
            mine.write("told.txt", "told\n").git("add", "--intent-to-add", "told.txt")
        }

        // 2. Test
        run {
            val repository = open()

            fun state() = listOf(
                mine.git("write-tree"), status().filter { "told" !in it }, mine.path.resolve("a.txt").readText(),
                mine.path.resolve("dir/new é.txt").readText(), mine.path.resolve("told.txt").readText(),
            )

            // The file Git had only been told about can't be written as it is.
            mine.git("reset", "--quiet", "told.txt")
            before = state()
            mine.git("add", "--intent-to-add", "told.txt")
            left = repository.branches.switch(repository.local("other"), Unfinished.Leave, "Half a\nmessage\n\nwith lines")
            away = status() to repository.read()
            back = repository.branches.switch(repository.local("main"))
            after = state()
            stashes = mine.git("stash", "list")
        }

        // 3. Assert
        run {
            assertEquals(Switched(hasLeft = true), left)
            assertTrue(away.first.isEmpty(), "${away.first}")
            assertEquals("other", away.second.head.branch)
            assertEquals(5, away.second.left["main"]?.fileCount)
            assertEquals("Half a\nmessage\n\nwith lines", away.second.left["main"]?.message)
            assertEquals("Half a\nmessage\n\nwith lines", back.restored?.message)
            assertFalse(back.hasLostStaging)
            assertEquals(before, after)
            assertEquals("", stashes)
        }
    }

    @Test
    fun changesComeBackOntoNewerCommits() = runTest {
        val fits: Switched
        val clashes: Switched
        val waiting: LeftChanges?
        val texts: List<String>

        // 1. Setup
        run {
            share()
            mine.git("branch", "other")
        }

        // 2. Test
        run {
            val repository = open()
            val main = suspend { repository.local("main") }
            val other = suspend { repository.local("other") }

            mine.write("a.txt", "1\n2\n3\nmine\n")
            repository.branches.switch(other())
            theirs.push("b.txt", "theirs\n")
            repository.branches.pull(main())
            fits = repository.branches.switch(main())
            texts = listOf("a.txt", "b.txt").map { mine.path.resolve(it).readText() }

            repository.branches.switch(other())
            theirs.push("a.txt", "theirs\n")
            repository.branches.pull(main())
            clashes = repository.branches.switch(main())
            waiting = repository.read().left["main"]
        }

        // 3. Assert
        run {
            assertNotNull(fits.restored)
            assertEquals(listOf("1\n2\n3\nmine\n", "theirs\n"), texts)
            assertNull(clashes.restored)
            assertEquals(listOf("a.txt"), clashes.clashes)
            assertEquals("theirs\n", mine.path.resolve("a.txt").readText())
            assertTrue(status().isEmpty())
            assertEquals(1, waiting?.fileCount)
        }
    }

    @Test
    fun newFileInTheWayKeepsChangesWaiting() = runTest {
        val result: Switched

        // 1. Setup
        run {
            share()
            mine.git("branch", "other")
            mine.write("a.txt", "unfinished\n").write("new.txt", "mine\n")
        }

        // 2. Test
        run {
            val repository = open()

            repository.branches.switch(repository.local("other"))
            theirs.push("new.txt", "theirs\n")
            repository.branches.pull(repository.local("main"))
            result = repository.branches.switch(repository.local("main"))
        }

        // 3. Assert
        run {
            assertEquals(listOf("new.txt"), result.clashes)
            assertTrue(status().isEmpty())
            assertEquals("theirs\n", mine.path.resolve("new.txt").readText())
            assertEquals("mine", mine.git("show", "stash@{0}^3:new.txt"))
        }
    }

    @Test
    fun bringChanges() = runTest {
        val simple: List<String>
        val merged: List<String>
        val texts: List<String>
        val stashes: String

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n2\n3\n4\n5\n").write("b.txt", "1\n").commit("First")
            mine.git("switch", "--create", "other")
            mine.write("a.txt", "ONE\n2\n3\n4\n5\n").commit("Other")
            mine.git("switch", "main")
            mine.write("b.txt", "2\n").write("new.txt", "new\n").git("add", "b.txt")
        }

        // 2. Test
        run {
            val repository = open()

            repository.branches.switch(repository.local("other"), Unfinished.Bring)
            simple = status()
            repository.branches.switch(repository.local("main"), Unfinished.Bring)
            // Now a file that isn't the same on both.
            mine.write("a.txt", "1\n2\n3\n4\nFIVE\n").git("add", "a.txt")
            repository.branches.switch(repository.local("other"), Unfinished.Bring)
            merged = status()
            texts = listOf(mine.path.resolve("a.txt").readText(), mine.git("show", ":a.txt"))
            stashes = mine.git("stash", "list")
        }

        // 3. Assert
        run {
            assertEquals(listOf("M  b.txt", "?? new.txt"), simple)
            assertEquals(listOf("M  a.txt", "M  b.txt", "?? new.txt"), merged)
            assertEquals(listOf("ONE\n2\n3\n4\nFIVE\n", "ONE\n2\n3\n4\nFIVE"), texts)
            assertEquals("", stashes)
        }
    }

    @Test
    fun bringChangesThatClash() = runTest {
        val clashes: List<String>
        val problem: Throwable?
        val before: List<String>
        val after: List<String>

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").write("b.txt", "1\n").commit("First")
            mine.git("switch", "--create", "other")
            mine.write("a.txt", "other\n").write("new.txt", "other\n").commit("Other")
            mine.git("switch", "main")
            mine.write("a.txt", "mine\n").write("b.txt", "mine\n").write("new.txt", "mine\n").git("add", "b.txt")
        }

        // 2. Test
        run {
            val repository = open()

            before = status() + mine.git("branch", "--show-current")
            clashes = repository.branches.findClashes(repository.local("other"))
            problem = runCatching {
                repository.branches.switch(repository.local("other"), Unfinished.Bring)
            }.exceptionOrNull()
            after = status() + mine.git("branch", "--show-current")
        }

        // 3. Assert
        run {
            assertEquals(listOf("a.txt", "new.txt"), clashes)
            assertEquals(clashes, assertIs<RefusedException>(problem).files)
            assertEquals(before, after)
            assertEquals("mine\n", mine.path.resolve("new.txt").readText())
            assertEquals("", mine.git("stash", "list"))
        }
    }

    @Test
    fun switchToRemoteBranch() = runTest {
        val head: Head
        val tracking: Tracking?

        // 1. Setup
        run {
            share()
            theirs.git("switch", "--create", "team/idea")
            theirs.push("idea.txt", "idea\n")
        }

        // 2. Test
        run {
            val repository = open()

            repository.branches.fetch()
            repository.branches.switch(repository.read().refs.single { it.kind == RefKind.Remote && it.name == "team/idea" })
            head = repository.read().head
            tracking = repository.local("team/idea").tracking
        }

        // 3. Assert
        run {
            assertEquals("team/idea", head.branch)
            assertEquals("origin" to "team/idea", tracking?.let { it.remote to it.branch })
        }
    }

    @Test
    fun failedSwitchPutsChangesBack() = runTest {
        val problem: Throwable?
        val hook: Switched
        val status: List<String>

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").write(".gitignore", "ignored/\n").commit("First")
            mine.git("branch", "elsewhere")
            mine.git("branch", "other")
            mine.git("worktree", "add", folder.resolve("copy").toString(), "elsewhere")
            mine.write("a.txt", "2\n").write("new.txt", "new\n").git("add", "a.txt")
        }

        // 2. Test
        run {
            val repository = open()

            // Git won't have the same branch open in two places.
            problem = runCatching { repository.branches.switch(repository.local("elsewhere")) }.exceptionOrNull()
            status = status()

            mine.write(".git/hooks/post-checkout", "#!/bin/sh\nexit 1\n")
            mine.path.resolve(".git/hooks/post-checkout").toFile().setExecutable(true)
            hook = repository.branches.switch(repository.local("other"))
        }

        // 3. Assert
        run {
            assertIs<GitException>(problem)
            assertEquals(listOf("M  a.txt", "?? new.txt"), status)
            assertTrue(hook.hasLeft)
            assertEquals("other", mine.git("branch", "--show-current"))
        }
    }

    @Test
    fun refuseWhileMerging() = runTest {
        val problem: Throwable?

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("switch", "--create", "other")
            mine.write("a.txt", "other\n").commit("Other")
            mine.git("switch", "main")
            mine.write("a.txt", "main\n").commit("Main")
            runCatching { mine.git("merge", "other") }
        }

        // 2. Test
        run {
            val repository = open()

            problem = runCatching { repository.branches.switch(repository.local("other")) }.exceptionOrNull()
        }

        // 3. Assert
        run {
            assertIs<RefusedException>(problem)
            assertTrue(mine.path.resolve(".git/MERGE_HEAD").exists())
            assertEquals("", mine.git("stash", "list"))
        }
    }

    @Test
    fun createRenameAndDelete() = runTest {
        val only: List<Int>
        val names: String
        val left: LeftChanges?
        val back: Switched
        val upstream: Tracking?
        val valid: List<Boolean>

        // 1. Setup
        run {
            share()
            mine.git("switch", "--create", "feature")
            mine.write("c.txt", "1\n").commit("Only here")
            mine.write("a.txt", "unfinished\n").write("new.txt", "new\n").git("add", "a.txt")
        }

        // 2. Test
        run {
            val repository = open()

            repository.branches.switch(repository.local("main"), message = "Half\n\nwritten")
            repository.branches.create("from-remote", repository.read().refs.single { it.kind == RefKind.Remote })
            upstream = repository.local("from-remote").tracking
            only = listOf("feature", "from-remote").map { repository.branches.countOnlyOn(repository.local(it)) }
            repository.branches.rename(repository.local("feature"), "team/better")
            left = repository.read().left["team/better"]
            back = repository.branches.switch(repository.local("team/better"))
            repository.branches.delete(repository.local("from-remote"))
            names = mine.git("branch", "--format=%(refname:short)")
            valid = listOf("fine/name", "two words", "-dash", "a..b", "").map { repository.branches.isValidName(it) }
        }

        // 3. Assert
        run {
            assertNull(upstream)
            assertEquals(listOf(1, 0), only)
            assertEquals("main\nteam/better", names)
            assertEquals(2, left?.fileCount)
            assertEquals("Half\n\nwritten", left?.message)
            assertEquals("Half\n\nwritten", back.restored?.message)
            assertEquals(listOf("?? new.txt", "M  a.txt").sorted(), status().sorted())
            assertEquals("", mine.git("stash", "list"))
            assertEquals(listOf(true, false, false, false, false), valid)
        }
    }

    @Test
    fun checkOutCommitAndTag() = runTest {
        val heads = ArrayList<Head>()
        val first: String

        // 1. Setup
        run {
            first = mine.init().write("a.txt", "1\n").commit("First")
            mine.write("a.txt", "2\n").commit("Second")
            mine.git("tag", "--annotate", "v2", "--message", "Two")
            // A branch with the same name as the tag, which mustn't be taken for it.
            mine.git("branch", "v2", first)
        }

        // 2. Test
        run {
            val repository = open()
            val snapshot = repository.read()

            repository.branches.switch(snapshot.commits.single { it.hash == first }.asRef())
            heads += repository.read().head
            repository.branches.switch(snapshot.refs.single { it.kind == RefKind.Tag })
            heads += repository.read().head
        }

        // 3. Assert
        run {
            assertEquals(listOf(Head(null, first), Head(null, mine.git("rev-parse", "main"))), heads)
        }
    }

    @Test
    fun deleteFromRemote() = runTest {
        val branches: String

        // 1. Setup
        run {
            share()
            mine.git("push", "origin", "main:refs/heads/old")
        }

        // 2. Test
        run {
            open().branches.deleteFrom("origin", "refs/heads/old")
            branches = remote.git("branch", "--format=%(refname:short)")
        }

        // 3. Assert
        run {
            assertEquals("main", branches)
        }
    }

    /** Git has no copy of an ignored file, and would replace it with the branch's own without a word. */
    @Test
    fun switchKeepsIgnoredFiles() = runTest {
        val refusals = ArrayList<Throwable?>()
        val during: List<String>
        val after: String

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").write(".env", "theirs\n").write("out/deep.txt", "theirs\n").commit("First")
            mine.git("tag", "v1")
            mine.git("branch", "old")
            mine.git("rm", "-r", "--cached", ".env", "out")
            mine.write(".gitignore", ".env\nout\n").git("add", ".gitignore")
            mine.git("commit", "--message", "Ignore them")
            mine.write(".env", "mine\n").write("out/deep.txt", "mine\n").write("a.txt", "unfinished\n")
        }

        // 2. Test
        run {
            val repository = open()

            refusals += runCatching { repository.branches.switch(repository.local("old")) }.exceptionOrNull()
            refusals += runCatching {
                repository.branches.switch(repository.read().refs.single { it.kind == RefKind.Tag }, Unfinished.Bring)
            }.exceptionOrNull()
            during = listOf(".env", "out/deep.txt", "a.txt").map { mine.path.resolve(it).readText() } + mine.git("stash", "list") +
                mine.git("branch", "--show-current")
            mine.path.resolve(".env").toFile().delete()
            mine.path.resolve("out").toFile().deleteRecursively()
            repository.branches.switch(repository.local("old"))
            after = mine.path.resolve(".env").readText()
        }

        // 3. Assert
        run {
            assertEquals(List(2) { listOf(".env", "out/deep.txt") }, refusals.map { assertIs<RefusedException>(it).files })
            assertEquals(listOf("mine\n", "mine\n", "unfinished\n", "", "main"), during)
            assertEquals("theirs\n", after)
        }
    }

    /** Git leaves these where they are, or loses nothing by replacing them. */
    @Test
    fun switchIsntStoppedByFoldersWithNothingToLose() = runTest {
        val branches = ArrayList<String>()

        // 1. Setup
        run {
            mine.init().write(".gitignore", "build\nvendor\n").commit("First")
            mine.git("switch", "--create", "other")
            mine.write("build", "a file\n").git("add", "--force", "build")
            mine.git("update-index", "--add", "--cacheinfo", "160000,${"1".repeat(40)},vendor/lib")
            mine.git("commit", "--message", "Other")
            mine.git("switch", "main")
            mine.path.resolve("build/empty").createDirectories()
            mine.write("vendor/lib/a.txt", "mine\n")
        }

        // 2. Test
        run {
            val repository = open()

            for (branch in listOf("other", "main", "other", "other")) {
                // The last time is from a branch with nothing in it yet.
                if (branches.size == 3) {
                    mine.git("switch", "--orphan", "empty")
                    mine.write(".git/info/exclude", "vendor\n")
                }
                repository.branches.switch(repository.local(branch))
                branches += mine.git("branch", "--show-current")
            }
        }

        // 3. Assert
        run {
            assertEquals(listOf("other", "main", "other", "other"), branches)
            assertEquals("a file\n", mine.path.resolve("build").readText())
            assertEquals("mine\n", mine.path.resolve("vendor/lib/a.txt").readText())
        }
    }

    @Test
    fun switchNamesAFolderItCantLookIn() = runTest {
        val locked = mine.path.resolve("build")
        val refused: Throwable?

        // 1. Setup
        run {
            mine.init().write(".gitignore", "build\n").commit("First")
            mine.git("switch", "--create", "other")
            mine.write("build", "a file\n").git("add", "--force", "build")
            mine.git("commit", "--message", "Other")
            mine.git("switch", "main")
            mine.write("build/out.txt", "mine\n")
            locked.toFile().setReadable(false)
        }

        // 2. Test
        run {
            val repository = open()

            refused = runCatching { repository.branches.switch(repository.local("other")) }.exceptionOrNull()
            locked.toFile().setReadable(true)
        }

        // 3. Assert
        run { assertEquals(listOf("build"), assertIs<RefusedException>(refused).files) }
    }

    @Test
    fun pullOnlyFastForwardsWhenGitIsSetTo() = runTest {
        val failure: Throwable?
        val head: String

        // 1. Setup
        run {
            share()
            mine.git("config", "pull.ff", "only")
            theirs.push("a.txt", "new\n")
            head = mine.write("b.txt", "mine\n").commit("Mine")
        }

        // 2. Test
        run {
            val repository = open()

            failure = runCatching { repository.branches.pull(repository.local("main")) }.exceptionOrNull()
        }

        // 3. Assert
        run {
            assertIs<GitException>(failure)
            assertEquals(head, mine.git("rev-parse", "HEAD"))
        }
    }

    /** Git's short name for a branch isn't just its name when there's a tag called the same. */
    @Test
    fun changesComeBackWhenATagSharesTheName() = runTest {
        val name: String?
        val back: Switched

        // 1. Setup
        run {
            mine.init().write("a.txt", "1\n").commit("First")
            mine.git("branch", "v1")
            mine.git("tag", "v1")
            mine.git("switch", "v1")
            mine.write("a.txt", "unfinished\n")
        }

        // 2. Test
        run {
            val repository = open()

            name = repository.read().head.branch
            repository.branches.switch(repository.local("main"))
            back = repository.branches.switch(repository.local("v1"))
        }

        // 3. Assert
        run {
            assertEquals("v1", name)
            assertEquals(1, back.restored?.fileCount)
            assertEquals(listOf("M a.txt"), status())
        }
    }

    /** Git starts ssh, which keeps its output open for as long as it's stuck. */
    @Test
    fun cancellingAFetchStopsWhatItStarted() = runBlocking {
        val started = folder.resolve("started")
        val took: Duration

        // 1. Setup
        run {
            share()
            mine.git("remote", "set-url", "origin", "ssh://git@example.invalid/team/tool.git")
            mine.git("config", "core.sshCommand", "sh -c 'touch \"$started\"; sleep 30; :' ssh")
            // Otherwise Git runs it once with no output, to find out which kind it is.
            mine.git("config", "ssh.variant", "ssh")
        }

        // 2. Test
        run {
            val repository = open()
            val job = launch(Dispatchers.Default) { repository.branches.fetch(isQuiet = true) }

            withTimeout(10.seconds) { while (!started.exists()) delay(20.milliseconds) }
            took = measureTime { job.cancelAndJoin() }
        }

        // 3. Assert
        run {
            assertTrue(took < 5.seconds, "$took")
        }
    }
}
