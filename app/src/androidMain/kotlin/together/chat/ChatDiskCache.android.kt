package together.chat

import android.util.AtomicFile
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.io.File

@Composable
internal actual fun rememberChatCacheFiles(): ChatCacheFiles {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        val directory = File(context.cacheDir, "pair_chat")
        object : ChatCacheFiles {
            override fun read(name: String, maxBytes: Int): ByteArray? {
                val file = File(directory, name)
                if (!file.isFile || file.length() !in 1L..maxBytes.toLong()) return null
                return AtomicFile(file).readFully().also { file.setLastModified(System.currentTimeMillis()) }
            }

            override fun write(name: String, data: ByteArray) {
                directory.mkdirs()
                val file = AtomicFile(File(directory, name))
                val stream = file.startWrite()
                try {
                    stream.write(data)
                    file.finishWrite(stream)
                } catch (failure: Exception) {
                    file.failWrite(stream)
                    throw failure
                }
            }

            override fun remove(name: String) = AtomicFile(File(directory, name)).delete()

            override fun list(): List<ChatCacheFile> = directory.listFiles().orEmpty().filter(File::isFile).map {
                ChatCacheFile(it.name, it.length(), it.lastModified())
            }
        }
    }
}
