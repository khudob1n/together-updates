package together.chat

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class AndroidVideoNoteRecorder(private val activity: ComponentActivity) {
    private val main = ContextCompat.getMainExecutor(activity)
    private var previewView by mutableStateOf<PreviewView?>(null)
    private var active: Capture? = null

    private class Capture(
        val file: File,
        val provider: ProcessCameraProvider,
        val preview: Preview,
        val video: VideoCapture<Recorder>,
    ) {
        val started = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        var recording: Recording? = null
        var discard = false
    }

    @Composable
    fun Preview(modifier: Modifier) {
        previewView?.let { view ->
            AndroidView(factory = { view }, modifier = modifier)
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun start() {
        val provider = suspendCancellableCoroutine<ProcessCameraProvider> { continuation ->
            val future = ProcessCameraProvider.getInstance(activity)
            future.addListener({
                if (continuation.isActive) {
                    try {
                        continuation.resume(future.get())
                    } catch (failure: Exception) {
                        continuation.resumeWithException(failure)
                    }
                }
            }, main)
        }
        val front = CameraSelector.DEFAULT_FRONT_CAMERA
        val selector = if (provider.hasCamera(front)) front else CameraSelector.DEFAULT_BACK_CAMERA
        if (!provider.hasCamera(selector)) throw ChatMediaFailure("на устройстве нет камеры")
        val view = PreviewView(activity).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            clipToVideoCircle()
        }
        val preview = Preview.Builder().build().apply { setSurfaceProvider(view.surfaceProvider) }
        val recorder = Recorder.Builder().setQualitySelector(
            QualitySelector.fromOrderedList(listOf(Quality.SD, Quality.HD), FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))
        ).build()
        val video = VideoCapture.Builder(recorder).setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).build()
        val file = File.createTempFile("video-note-", ".mp4", activity.cacheDir)
        val capture = Capture(file, provider, preview, video)
        active = capture
        previewView = view
        try {
            provider.bindToLifecycle(activity, selector, preview, video)
            val output = FileOutputOptions.Builder(file)
                .setDurationLimitMillis(VideoNoteSecondsLimit * 1_000L)
                .setFileSizeLimit(ChatFileLimit.toLong())
                .build()
            capture.recording = recorder.prepareRecording(activity, output).withAudioEnabled().start(main) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> capture.started.complete(Unit)
                    is VideoRecordEvent.Finalize -> {
                        val success = event.error in listOf(
                            VideoRecordEvent.Finalize.ERROR_NONE,
                            VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
                            VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
                        )
                        if (success) capture.finished.complete(Unit)
                        else {
                            val failure = ChatMediaFailure("не удалось сохранить видеозапись")
                            capture.started.completeExceptionally(failure)
                            capture.finished.completeExceptionally(failure)
                        }
                        if (capture.discard) release(capture)
                    }
                }
            }
            capture.started.await()
        } catch (failure: Exception) {
            discard(capture)
            throw failure
        }
    }

    suspend fun finish(): ChatDraft {
        val capture = active ?: throw ChatMediaFailure("нет активной видеозаписи")
        capture.recording?.stop()
        return try {
            capture.finished.await()
            withContext(Dispatchers.IO) { videoNoteDraft(capture.file.inputStream().use { it.readForChat() }) }
        } finally {
            discard(capture)
        }
    }

    fun cancel() {
        active?.let(::discard)
    }

    private fun discard(capture: Capture) {
        if (capture.discard) return
        capture.discard = true
        if (active === capture) {
            active = null
            previewView = null
        }
        if (capture.recording == null || capture.finished.isCompleted) release(capture)
        else capture.recording?.stop()
    }

    private fun release(capture: Capture) {
        capture.provider.unbind(capture.preview, capture.video)
        capture.file.delete()
    }
}

@Composable
internal fun AndroidVideoNotePlayer(draft: ChatDraft, modifier: Modifier, finished: (Boolean) -> Unit) {
    val context = LocalContext.current
    val callback by rememberUpdatedState(finished)
    var path by remember(draft) { mutableStateOf<String?>(null) }
    LaunchedEffect(draft) {
        val file = File.createTempFile("play-note-", ".mp4", context.cacheDir)
        try {
            withContext(Dispatchers.IO) { file.writeBytes(draft.bytes) }
            path = file.absolutePath
            awaitCancellation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            callback(false)
        } finally {
            file.delete()
        }
    }
    path?.let { videoPath ->
        AndroidView(
            factory = { VideoNoteTexture(it, videoPath) { success -> callback(success) } },
            modifier = modifier,
            onReset = null,
            onRelease = { it.close() },
        )
    }
}

private class VideoNoteTexture(
    context: Context,
    private val path: String,
    private val finished: (Boolean) -> Unit,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private var player: MediaPlayer? = null
    private var surface: Surface? = null

    init {
        clipToVideoCircle()
        surfaceTextureListener = this
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val renderSurface = Surface(texture)
        surface = renderSurface
        val audioVideo = MediaPlayer()
        player = audioVideo
        try {
            audioVideo.setDataSource(path)
            audioVideo.setSurface(renderSurface)
            audioVideo.setOnVideoSizeChangedListener { _, _, _ -> fillCircle() }
            audioVideo.setOnPreparedListener {
                fillCircle()
                it.start()
            }
            audioVideo.setOnCompletionListener { finished(true) }
            audioVideo.setOnErrorListener { _, _, _ -> finished(false); true }
            audioVideo.prepareAsync()
        } catch (_: Exception) {
            close()
            finished(false)
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = fillCircle()
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        close()
        return true
    }

    fun close() {
        player?.release()
        player = null
        surface?.release()
        surface = null
    }

    private fun fillCircle() {
        val video = player ?: return
        if (video.videoWidth == 0 || video.videoHeight == 0 || width == 0 || height == 0) return
        val ratio = (video.videoWidth.toFloat() / video.videoHeight) / (width.toFloat() / height)
        setTransform(Matrix().apply {
            setScale(ratio.coerceAtLeast(1f), (1 / ratio).coerceAtLeast(1f), width / 2f, height / 2f)
        })
    }
}

private fun View.clipToVideoCircle() {
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setOval(0, 0, view.width, view.height)
        }
    }
    clipToOutline = true
}
