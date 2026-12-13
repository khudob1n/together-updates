package together.account

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import together.Appearance
import together.ui.SquircleShape

internal enum class ProfileGlyph { Pencil, Heart, Check, Chevron, Refresh, Exit, Download }

@Composable
internal fun ProfileIcon(glyph: ProfileGlyph, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        scale(size.width / 24f, size.height / 24f, Offset.Zero) {
            val path = Path()
            val stroke = Stroke(width = 2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            with(path) {
                when (glyph) {
                    ProfileGlyph.Pencil -> {
                        moveTo(3f, 21f)
                        lineTo(4.3f, 15.6f)
                        lineTo(14.9f, 5f)
                        lineTo(19f, 9.1f)
                        lineTo(8.4f, 19.7f)
                        close()
                        moveTo(16.2f, 3.7f)
                        cubicTo(19.2f, .4f, 23.6f, 4.8f, 20.3f, 7.8f)
                        close()
                    }
                    ProfileGlyph.Heart -> {
                        moveTo(12f, 21.3f)
                        cubicTo(-6f, 10.1f, 4.4f, -2f, 12f, 6.5f)
                        cubicTo(19.6f, -2f, 30f, 10.1f, 12f, 21.3f)
                        close()
                    }
                    ProfileGlyph.Check -> {
                        moveTo(5f, 12.5f)
                        lineTo(10f, 17.5f)
                        lineTo(19.5f, 7f)
                    }
                    ProfileGlyph.Chevron -> {
                        moveTo(9f, 5.5f)
                        lineTo(15.5f, 12f)
                        lineTo(9f, 18.5f)
                    }
                    ProfileGlyph.Refresh -> {
                        moveTo(20.5f, 4f)
                        lineTo(20.5f, 9.5f)
                        lineTo(15f, 9.5f)
                        moveTo(20f, 9f)
                        cubicTo(17f, .6f, 5f, 2f, 3.5f, 10f)
                        moveTo(3.5f, 20f)
                        lineTo(3.5f, 14.5f)
                        lineTo(9f, 14.5f)
                        moveTo(4f, 15f)
                        cubicTo(7f, 23.4f, 19f, 22f, 20.5f, 14f)
                    }
                    ProfileGlyph.Exit -> {
                        moveTo(10f, 3.5f)
                        lineTo(6f, 3.5f)
                        quadraticTo(3f, 3.5f, 3f, 6.5f)
                        lineTo(3f, 17.5f)
                        quadraticTo(3f, 20.5f, 6f, 20.5f)
                        lineTo(10f, 20.5f)
                        moveTo(10f, 12f)
                        lineTo(21f, 12f)
                        moveTo(16f, 7f)
                        lineTo(21f, 12f)
                        lineTo(16f, 17f)
                    }
                    ProfileGlyph.Download -> {
                        moveTo(12f, 3f)
                        lineTo(12f, 15f)
                        moveTo(7f, 10f)
                        lineTo(12f, 15f)
                        lineTo(17f, 10f)
                        moveTo(4f, 17f)
                        quadraticTo(4f, 21f, 8f, 21f)
                        lineTo(16f, 21f)
                        quadraticTo(20f, 21f, 20f, 17f)
                    }
                }
            }
            if (glyph == ProfileGlyph.Heart || glyph == ProfileGlyph.Pencil) drawPath(path, color)
            else drawPath(path, color, style = stroke)
        }
    }
}

internal fun accentGradient(pink: Boolean) = Brush.linearGradient(
    if (pink) listOf(Color(0xFFFF8489), Color(0xFFE52364), Color(0xFFA72BB5))
    else listOf(Color(0xFF52BEFF), Color(0xFF255EED), Color(0xFF7144ED)),
)

internal val ProfilePortraitTop = 34.dp
private val ProfilePortraitSize = 116.dp

@Composable
internal fun ProfilePortrait(name: String, photo: ImageBitmap?, pink: Boolean, self: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val badge = if (self) colors.primary else Color(0xFFFF426B)
    val ring = if (self) 3.5.dp else 2.dp
    val portrait = SquircleShape(if (self) 51.dp else 21.dp)
    val badgeShape = SquircleShape(if (self) 19.dp else 10.dp)
    Box(Modifier.size(if (self) ProfilePortraitSize else 46.dp).clearAndSetSemantics {}) {
        val frame = if (self) Modifier.background(colors.surface, portrait.copy(cornerRadius = portrait.cornerRadius + ring)).padding(ring) else Modifier
        Box(frame.fillMaxSize().clip(portrait).background(accentGradient(pink)), Alignment.Center) {
            if (photo != null) {
                Image(photo, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                val initial = name.trim().let { it.take(if (it.firstOrNull()?.isHighSurrogate() == true) 2 else 1) }
                val fontSize = if (self) 46.sp else 20.sp
                Text(initial.replaceFirstChar { it.titlecase() }, color = Color.White, maxLines = 1,
                    fontWeight = FontWeight.ExtraBold, fontSize = fontSize, lineHeight = fontSize)
            }
        }
        Box(
            Modifier.align(Alignment.BottomEnd).offset(x = 4.dp, y = 3.dp)
                .size(if (self) 40.dp else 21.dp).background(colors.surface, badgeShape)
                .padding(ring).background(badge, badgeShape.copy(cornerRadius = badgeShape.cornerRadius - ring)),
            Alignment.Center,
        ) {
            ProfileIcon(if (self) ProfileGlyph.Pencil else ProfileGlyph.Heart, Color.White,
                Modifier.size(if (self) 22.dp else 13.dp))
        }
    }
}

private fun DrawScope.star(x: Float, y: Float, radius: Float, color: Color) {
    val center = Offset(size.width * x, size.height * y)
    val r = radius.dp.toPx()
    drawPath(Path().apply {
        moveTo(center.x, center.y - r)
        quadraticTo(center.x + r * .1f, center.y - r * .1f, center.x + r, center.y)
        quadraticTo(center.x + r * .1f, center.y + r * .1f, center.x, center.y + r)
        quadraticTo(center.x - r * .1f, center.y + r * .1f, center.x - r, center.y)
        quadraticTo(center.x - r * .1f, center.y - r * .1f, center.x, center.y - r)
    }, color)
}

private class BannerPalette(
    val base: Color,
    val glow: Color,
    val left: List<Color>,
    val right: List<Color>,
)

private val Appearance.bannerPalette: BannerPalette
    get() = when (this) {
        Appearance.BlueLight -> BannerPalette(
            Color(0xFF9DCEFF), Color(0xFFACC4FF),
            listOf(Color(0xFF91BEFF), Color(0xFF6DDAFF), Color(0xFFADFAFF)),
            listOf(Color(0xFFD8F6FF), Color(0xFFA8A3FF), Color(0xFFD4C8FF)),
        )
        Appearance.BlueDark -> BannerPalette(
            Color(0xFF132D62), Color(0xFF6559CC),
            listOf(Color(0xFF53C8FA), Color(0xFF2167CE), Color(0xFF204292)),
            listOf(Color(0xFFB4CCFF), Color(0xFF7763E3), Color(0xFF443787)),
        )
        Appearance.PinkLight -> BannerPalette(
            Color(0xFFFFC7C4), Color(0xFFFFA3D3),
            listOf(Color(0xFFFFA5CB), Color(0xFFFF85B1), Color(0xFFFFC2DD)),
            listOf(Color(0xFFFFE6B9), Color(0xFFFF9C89), Color(0xFFFFC5AC)),
        )
        Appearance.PinkDark -> BannerPalette(
            Color(0xFF531433), Color(0xFFD43B71),
            listOf(Color(0xFFFF6D9E), Color(0xFFE23770), Color(0xFFBB366C)),
            listOf(Color(0xFFFFB69B), Color(0xFFEA747D), Color(0xFF9A4264)),
        )
    }

@Composable
internal fun ProfileBanner(appearance: Appearance) {
    val surface = MaterialTheme.colorScheme.surface
    Spacer(
        Modifier.fillMaxWidth().height(ProfilePortraitTop + ProfilePortraitSize + 12.dp).drawWithCache {
            // Use one view box for both shapes so their overlap stays centered at any card width.
            val art = Size(816f, 360f)
            val palette = appearance.bannerPalette
            val left = SquircleShape.path(466f, 450f, 130f).apply {
                translate(Offset(0f, -450f))
                transform(Matrix().apply { rotateZ(18f) })
                translate(Offset(19f, 208f))
            }
            val right = SquircleShape.path(390f, 278f, 136f).apply {
                translate(Offset(-390f, -278f))
                transform(Matrix().apply { rotateZ(-18f) })
                translate(Offset(797f, 208f))
            }
            val backdrop = Brush.radialGradient(
                listOf(palette.glow, palette.base), center = Offset(410f, 156f), radius = 460f,
            )
            val cyanOrRose = Brush.linearGradient(palette.left, Offset(404f, 10f), Offset(45f, 170f))
            val lilacOrPeach = Brush.radialGradient(palette.right, center = Offset(424f, 8f), radius = 390f)
            fun highlight(x: Float, color: Color) = Brush.radialGradient(
                listOf(color.copy(alpha = .44f), color.copy(alpha = 0f)),
                center = Offset(x, -28f), radius = 240f,
            )
            val leftLight = highlight(48f, palette.left.first())
            val rightLight = highlight(768f, palette.right.first())
            val edge = Brush.verticalGradient(
                listOf(Color.White.copy(alpha = if (appearance.dark) .26f else .52f), Color.White.copy(alpha = 0f)),
                endY = art.height * .69f,
            )
            val rim = Stroke(width = 1.6f)
            // Fade all layers together into the actual card surface. The portrait is a separate sibling.
            val fade = Brush.verticalGradient(
                0f to surface.copy(alpha = 0f),
                .42f to surface.copy(alpha = 0f),
                .56f to surface.copy(alpha = .12f),
                .68f to surface.copy(alpha = .41f),
                .80f to surface.copy(alpha = .74f),
                .92f to surface.copy(alpha = .95f),
                1f to surface,
                endY = art.height,
            )
            onDrawBehind {
                clipRect {
                    scale(size.width / art.width, size.height / art.height, Offset.Zero) {
                        drawRect(backdrop, size = art)
                        drawPath(left, cyanOrRose, alpha = .94f)
                        drawPath(left, edge, style = rim)
                        drawPath(right, lilacOrPeach, alpha = .93f)
                        drawPath(right, edge, style = rim)
                        drawRect(leftLight, size = art)
                        drawRect(rightLight, size = art)
                        drawRect(fade, size = art)
                    }
                }
            }
        },
    )
}

@Composable
internal fun ThemeLandscape(pink: Boolean, night: Boolean, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sky = when {
            night && pink -> listOf(Color(0xFF381645), Color(0xFFF978AC))
            night -> listOf(Color(0xFF102568), Color(0xFF9986FF))
            pink -> listOf(Color(0xFFFFAAC3), Color(0xFFFFEFBE))
            else -> listOf(Color(0xFF75CFFF), Color(0xFFFFF1D9))
        }
        drawRect(Brush.verticalGradient(sky))
        val orb = Offset(w * .3f, h * .38f)
        val r = h * .17f
        val light = if (night) Color(0xFFCFC5FF) else Color(0xFFFFEC90)
        drawRect(Brush.radialGradient(listOf(light, light.copy(alpha = 0f)), orb, r * 2.6f))
        if (night) {
            drawPath(Path().apply {
                moveTo(orb.x + r * .25f, orb.y - r)
                cubicTo(orb.x - r * 1.6f, orb.y - r, orb.x - r * 1.1f, orb.y + r * 1.7f, orb.x + r * .55f, orb.y + r * .83f)
                quadraticTo(orb.x + r, orb.y + r * .5f, orb.x + r, orb.y + .2f * r)
                quadraticTo(orb.x - r * .12f, orb.y + r * .55f, orb.x + r * .25f, orb.y - r)
            }, Color.White)
            star(.12f, .39f, 2.5f, Color.White)
            star(.53f, .24f, 2.8f, Color.White)
            star(.65f, .46f, 1.7f, Color.White)
        } else {
            drawCircle(Color(0xFFFFFCDB), r, orb)
        }
        val far = when {
            night && pink -> Color(0xFFA54183)
            night -> Color(0xFF4E4DBA)
            pink -> Color(0xFFFF93A8)
            else -> Color(0xFF6FB0FF)
        }
        val near = when {
            night && pink -> Color(0xFF651953)
            night -> Color(0xFF232C88)
            pink -> Color(0xFFF74D80)
            else -> Color(0xFF367AF6)
        }
        drawPath(Path().apply {
            moveTo(0f, .48f * h)
            cubicTo(.32f * w, .4f * h, .38f * w, 1.02f * h, w, .64f * h)
            lineTo(w, h)
            lineTo(0f, h)
        }, far)
        drawPath(Path().apply {
            moveTo(0f, .89f * h)
            cubicTo(.48f * w, .88f * h, .64f * w, .32f * h, w, .51f * h)
            lineTo(w, h)
            lineTo(0f, h)
        }, near)
    }
}
