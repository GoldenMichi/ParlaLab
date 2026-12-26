package com.parlalab.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Colores con significado: pregunta, respuesta, cada personaje, acierto y error. */
@Immutable
data class Meaning(
    val question: Color, val answer: Color, val good: Color, val fair: Color, val bad: Color, val characters: List<Color>
)

private val lightMeaning = Meaning(
    question = Color(0xFF1F5FBF), answer = Color(0xFF7A3E9D), good = Color(0xFF1B7A4B), fair = Color(0xFF8F5B00), bad = Color(0xFFB3261E),
    characters = listOf(Color(0xFF00696D), Color(0xFF9A4600), Color(0xFF5B4FA8), Color(0xFF4F6600), Color(0xFF9C2F66), Color(0xFF335F8A))
)
private val darkMeaning = Meaning(
    question = Color(0xFF9CC2FF), answer = Color(0xFFDDB3F5), good = Color(0xFF7FD6A4), fair = Color(0xFFF2BE6A), bad = Color(0xFFFFB4AB),
    characters = listOf(Color(0xFF7ED5D9), Color(0xFFFFB782), Color(0xFFC8BFFF), Color(0xFFBFD37A), Color(0xFFFFB0D0), Color(0xFFA4CBF5))
)

private val LocalMeaning = staticCompositionLocalOf { lightMeaning }
val meaning: Meaning @Composable get() = LocalMeaning.current

private val light = lightColorScheme(
    primary = Color(0xFF16324F), onPrimary = Color.White, primaryContainer = Color(0xFFD6E4F5), onPrimaryContainer = Color(0xFF0B2239),
    secondary = Color(0xFF8A5200), onSecondary = Color.White, secondaryContainer = Color(0xFFFFE2B8), onSecondaryContainer = Color(0xFF2E1A00),
    background = Color(0xFFF6F7FA), onBackground = Color(0xFF17202A), surface = Color(0xFFF6F7FA), onSurface = Color(0xFF17202A),
    surfaceVariant = Color(0xFFE4E9EF), onSurfaceVariant = Color(0xFF44505C), surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFE9EDF2), outline = Color(0xFF74808C), outlineVariant = Color(0xFFCBD3DB),
    error = Color(0xFFB3261E), errorContainer = Color(0xFFFCE4E1), onErrorContainer = Color(0xFF5C100B)
)
private val dark = darkColorScheme(
    primary = Color(0xFFA9CBF0), onPrimary = Color(0xFF0B2239), primaryContainer = Color(0xFF234362), onPrimaryContainer = Color(0xFFD6E4F5),
    secondary = Color(0xFFFFC26E), onSecondary = Color(0xFF402600), secondaryContainer = Color(0xFF5C3A08), onSecondaryContainer = Color(0xFFFFE2B8),
    background = Color(0xFF0F151C), onBackground = Color(0xFFE2E8EE), surface = Color(0xFF0F151C), onSurface = Color(0xFFE2E8EE),
    surfaceVariant = Color(0xFF2A343E), onSurfaceVariant = Color(0xFFB9C4CE), surfaceContainer = Color(0xFF19222B),
    surfaceContainerHigh = Color(0xFF202B35), surfaceContainerHighest = Color(0xFF2A3641), outline = Color(0xFF87939F), outlineVariant = Color(0xFF3A4651),
    error = Color(0xFFFFB4AB), errorContainer = Color(0xFF5C1D18), onErrorContainer = Color(0xFFFFDAD6)
)

@Composable
fun ParlaTheme(content: @Composable () -> Unit) {
    val isDark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalMeaning provides if (isDark) darkMeaning else lightMeaning) {
        MaterialTheme(colorScheme = if (isDark) dark else light, content = content)
    }
}
