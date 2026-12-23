package legit.app.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException

/**
 * Whether the computer is set to dark. Compose can't tell on Linux, so the desktop is asked there, and asked again
 * whenever [isFocused] changes in case it was switched meanwhile.
 */
@Composable
fun isComputerDark(isFocused: Boolean): Boolean {
    val linux by produceState<Boolean?>(null, isFocused) { value = readLinuxSetting() }

    return linux ?: isSystemInDarkTheme()
}

private suspend fun readLinuxSetting(): Boolean? {
    if (!System.getProperty("os.name").startsWith("Linux")) return null

    return runInterruptible(Dispatchers.IO) {
        try {
            val process = ProcessBuilder(
                "gdbus", "call", "--session", "--timeout", "2",
                "--dest", "org.freedesktop.portal.Desktop",
                "--object-path", "/org/freedesktop/portal/desktop",
                "--method", "org.freedesktop.portal.Settings.Read",
                "org.freedesktop.appearance", "color-scheme",
            ).redirectErrorStream(true).start()

            parseColourScheme(process.inputStream.readBytes().decodeToString())
        } catch (_: IOException) {
            null
        }
    }
}

/** The answer looks like `(<<uint32 1>>,)`, where 1 is dark, 2 is light and 0 is no preference. */
internal fun parseColourScheme(answer: String): Boolean? =
    Regex("uint32 (\\d)").find(answer)?.groupValues?.get(1)?.let { it == "1" }
