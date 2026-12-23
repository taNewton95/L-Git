package legit.app.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.sp

@Immutable
data class Colours(
    val isDark: Boolean,
    /** Behind the panels. */
    val back: Color,
    val panel: Color,
    /** Menus, dialogs and the shaded headers. */
    val raised: Color,
    val line: Color,
    val outline: Color,
    val text: Color,
    val dim: Color,
    val faint: Color,
    val primary: Color,
    val onPrimary: Color,
    val tonal: Color,
    val onTonal: Color,
    val selected: Color,
    val added: Color,
    val removed: Color,
    val inverse: Color,
    val onInverse: Color,
    val statusAdded: Color,
    val statusDeleted: Color,
    val statusChanged: Color,
    val statusRenamed: Color,
    val onStatus: Color,
    /** The heading of each part of a file. */
    val band: Color,
    val warning: Color,
    val merged: Color,
    /** The two sides of a conflict: behind the lines, and the stripe over each side. */
    val ours: Color,
    val oursStripe: Color,
    val theirs: Color,
    val theirsStripe: Color,
    /** Where one side of a conflict has nothing. */
    val blank: Color,
    val code: CodeColours,
    /** The pastel lines of the graph, the only place these are used. */
    val graph: List<Color>,
) {
    /** Text on top of a [graph] colour, which is pale in both themes. */
    val onGraph: Color get() = Color(0xFF1D2630)
}

/** Behind changed lines: the line, its numbers, and the words that differ. Then the colours of the code itself. */
@Immutable
data class CodeColours(
    val gutter: Color,
    val addedLine: Color,
    val addedGutter: Color,
    val addedWord: Color,
    val removedLine: Color,
    val removedGutter: Color,
    val removedWord: Color,
    val keyword: Color,
    val text: Color,
    val number: Color,
    val comment: Color,
)

private val Dark = Colours(
    isDark = true,
    back = Color(0xFF111318),
    panel = Color(0xFF1B1E23),
    raised = Color(0xFF2B2E35),
    line = Color(0xFF33363D),
    outline = Color(0xFF8E9099),
    text = Color(0xFFE2E2E9),
    dim = Color(0xFFC0C3CD),
    faint = Color(0xFFA0A3AD),
    primary = Color(0xFFAAC7FF),
    onPrimary = Color(0xFF0A305F),
    tonal = Color(0xFF3E4759),
    onTonal = Color(0xFFDAE2F9),
    selected = Color(0xFF36415A),
    added = Color(0xFF9BD5A0),
    removed = Color(0xFFFFB4AB),
    inverse = Color(0xFFE2E2E9),
    onInverse = Color(0xFF2E3036),
    statusAdded = Color(0xFF8FD19A),
    statusDeleted = Color(0xFFFF9D94),
    statusChanged = Color(0xFFF0C060),
    statusRenamed = Color(0xFFB9A5FF),
    onStatus = Color(0xFF16181C),
    band = Color(0xFF24272D),
    warning = Color(0xFFECC06C),
    merged = Color(0xFFCDB8FF),
    ours = Color(0xFF253A56),
    oursStripe = Color(0xFFAAC7FF),
    theirs = Color(0xFF46381D),
    theirsStripe = Color(0xFFECC06C),
    blank = Color(0xFF282B31),
    code = CodeColours(
        gutter = Color(0xFF20242A),
        addedLine = Color(0xFF1F3126),
        addedGutter = Color(0xFF294533),
        addedWord = Color(0xFF2B5236),
        removedLine = Color(0xFF38252A),
        removedGutter = Color(0xFF533036),
        removedWord = Color(0xFF692F37),
        keyword = Color(0xFFC9B8FF),
        text = Color(0xFFA5D6A7),
        number = Color(0xFFF5BD8F),
        comment = Color(0xFF9A9DA7),
    ),
    graph = listOf(
        Color(0xFF9CC8F0), Color(0xFFF7C5A0), Color(0xFFB5DDA3), Color(0xFFEFB4DA),
        Color(0xFFF5B0B5), Color(0xFF9BDAC8), Color(0xFFC5B4EE), Color(0xFFECD68E),
    ),
)

private val Light = Colours(
    isDark = false,
    back = Color(0xFFEFF1F8),
    panel = Color(0xFFFFFFFF),
    raised = Color(0xFFECEEF5),
    line = Color(0xFFE1E3EA),
    outline = Color(0xFF74777F),
    text = Color(0xFF191C20),
    dim = Color(0xFF44474E),
    faint = Color(0xFF62656E),
    primary = Color(0xFF2F5DA8),
    onPrimary = Color(0xFFFFFFFF),
    tonal = Color(0xFFD9E3F8),
    onTonal = Color(0xFF2B3A55),
    selected = Color(0xFFD6E3FF),
    added = Color(0xFF256B33),
    removed = Color(0xFFBA1A1A),
    inverse = Color(0xFF2E3036),
    onInverse = Color(0xFFF0F0F7),
    statusAdded = Color(0xFF2B7A3B),
    statusDeleted = Color(0xFFC62828),
    statusChanged = Color(0xFFA86400),
    statusRenamed = Color(0xFF6B46C1),
    onStatus = Color(0xFFFFFFFF),
    band = Color(0xFFF5F6FB),
    warning = Color(0xFF7D5700),
    merged = Color(0xFF6B3FB5),
    ours = Color(0xFFE0EBFF),
    oursStripe = Color(0xFF2F5DA8),
    theirs = Color(0xFFFDEFD2),
    theirsStripe = Color(0xFFA87400),
    blank = Color(0xFFEEF0F6),
    code = CodeColours(
        gutter = Color(0xFFF7F8FC),
        addedLine = Color(0xFFEDF8EF),
        addedGutter = Color(0xFFD2EDD7),
        addedWord = Color(0xFFB4E2BC),
        removedLine = Color(0xFFFEF1F0),
        removedGutter = Color(0xFFFAD9D6),
        removedWord = Color(0xFFF7BDB8),
        keyword = Color(0xFF5B3FA8),
        text = Color(0xFF256B33),
        number = Color(0xFF8F4A00),
        comment = Color(0xFF666A73),
    ),
    graph = listOf(
        Color(0xFF86B9E6), Color(0xFFF3B78C), Color(0xFFA3D08F), Color(0xFFE6A3CF),
        Color(0xFFF0A0A6), Color(0xFF86CDB9), Color(0xFFB7A3E3), Color(0xFFDFC674),
    ),
)

private val LocalColours = staticCompositionLocalOf<Colours> { error("LegitTheme is missing") }

/** These come with the app, so it looks the same on every computer. Weights in between use the nearest of the two. */
private val Sans = FontFamily(
    Font("fonts/NotoSans-Regular.ttf", FontWeight.Normal),
    Font("fonts/NotoSans-Bold.ttf", FontWeight.Bold),
)
private val Mono = FontFamily(
    Font("fonts/NotoSansMono-Regular.ttf", FontWeight.Normal),
    Font("fonts/NotoSansMono-Bold.ttf", FontWeight.Bold),
)

/** The text sizes used across the app. */
object TextStyles {
    val body = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontFamily = Sans)
    val small = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontFamily = Sans)
    val caption = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, fontFamily = Sans)
    val name = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontFamily = Sans)
    val title = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontFamily = Sans)
    val heading = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontFamily = Sans)
    val code = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, fontFamily = Mono)
    val diff = TextStyle(fontSize = 12.sp, lineHeight = 19.sp, fontFamily = Mono)
}

object LegitTheme {
    val colours: Colours @Composable get() = LocalColours.current
}

/** For Material's own controls. */
private val typography = Typography().run {
    copy(
        displayLarge = displayLarge.copy(fontFamily = Sans),
        displayMedium = displayMedium.copy(fontFamily = Sans),
        displaySmall = displaySmall.copy(fontFamily = Sans),
        headlineLarge = headlineLarge.copy(fontFamily = Sans),
        headlineMedium = headlineMedium.copy(fontFamily = Sans),
        headlineSmall = headlineSmall.copy(fontFamily = Sans),
        titleLarge = titleLarge.copy(fontFamily = Sans),
        titleMedium = titleMedium.copy(fontFamily = Sans),
        titleSmall = titleSmall.copy(fontFamily = Sans),
        bodyLarge = TextStyles.body,
        bodyMedium = bodyMedium.copy(fontFamily = Sans),
        bodySmall = TextStyles.small,
        labelLarge = TextStyles.body,
        labelMedium = labelMedium.copy(fontFamily = Sans),
        labelSmall = labelSmall.copy(fontFamily = Sans),
    )
}

@Composable
fun LegitTheme(isDark: Boolean, content: @Composable () -> Unit) {
    val colours = if (isDark) Dark else Light
    val base = if (isDark) darkColorScheme() else lightColorScheme()

    MaterialTheme(
        colorScheme = base.copy(
            primary = colours.primary,
            onPrimary = colours.onPrimary,
            secondaryContainer = colours.tonal,
            onSecondaryContainer = colours.onTonal,
            background = colours.back,
            onBackground = colours.text,
            surface = colours.panel,
            onSurface = colours.text,
            onSurfaceVariant = colours.dim,
            surfaceContainer = colours.raised,
            surfaceContainerHigh = colours.raised,
            surfaceTint = colours.panel,
            outline = colours.outline,
            outlineVariant = colours.line,
            error = colours.removed,
        ),
        typography = typography,
    ) {
        CompositionLocalProvider(LocalColours provides colours, content = content)
    }
}
