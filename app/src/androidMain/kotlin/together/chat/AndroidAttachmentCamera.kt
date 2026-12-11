package together.chat

import android.annotation.SuppressLint
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal class AndroidAttachmentCamera(
    private val activity: ComponentActivity,
    private val requirePermissions: suspend (Boolean) -> Unit,
) : ChatAttachmentCamera {
    private val main = ContextCompat.getMainExecutor(activity)
    private val previewView = PreviewView(activity).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    }
    private var provider: ProcessCameraProvider? = null
    private var bound = emptyList<UseCase>()
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var closed = false

    @Composable
    override fun Preview(modifier: Modifier) {
        AndroidView(factory = { previewView }, modifier = modifier)
    }

    override suspend fun open(video: Boolean, front: Boolean) {
        requirePermissions(video)
        val cameraProvider = provider ?: awaitCameraProvider(activity)
        if (closed) return
        provider = cameraProvider
        val preferred = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val alternative = if (front) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        val selector = if (cameraProvider.hasCamera(preferred)) preferred else alternative
        if (!cameraProvider.hasCamera(selector)) throw ChatMediaFailure("на устройстве нет камеры")

        cameraProvider.unbind(*bound.toTypedArray())
        bound = emptyList()
        val preview = Preview.Builder().build().apply { setSurfaceProvider(previewView.surfaceProvider) }
        imageCapture = if (video) null else ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
        videoCapture = if (!video) null else VideoCapture.Builder(Recorder.Builder()
            .setQualitySelector(QualitySelector.fromOrderedList(
                listOf(Quality.HD, Quality.SD), FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
            )).build())
            .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).build()
        val capture = imageCapture ?: checkNotNull(videoCapture)
        cameraProvider.bindToLifecycle(activity, selector, preview, capture)
        bound = listOf(preview, capture)
    }

    override suspend fun takePhoto(): ChatDraft {
        val output = imageCapture ?: throw ChatMediaFailure("камера ещё не готова")
        val file = File.createTempFile("chat-photo-", ".jpg", activity.cacheDir)
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                output.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), main,
                    object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                            if (continuation.isActive) continuation.resume(Unit) else file.delete()
                        }

                        override fun onError(exception: ImageCaptureException) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(ChatMediaFailure("не удалось сделать фото"))
                            } else file.delete()
                        }
                    })
            }
            return readCapture(file, video = false)
        } finally {
            file.delete()
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun recordVideo(started: () -> Unit): ChatDraft {
        val output = videoCapture?.output ?: throw ChatMediaFailure("камера ещё не готова")
        val file = File.createTempFile("chat-movie-", ".mp4", activity.cacheDir)
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                val options = FileOutputOptions.Builder(file)
                    .setFileSizeLimit(ChatFileLimit.toLong() - 128 * 1024L)
                    .setDurationLimitMillis(VideoNoteSecondsLimit * 1_000L)
                    .build()
                recording = output.prepareRecording(activity, options).withAudioEnabled().start(main) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> if (continuation.isActive) started()
                        is VideoRecordEvent.Finalize -> {
                            recording = null
                            val usable = event.error in listOf(
                                VideoRecordEvent.Finalize.ERROR_NONE,
                                VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
                                VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
                            )
                            if (!continuation.isActive) file.delete()
                            else if (usable) continuation.resume(Unit)
                            else continuation.resumeWithException(ChatMediaFailure("не удалось записать видео"))
                        }
                    }
                }
                continuation.invokeOnCancellation { activity.runOnUiThread { stopVideo() } }
            }
            return readCapture(file, video = true)
        } finally {
            file.delete()
        }
    }

    override fun stopVideo() {
        recording?.stop()
    }

    override fun close() {
        closed = true
        stopVideo()
        provider?.unbind(*bound.toTypedArray())
        bound = emptyList()
    }

    private suspend fun readCapture(file: File, video: Boolean): ChatDraft = withContext(Dispatchers.IO) {
        chatDraft(ChatMediaSource.Library, if (video) "видео.mp4" else "фото.jpg",
            if (video) "video/mp4" else "image/jpeg", file.inputStream().use { it.readForChat() })
    }
}

internal suspend fun awaitCameraProvider(activity: ComponentActivity): ProcessCameraProvider =
    suspendCancellableCoroutine { continuation ->
        val future = ProcessCameraProvider.getInstance(activity)
        future.addListener({
            if (continuation.isActive) {
                try {
                    continuation.resume(future.get())
                } catch (failure: Exception) {
                    continuation.resumeWithException(failure)
                }
            }
        }, ContextCompat.getMainExecutor(activity))
    }
