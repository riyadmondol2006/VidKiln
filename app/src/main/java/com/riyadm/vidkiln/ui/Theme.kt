package com.riyadm.vidkiln.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.riyadm.vidkiln.R
import com.riyadm.vidkiln.model.Kind

/** Neutral greys around the picture so colour judgements stay honest; ember is reserved for the playhead and primary actions. */
@Immutable data class Palette(val dark: Boolean, val bg: Color, val surface: Color, val raised: Color, val line: Color, val text: Color, val muted: Color, val accent: Color, val onAccent: Color, val gold: Color, val danger: Color)

private val Dark = Palette(true, Color(0xFF121114), Color(0xFF1B1A1F), Color(0xFF28262E), Color(0xFF38353F), Color(0xFFF3F0EC), Color(0xFFABA5B1), Color(0xFFFF6A3D), Color(0xFF210B03), Color(0xFFFFC23D), Color(0xFFFF7A72))
private val Light = Palette(false, Color(0xFFF6F4F1), Color(0xFFFFFFFF), Color(0xFFEAE6E1), Color(0xFFD5CFC8), Color(0xFF1D1A20), Color(0xFF625C67), Color(0xFFCF3C12), Color(0xFFFFFFFF), Color(0xFF9A6200), Color(0xFFB3261E))
val LocalPalette = staticCompositionLocalOf { Dark }
val pal: Palette @Composable get() = LocalPalette.current

/** Track colours, named after glazes. The same hue marks a kind everywhere in the app. */
fun Kind.glaze(): Color = when (this) { Kind.VIDEO, Kind.IMAGE, Kind.COLOR -> Color(0xFF4E8F6A); Kind.TEXT -> Color(0xFF946410); Kind.STICKER -> Color(0xFFBC4672); Kind.DRAW -> Color(0xFF1F7F76); Kind.EFFECT -> Color(0xFF7B61D1); Kind.AUDIO -> Color(0xFF3E74D6); Kind.GROUP -> Color(0xFFA9603C); Kind.NULL -> Color(0xFF6D6877) }

private fun geist(w: Int) = Font(R.font.geist, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
private val Ui = FontFamily(geist(400), geist(500), geist(600), geist(700))
val Display = FontFamily(Font(R.font.bricolage, FontWeight(700), variationSettings = FontVariation.Settings(FontVariation.weight(700))), Font(R.font.bricolage, FontWeight(600), variationSettings = FontVariation.Settings(FontVariation.weight(600))))
/** Fixed-width digits for timecodes and values. */
val Digits = TextStyle(fontFamily = Ui, fontWeight = FontWeight(500), fontSize = 13.sp, fontFeatureSettings = "tnum")

private val Type = Typography().let { t ->
    fun TextStyle.ui(w: Int, s: Int, l: Int) = copy(fontFamily = Ui, fontWeight = FontWeight(w), fontSize = s.sp, lineHeight = l.sp, letterSpacing = 0.em)
    t.copy(headlineLarge = t.headlineLarge.copy(fontFamily = Display, fontWeight = FontWeight(700), fontSize = 30.sp, lineHeight = 34.sp, letterSpacing = (-.02).em), headlineMedium = t.headlineMedium.copy(fontFamily = Display, fontWeight = FontWeight(700), fontSize = 24.sp, lineHeight = 28.sp, letterSpacing = (-.015).em), titleLarge = t.titleLarge.copy(fontFamily = Display, fontWeight = FontWeight(600), fontSize = 20.sp, lineHeight = 25.sp, letterSpacing = (-.01).em),
        titleMedium = t.titleMedium.ui(600, 16, 22), titleSmall = t.titleSmall.ui(600, 14, 19), bodyLarge = t.bodyLarge.ui(400, 16, 24), bodyMedium = t.bodyMedium.ui(400, 14, 20), bodySmall = t.bodySmall.ui(400, 13, 18), labelLarge = t.labelLarge.ui(600, 14, 20), labelMedium = t.labelMedium.ui(500, 12, 16), labelSmall = t.labelSmall.ui(500, 11, 14))
}

@Composable fun VidKilnTheme(mode: String, content: @Composable () -> Unit) {
    val dark = when (mode) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }; val p = if (dark) Dark else Light
    val c = if (dark) darkColorScheme(primary = p.accent, onPrimary = p.onAccent, primaryContainer = Color(0xFF4A1F10), onPrimaryContainer = Color(0xFFFFDBCF), secondary = p.muted, secondaryContainer = p.raised, onSecondaryContainer = p.text, background = p.bg, onBackground = p.text, surface = p.surface, onSurface = p.text, surfaceVariant = p.raised, onSurfaceVariant = p.muted, outline = p.line, outlineVariant = p.line, error = p.danger, inverseSurface = if (dark) Color(0xFFF3F0EC) else Color(0xFF2A272F), inverseOnSurface = if (dark) Color(0xFF1D1A20) else Color(0xFFF6F4F1), inversePrimary = if (dark) Color(0xFFB3360F) else Color(0xFFFFB59B), surfaceContainer = p.surface, surfaceContainerLow = p.surface, surfaceContainerHigh = p.raised, surfaceContainerHighest = p.raised, surfaceContainerLowest = p.bg)
    else lightColorScheme(primary = p.accent, onPrimary = p.onAccent, primaryContainer = Color(0xFFFFDBCF), onPrimaryContainer = Color(0xFF3A0B00), secondary = p.muted, secondaryContainer = p.raised, onSecondaryContainer = p.text, background = p.bg, onBackground = p.text, surface = p.surface, onSurface = p.text, surfaceVariant = p.raised, onSurfaceVariant = p.muted, outline = p.line, outlineVariant = p.line, error = p.danger, inverseSurface = if (dark) Color(0xFFF3F0EC) else Color(0xFF2A272F), inverseOnSurface = if (dark) Color(0xFF1D1A20) else Color(0xFFF6F4F1), inversePrimary = if (dark) Color(0xFFB3360F) else Color(0xFFFFB59B), surfaceContainer = p.surface, surfaceContainerLow = p.surface, surfaceContainerHigh = p.raised, surfaceContainerHighest = p.raised, surfaceContainerLowest = p.bg)
    CompositionLocalProvider(LocalPalette provides p) { MaterialTheme(c, typography = Type, shapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp), extraLarge = RoundedCornerShape(24.dp)), content = content) }
}
