package together.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import together.resources.Res
import together.resources.chat_attach
import together.resources.chat_close
import together.resources.chat_down
import together.resources.chat_file
import together.resources.chat_gallery
import together.resources.chat_mic
import together.resources.chat_pause
import together.resources.chat_play
import together.resources.chat_send
import together.resources.chat_video
import together.ui.accentIconTint

internal enum class ChatGlyph(val resource: DrawableResource) {
    Attach(Res.drawable.chat_attach),
    Close(Res.drawable.chat_close),
    Down(Res.drawable.chat_down),
    Mic(Res.drawable.chat_mic),
    Video(Res.drawable.chat_video),
    Send(Res.drawable.chat_send),
    Play(Res.drawable.chat_play),
    Pause(Res.drawable.chat_pause),
    File(Res.drawable.chat_file),
    Gallery(Res.drawable.chat_gallery),
}

@Composable
internal fun ChatIcon(
    glyph: ChatGlyph,
    description: String?,
    ink: Color = LocalContentColor.current,
    modifier: Modifier = Modifier,
    vivid: Boolean = true,
) {
    val tint = remember(ink, vivid) { accentIconTint(ink.copy(alpha = 1f), vivid = vivid) }
    Image(
        painter = painterResource(glyph.resource),
        contentDescription = description,
        modifier = modifier.size(32.dp),
        alpha = ink.alpha,
        colorFilter = tint,
    )
}
