package legit.app.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException

/** Whether the computer is set to show less movement. */
val LocalReducedMotion = staticCompositionLocalOf { false }

/** Asks again whenever [isFocused] changes, in case it was switched meanwhile. */
@Composable
fun isMotionReduced(isFocused: Boolean): Boolean {
    val isReduced by produceState(false, isFocused) { value = runInterruptible(Dispatchers.IO) { readMotionSetting() } }

    return isReduced
}

private fun readMotionSetting(): Boolean {
    val system = System.getProperty("os.name")

    return when {
        system.startsWith("Linux") -> ask("gsettings", "get", "org.gnome.desktop.interface", "enable-animations") == "false"
        system.startsWith("Mac") -> ask("defaults", "read", "com.apple.universalaccess", "reduceMotion") == "1"
        system.startsWith("Windows") ->
            ask("reg", "query", "HKCU\\Control Panel\\Desktop\\WindowMetrics", "/v", "MinAnimate").endsWith(" 0")
        else -> false
    }
}

private fun ask(vararg command: String): String = try {
    ProcessBuilder(*command).redirectErrorStream(true).start().inputStream.readBytes().decodeToString().trim()
} catch (_: IOException) {
    ""
}
