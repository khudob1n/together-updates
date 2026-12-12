package together.chat

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.util.Size
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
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
    private var videoPermission: CancellableContinuation<Boolean>? = null
    private var galleryPermission: CancellableContinuation<Boolean>? = null
    private var photoPermission: CancellableContinuation<Boolean>? = null
    private val videoRecorder = lazy { AndroidVideoNoteRecorder(activity) }
    private var permissionResult: CancellableContinuation<Boolean>? = null
    private var recorder: MediaRecorder? = null
    private var voiceFile: File? = null
    private var player: MediaPlayer? = null
    private var playerFile: File? = null
    private var voiceReady = false
    private var voicePaused = false
    private var voiceSpeed = 1f

    private val photos = activity.registerForActivityResult(ActivityResultContracts.PickVisualMedia(), ::onSelected)
    private val documents = activity.registerForActivityResult(ActivityResultContracts.OpenDocument(), ::onSelected)
    private val galleryPermissions = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val continuation = galleryPermission
        galleryPermission = null
        continuation?.resume(hasGalleryAccess())
    }
    private val photoPermissionRequest = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val continuation = photoPermission
        photoPermission = null
        continuation?.resume(allowed)
    }
    private val cameraPermissions = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val continuation = videoPermission
        videoPermission = null
        continuation?.resume(hasPermission(Manifest.permission.CAMERA) && hasPermission(Manifest.permission.RECORD_AUDIO))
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
        val uri = suspendCancellableCoroutine<Uri?> { continuation ->
            selection = continuation
            if (source == ChatMediaSource.Library) {
                photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            } else documents.launch(arrayOf("*/*"))
        } ?: return null
        return readSelected(uri, source)
    }

    override suspend fun openGallery(): Boolean {
        if (hasGalleryAccess()) return true
        return suspendCancellableCoroutine { continuation ->
            galleryPermission = continuation
            val permissions = when {
                Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
                else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            galleryPermissions.launch(permissions)
        }
    }

    private fun hasGalleryAccess(): Boolean = if (Build.VERSION.SDK_INT >= 33) {
        hasPermission(Manifest.permission.READ_MEDIA_IMAGES) || hasPermission(Manifest.permission.READ_MEDIA_VIDEO) ||
            (Build.VERSION.SDK_INT >= 34 && hasPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
    } else {
        hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    override suspend fun galleryPage(offset: Int, limit: Int): List<ChatGalleryItem> = withContext(Dispatchers.IO) {
        val mediaType = MediaStore.Files.FileColumns.MEDIA_TYPE
        val date = MediaStore.MediaColumns.DATE_ADDED
        val id = MediaStore.MediaColumns._ID
        val photoType = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
        val videoType = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
        activity.contentResolver.query(
            MediaStore.Files.getContentUri("external"), arrayOf(id, mediaType),
            "$mediaType IN (?, ?)", arrayOf(photoType.toString(), videoType.toString()), "$date DESC, $id DESC",
        )?.use { cursor ->
            if (!cursor.moveToPosition(offset)) return@use emptyList()
            buildList {
                do {
                    val video = cursor.getInt(1) == videoType
                    val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    add(ChatGalleryItem(ContentUris.withAppendedId(collection, cursor.getLong(0)).toString(), video))
                } while (size < limit && cursor.moveToNext())
            }
        }.orEmpty()
    }

    @Suppress("DEPRECATION")
    override suspend fun galleryThumbnail(item: ChatGalleryItem): ImageBitmap? = withContext(Dispatchers.IO) {
        val uri = Uri.parse(item.id)
        val resolver = activity.contentResolver
        val bitmap = if (Build.VERSION.SDK_INT >= 29) {
            resolver.loadThumbnail(uri, Size(240, 240), null)
        } else if (item.video) {
            MediaStore.Video.Thumbnails.getThumbnail(resolver, ContentUris.parseId(uri),
                MediaStore.Video.Thumbnails.MINI_KIND, null)
        } else {
            MediaStore.Images.Thumbnails.getThumbnail(resolver, ContentUris.parseId(uri),
                MediaStore.Images.Thumbnails.MINI_KIND, null)
        }
        bitmap?.asImageBitmap()
    }

    override suspend fun pickGalleryItem(item: ChatGalleryItem): ChatDraft =
        readSelected(Uri.parse(item.id), ChatMediaSource.Library)

    override fun attachmentCamera(): ChatAttachmentCamera = AndroidAttachmentCamera(activity, ::requireCamera)

    private suspend fun requireCamera(video: Boolean) {
        if (video) {
            val missing = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO).filterNot(::hasPermission)
            if (missing.isEmpty()) return
            val allowed = suspendCancellableCoroutine<Boolean> { continuation ->
                videoPermission = continuation
                cameraPermissions.launch(missing.toTypedArray())
            }
            if (!allowed) throw ChatMediaFailure("Разреши доступ к камере и микрофону в настройках")
            return
        }
        val allowed = hasPermission(Manifest.permission.CAMERA) || suspendCancellableCoroutine { continuation ->
            photoPermission = continuation
            photoPermissionRequest.launch(Manifest.permission.CAMERA)
        }
        if (!allowed) throw ChatMediaFailure("Разреши доступ к камере в настройках")
    }

    private suspend fun readSelected(uri: Uri, source: ChatMediaSource): ChatDraft = withContext(Dispatchers.IO) {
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
        val stream = resolver.openInputStream(uri) ?: throw ChatMediaFailure("Файл недоступен")
        chatDraft(source, name, mime, stream.use { it.readForChat() })
    }

    private fun hasPermission(permission: String) =
        ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED

    override val videoNoteCameras by lazy {
        val manager = activity.packageManager
        val hasFront = manager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)
        VideoNoteCameras(
            canSwitch = hasFront && manager.hasSystemFeature(PackageManager.FEATURE_CAMERA),
            canRecordBoth = manager.hasSystemFeature(PackageManager.FEATURE_CAMERA_CONCURRENT),
            hasTorch = manager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH),
            hasFront = hasFront,
        )
    }

    override suspend fun startVideoNote(back: Boolean, dual: Boolean) {
        requireCamera(video = true)
        videoRecorder.value.start(back, dual)
    }

    override suspend fun switchVideoNoteCamera() = videoRecorder.value.switchCamera()

    override suspend fun setVideoNoteDual(enabled: Boolean) = videoRecorder.value.setDual(enabled)

    override suspend fun setVideoNoteTorch(enabled: Boolean) = videoRecorder.value.setTorch(enabled)
    override fun setVideoNoteZoom(ratio: Float) = videoRecorder.value.setZoom(ratio)
    override suspend fun finishVideoNote(): ChatDraft = videoRecorder.value.finish()
    override fun cancelVideoNote() {
        if (videoRecorder.isInitialized()) videoRecorder.value.cancel()
    }

    override fun videoNotePreviewFrame(): ImageBitmap? =
        runCatching { videoRecorder.value.previewBitmap()?.asImageBitmap() }.getOrNull()

    override fun videoNotePreviewReady(): Boolean = videoRecorder.value.previewReady()
    override fun videoNoteRecordingLevel(): Float = videoRecorder.value.recordingLevel()

    @Composable
    override fun VideoNoteCamera(modifier: Modifier) = videoRecorder.value.Preview(modifier)

    override suspend fun inspectAttachment(draft: ChatDraft, photoMaxDimension: Int): ChatAttachmentPreview =
        withContext(Dispatchers.IO) {
            if (draft.attachment.kind == ChatMediaKind.Photo) {
                return@withContext ChatAttachmentPreview(0, frame = androidChatPhoto(draft.bytes, photoMaxDimension))
            }
            inspectRecordedMedia(draft)
        }

    private suspend fun inspectRecordedMedia(draft: ChatDraft): ChatAttachmentPreview {
        val video = draft.attachment.kind == ChatMediaKind.Video
        val file = File.createTempFile("chat-note-", if (video) ".mp4" else ".m4a", activity.cacheDir)
        try {
            file.writeBytes(draft.bytes)
            return inspectAndroidNote(file, video)
        } finally {
            file.delete()
        }
    }

    @Composable
    override fun VideoNotePlayer(
        draft: ChatDraft,
        modifier: Modifier,
        paused: Boolean,
        speed: Float,
        position: (Long) -> Unit,
        finished: (Boolean) -> Unit,
        circle: Boolean,
        fill: Boolean,
        seek: NoteSeekRequest?,
    ) = AndroidVideoNotePlayer(draft, modifier, paused, speed, position, finished, fill, seek)

    override suspend fun startVoice() {
        val allowed = hasPermission(Manifest.permission.RECORD_AUDIO) ||
            suspendCancellableCoroutine { continuation ->
                permissionResult = continuation
                microphone.launch(Manifest.permission.RECORD_AUDIO)
            }
        if (!allowed) throw ChatMediaFailure("Разреши доступ к микрофону в настройках")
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

    override fun voiceRecordingLevel(): Float =
        runCatching { (recorder?.maxAmplitude ?: 0) / 32767f }.getOrDefault(0f).coerceIn(0f, 1f)

    override fun cancelVoice() {
        recorder?.release()
        recorder = null
        voiceFile?.delete()
        voiceFile = null
    }

    private val voiceSeek = MediaPlayerSeek()

    override suspend fun playVoice(draft: ChatDraft, speed: Float, startAtMillis: Long, finished: () -> Unit) {
        val file = File.createTempFile("play-", ".m4a", activity.cacheDir)
        playerFile = file
        voiceSpeed = speed
        if (startAtMillis > 0) voiceSeek.request(startAtMillis, null)
        try {
            withContext(Dispatchers.IO) { file.writeBytes(draft.bytes) }
            if (playerFile != file) return
            val audio = MediaPlayer()
            player = audio
            audio.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            audio.setDataSource(file.absolutePath)
            audio.setOnPreparedListener {
                voiceReady = true
                voiceSeek.apply(it)
                if (!voicePaused) it.playNoteAt(voiceSpeed)
            }
            audio.setOnSeekCompleteListener(voiceSeek::complete)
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
        voiceReady = false
        voicePaused = false
        voiceSpeed = 1f
        voiceSeek.reset()
        playerFile?.delete()
        playerFile = null
    }

    override fun pauseVoice(paused: Boolean) {
        voicePaused = paused
        if (voiceReady) player?.let { if (paused) it.pause() else it.playNoteAt(voiceSpeed) }
    }

    override fun setVoiceSpeed(speed: Float) {
        voiceSpeed = speed
        if (voiceReady && !voicePaused) player?.playNoteAt(speed)
    }

    override fun voicePosition(): Long = voiceSeek.position(player.takeIf { voiceReady })

    override fun seekVoice(positionMillis: Long) {
        voiceSeek.request(positionMillis, player.takeIf { voiceReady })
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
            throw ChatMediaFailure("Нет приложения для открытия этого файла")
        }
    }

    private fun shareUri(file: File): Uri =
        FileProvider.getUriForFile(activity, "${activity.packageName}.chat", file)

    private fun mediaDirectory() = File(activity.cacheDir, "chat-media").apply { mkdirs() }
}

internal fun MediaPlayer.playNoteAt(speed: Float) {
    try {
        playbackParams = PlaybackParams().allowDefaults().setSpeed(speed).setPitch(1f)
    } catch (_: IllegalArgumentException) {
        // Some devices reject speed changes for individual decoders.
    }
    if (!isPlaying) start()
}

private fun checkSize(size: Long) {
    if (size > ChatFileLimit) throw ChatMediaFailure("Максимальный размер файла — 20 МБ")
}

internal fun InputStream.readForChat(): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(32 * 1024)
    while (true) {
        val count = read(buffer)
        if (count == -1) return result.toByteArray()
        checkSize(result.size().toLong() + count)
        result.write(buffer, 0, count)
    }
}
