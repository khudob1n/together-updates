package together.chat

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

class ChatFileProvider : FileProvider()

internal class AndroidChatMedia(private val activity: ComponentActivity) : ChatMedia {
    private var selection: CancellableContinuation<Uri?>? = null
    private var cameraResult: CancellableContinuation<ActivityResult>? = null
    private var permissionResult: CancellableContinuation<Boolean>? = null
    private var recorder: MediaRecorder? = null
    private var voiceFile: File? = null
    private var player: MediaPlayer? = null
    private var playerFile: File? = null

    private val photos = activity.registerForActivityResult(ActivityResultContracts.PickVisualMedia(), ::onSelected)
    private val documents = activity.registerForActivityResult(ActivityResultContracts.OpenDocument(), ::onSelected)
    private val camera = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val continuation = cameraResult
        cameraResult = null
        continuation?.resume(result)
    }
    private val microphone = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val continuation = permissionResult
        permissionResult = null
        continuation?.resume(allowed)
    }

    private fun onSelected(uri: Uri?) {
        val continuation = selection
        selection = null
        continuation?.resume(uri)
    }

    override suspend fun pick(source: ChatMediaSource): ChatDraft? {
        if (source == ChatMediaSource.Camera) return recordVideo()
        val uri = suspendCancellableCoroutine<Uri?> { continuation ->
            selection = continuation
            if (source == ChatMediaSource.Library) {
                photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            } else documents.launch(arrayOf("*/*"))
        } ?: return null
        return withContext(Dispatchers.IO) {
            val resolver = activity.contentResolver
            var name = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) {
                    if (!it.isNull(1)) checkSize(it.getLong(1))
                    name = it.getString(0) ?: name
                }
            }
            val mime = resolver.getType(uri)?.takeUnless { it == "application/octet-stream" }
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"
            val stream = resolver.openInputStream(uri) ?: throw ChatMediaFailure("файл недоступен")
            chatDraft(source, name, mime, stream.use { it.readForChat() })
        }
    }

    private suspend fun recordVideo(): ChatDraft? {
        val file = File.createTempFile("video-", ".mp4", mediaDirectory())
        try {
            val uri = shareUri(file)
            val intent = Intent(MediaStore.ACTION_VIDEO_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 0)
                putExtra(MediaStore.EXTRA_DURATION_LIMIT, 30)
                putExtra(MediaStore.EXTRA_SIZE_LIMIT, ChatFileLimit.toLong())
                clipData = ClipData.newRawUri("видео", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            val result = try {
                suspendCancellableCoroutine<ActivityResult> { continuation ->
                    cameraResult = continuation
                    camera.launch(intent)
                }
            } catch (_: ActivityNotFoundException) {
                throw ChatMediaFailure("на устройстве нет приложения камеры")
            }
            if (result.resultCode != Activity.RESULT_OK) return null
            return withContext(Dispatchers.IO) {
                checkSize(file.length())
                val alternate = result.data?.data
                val stream = if (file.length() > 0) file.inputStream()
                else alternate?.let(activity.contentResolver::openInputStream)
                    ?: throw ChatMediaFailure("не удалось сохранить видео")
                chatDraft(ChatMediaSource.Camera, "видеосообщение.mp4", "video/mp4",
                    stream.use { it.readForChat() })
            }
        } finally {
            cameraResult = null
            file.delete()
        }
    }

    override suspend fun startVoice() {
        val allowed = ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ||
            suspendCancellableCoroutine { continuation ->
                permissionResult = continuation
                microphone.launch(Manifest.permission.RECORD_AUDIO)
            }
        if (!allowed) throw ChatMediaFailure("разреши доступ к микрофону в настройках")
        val file = File.createTempFile("voice-", ".m4a", activity.cacheDir)
        voiceFile = file
        val recording = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(activity)
        else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        recorder = recording
        try {
            recording.setAudioSource(MediaRecorder.AudioSource.MIC)
            recording.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recording.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recording.setAudioChannels(1)
            recording.setAudioSamplingRate(44_100)
            recording.setAudioEncodingBitRate(64_000)
            recording.setOutputFile(file.absolutePath)
            recording.prepare()
            recording.start()
        } catch (failure: Exception) {
            cancelVoice()
            throw failure
        }
    }

    override suspend fun finishVoice(): ChatDraft {
        val recording = checkNotNull(recorder)
        val file = checkNotNull(voiceFile)
        recorder = null
        voiceFile = null
        try {
            try { recording.stop() } finally { recording.release() }
            return withContext(Dispatchers.IO) { voiceDraft(file.inputStream().use { it.readForChat() }) }
        } finally {
            file.delete()
        }
    }

    override fun cancelVoice() {
        recorder?.release()
        recorder = null
        voiceFile?.delete()
        voiceFile = null
    }

    override suspend fun playVoice(draft: ChatDraft, finished: () -> Unit) {
        val file = File.createTempFile("play-", ".m4a", activity.cacheDir)
        playerFile = file
        try {
            withContext(Dispatchers.IO) { file.writeBytes(draft.bytes) }
            val audio = MediaPlayer()
            player = audio
            audio.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            audio.setDataSource(file.absolutePath)
            audio.setOnPreparedListener { it.start() }
            audio.setOnCompletionListener {
                stopVoice()
                finished()
            }
            audio.setOnErrorListener { _, _, _ ->
                stopVoice()
                finished()
                true
            }
            audio.prepareAsync()
        } catch (failure: Exception) {
            stopVoice()
            throw failure
        }
    }

    override fun stopVoice() {
        player?.release()
        player = null
        playerFile?.delete()
        playerFile = null
    }

    override suspend fun preview(draft: ChatDraft) {
        val file = withContext(Dispatchers.IO) {
            val directory = mediaDirectory()
            val expires = System.currentTimeMillis() - 24 * 60 * 60_000L
            directory.listFiles()?.filter { it.lastModified() < expires }?.forEach { it.deleteRecursively() }
            val folder = File(directory, "preview-${UUID.randomUUID()}").apply { mkdir() }
            File(folder, draft.attachment.name).apply { writeBytes(draft.bytes) }
        }
        val uri = shareUri(file)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, draft.attachment.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            file.parentFile?.deleteRecursively()
            throw ChatMediaFailure("нет приложения для открытия этого файла")
        }
    }

    private fun shareUri(file: File): Uri =
        FileProvider.getUriForFile(activity, "${activity.packageName}.chat", file)

    private fun mediaDirectory() = File(activity.cacheDir, "chat-media").apply { mkdirs() }
}

private fun checkSize(size: Long) {
    if (size > ChatFileLimit) throw ChatMediaFailure("максимальный размер файла — 20 МБ")
}

private fun InputStream.readForChat(): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(32 * 1024)
    while (true) {
        val count = read(buffer)
        if (count == -1) return result.toByteArray()
        checkSize(result.size().toLong() + count)
        result.write(buffer, 0, count)
    }
}
