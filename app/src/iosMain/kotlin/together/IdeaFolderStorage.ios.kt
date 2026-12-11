package together

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.backhandler.BackHandler
import platform.Foundation.NSUserDefaults

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal actual fun IdeaFolderBackHandler(enabled: Boolean, onBack: () -> Unit) = BackHandler(enabled, onBack)

@Composable
internal actual fun rememberIdeaFolderStorage(): IdeaFolderStorage = remember {
    val preferences = NSUserDefaults.standardUserDefaults
    object : IdeaFolderStorage {
        override fun read(accountKey: String): String? = preferences.stringForKey("idea_folders.$accountKey")

        override fun write(accountKey: String, value: String) {
            preferences.setObject(value, forKey = "idea_folders.$accountKey")
        }
    }
}
