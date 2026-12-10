package together

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import together.ui.SquircleShape
import together.update.AppUpdates
import java.io.File

class MainActivity : ComponentActivity() {
    private val updates by lazy { AppUpdates(this) }
    private var readyUpdate by mutableStateOf<File?>(null)
    private var lastOfferedUpdate: File? = null
    private val allowInstall = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Build.VERSION.SDK_INT >= 26 && packageManager.canRequestPackageInstalls()) {
            updates.readyApk()?.let(::install)
        }
    }
    private val allowNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TogetherApp {
                readyUpdate?.let { apk ->
                    AlertDialog(
                        onDismissRequest = { readyUpdate = null },
                        shape = SquircleShape(24.dp),
                        title = { Text("Обновление Together готово") },
                        text = {
                            Text("Установите скачанную версию через Android. После разрешения установки из Together будущие обновления могут устанавливаться в фоне.")
                        },
                        confirmButton = {
                            TextButton(
                                shape = SquircleShape(14.dp),
                                onClick = {
                                    readyUpdate = null
                                    install(apk)
                                },
                            ) { Text("Установить") }
                        },
                        dismissButton = {
                            TextButton(
                                shape = SquircleShape(14.dp),
                                onClick = { readyUpdate = null },
                            ) { Text("Позже") }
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
        setIntent(intent)
        offerUpdate(intent.action == AppUpdates.OPEN_UPDATE)
    }

    private fun offerUpdate(fromNotification: Boolean) {
        if (fromNotification) intent.action = null
        val apk = updates.readyApk() ?: return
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
            Toast.makeText(this, "Установщик Android недоступен", Toast.LENGTH_LONG).show()
        }
    }
}
