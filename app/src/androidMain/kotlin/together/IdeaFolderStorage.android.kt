package together

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
internal actual fun IdeaFolderBackHandler(enabled: Boolean, onBack: () -> Unit) = BackHandler(enabled, onBack)

@Composable
internal actual fun rememberIdeaFolderStorage(): IdeaFolderStorage {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        val preferences = context.getSharedPreferences("idea_folders", Context.MODE_PRIVATE)
        object : IdeaFolderStorage {
            override fun read(accountKey: String): String? = preferences.getString(accountKey, null)

            override fun write(accountKey: String, value: String) {
                preferences.edit().putString(accountKey, value).apply()
            }
        }
    }
}
