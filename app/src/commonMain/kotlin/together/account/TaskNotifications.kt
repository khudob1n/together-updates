package together.account

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.MutableStateFlow

internal data class TaskNotification(val id: Long, val atMillis: Long, val title: String)

internal interface TaskNotifications {
    val allowed: Boolean
    fun requestPermission()
    suspend fun synchronize(upcoming: List<TaskNotification>)
}

internal val openTasksFromNotification = MutableStateFlow(false)

@Composable
internal expect fun rememberTaskNotifications(): TaskNotifications
