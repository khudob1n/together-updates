package together.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.JsonObject
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import together.chat.chatNowMillis
import together.chat.formatChatTime

internal data class PairPresence(val partner: ChatPartner?)

internal data class ChatPartner(
    val name: String,
    val avatarUrl: String?,
    val lastSeenSecondsAgo: Long?,
    val onlineForSeconds: Long,
    val receivedAt: TimeMark,
)

@Composable
internal fun rememberPairPresence(account: Account, enabled: Boolean, chatVisible: Boolean): PairPresence? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val pairId = account.pair?.text("id")
    var presence by remember(account, account.signedInEmail, pairId) { mutableStateOf<PairPresence?>(null) }
    LaunchedEffect(account, account.signedInEmail, pairId, lifecycle, enabled, chatVisible) {
        if (enabled) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                try {
                    val partner = account.reportPresence()["partner"] as? JsonObject
                    presence = PairPresence(partner?.let {
                        ChatPartner(
                            it.text("name")?.takeIf(String::isNotBlank) ?: "Партнёр",
                            it.text("avatar_url"),
                            it.text("last_seen_seconds_ago")?.toLongOrNull(),
                            it.text("online_for_seconds")?.toLongOrNull() ?: 0,
                            TimeSource.Monotonic.markNow(),
                        )
                    })
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The last snapshot can still age while the connection recovers.
                }
                delay(if (chatVisible) 5_000 else 20_000)
            }
        }
    }
    return presence
}

@Composable
internal fun ChatPartner.statusLabel(): String {
    var elapsed by remember(receivedAt) { mutableLongStateOf(receivedAt.elapsedNow().inWholeSeconds) }
    LaunchedEffect(receivedAt) {
        while (isActive) {
            elapsed = receivedAt.elapsedNow().inWholeSeconds
            delay(1_000)
        }
    }
    val age = lastSeenSecondsAgo?.plus(elapsed) ?: return "Статус неизвестен"
    return when {
        elapsed < onlineForSeconds -> "Онлайн"
        age < 60 -> "В сети недавно"
        age < 86_400 -> "Был в сети в ${formatChatTime(chatNowMillis() - age * 1_000)}"
        else -> "В сети ${age / 86_400} дн назад"
    }
}
