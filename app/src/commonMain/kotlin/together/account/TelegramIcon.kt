package together.account

import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale

// The adjacent label already names Telegram for screen readers.
@Composable
internal fun TelegramIcon(modifier: Modifier, color: Color = LocalContentColor.current) {
    Spacer(modifier.drawWithCache {
        val plane = Path().apply {
            moveTo(2.1f, 10.8f)
            cubicTo(8.4f, 8.1f, 14.6f, 5.5f, 20.6f, 3.2f)
            cubicTo(22.1f, 2.7f, 22.8f, 3.4f, 22.6f, 4.9f)
            cubicTo(22.1f, 9.1f, 20.9f, 15.3f, 20f, 19.5f)
            cubicTo(19.6f, 21.3f, 18.6f, 21.6f, 17.1f, 20.6f)
            lineTo(10.9f, 16.3f)
            cubicTo(9.9f, 15.6f, 9.8f, 15.1f, 10.9f, 14.1f)
            lineTo(17.5f, 7.9f)
            cubicTo(18f, 7.4f, 17.6f, 7.1f, 17.1f, 7.4f)
            lineTo(8.4f, 13.1f)
            cubicTo(7.5f, 13.7f, 6.8f, 13.8f, 5.6f, 13.4f)
            lineTo(2.1f, 12.3f)
            cubicTo(.8f, 11.9f, .8f, 11.4f, 2.1f, 10.8f)
            close()
        }
        onDrawBehind {
            scale(size.width / 24f, size.height / 24f, Offset.Zero) { drawPath(plane, color) }
        }
    })
}
