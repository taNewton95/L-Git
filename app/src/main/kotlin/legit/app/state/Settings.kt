package legit.app.state

import java.awt.Desktop
import java.lang.ProcessBuilder.Redirect.DISCARD
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.createParentDirectories
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.isDirectory
import kotlin.io.path.outputStream

enum class ThemeChoice(val label: String) {
    System("Match my computer"),
    Light("Light"),
    Dark("Dark"),
}

/** How wide the panels either side of the graph are. */
data class PanelWidths(val left: Int = 256, val right: Int = 360) {

    /** The nearest there's [room] for, always leaving some for the graph. */
    fun fit(room: Int): PanelWidths {
        val right = right.coerceIn(MIN_RIGHT, maxOf(MIN_RIGHT, room - MIN_GRAPH - MIN_LEFT))

        return PanelWidths(left.coerceIn(MIN_LEFT, maxOf(MIN_LEFT, room - MIN_GRAPH - right)), right)
    }

    /** Changes the left one, as far as there's [room] for. What's chosen stays as it was if that makes no difference. */
    fun withLeft(width: Int, room: Int): PanelWidths {
        val shown = fit(room)
        val left = width.coerceIn(MIN_LEFT, maxOf(MIN_LEFT, room - MIN_GRAPH - shown.right))

        return if (left == shown.left) this else shown.copy(left = left)
    }

    fun withRight(width: Int, room: Int): PanelWidths {
        val shown = fit(room)
        val right = width.coerceIn(MIN_RIGHT, maxOf(MIN_RIGHT, room - MIN_GRAPH - shown.left))

        return if (right == shown.right) this else shown.copy(right = right)
    }

    private companion object {
        const val MIN_LEFT = 180
        const val MIN_RIGHT = 280
        const val MIN_GRAPH = 352
    }
}

data class Settings(
    val theme: ThemeChoice = ThemeChoice.System,
    /** Folders whose repositories are all listed, including ones added to them later. */
    val folders: List<Path> = emptyList(),
    /** Repositories added one at a time. */
    val repositories: List<Path> = emptyList(),
    val lastRepository: Path? = null,
    /** The repositories opened most recently, newest first, starting with the open one. */
    val recent: List<Path> = emptyList(),
    /** Leave changes to spacing out of a file's changes. */
    val hideWhitespace: Boolean = false,
    val panels: PanelWidths = PanelWidths(),
    /** What's left out of each repository's graph. */
    val hidden: Map<Path, Hidden> = emptyMap(),
    /** The lists that are collapsed in each repository's tree, by title. */
    val collapsed: Map<Path, Set<String>> = emptyMap(),
)

/** Keeps [Settings] in a file between runs. */
class SettingsStore(private val file: Path = defaultFile()) {

    fun load(): Settings {
        if (!file.exists()) return Settings()

        val values = Properties().apply { file.inputStream().use { load(it.reader()) } }

        return Settings(
            theme = ThemeChoice.entries.find { it.name == values.getProperty(THEME) } ?: ThemeChoice.System,
            folders = values.paths(FOLDERS),
            repositories = values.paths(REPOSITORIES),
            lastRepository = values.paths(LAST).firstOrNull(),
            recent = values.paths(RECENT),
            hideWhitespace = values.getProperty(HIDE_WHITESPACE).toBoolean(),
            panels = PanelWidths().let { usual ->
                PanelWidths(
                    left = values.getProperty(LEFT_WIDTH)?.toIntOrNull() ?: usual.left,
                    right = values.getProperty(RIGHT_WIDTH)?.toIntOrNull() ?: usual.right,
                )
            },
            hidden = values.byRepository(HIDDEN).mapValues { Hidden.parse(it.value) },
            collapsed = values.byRepository(COLLAPSED).mapValues { it.value.split('\n').toSet() },
        )
    }

    fun save(settings: Settings) {
        val values = Properties().apply {
            setProperty(THEME, settings.theme.name)
            setProperty(FOLDERS, settings.folders.joinToString("\n"))
            setProperty(REPOSITORIES, settings.repositories.joinToString("\n"))
            setProperty(LAST, settings.lastRepository?.toString().orEmpty())
            setProperty(RECENT, settings.recent.joinToString("\n"))
            setProperty(HIDE_WHITESPACE, settings.hideWhitespace.toString())
            setProperty(LEFT_WIDTH, settings.panels.left.toString())
            setProperty(RIGHT_WIDTH, settings.panels.right.toString())
            settings.hidden.forEach { (root, hidden) -> setProperty("$HIDDEN$root", hidden.save()) }
            settings.collapsed.forEach { (root, titles) -> setProperty("$COLLAPSED$root", titles.joinToString("\n")) }
        }

        file.createParentDirectories().outputStream().use { stream ->
            stream.writer().use { values.store(it, null) }
        }
    }

    private fun Properties.paths(key: String): List<Path> =
        getProperty(key).orEmpty().split('\n').filter { it.isNotEmpty() }.map { Path.of(it) }

    /** Every value whose key is [prefix] and then a repository's folder. */
    private fun Properties.byRepository(prefix: String): Map<Path, String> =
        stringPropertyNames().filter { it.startsWith(prefix) }.associate { Path.of(it.removePrefix(prefix)) to getProperty(it) }

    companion object {
        private const val THEME = "theme"
        private const val FOLDERS = "folders"
        private const val REPOSITORIES = "repositories"
        private const val LAST = "lastRepository"
        private const val RECENT = "recent"
        private const val HIDE_WHITESPACE = "hideWhitespace"
        private const val LEFT_WIDTH = "leftWidth"
        private const val RIGHT_WIDTH = "rightWidth"
        private const val HIDDEN = "hidden."
        private const val COLLAPSED = "collapsed."

        private fun defaultFile(): Path {
            val home = Path.of(System.getProperty("user.home"))
            val os = System.getProperty("os.name").lowercase()
            val folder = when {
                "win" in os && "darwin" !in os -> System.getenv("APPDATA")?.let { Path.of(it) }
                "mac" in os -> home.resolve("Library/Application Support")
                else -> System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotEmpty() }?.let { Path.of(it) }
            } ?: home.resolve(".config")

            return folder.resolve("legit").resolve("settings.properties")
        }
    }
}

/** What adding a folder would bring in. */
sealed interface FolderContents {
    data class Single(val repository: Path) : FolderContents
    data class Several(val folder: Path, val repositories: List<Path>) : FolderContents
    data object Nothing : FolderContents
}

/** Finds the repositories in [folder]: the folder itself if it is one, or else those directly inside it. */
fun lookInside(folder: Path): FolderContents {
    if (!Files.isDirectory(folder)) return FolderContents.Nothing
    if (folder.isRepository()) return FolderContents.Single(folder)

    val inside = repositoriesIn(folder)

    return if (inside.isEmpty()) FolderContents.Nothing else FolderContents.Several(folder, inside)
}

fun repositoriesIn(folder: Path): List<Path> = try {
    Files.list(folder).use { children ->
        children.filter { it.isRepository() }.toList().sortedBy { it.fileName.toString().lowercase() }
    }
} catch (_: java.io.IOException) {
    emptyList()
}

/** A worktree has a `.git` file rather than a folder, so either counts. */
private fun Path.isRepository(): Boolean = resolve(".git").exists()

/** Reads a path as typed, where `~` stands for the home folder. */
fun parseFolder(text: String): Path? {
    val typed = text.trim()

    if (typed.isEmpty()) return null

    val home = System.getProperty("user.home")
    val full = if (typed == "~" || typed.startsWith("~/")) home + typed.drop(1) else typed

    return try {
        Path.of(full).takeIf { it.isAbsolute }?.normalize()
    } catch (_: java.nio.file.InvalidPathException) {
        null
    }
}

/** Opens a folder in whatever this computer uses to look through files. */
fun openInFileManager(folder: Path) {
    require(folder.isDirectory()) { "$folder isn't there" }

    if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
        Desktop.getDesktop().open(folder.toFile())
    } else {
        // Java needs GTK for this on Linux, which not every desktop has.
        // Whatever it starts may go on writing to these long after it's finished.
        ProcessBuilder("xdg-open", folder.toString()).redirectOutput(DISCARD).redirectError(DISCARD).start()
    }
}

/** Shortens the home folder to `~`. */
fun Path.display(): String {
    val home = Path.of(System.getProperty("user.home"))

    return when {
        this == home -> "~"
        startsWith(home) -> "~/" + home.relativize(this).joinToString("/")
        else -> toString()
    }
}
