package dev.s24monitor

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

class Palette(
    val bg: Color,
    val bgBrush: Brush?,
    val card: Color,
    val border: Color?,
    val text: Color,
    val sub: Color,
    val accent: Color,
    val onAccent: Color,
    val soft: Color,
    val good: Color,
    val warn: Color,
    val bad: Color,
    val track: Color,
)

class Style(
    val kind: ThemeKind,
    val p: Palette,
    val cardShape: Shape,
    val btnShape: Shape,
    val fieldShape: Shape,
    val pad: Dp,
    val glass: Boolean,
)

val LocalStyle = staticCompositionLocalOf<Style> { error("Style not provided") }

fun buildStyle(kind: ThemeKind, dark: Boolean): Style = when (kind) {
    ThemeKind.ONE_UI -> Style(
        kind = kind,
        p = if (dark) Palette(
            bg = Color(0xFF000000), bgBrush = null, card = Color(0xFF1E1E1E), border = null,
            text = Color(0xFFF2F2F2), sub = Color(0xFF9A9A9A),
            accent = Color(0xFF3E91FF), onAccent = Color.White, soft = Color(0xFF303030),
            good = Color(0xFF4CD08A), warn = Color(0xFFFFB84D), bad = Color(0xFFFF6B6B),
            track = Color(0xFF353535),
        ) else Palette(
            bg = Color(0xFFF4F4F4), bgBrush = null, card = Color.White, border = null,
            text = Color(0xFF111111), sub = Color(0xFF6E6E6E),
            accent = Color(0xFF3E91FF), onAccent = Color.White, soft = Color(0xFFEDEDED),
            good = Color(0xFF1FA463), warn = Color(0xFFE08A00), bad = Color(0xFFE5484D),
            track = Color(0xFFE6E6E6),
        ),
        cardShape = RoundedCornerShape(28.dp),
        btnShape = RoundedCornerShape(percent = 50),
        fieldShape = RoundedCornerShape(16.dp),
        pad = 20.dp,
        glass = false,
    )
    ThemeKind.IOS -> Style(
        kind = kind,
        p = if (dark) Palette(
            bg = Color(0xFF0A1530),
            bgBrush = Brush.linearGradient(listOf(Color(0xFF0A1530), Color(0xFF1B1140), Color(0xFF082B3A))),
            card = Color(0x1FFFFFFF), border = Color(0x40FFFFFF),
            text = Color.White, sub = Color(0xB3EBEBF5),
            accent = Color(0xFF0A84FF), onAccent = Color.White, soft = Color(0x26FFFFFF),
            good = Color(0xFF30D158), warn = Color(0xFFFFD60A), bad = Color(0xFFFF453A),
            track = Color(0x26FFFFFF),
        ) else Palette(
            bg = Color(0xFFDCEBFF),
            bgBrush = Brush.linearGradient(listOf(Color(0xFFDCEBFF), Color(0xFFEFE6FF), Color(0xFFFFE8F0))),
            card = Color(0x99FFFFFF), border = Color(0xCCFFFFFF),
            text = Color(0xFF111114), sub = Color(0xFF5E5E66),
            accent = Color(0xFF007AFF), onAccent = Color.White, soft = Color(0x80FFFFFF),
            good = Color(0xFF248A3D), warn = Color(0xFFB25000), bad = Color(0xFFD70015),
            track = Color(0x1A000000),
        ),
        cardShape = RoundedCornerShape(32.dp),
        btnShape = RoundedCornerShape(percent = 50),
        fieldShape = RoundedCornerShape(18.dp),
        pad = 20.dp,
        glass = true,
    )
}
