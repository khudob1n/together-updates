package together.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.ContentScale
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.http.encodedPath
import io.ktor.http.takeFrom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap
import together.chat.AvatarByteLimit
import together.chat.ChatCacheScope
import together.chat.ChatDiskCache

internal val AvatarShape = SquircleShape(14.dp)

private fun Url.isTelegramPhoto(): Boolean =
    protocol == URLProtocol.HTTPS && port == 443 && user == null && password == null &&
        (host == "t.me" && encodedPath.startsWith("/i/userpic/") ||
            Regex("cdn[0-9]*\\.telesco\\.pe").matches(host) && encodedPath.startsWith("/file/") ||
            host.endsWith(".telegram.org"))

@Composable
internal fun rememberAvatar(
    url: String?,
    disk: ChatDiskCache? = null,
    scope: ChatCacheScope? = null,
): ImageBitmap? {
    val http = remember {
        HttpClient {
            followRedirects = false
            install(HttpTimeout) { requestTimeoutMillis = 8_000 }
        }
    }
    DisposableEffect(http) { onDispose { http.close() } }
    return key(url, disk, scope) {
        val image by produceState<ImageBitmap?>(null) {
            if (url == null) return@produceState
            try {
                var address = Url(url)
                if (!address.isTelegramPhoto()) return@produceState
                if (scope != null && disk != null) {
                    value = disk.avatar(scope, url)?.decodeAvatar()
                    if (value != null) return@produceState
                }
                repeat(4) {
                    if (!address.isTelegramPhoto()) return@produceState
                    val redirect = http.prepareGet(address).execute { response ->
                        if (response.status.isSuccess()) {
                            val bytes = response.bodyAsChannel().readRemaining(AvatarByteLimit + 1L).readByteArray()
                            if (bytes.size in 1..AvatarByteLimit) {
                                value = bytes.decodeAvatar()
                                if (value != null && scope != null) disk?.saveAvatar(scope, url, bytes)
                            }
                            null
                        } else if (response.status.value in listOf(301, 302, 303, 307, 308)) {
                            response.headers[HttpHeaders.Location]
                        } else null
                    } ?: return@produceState
                    address = URLBuilder(address).takeFrom(redirect).build()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the initials when Telegram's photo is unavailable.
            }
        }
        image
    }
}

private suspend fun ByteArray.decodeAvatar(): ImageBitmap? = withContext(Dispatchers.Default) {
    runCatching { decodeToImageBitmap() }.getOrNull()
}

@Composable
internal fun Avatar(name: String, image: ImageBitmap?, modifier: Modifier) {
    Box(
        modifier.clip(AvatarShape).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (image == null) {
            Text(name.trim().take(1).uppercase().ifEmpty { "Я" }, color = MaterialTheme.colorScheme.onSecondaryContainer)
        } else {
            Image(image, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        }
    }
}
