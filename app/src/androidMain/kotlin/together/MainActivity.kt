package together

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import together.account.SessionStore
import together.account.rememberAccount
import together.account.receiveTogetherLink
import together.account.ApiFailure
import together.account.OpenTasksAction
import together.account.openTasksFromNotification
import together.chat.AndroidChatMedia
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import together.ui.SquircleShape
import together.update.AppUpdates
import java.io.File

class MainActivity : ComponentActivity() {
    private val chatMedia = AndroidChatMedia(this)
    private val updates by lazy { AppUpdates(this) }
    private var readyUpdate by mutableStateOf<File?>(null)
    private var checkingUpdate by mutableStateOf(false)
    private var telegramCallback: Channel<String?>? = null
    private var updateMessage by mutableStateOf<String?>(null)
    private var lastOfferedUpdate: File? = null
    private val allowInstall = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Build.VERSION.SDK_INT >= 26 && packageManager.canRequestPackageInstalls()) {
            updates.readyApk()?.let(::install)
        }
    }
    private val allowNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleTogetherIntent(intent)
        val preferences = getSharedPreferences("appearance", MODE_PRIVATE)
        var appearance by mutableStateOf(preferences.getString("style", "blue-light") ?: "blue-light")
        setContent {
            val store = remember { SessionStore(applicationContext) }
            val account = rememberAccount(store::read, store::write)
            val accountScope = rememberCoroutineScope()
            LaunchedEffect(appearance.endsWith("-dark")) {
                val transparent = android.graphics.Color.TRANSPARENT
                val bars = if (appearance.endsWith("-dark")) SystemBarStyle.dark(transparent)
                else SystemBarStyle.light(transparent, transparent)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            TogetherApp(
                account = account,
                chatMedia = chatMedia,
                openTelegram = ::openTelegram,
                mapContent = { modifier, dark, active, _, demo, name, avatar, tracking ->
                    AndroidMap(modifier, dark, active, demo, name, avatar, tracking)
                },
                initialAppearance = appearance,
                onAppearanceChanged = { chosen ->
                    appearance = chosen
                    preferences.edit().putString("style", chosen).apply()
                },
                profileName = account.name,
                onProfileNameChanged = if (account.signedInEmail != null) {
                    { name -> accountScope.launch { account.saveName(name) } }
                } else null,
                profileExtras = {
                    ProfileSection("обновления") {
                        val versionName = remember { updates.versionName }
                        versionName?.let {
                            Text("версия $it", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        FilledTonalButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { checkForUpdate() },
                            enabled = updates.enabled && !checkingUpdate,
                            shape = ControlShape,
                        ) {
                            Text(if (checkingUpdate) "проверяем обновления…" else "проверить обновления")
                        }
                        val status = if (updates.enabled) updateMessage else "канал обновлений не настроен."
                        status?.let {
                            Text(
                                it,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                },
            ) {
                readyUpdate?.let { apk ->
                    AlertDialog(
                        onDismissRequest = { readyUpdate = null },
                        shape = SquircleShape(24.dp),
                        title = { Text("обновление готово") },
                        text = {
                            Text("установите скачанную версию. после разрешения установки из этого источника будущие обновления могут устанавливаться в фоне.")
                        },
                        confirmButton = {
                            TextButton(
                                shape = SquircleShape(14.dp),
                                onClick = {
                                    readyUpdate = null
                                    install(apk)
                                },
                            ) { Text("установить") }
                        },
                        dismissButton = {
                            TextButton(
                                shape = SquircleShape(14.dp),
                                onClick = { readyUpdate = null },
                            ) { Text("позже") }
                        },
                    )
                }
            }
        }
        updates.schedule()
        if (updates.shouldRequestNotifications()) {
            allowNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onResume() {
        super.onResume()
        offerUpdate(intent.action == AppUpdates.OPEN_UPDATE)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleTogetherIntent(intent)
        setIntent(intent)
        offerUpdate(intent.action == AppUpdates.OPEN_UPDATE)
    }

    private fun handleTogetherIntent(intent: Intent) {
        if (intent.action == OpenTasksAction) openTasksFromNotification.value = true
        val uri = intent.data ?: return
        if (uri.scheme == "https" && uri.encodedAuthority == "app1560010870-login.tg.dev" && uri.path == "/tglogin") {
            telegramCallback?.trySend(uri.getQueryParameter("code")?.takeIf { it.isNotBlank() })
            return
        }
        receiveTogetherLink(uri.toString())
    }

    private suspend fun openTelegram(url: String): String? {
        val callback = Channel<String?>(1)
        telegramCallback = callback
        try {
            try {
                startActivity(
                    Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                        .setPackage("org.telegram.messenger")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: android.content.ActivityNotFoundException) {
                return null
            }
            return withTimeoutOrNull(5 * 60_000L) {
                callback.receive() ?: throw ApiFailure(400, "telegram_cancelled")
            } ?: throw ApiFailure(400, "invalid_login")
        } finally {
            telegramCallback = null
            callback.close()
        }
    }

    private fun checkForUpdate(fromNotification: Boolean = false) {
        if (checkingUpdate || !updates.enabled) return
        checkingUpdate = true
        updateMessage = null
        lifecycleScope.launch {
            try {
                val apk = updates.checkAndDownload(manual = true)
                if (apk == null) {
                    updateMessage = "установлена последняя версия."
                    if (fromNotification) Toast.makeText(this@MainActivity, updateMessage, Toast.LENGTH_SHORT).show()
                } else {
                    lastOfferedUpdate = apk
                    readyUpdate = apk
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("TogetherUpdates", "Manual update check failed", error)
                updateMessage = "не удалось проверить обновления. попробуйте ещё раз."
                if (fromNotification) Toast.makeText(this@MainActivity, updateMessage, Toast.LENGTH_LONG).show()
            } finally {
                checkingUpdate = false
            }
        }
    }

    private fun offerUpdate(fromNotification: Boolean) {
        if (fromNotification) intent.action = null
        val apk = updates.readyApk()
        if (apk == null) {
            if (fromNotification) checkForUpdate(fromNotification = true)
            return
        }
        if (fromNotification || apk != lastOfferedUpdate) {
            lastOfferedUpdate = apk
            readyUpdate = apk
        }
    }

    private fun install(apk: File) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                allowInstall.launch(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", packageName, null)),
                )
            } else {
                startActivity(updates.installerIntent(apk))
            }
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "системный установщик недоступен", Toast.LENGTH_LONG).show()
        }
    }
}
