package legit.core.git

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** Where to clone from, and the folder name that suggests. */
data class CloneAddress(val address: String, val name: String)

/** How far a clone has got, as a fraction when Git gives one. */
data class CloneProgress(val step: String, val fraction: Float?)

/** Reads an address as pasted, which may be a whole `git clone` command. Returns null if it isn't one. */
fun parseCloneAddress(text: String): CloneAddress? {
    val address = text.trim().replace(Regex("^git\\s+clone\\s+"), "").trim().removeSurrounding("\"").removeSurrounding("'")
    val isAddress = Regex("^(https?|ssh|git|file)://[^\\s/]*/\\S+$", RegexOption.IGNORE_CASE).matches(address) ||
        Regex("^[\\w.-]+@[\\w.-]+:\\S+$").matches(address) || Regex("^~?/\\S+$").matches(address)
    val name = address.trimEnd('/').replace(Regex("\\.git$", RegexOption.IGNORE_CASE), "").trimEnd('/')
        .split('/', ':').last()

    return if (isAddress && name.isNotEmpty() && name.any { it != '.' }) CloneAddress(address, name) else null
}

/** Clones into [folder], which mustn't exist yet. If it fails or is cancelled, nothing is left behind. */
suspend fun clone(address: String, folder: Path, onProgress: (CloneProgress) -> Unit) {
    if (Files.exists(folder)) throw RefusedException("There's already a folder called ${folder.fileName} there")

    val parent = folder.toAbsolutePath().parent
    val home = System.getProperty("user.home")
    var isDone = false

    Files.createDirectories(parent)

    try {
        // With no shell to do it, Git would look for a folder that's really called ~.
        Git(parent).run(
            "clone", "--progress", "--", if (address.startsWith("~/")) home + address.drop(1) else address, folder.toString(),
            onError = { piece -> parseProgress(piece)?.let(onProgress) },
        )
        isDone = true
    } finally {
        // Git tidies up after itself, but not if it's stopped before it gets the chance.
        if (!isDone) delete(folder)
    }
}

/**
 * Deletes a folder and what's in it. A link is only taken away, never followed, as a repository can hold ones that lead
 * out of its folder.
 */
@OptIn(ExperimentalPathApi::class)
private fun delete(folder: Path) = try {
    folder.deleteRecursively()
} catch (_: IOException) {
    // Whatever stopped the clone matters more than what it left behind.
}

internal fun parseProgress(piece: String): CloneProgress? {
    val (step, percent) = Regex("(Receiving objects|Resolving deltas|Updating files): +(\\d+)%").findAll(piece).lastOrNull()
        ?.destructured ?: return null
    val name = when (step) {
        "Receiving objects" -> "Downloading"
        "Resolving deltas" -> "Unpacking"
        else -> "Writing files"
    }

    return CloneProgress(name, percent.toInt() / 100f)
}
