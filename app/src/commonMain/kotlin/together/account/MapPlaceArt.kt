package together.account

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.dp
import together.Appearance
import together.ui.SquircleShape

@Composable
internal fun MapPlaceArt(home: Boolean, modifier: Modifier) {
    val pink = MaterialTheme.colorScheme.primary == Appearance.PinkLight.accent
    Box(modifier.clip(SquircleShape(23.dp)).background(accentGradient(pink)), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset(size.width * .28f, size.height)
            val glow = if (pink) Color(0xFFFFBD67) else Color(0xFFCEC5FF)
            drawRect(Brush.radialGradient(listOf(glow, Color.Transparent), center, size.width * .65f))
        }
        if (!home) ProfileIcon(ProfileGlyph.Heart, Color.White, Modifier.fillMaxSize(.6f))
        else Canvas(Modifier.fillMaxSize(.7f)) {
            scale(size.width / 32f, size.height / 32f, Offset.Zero) {
                val house = Path().apply {
                    moveTo(3f, 14f)
                    quadraticTo(3f, 12f, 5f, 10.4f)
                    lineTo(13f, 4f)
                    quadraticTo(16f, 1.6f, 19f, 4f)
                    lineTo(27f, 10.4f)
                    quadraticTo(29f, 12f, 29f, 14f)
                    lineTo(29f, 23f)
                    quadraticTo(29f, 29f, 23f, 29f)
                    lineTo(9f, 29f)
                    quadraticTo(3f, 29f, 3f, 23f)
                    close()
                }
                drawPath(house, Color.White)
                clipPath(house) {
                    drawRoundRect(if (pink) Color(0xFFFF5273) else Color(0xFF547BFF),
                        Offset(12f, 17.5f), Size(8f, 14f), CornerRadius(4f))
                }
            }
        }
    }
}
