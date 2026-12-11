@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.time.ExperimentalTime::class, kotlinx.cinterop.BetaInteropApi::class)

package together.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.*
import platform.posix.memcpy

@Composable
internal actual fun rememberChatCacheFiles(): ChatCacheFiles = remember {
    val base = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).firstOrNull() as? String
    val directory = base?.let { "$it/pair_chat" }
    val manager = NSFileManager.defaultManager
    object : ChatCacheFiles {
        override fun read(name: String, maxBytes: Int): ByteArray? {
            val parent = directory ?: return null
            val path = "$parent/$name"
            val length = (manager.attributesOfItemAtPath(path, null)?.get(NSFileSize) as? NSNumber)?.longLongValue ?: return null
            if (length !in 1L..maxBytes.toLong()) return null
            val content = NSData.dataWithContentsOfFile(path) ?: return null
            if (content.length.toLong() != length) return null
            manager.setAttributes(mapOf(NSFileModificationDate to NSDate()), path, null)
            return ByteArray(length.toInt()).also { bytes ->
                bytes.usePinned { memcpy(it.addressOf(0), content.bytes, content.length) }
            }
        }

        override fun write(name: String, data: ByteArray) {
            val parent = directory ?: return
            manager.createDirectoryAtPath(parent, true, null, null)
            data.usePinned {
                NSData.create(bytes = it.addressOf(0), length = data.size.convert()).writeToFile("$parent/$name", atomically = true)
            }
        }

        override fun remove(name: String) {
            directory?.let { manager.removeItemAtPath("$it/$name", null) }
        }

        override fun list(): List<ChatCacheFile> {
            val parent = directory ?: return emptyList()
            return manager.contentsOfDirectoryAtPath(parent, null).orEmpty().filterIsInstance<String>().mapNotNull { name ->
                val attributes = manager.attributesOfItemAtPath("$parent/$name", null) ?: return@mapNotNull null
                val size = (attributes[NSFileSize] as? NSNumber)?.longLongValue ?: return@mapNotNull null
                val time = (attributes[NSFileModificationDate] as? NSDate)?.timeIntervalSince1970 ?: 0.0
                ChatCacheFile(name, size, (time * 1000).toLong())
            }
        }
    }
}
