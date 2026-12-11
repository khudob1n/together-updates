package together.chat

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.text.DateFormat
import java.util.Date

@Composable
internal actual fun rememberChatTimelineStorage(): ChatTimelineStorage {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        val preferences = context.getSharedPreferences("chat_timeline", Context.MODE_PRIVATE)
        object : ChatTimelineStorage {
            override fun read(pairId: String) = preferences.getString(pairId, null)
            override fun write(pairId: String, data: String) {
                preferences.edit().putString(pairId, data).apply()
            }
        }
    }
}

internal actual fun chatNowMillis(): Long = System.currentTimeMillis()

internal actual fun formatChatTime(epochMillis: Long): String =
    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(epochMillis))
