package together.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember

@Composable
internal fun rememberAccount(readSession: () -> String?, writeSession: (String?) -> Unit): Account {
    val api = remember { TogetherApi() }
    DisposableEffect(api) { onDispose { api.close() } }
    return remember(api) { Account(api, writeSession, readSession()) }
}
