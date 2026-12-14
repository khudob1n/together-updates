package together

import androidx.compose.runtime.remember
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitViewController
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.cinterop.ExperimentalForeignApi
import platform.UIKit.UIViewController
import together.account.rememberAccount
import together.account.IosTelegram
import together.account.BackgroundLocationSource
import together.account.BackgroundSharing
import together.account.MapTracking
import together.chat.ChatMediaIos
import together.chat.IosChatMedia
import together.chat.PickupNavigation

@OptIn(ExperimentalForeignApi::class)
fun MainViewController(
    initialAppearance: String,
    onAppearanceChanged: (String) -> Unit,
    mapViewControllerFactory: (String, String, String) -> UIViewController,
    updateMapState: (UIViewController, String, String, String, String, String?, MapTracking) -> Unit,
    readSession: () -> String?,
    writeSession: (String?) -> Unit,
    telegram: IosTelegram,
    backgroundLocation: BackgroundLocationSource,
    chatMedia: ChatMediaIos,
    createPickupNavigation: () -> PickupNavigation,
): UIViewController = ComposeUIViewController {
    val background = remember(backgroundLocation) { BackgroundSharing(backgroundLocation) }
    val account = rememberAccount(readSession, writeSession, background)
    TogetherApp(
        account = account,
        nativeTelegram = remember(telegram) { telegram.launcher() },
        chatMedia = remember(chatMedia) { IosChatMedia(chatMedia) },
        mapContent = { modifier, dark, active, accentHex, demo, name, _, tracking ->
            val mode = if (dark) "dark" else "light"
            val visibility = when {
                !active -> "hidden"
                demo -> "demo"
                else -> "visible"
            }
            UIKitViewController(
                factory = { mapViewControllerFactory(mode, visibility, accentHex) },
                update = { updateMapState(it, mode, visibility, accentHex, name, account.avatarUrl.takeUnless { demo },
                    tracking) },
                modifier = modifier,
                properties = UIKitInteropProperties(
                    interactionMode = UIKitInteropInteractionMode.NonCooperative,
                    isNativeAccessibilityEnabled = active,
                ),
            )
        },
        createPickupNavigation = createPickupNavigation,
        initialAppearance = initialAppearance,
        onAppearanceChanged = onAppearanceChanged,
    )
}
