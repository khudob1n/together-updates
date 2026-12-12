package together.account

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import org.json.JSONArray
import org.json.JSONObject
import together.MainActivity

internal const val OpenTasksAction = "together.OPEN_TASKS"
private const val AlarmAction = "together.TASK_REMINDER"
private const val ChannelId = "task_reminders"

private fun Context.notificationsAllowed(): Boolean =
    getSystemService(NotificationManager::class.java).areNotificationsEnabled()

@Composable
internal actual fun rememberTaskNotifications(): TaskNotifications {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val permission = remember(context) { mutableStateOf(context.notificationsAllowed()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permission.value = context.notificationsAllowed()
    }
    LaunchedEffect(context, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            permission.value = context.notificationsAllowed()
        }
    }
    return remember(context, launcher) {
        object : TaskNotifications {
            override val allowed get() = permission.value

            override fun requestPermission() {
                if (Build.VERSION.SDK_INT >= 33 && !allowed) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                else if (!allowed) {
                    context.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }

            override suspend fun synchronize(upcoming: List<TaskNotification>) {
                AndroidTaskAlarms.update(context, if (allowed) upcoming else emptyList())
            }
        }
    }
}

class TaskAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AlarmAction -> AndroidTaskAlarms.deliver(context)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> AndroidTaskAlarms.restore(context)
        }
    }
}

private object AndroidTaskAlarms {
    private const val Preferences = "task_notification_schedule"
    private const val Upcoming = "upcoming"

    private fun read(context: Context): List<TaskNotification> = runCatching {
        val data = JSONArray(context.getSharedPreferences(Preferences, Context.MODE_PRIVATE).getString(Upcoming, "[]"))
        List(data.length()) { index ->
            val row = data.getJSONObject(index)
            TaskNotification(row.getLong("id"), row.getLong("at"), row.getString("title"))
        }
    }.getOrDefault(emptyList())

    private fun write(context: Context, upcoming: List<TaskNotification>) {
        val rows = JSONArray()
        upcoming.forEach {
            rows.put(JSONObject().put("id", it.id).put("at", it.atMillis).put("title", it.title))
        }
        context.getSharedPreferences(Preferences, Context.MODE_PRIVATE).edit().putString(Upcoming, rows.toString()).apply()
    }

    private fun arm(context: Context, first: TaskNotification?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val target = PendingIntent.getBroadcast(context, 0,
            Intent(context, TaskAlarmReceiver::class.java).setAction(AlarmAction),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (first == null) alarms.cancel(target)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, first.atMillis, target)
    }

    fun update(context: Context, upcoming: List<TaskNotification>) {
        val next = upcoming.filter { it.atMillis > System.currentTimeMillis() }.sortedBy(TaskNotification::atMillis)
        if (next == read(context)) return
        write(context, next)
        arm(context, next.firstOrNull())
    }

    fun restore(context: Context) {
        val next = read(context).filter { it.atMillis > System.currentTimeMillis() }
        write(context, next)
        arm(context, next.firstOrNull())
    }

    fun deliver(context: Context) {
        val now = System.currentTimeMillis()
        val (ready, waiting) = read(context).partition { it.atMillis <= now }
        write(context, waiting)
        arm(context, waiting.firstOrNull())
        if (!context.notificationsAllowed() || ready.isEmpty()) return
        val notifications = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            notifications.createNotificationChannel(NotificationChannel(ChannelId, "Напоминания о задачах",
                NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).setAction(OpenTasksAction),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        ready.forEach { reminder ->
            val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, ChannelId) else Notification.Builder(context)
            notifications.notify("task", reminder.id.toInt(), builder
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle("Напоминание о задаче").setContentText(reminder.title)
                .setStyle(Notification.BigTextStyle().bigText(reminder.title))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setAutoCancel(true).setContentIntent(open).build())
        }
    }
}
