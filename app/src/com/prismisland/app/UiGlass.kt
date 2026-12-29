package com.prismisland.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.SwitchDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassMaterials
import top.yukonga.miuix.kmp.material.GlassShape

/**
 * v1.7.0 — componentes da interface da referência dele
 * (imagem 2026-12-26): azul-marinho escuro, gradientes azul/roxo,
 * cartões de vidro fosco com bordas luminosas azuladas.
 *
 * O vidro é o miuix-glass REAL (top.yukonga.miuix.kmp:miuix-glass
 * 0.9.5-rc06): glassPanel amostra o fundo via backdrop e aplica
 * blur/refração com RuntimeShader (Android 13+; abaixo cai no
 * fallback opaco da própria lib). Transparência/blur/cantos das
 * preferências entram de verdade: alpha do painel, blurRadius do
 * material e raio do GlassShape.
 */
object PrismColors {
    val bgDeep = Color(0xFF030B1E)
    val bgNavy = Color(0xFF071633)
    val bgBlue = Color(0xFF0A2A66)
    val purple = Color(0xFF7B4DFF)
    val violet = Color(0xFFB04DFF)
    val blue = Color(0xFF2B8CFF)
    val cyan = Color(0xFF35C4FF)
    val green = Color(0xFF2EE66B)
    val red = Color(0xFFFF6B6B)
    val white = Color.White
    val whiteSoft = Color(0xB8FFFFFF)
    val whiteFaint = Color(0x80FFFFFF)
    val cardFallback = Color(0xCC0D1E42)

    fun accent(index: Int): Color = when (index) {
        1 -> purple
        2 -> Color(0xFF2BD97B)
        3 -> Color(0xFFFF5CA8)
        else -> blue
    }
}

/** Estado do vidro vindo das preferências (Personalização). */
data class GlassPrefs(
    val transparency: Int = 80,
    val blur: Int = 60,
    val corners: Int = 100,
    val liquidGlass: Boolean = true,
    val accent: Int = 0,
    val animSpeed: Int = 100,
) {
    val accentColor: Color get() = PrismColors.accent(accent)
    fun cornerDp(base: Float): Dp = (base * corners / 100f).dp
}

val LocalGlassPrefs = compositionLocalOf { GlassPrefs() }
val LocalBackdrop = compositionLocalOf<Backdrop?> { null }

/** Fundo azul-marinho com ondas/gradientes azul-roxo da referência. */
@Composable
fun PrismBackground(accent: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxSize()) {
        drawRect(
            Brush.verticalGradient(
                listOf(PrismColors.bgDeep, PrismColors.bgNavy, PrismColors.bgBlue, PrismColors.bgDeep)
            )
        )
        // brilhos suaves (o backdrop do vidro amostra isto)
        drawCircle(
            Brush.radialGradient(listOf(accent.copy(alpha = 0.55f), Color.Transparent)),
            radius = size.width * 0.85f,
            center = Offset(size.width * 0.15f, size.height * 0.08f)
        )
        drawCircle(
            Brush.radialGradient(listOf(PrismColors.violet.copy(alpha = 0.45f), Color.Transparent)),
            radius = size.width * 0.9f,
            center = Offset(size.width * 0.95f, size.height * 0.30f)
        )
        drawCircle(
            Brush.radialGradient(listOf(PrismColors.cyan.copy(alpha = 0.40f), Color.Transparent)),
            radius = size.width * 0.95f,
            center = Offset(size.width * 0.55f, size.height * 1.02f)
        )
        // ondas luminosas
        for ((i, alpha) in listOf(0.35f, 0.22f, 0.14f).withIndex()) {
            val yBase = size.height * (0.16f + i * 0.34f)
            val path = Path().apply {
                moveTo(-size.width * 0.1f, yBase)
                cubicTo(
                    size.width * 0.3f, yBase - size.height * 0.10f,
                    size.width * 0.55f, yBase + size.height * 0.08f,
                    size.width * 1.1f, yBase - size.height * 0.05f
                )
            }
            drawPath(
                path,
                Brush.horizontalGradient(
                    listOf(Color.Transparent, accent.copy(alpha = alpha),
                        PrismColors.violet.copy(alpha = alpha), Color.Transparent)
                ),
                style = Stroke(width = size.width * 0.055f, cap = StrokeCap.Round)
            )
        }
    }
}

/** Cartão de vidro fosco (miuix-glass real) com borda luminosa. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerBase: Float = 26f,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val prefs = LocalGlassPrefs.current
    val backdrop = LocalBackdrop.current
    val corner = prefs.cornerDp(cornerBase).coerceAtMost(48.dp)
    val shape = GlassShape(corner)
    val alpha = 0.35f + 0.65f * (prefs.transparency / 100f)
    val material = GlassMaterials.puredThinGlass(isDark = true)
        .copy(blurRadius = (4f + prefs.blur * 0.36f).dp)
    var m = modifier
        .fillMaxWidth()
        .glassPanel(
            backdrop = if (prefs.liquidGlass) backdrop else null,
            shape = shape,
            style = GlassDefaults.style(isDark = true),
            alpha = alpha,
            material = material,
            stroke = GlassEdgeStrokes.forTheme(isDark = true),
            shading = true,
            fallback = Modifier
                .clip(RoundedCornerShape(corner))
                .background(PrismColors.cardFallback)
                .border(
                    1.dp,
                    Brush.verticalGradient(
                        listOf(Color(0x66BFE0FF), Color(0x223D7BFF), Color(0x552B8CFF))
                    ),
                    RoundedCornerShape(corner)
                ),
        )
    if (onClick != null) m = m.clickable { onClick() }
    Box(m.padding(horizontal = 20.dp, vertical = 18.dp)) { content() }
}

@Composable
fun GlassButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val prefs = LocalGlassPrefs.current
    val backdrop = LocalBackdrop.current
    val corner = prefs.cornerDp(999f).coerceAtMost(32.dp)
    val shape = GlassShape(corner)
    Box(
        modifier
            .fillMaxWidth()
            .glassPanel(
                backdrop = if (prefs.liquidGlass && !primary) backdrop else null,
                shape = shape,
                style = GlassDefaults.style(isDark = true),
                alpha = if (enabled) 1f else 0.45f,
                material = GlassMaterials.puredThinGlass(isDark = true),
                stroke = GlassEdgeStrokes.forTheme(isDark = true),
                shading = false,
                fallback = Modifier
                    .clip(RoundedCornerShape(corner))
                    .background(
                        if (primary) Brush.horizontalGradient(
                            listOf(prefs.accentColor, PrismColors.purple)
                        ) else Brush.verticalGradient(
                            listOf(Color(0x40FFFFFF), Color(0x14FFFFFF))
                        )
                    )
                    .border(1.dp, Color(0x55BFE0FF), RoundedCornerShape(corner)),
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 18.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (enabled) PrismColors.white else PrismColors.whiteFaint,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

/** Linha título+subtítulo+switch (Miuix Switch real, azul da referência). */
@Composable
fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    icon: (@Composable () -> Unit)? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    val accent = LocalGlassPrefs.current.accentColor
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Box(
                Modifier.size(46.dp).clip(CircleShape)
                    .background(Color(0x332B8CFF))
                    .border(1.dp, Color(0x44BFE0FF), CircleShape),
                contentAlignment = Alignment.Center
            ) { icon() }
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = PrismColors.white, fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold)
            if (subtitle.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = PrismColors.whiteSoft, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.switchColors(
                checkedTrackColor = accent,
                checkedThumbColor = Color.White,
                uncheckedTrackColor = Color(0xFF2A3D66),
                uncheckedThumbColor = Color(0xFFB9C8E8),
            )
        )
    }
}

/** Logo prisma triangular azul/roxo da referência, desenhado em Canvas. */
@Composable
fun PrismLogo(size: Dp = 84.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val top = Offset(w * 0.52f, h * 0.04f)
        val left = Offset(w * 0.06f, h * 0.88f)
        val right = Offset(w * 0.96f, h * 0.88f)
        val inner = Offset(w * 0.52f, h * 0.62f)
        fun tri(a: Offset, b: Offset, c: Offset, brush: Brush) {
            drawPath(Path().apply {
                moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); close()
            }, brush)
        }
        tri(top, left, inner, Brush.linearGradient(
            listOf(Color(0xFF7FD4FF), Color(0xFF2B8CFF), Color(0xFF5B4DFF))))
        tri(top, inner, right, Brush.linearGradient(
            listOf(Color(0xFFB04DFF), Color(0xFF7B4DFF), Color(0xFF2B4DFF))))
        tri(left, right, inner, Brush.linearGradient(
            listOf(Color(0xFF2B8CFF), Color(0xFF8A4DFF))))
        drawPath(Path().apply {
            moveTo(top.x, top.y); lineTo(left.x, left.y)
            lineTo(right.x, right.y); close()
        }, Color(0xAACFEAFF), style = Stroke(width = w * 0.018f))
    }
}

/** Ícones simples em traço (sem depender de fonte de ícones). */
@Composable
fun LineIcon(kind: String, color: Color = Color.White, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val st = Stroke(width = w * 0.09f, cap = StrokeCap.Round)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(color, Offset(w * x1, h * y1), Offset(w * x2, h * y2),
                strokeWidth = w * 0.09f, cap = StrokeCap.Round)
        when (kind) {
            "home" -> {
                drawPath(Path().apply {
                    moveTo(w * .18f, h * .48f); lineTo(w * .5f, h * .18f)
                    lineTo(w * .82f, h * .48f); lineTo(w * .82f, h * .84f)
                    lineTo(w * .18f, h * .84f); close()
                }, color, style = st)
            }
            "grid" -> {
                for (x in listOf(.22f, .56f)) for (y in listOf(.22f, .56f))
                    drawRoundRect(color, Offset(w * x, h * y),
                        androidx.compose.ui.geometry.Size(w * .24f, h * .24f),
                        androidx.compose.ui.geometry.CornerRadius(w * .06f), style = st)
            }
            "pencil" -> {
                line(.22f, .78f, .66f, .30f); line(.66f, .30f, .78f, .42f)
                line(.78f, .42f, .34f, .86f); line(.22f, .78f, .34f, .86f)
            }
            "gear" -> {
                drawCircle(color, w * .17f, Offset(w / 2, h / 2), style = st)
                for (a in 0 until 8) {
                    val ang = a * Math.PI / 4
                    line(.5f + .30f * kotlin.math.cos(ang).toFloat(),
                        .5f + .30f * kotlin.math.sin(ang).toFloat(),
                        .5f + .42f * kotlin.math.cos(ang).toFloat(),
                        .5f + .42f * kotlin.math.sin(ang).toFloat())
                }
            }
            "music" -> {
                line(.42f, .78f, .42f, .28f); line(.42f, .28f, .76f, .20f)
                line(.76f, .20f, .76f, .68f)
                drawCircle(color, w * .13f, Offset(w * .32f, h * .80f))
                drawCircle(color, w * .13f, Offset(w * .66f, h * .70f))
            }
            "bell" -> {
                drawPath(Path().apply {
                    moveTo(w * .28f, h * .72f); lineTo(w * .28f, h * .46f)
                    cubicTo(w * .28f, h * .26f, w * .72f, h * .26f, w * .72f, h * .46f)
                    lineTo(w * .72f, h * .72f); close()
                }, color, style = st)
                drawCircle(color, w * .07f, Offset(w * .5f, h * .84f))
            }
            "battery" -> {
                drawRoundRect(color, Offset(w * .14f, h * .32f),
                    androidx.compose.ui.geometry.Size(w * .64f, h * .36f),
                    androidx.compose.ui.geometry.CornerRadius(w * .08f), style = st)
                drawRect(PrismColors.green, Offset(w * .20f, h * .38f),
                    androidx.compose.ui.geometry.Size(w * .44f, h * .24f))
                line(.84f, .42f, .84f, .58f)
            }
            "bolt" -> drawPath(Path().apply {
                moveTo(w * .56f, h * .12f); lineTo(w * .28f, h * .54f)
                lineTo(w * .48f, h * .54f); lineTo(w * .40f, h * .88f)
                lineTo(w * .74f, h * .42f); lineTo(w * .52f, h * .42f); close()
            }, color)
            "wifi" -> {
                for (r in listOf(.34f, .24f)) drawArc(color, 215f, 110f, false,
                    Offset(w * (.5f - r), h * (.62f - r)),
                    androidx.compose.ui.geometry.Size(w * r * 2, h * r * 2), style = st)
                drawCircle(color, w * .06f, Offset(w * .5f, h * .72f))
            }
            "download" -> { line(.5f, .16f, .5f, .62f); line(.32f, .46f, .5f, .64f)
                line(.68f, .46f, .5f, .64f); line(.22f, .84f, .78f, .84f) }
            "record" -> { drawCircle(color, w * .34f, Offset(w / 2, h / 2), style = st)
                drawCircle(Color(0xFFFF3B30), w * .16f, Offset(w / 2, h / 2)) }
            "mic" -> {
                drawRoundRect(color, Offset(w * .40f, h * .14f),
                    androidx.compose.ui.geometry.Size(w * .20f, h * .42f),
                    androidx.compose.ui.geometry.CornerRadius(w * .10f), style = st)
                drawArc(color, 0f, 180f, false, Offset(w * .26f, h * .34f),
                    androidx.compose.ui.geometry.Size(w * .48f, h * .44f), style = st)
                line(.5f, .78f, .5f, .90f)
            }
            "key" -> {
                drawCircle(color, w * .20f, Offset(w * .36f, h * .62f), style = st)
                line(.50f, .48f, .82f, .18f); line(.68f, .30f, .80f, .42f)
            }
            "lock" -> {
                drawRoundRect(color, Offset(w * .24f, h * .44f),
                    androidx.compose.ui.geometry.Size(w * .52f, h * .40f),
                    androidx.compose.ui.geometry.CornerRadius(w * .08f), style = st)
                drawArc(color, 180f, 180f, false, Offset(w * .32f, h * .16f),
                    androidx.compose.ui.geometry.Size(w * .36f, h * .40f), style = st)
            }
            "check" -> { line(.20f, .54f, .42f, .76f); line(.42f, .76f, .82f, .26f) }
            "chevron" -> { line(.38f, .24f, .64f, .5f); line(.64f, .5f, .38f, .76f) }
            "back" -> { line(.62f, .24f, .36f, .5f); line(.36f, .5f, .62f, .76f) }
            else -> drawCircle(color, w * .3f, Offset(w / 2, h / 2), style = st)
        }
    }
}
