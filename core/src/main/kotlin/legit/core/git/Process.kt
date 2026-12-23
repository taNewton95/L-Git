package legit.core.git

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.file.Path

internal class ProcessResult(val output: String, val error: String, val exitCode: Int)

/**
 * Runs a program to its end, or stops it if the caller is cancelled. [onError] is given what it writes to its error
 * output as it comes, which is where progress goes.
 */
internal suspend fun runProcess(
    command: List<String>,
    directory: Path?,
    environment: Map<String, String>,
    input: ByteArray = ByteArray(0),
    charset: Charset = Charsets.UTF_8,
    onError: ((String) -> Unit)? = null,
): ProcessResult = coroutineScope {
    val process = ProcessBuilder(command).directory(directory?.toFile()).apply { environment() += environment }.start()

    try {
        // Everything happens at once, as the program stops when any of these fills up.
        launch(Dispatchers.IO) {
            try {
                process.outputStream.use { it.write(input) }
            } catch (_: IOException) {
                // It finished without reading everything, and its exit code says whether that's a problem.
            }
        }
        val output = async(Dispatchers.IO) { runInterruptible { String(process.inputStream.readBytes(), charset) } }
        val error = async(Dispatchers.IO) { runInterruptible { process.errorStream.readAll(onError) } }

        ProcessResult(
            output = output.await(),
            error = error.await(),
            exitCode = runInterruptible(Dispatchers.IO) { process.waitFor() },
        )
    } finally {
        process.stop()
    }
}

/**
 * Stops a program along with any it started, such as the `ssh` behind a fetch. Those keep its output open, and reading
 * that would go on waiting for them.
 */
private fun Process.stop() {
    if (!isAlive) return

    // Found first, as there's no telling which they were once it's gone.
    val started = descendants().toList()

    destroy()
    started.forEach { it.destroy() }
}

private fun InputStream.readAll(onPiece: ((String) -> Unit)?): String {
    if (onPiece == null) return readBytes().decodeToString()

    val all = ByteArrayOutputStream()
    val buffer = ByteArray(4096)

    while (true) {
        val count = read(buffer)

        if (count < 0) return all.toByteArray().decodeToString()

        all.write(buffer, 0, count)
        onPiece(buffer.decodeToString(0, count))
    }
}
