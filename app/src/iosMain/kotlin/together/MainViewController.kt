package together

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitViewController
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.launch
import platform.UIKit.UIViewController
import together.account.AccountSettings
import together.account.rememberAccount
import together.account.PartnerMapPoint
import together.chat.ChatMediaIos
import together.chat.IosChatMedia

@OptIn(ExperimentalForeignApi::class)
fun MainViewController(
    initialAppearance: String,
    onAppearanceChanged: (String) -> Unit,
    mapViewControllerFactory: (String, String, String) -> UIViewController,
    updateMapState: (UIViewController, String, String, String, String, String?, PartnerMapPoint?, Int) -> Unit,
    readSession: () -> String?,
    writeSession: (String?) -> Unit,
    chatMedia: ChatMediaIos,
): UIViewController = ComposeUIViewController {
    val account = rememberAccount(readSession, writeSession)
    val accountScope = rememberCoroutineScope()
    TogetherApp(
        account = account,
        chatMedia = remember(chatMedia) { IosChatMedia(chatMedia) },
        mapContent = { modifier, dark, active, accentHex, demo, name, _, partner, focusRequest ->
            val mode = if (dark) "dark" else "light"
            val visibility = when {
                !active -> "hidden"
                demo -> "demo"
                else -> "visible"
            }
            UIKitViewController(
                factory = { mapViewControllerFactory(mode, visibility, accentHex) },
                update = { updateMapState(it, mode, visibility, accentHex, name, account.avatarUrl.takeUnless { demo },
                    partner, focusRequest) },
                modifier = modifier,
                properties = UIKitInteropProperties(
                    interactionMode = UIKitInteropInteractionMode.NonCooperative,
                    isNativeAccessibilityEnabled = active,
                ),
            )
        },
        initialAppearance = initialAppearance,
        onAppearanceChanged = onAppearanceChanged,
        profileName = account.name,
        onProfileNameChanged = if (account.signedInEmail != null) {
            { name -> accountScope.launch { account.saveName(name) } }
        } else null,
        profileExtras = { AccountSettings(account) },
    )
}
