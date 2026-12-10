package together.account

import kotlinx.coroutines.flow.MutableStateFlow

internal val pendingInvitation = MutableStateFlow<String?>(null)

internal fun invitationToken(input: String): String? {
    val value = input.trim()
    val token = when {
        value.startsWith("https://together-api.khudobin-vs1.workers.dev/invite#") -> value.substringAfter('#')
        value.startsWith("together://invite?") -> value.substringAfter('?')
            .split('&').firstOrNull { it.startsWith("token=") }?.substringAfter('=')
        else -> value
    }
    return token?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{43}")) }
}

fun receiveTogetherLink(url: String) {
    if (url.startsWith("together://invite?")) {
        invitationToken(url)?.let { pendingInvitation.value = it }
    }
}
