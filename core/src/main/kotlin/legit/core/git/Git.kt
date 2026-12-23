package legit.core.git

import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.Path

/** A Git command that finished with an error. [message] is what Git said, so it can be shown as it is. */
class GitException(val command: List<String>, val exitCode: Int, message: String) : Exception(message)

/** Runs the installed `git` in [directory]. */
class Git(val directory: Path) {

    /**
     * Runs a command and returns its output, or throws a [GitException] if it fails. A few commands use other exit
     * codes for an ordinary answer, which [success] allows.
     *
     * [input] is given to the command to read. A [charset] of ISO-8859-1 keeps every byte of a file as it is, whatever
     * the file is written in. [environment] is added to what Git is started with, and
     * [onError] hears its progress.
     */
    suspend fun run(
        vararg args: String,
        success: IntRange = 0..0,
        input: String = "",
        charset: Charset = Charsets.UTF_8,
        environment: Map<String, String> = emptyMap(),
        onError: ((String) -> Unit)? = null,
    ): String {
        val result = execute(args.toList(), input.toByteArray(charset), charset, environment, onError)

        if (result.exitCode !in success) {
            throw GitException(
                command = args.toList(),
                exitCode = result.exitCode,
                message = result.error.trim().ifEmpty { result.output.trim() }
                    .ifEmpty { "git ${args.first()} failed (${result.exitCode})" },
            )
        }

        return result.output
    }

    /** Runs a command whose failure is an ordinary answer, such as asking for a branch that isn't there. */
    suspend fun runOrNull(vararg args: String): String? {
        val result = execute(args.toList())

        return result.output.takeIf { result.exitCode == 0 }
    }

    private suspend fun execute(
        args: List<String>,
        input: ByteArray = ByteArray(0),
        charset: Charset = Charsets.UTF_8,
        extra: Map<String, String> = emptyMap(),
        onError: ((String) -> Unit)? = null,
    ): ProcessResult = try {
        runProcess(listOf("git") + args, directory, ENVIRONMENT + extra, input, charset, onError)
    } catch (e: IOException) {
        throw GitException(args, -1, "Git couldn't be started. Is it installed?")
    }

    private companion object {
        val ENVIRONMENT = mapOf(
            // Reading must never take locks another Git command is waiting for, or stop to ask for a password.
            "GIT_OPTIONAL_LOCKS" to "0",
            "GIT_TERMINAL_PROMPT" to "0",
            "SSH_ASKPASS_REQUIRE" to "prefer",
            // An editor that does nothing, for commands that would open one.
            "GIT_EDITOR" to ":",
            "GIT_SEQUENCE_EDITOR" to ":",
            "LC_ALL" to "C.UTF-8",
        )
    }
}
