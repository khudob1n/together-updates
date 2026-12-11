package together.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSUserDefaults
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970

@Composable
internal actual fun rememberChatTimelineStorage(): ChatTimelineStorage = remember {
    val defaults = NSUserDefaults.standardUserDefaults
    object : ChatTimelineStorage {
        override fun read(pairId: String) = defaults.stringForKey("chat_timeline.$pairId")
        override fun write(pairId: String, data: String) {
            defaults.setObject(data, forKey = "chat_timeline.$pairId")
        }
    }
}

internal actual fun chatNowMillis(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()

internal actual fun formatChatTime(epochMillis: Long): String =
    NSDateFormatter().apply { timeStyle = NSDateFormatterShortStyle }
        .stringFromDate(NSDate.dateWithTimeIntervalSince1970(epochMillis / 1000.0))
