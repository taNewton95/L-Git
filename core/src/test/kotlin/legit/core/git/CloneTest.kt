package legit.core.git

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CloneTest {
    private val folder: Path = Files.createTempDirectory("legit-clone")
    private val source = TestRepository(Files.createDirectories(folder.resolve("source")))

    @AfterTest
    fun tearDown() {
        folder.toFile().deleteRecursively()
    }

    @Test
    fun addresses() {
        val names: List<String?>
        val rejected: List<CloneAddress?>
        val pasted: CloneAddress?

        // 1. Setup
        run {}

        // 2. Test
        run {
            names = listOf(
                "https://github.com/octocat/Hello.World.git", "https://example.com/team/tool/", "git@example.com:team/tool.git",
                "ssh://git@example.com:22/team/tool", "file:///srv/tool.git", "~/code/tool", "me@host:tool",
            ).map { parseCloneAddress(it)?.name }
            pasted = parseCloneAddress("  git clone \"https://example.com/team/tool.git\" ")
            rejected = listOf("", "hello", "octocat/hello", "https://example.com", "two words", "--upload-pack=x", "ext::sh -c x")
                .map { parseCloneAddress(it) }
        }

        // 3. Assert
        run {
            assertEquals(listOf<String?>("Hello.World", "tool", "tool", "tool", "tool", "tool", "tool"), names)
            assertEquals(CloneAddress("https://example.com/team/tool.git", "tool"), pasted)
            assertTrue(rejected.all { it == null }, "$rejected")
        }
    }

    @Test
    fun cloneAndProgress() = runTest {
        val steps = ArrayList<CloneProgress>()
        val again: Throwable?
        val missing: Throwable?
        val target = folder.resolve("new/copy")

        // 1. Setup
        run {
            source.init().write("a.txt", "1\n").commit("First")
        }

        // 2. Test
        run {
            clone("file://${source.path}", target) { synchronized(steps) { steps += it } }
            again = runCatching { clone(source.path.toString(), target) {} }.exceptionOrNull()
            missing = runCatching { clone("$folder/nothing", folder.resolve("missing")) {} }.exceptionOrNull()
        }

        // 3. Assert
        run {
            assertEquals("1\n", target.resolve("a.txt").readText())
            assertEquals(CloneProgress("Downloading", 1f), steps.last { it.step == "Downloading" })
            assertIs<RefusedException>(again)
            assertIs<GitException>(missing)
            assertEquals(false, folder.resolve("missing").exists())
        }
    }

    @Test
    fun cancelLeavesNothing() = runBlocking {
        val target = folder.resolve("copy")
        val wasThere: Boolean
        val left: List<String>

        // 1. Setup
        run {}

        // 2. Test
        run {
            // Takes the connection and then says nothing, so the clone never gets anywhere.
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                val job = async(Dispatchers.Default) {
                    clone("git://127.0.0.1:${server.localPort}/team/tool", target) {}
                }

                withContext(Dispatchers.IO) { server.accept() }.use { wasThere = target.exists(); job.cancelAndJoin() }
            }
            left = folder.listDirectoryEntries().map { it.fileName.toString() }.filter { it.startsWith("copy") }
        }

        // 3. Assert
        run {
            assertTrue(wasThere)
            assertEquals(emptyList(), left)
        }
    }

    @Test
    fun progress() {
        val results: List<CloneProgress?>

        // 1. Setup
        run {}

        // 2. Test
        run {
            results = listOf(
                "Receiving objects:  42% (42/100), 1.00 MiB | 2.00 MiB/s\r", "Resolving deltas:   5% (1/20)\r",
                "Updating files: 100% (7/7)\rUpdating files: 100% (7/7), done.\n", "remote: Counting objects: 3\n",
            ).map { parseProgress(it) }
        }

        // 3. Assert
        run {
            assertEquals(CloneProgress("Downloading", 0.42f), results[0])
            assertEquals(CloneProgress("Unpacking", 0.05f), results[1])
            assertEquals(CloneProgress("Writing files", 1f), results[2])
            assertNull(results[3])
        }
    }

    /** A repository can hold a link to a folder beside the one it's cloned to. */
    @Test
    fun failedCloneLeavesLinkedFoldersAlone() = runTest {
        val target = folder.resolve("copy")
        val failure: Throwable?

        // 1. Setup
        run {
            Files.writeString(Files.createDirectories(folder.resolve("other-project")).resolve("work.txt"), "work\n")
            source.init().write("z.txt", "1\n")
            Files.createSymbolicLink(source.path.resolve("a-link"), Path.of("../other-project"))
            source.commit("First")

            // Without what's in the last file, Git fails once it's already made the link.
            val hash = source.git("rev-parse", "HEAD:z.txt")

            Files.delete(source.path.resolve(".git/objects/${hash.take(2)}/${hash.drop(2)}"))
        }

        // 2. Test
        run {
            failure = runCatching { clone(source.path.toString(), target) {} }.exceptionOrNull()
        }

        // 3. Assert
        run {
            assertIs<GitException>(failure)
            assertEquals(false, target.exists())
            assertEquals("work\n", folder.resolve("other-project/work.txt").readText())
        }
    }
}
