package together.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.time.Duration.Companion.minutes

@Composable
internal fun rememberAccount(readSession: () -> String?, writeSession: (String?) -> Unit): Account {
    val api = remember { TogetherApi() }
    DisposableEffect(api) { onDispose { api.close() } }
    val account = remember(api) { Account(api, writeSession, readSession()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(account, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                account.refreshIfNeeded()
                delay(15.minutes)
            }
        }
    }
    return account
}
