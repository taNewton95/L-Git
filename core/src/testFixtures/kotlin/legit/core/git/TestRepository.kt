package legit.core.git

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText

/** A throwaway repository, driven with the real `git` and untouched by the settings on this computer. */
class TestRepository(val path: Path = Files.createTempDirectory("legit-test")) : AutoCloseable {
    private var clock = 1_700_000_000L

    fun git(vararg args: String): String {
        val process = ProcessBuilder(listOf("git") + args).directory(path.toFile()).redirectErrorStream(true).apply {
            environment() += mapOf(
                "GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_SYSTEM" to "/dev/null",
                "GIT_AUTHOR_NAME" to "Ada", "GIT_AUTHOR_EMAIL" to "ada@example.com", "GIT_AUTHOR_DATE" to "$clock +0000",
                "GIT_COMMITTER_NAME" to "Ada", "GIT_COMMITTER_EMAIL" to "ada@example.com",
                "GIT_COMMITTER_DATE" to "$clock +0000",
            )
        }.start()
        val output = process.inputStream.readBytes().decodeToString()

        check(process.waitFor() == 0) { "git ${args.joinToString(" ")}: $output" }

        return output.trim()
    }

    fun init() = apply {
        git("init", "--initial-branch=main")
        // For commits made by the app itself, which uses this computer's own settings.
        git("config", "user.name", "Ada")
        git("config", "user.email", "ada@example.com")
        git("config", "commit.gpgsign", "false")
        git("config", "tag.gpgsign", "false")
        git("config", "core.hooksPath", ".git/hooks")
    }

    /** What the next commit would hold for a file, or null if it isn't in it. */
    fun staged(file: String): ByteArray? {
        val process = ProcessBuilder("git", "cat-file", "blob", ":$file").directory(path.toFile()).start()
        val bytes = process.inputStream.readBytes()

        return bytes.takeIf { process.waitFor() == 0 }
    }

    fun write(file: String, text: String) = apply {
        path.resolve(file).createParentDirectories().writeText(text)
    }

    /** Commits everything, a minute after the last one, and returns the hash. */
    fun commit(message: String): String {
        clock += 60
        git("add", "--all")
        git("commit", "--allow-empty", "--message", message)
        return git("rev-parse", "HEAD")
    }

    fun tick() = apply { clock += 60 }

    override fun close() {
        path.toFile().deleteRecursively()
    }
}
