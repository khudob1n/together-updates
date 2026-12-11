package together.account

import kotlinx.coroutines.flow.MutableStateFlow

internal val pendingInvitation = MutableStateFlow<String?>(null)

internal val pairCodeFormat = Regex("[0-9]{6}")
private val invitationTokenFormat = Regex("[A-Za-z0-9_-]{43}")

internal fun invitationValue(input: String): String? {
    val value = input.trim()
    if (pairCodeFormat.matches(value)) return value
    val token = when {
        value.startsWith("https://together-api.khudobin-vs1.workers.dev/invite#") -> value.substringAfter('#')
        value.startsWith("together://invite?") -> value.substringAfter('?')
            .split('&').firstOrNull { it.startsWith("token=") }?.substringAfter('=')
        else -> value
    }
    return token?.takeIf(invitationTokenFormat::matches)
}

fun receiveTogetherLink(url: String) {
    if (url.startsWith("together://invite?")) {
        invitationValue(url)?.let { pendingInvitation.value = it }
    }
}
