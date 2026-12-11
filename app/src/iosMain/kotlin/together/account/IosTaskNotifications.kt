@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.time.ExperimentalTime::class)

package together.account

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter
import kotlin.coroutines.resume
import kotlin.time.Clock

private const val Prefix = "together-task:"

fun openTaskRemindersTab() {
    openTasksFromNotification.value = true
}

@Composable
internal actual fun rememberTaskNotifications(): TaskNotifications {
    val center = remember { UNUserNotificationCenter.currentNotificationCenter() }
    val permission = remember { mutableStateOf(false) }
    val denied = remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(center, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            center.getNotificationSettingsWithCompletionHandler { settings ->
                val status = settings?.authorizationStatus
                scope.launch {
                    permission.value = status == UNAuthorizationStatusAuthorized || status == UNAuthorizationStatusProvisional
                    denied.value = status == UNAuthorizationStatusDenied
                }
            }
        }
    }
    return remember(center, scope) {
        object : TaskNotifications {
            override val allowed get() = permission.value

            override fun requestPermission() {
                if (allowed) return
                if (denied.value) {
                    NSURL.URLWithString(UIApplicationOpenSettingsURLString)?.let {
                        UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null)
                    }
                    return
                }
                center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { granted, _ ->
                    scope.launch {
                        permission.value = granted
                        denied.value = !granted
                    }
                }
            }

            override suspend fun synchronize(upcoming: List<TaskNotification>) {
                val now = Clock.System.now().toEpochMilliseconds()
                val desired = upcoming.asSequence().filter { it.atMillis > now }
                    .sortedBy(TaskNotification::atMillis).take(64).associateBy { "$Prefix${it.id}:${it.atMillis}" }
                val existing = suspendCancellableCoroutine<Map<String, UNNotificationRequest>> { continuation ->
                    center.getPendingNotificationRequestsWithCompletionHandler { requests ->
                        continuation.resume(requests.orEmpty().filterIsInstance<UNNotificationRequest>()
                            .filter { it.identifier.startsWith(Prefix) }.associateBy { it.identifier })
                    }
                }
                center.removePendingNotificationRequestsWithIdentifiers((existing.keys - desired.keys).toList())
                // Permission changes trigger another reconciliation. Preserve already accepted requests on startup.
                if (!allowed) return
                for ((identifier, task) in desired) {
                    if (existing[identifier]?.content?.body == task.title) continue
                    val delay = (task.atMillis - Clock.System.now().toEpochMilliseconds()) / 1000.0
                    if (delay <= 0.0) continue
                    val content = UNMutableNotificationContent().apply {
                        setTitle("напоминание о задаче")
                        setBody(task.title)
                        setSound(UNNotificationSound.defaultSound())
                    }
                    val trigger = UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(delay.coerceAtLeast(1.0), false)
                    val request = UNNotificationRequest.requestWithIdentifier(identifier, content, trigger)
                    center.addNotificationRequest(request, null)
                }
            }
        }
    }
}
