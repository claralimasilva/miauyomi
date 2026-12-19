package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/** Miau Original: the same accent and surfaces used by Miauboxd. */
internal object TachiyomiColorScheme : BaseColorScheme() {

    override val darkScheme = darkColorScheme(
        primary = Color(0xFFFFB0D0),
        onPrimary = Color(0xFF551536),
        primaryContainer = Color(0xFF763052),
        onPrimaryContainer = Color(0xFFFFD8E8),
        inversePrimary = Color(0xFFC0447B),
        secondary = Color(0xFFFFB0D0), // Unread badge
        onSecondary = Color(0xFF551536), // Unread badge text
        secondaryContainer = Color(0xFF763052), // Navigation bar selector pill & pro
        onSecondaryContainer = Color(0xFFFFD8E8), // Navigation bar selector icon
        tertiary = Color(0xFF7ADC77), // Downloaded badge
        onTertiary = Color(0xFF003909), // Downloaded badge text
        tertiaryContainer = Color(0xFF005312),
        onTertiaryContainer = Color(0xFF95F990),
        background = Color(0xFF191419),
        onBackground = Color(0xFFF1E7ED),
        surface = Color(0xFF191419),
        onSurface = Color(0xFFF1E7ED),
        surfaceVariant = Color(0xFF302630), // Navigation bar background (ThemePrefWidget)
        onSurfaceVariant = Color(0xFFDBC6D0),
        surfaceTint = Color(0xFFFFB0D0),
        inverseSurface = Color(0xFFF1E7ED),
        inverseOnSurface = Color(0xFF191419),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        outline = Color(0xFFA28D98),
        outlineVariant = Color(0xFF594550),
        surfaceContainerLowest = Color(0xFF1C161D),
        surfaceContainerLow = Color(0xFF251E25),
        surfaceContainer = Color(0xFF302630), // Navigation bar background
        surfaceContainerHigh = Color(0xFF302630),
        surfaceContainerHighest = Color(0xFF3B2D39),
    )

    override val lightScheme = lightColorScheme(
        primary = Color(0xFFC0447B),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFFFD8E8),
        onPrimaryContainer = Color(0xFF390D29),
        inversePrimary = Color(0xFFFFB0D0),
        secondary = Color(0xFFC0447B), // Unread badge
        onSecondary = Color(0xFFFFFFFF), // Unread badge text
        secondaryContainer = Color(0xFFFFD8E8), // Navigation bar selector pill & progress indicator (remaining)
        onSecondaryContainer = Color(0xFF390D29), // Navigation bar selector icon
        tertiary = Color(0xFF006E1B), // Downloaded badge
        onTertiary = Color(0xFFFFFFFF), // Downloaded badge text
        tertiaryContainer = Color(0xFF95F990),
        onTertiaryContainer = Color(0xFF002203),
        background = Color(0xFFFFF3F7),
        onBackground = Color(0xFF191419),
        surface = Color(0xFFFFF3F7),
        onSurface = Color(0xFF191419),
        surfaceVariant = Color(0xFFFDE8F1), // Navigation bar background (ThemePrefWidget)
        onSurfaceVariant = Color(0xFF594550),
        surfaceTint = Color(0xFFC0447B),
        inverseSurface = Color(0xFF382733),
        inverseOnSurface = Color(0xFFFBEDF3),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        outline = Color(0xFF806874),
        outlineVariant = Color(0xFFDBC6D0),
        surfaceContainerLowest = Color(0xFFFFF9FB),
        surfaceContainerLow = Color(0xFFFFF0F5),
        surfaceContainer = Color(0xFFFDE8F1), // Navigation bar background
        surfaceContainerHigh = Color(0xFFFFFFFF),
        surfaceContainerHighest = Color(0xFFFFFFFF),
    )
}
