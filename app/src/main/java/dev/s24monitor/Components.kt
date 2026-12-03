package dev.s24monitor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun T(
    text: String,
    size: TextUnit = 14.sp,
    weight: FontWeight = FontWeight.Normal,
    color: Color = LocalStyle.current.p.text,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
) {
    Text(
        text, modifier, color = color, fontSize = size, fontWeight = weight,
        fontFamily = if (mono) FontFamily.Monospace else null,
    )
}

@Composable
fun AppBackground(content: @Composable BoxScope.() -> Unit) {
    val p = LocalStyle.current.p
    val brush: Brush = p.bgBrush ?: SolidColor(p.bg)
    Box(Modifier.fillMaxSize().background(brush), content = content)
}

@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val st = LocalStyle.current
    var m = modifier.clip(st.cardShape).background(st.p.card)
    if (st.glass) {
        m = m.background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.20f), Color.Transparent)))
    }
    val border = st.p.border
    if (border != null) m = m.border(1.dp, border, st.cardShape)
    Column(m.padding(st.pad), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (title != null) T(title, 15.sp, FontWeight.SemiBold, st.p.sub)
        content()
    }
}

enum class BtnKind { PRIMARY, SECONDARY, DANGER }

@Composable
fun AppButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: BtnKind = BtnKind.PRIMARY,
    enabled: Boolean = true,
) {
    val st = LocalStyle.current
    val p = st.p
    val bg = when (kind) {
        BtnKind.PRIMARY -> p.accent
        BtnKind.SECONDARY -> p.soft
        BtnKind.DANGER -> p.bad.copy(alpha = 0.16f)
    }
    val fg = when (kind) {
        BtnKind.PRIMARY -> p.onAccent
        BtnKind.SECONDARY -> p.text
        BtnKind.DANGER -> p.bad
    }
    var m = modifier.heightIn(min = 48.dp).alpha(if (enabled) 1f else 0.45f).clip(st.btnShape).background(bg)
    val border = p.border
    if (st.glass && kind != BtnKind.PRIMARY && border != null) m = m.border(1.dp, border, st.btnShape)
    Box(
        m.clickable(enabled = enabled, onClick = onClick).padding(horizontal = 22.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) { T(text, 15.sp, FontWeight.SemiBold, fg) }
}

@Composable
fun AppField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    kb: KeyboardType = KeyboardType.Text,
) {
    val st = LocalStyle.current
    val p = st.p
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        T(label, 13.sp, color = p.sub)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = p.text, fontSize = 16.sp),
            cursorBrush = SolidColor(p.accent),
            keyboardOptions = KeyboardOptions(keyboardType = kb),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clip(st.fieldShape).background(p.soft)
                .padding(horizontal = 14.dp, vertical = 13.dp),
        )
    }
}

@Composable
fun Meter(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    val p = LocalStyle.current.p
    Box(modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(50)).background(p.track)) {
        Box(
            Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight()
                .clip(RoundedCornerShape(50)).background(color)
        )
    }
}

@Composable
fun Spark(values: List<Float>, color: Color, modifier: Modifier = Modifier, maxV: Float = 125f) {
    Canvas(modifier) {
        if (values.size < 2) return@Canvas
        val w = size.width
        val h = size.height
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = w * i / (values.size - 1)
            val y = h - (v / maxV).coerceIn(0f, 1f) * h
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun Stat(label: String, value: String, modifier: Modifier = Modifier, color: Color = LocalStyle.current.p.text) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        T(label, 12.sp, color = LocalStyle.current.p.sub)
        T(value, 22.sp, FontWeight.SemiBold, color)
    }
}

@Composable
fun tempColor(v: Float?, warn: Float, bad: Float): Color {
    val p = LocalStyle.current.p
    return when {
        v == null -> p.text
        v >= bad -> p.bad
        v >= warn -> p.warn
        else -> p.good
    }
}
