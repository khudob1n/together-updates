package together.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSURL
import platform.UIKit.UIApplication

class IosTelegram(private val universalLinks: Boolean) {
    private var pending: CompletableDeferred<String?>? = null

    internal fun launcher(): NativeTelegram? {
        val checkUrl = NSURL.URLWithString("tg://resolve") ?: return null
        if (!UIApplication.sharedApplication.canOpenURL(checkUrl)) return null
        return NativeTelegram(if (universalLinks) "ios" else "ios-relay", ::open, requestOnDevice = true)
    }

    // Only the active attempt can consume a callback. PKCE is checked on the server.
    fun receive(code: String?) {
        pending?.complete(code)
    }

    private suspend fun open(link: String): String? {
        val url = NSURL.URLWithString(link) ?: return null
        val reply = CompletableDeferred<String?>()
        val opened = CompletableDeferred<Boolean>()
        pending = reply
        try {
            UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any>()) { opened.complete(it) }
            if (!opened.await()) return null
            return withTimeoutOrNull(5 * 60_000L) {
                reply.await() ?: throw ApiFailure(400, "telegram_cancelled")
            } ?: throw ApiFailure(400, "invalid_login")
        } finally {
            if (pending === reply) pending = null
            reply.cancel()
        }
    }
}
