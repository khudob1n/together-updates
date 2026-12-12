package together.chat

import android.os.Build
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.CompositionSettings
import androidx.camera.core.ConcurrentCamera
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.TorchState
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.media3.effect.Media3Effect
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
import androidx.compose.runtime.key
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class AndroidVideoNoteRecorder(private val activity: ComponentActivity) {
    private val main = ContextCompat.getMainExecutor(activity)
    private var previewView by mutableStateOf<PreviewView?>(null)
    private var active: Capture? = null

    private class Capture(val provider: ProcessCameraProvider, var selector: CameraSelector, var dual: Boolean) {
        val changes = Mutex()
        val files = mutableListOf<AndroidRecordedNotePart>()
        var segment: Segment? = null
        var finishing = false
        var discarded = false
        var zoom = 1f
    }

    private class Segment(val file: File, val dual: Boolean) {
        val started = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Boolean>()
        var recording: Recording? = null
        var torchCamera: Camera? = null
        var cameras = emptyList<Camera>()
        var discard = false
        var effect: Media3Effect? = null
        var audioLevel = 0f
    }

    @Composable
    fun Preview(modifier: Modifier) {
        previewView?.let { view ->
            key(view) { AndroidView(factory = { view }, modifier = modifier) }
        }
    }

    fun previewReady() = previewView?.previewStreamState?.value == PreviewView.StreamState.STREAMING

    fun recordingLevel() = active?.segment?.audioLevel ?: 0f

    fun previewBitmap() = previewView?.takeIf { previewReady() }?.bitmap

    suspend fun start(back: Boolean, dual: Boolean) {
        val provider = awaitCameraProvider(activity)
        val preferred = selector(back)
        val selected = if (provider.hasCamera(preferred)) preferred else selector(!back)
        if (!provider.hasCamera(selected)) throw ChatMediaFailure("На устройстве нет камеры")
        val capture = Capture(provider, selected, dual)
        active = capture
        try {
            capture.changes.withLock { startSegment(capture, selected, dual) }
        } catch (failure: Exception) {
            discard(capture)
            throw failure
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun startSegment(capture: Capture, selector: CameraSelector, dual: Boolean) {
        if (capture.finishing || capture.discarded) throw ChatMediaFailure("Видеозапись уже завершена")
        val view = PreviewView(activity).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        val preview = Preview.Builder().apply {
            if (dual) setResolutionSelector(ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build())
        }.build().apply { setSurfaceProvider(view.surfaceProvider) }
        val recorder = Recorder.Builder().setQualitySelector(
            QualitySelector.fromOrderedList(listOf(Quality.SD, Quality.HD), FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))
        ).build()
        val video = VideoCapture.Builder(recorder)
            .setMirrorMode(if (dual) MirrorMode.MIRROR_MODE_OFF else MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
            .build()
        val segment = Segment(File.createTempFile("video-note-", ".mp4", activity.cacheDir), dual)
        capture.segment = segment
        previewView = view
        try {
            segment.cameras = bindCameras(capture.provider, selector, preview, video, segment)
            segment.torchCamera = segment.cameras.firstOrNull { it.cameraInfo.hasFlashUnit() }
            val output = FileOutputOptions.Builder(segment.file)
                .setDurationLimitMillis(VideoNoteSecondsLimit * 1_000L)
                .setFileSizeLimit(ChatFileLimit.toLong())
                .build()
            segment.recording = recorder.prepareRecording(activity, output).withAudioEnabled().start(main) { event ->
                segment.audioLevel = event.recordingStats.audioStats.audioAmplitude.toFloat().coerceIn(0f, 1f)
                when (event) {
                    is VideoRecordEvent.Start -> segment.started.complete(Unit)
                    is VideoRecordEvent.Finalize -> {
                        val success = event.error in listOf(
                            VideoRecordEvent.Finalize.ERROR_NONE,
                            VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
                            VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
                        )
                        segment.finished.complete(success)
                        if (!success) {
                            segment.started.completeExceptionally(ChatMediaFailure("Не удалось начать видеозапись"))
                        }
                        if (segment.discard) segment.file.delete()
                    }
                }
            }
            if (withTimeoutOrNull(5_000) { segment.started.await() } == null) {
                throw ChatMediaFailure("Камера не успела включиться")
            }
            if (capture.zoom != 1f) applyZoom(segment, capture.zoom)
        } catch (failure: Exception) {
            releaseSegment(capture, segment, keepFile = false)
            throw failure
        }
    }

    private fun bindCameras(
        provider: ProcessCameraProvider,
        selector: CameraSelector,
        preview: Preview,
        video: VideoCapture<Recorder>,
        segment: Segment,
    ): List<Camera> {
        if (!segment.dual) {
            return listOf(provider.bindToLifecycle(activity, selector, preview, video))
        }
        val combination = provider.availableConcurrentCameraInfos.firstOrNull { cameras ->
            cameras.any { it.lensFacing == CameraSelector.LENS_FACING_BACK } &&
                cameras.any { it.lensFacing == CameraSelector.LENS_FACING_FRONT }
        } ?: throw ChatMediaFailure("Одновременная запись с двух камер недоступна")
        val primaryFacing = if (selector === CameraSelector.DEFAULT_BACK_CAMERA) {
            CameraSelector.LENS_FACING_BACK
        } else CameraSelector.LENS_FACING_FRONT
        val primary = combination.first { it.lensFacing == primaryFacing }.cameraSelector
        val secondary = combination.first { it.lensFacing != primaryFacing }.cameraSelector
        val effect = Media3Effect(activity, CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE, main) {
            segment.started.completeExceptionally(ChatMediaFailure("Не удалось обработать два ракурса"))
            segment.recording?.stop()
        }
        segment.effect = effect
        effect.setEffects(listOf(AndroidVideoNoteCircles(true)))
        val useCases = UseCaseGroup.Builder().addUseCase(preview).addUseCase(video).addEffect(effect).build()
        val left = CompositionSettings.Builder().setScale(.5f, 1f).setOffset(-.5f, 0f).build()
        val right = CompositionSettings.Builder().setScale(.5f, 1f).setOffset(.5f, 0f).build()
        try {
            val cameras = provider.bindToLifecycle(listOf(
                ConcurrentCamera.SingleCameraConfig(primary, useCases, left, activity),
                ConcurrentCamera.SingleCameraConfig(secondary, useCases, right, activity),
            ))
            return cameras.cameras
        } catch (_: IllegalArgumentException) {
            throw ChatMediaFailure("Не удалось запустить обе камеры")
        } catch (_: UnsupportedOperationException) {
            throw ChatMediaFailure("Одновременная запись с двух камер недоступна")
        }
    }

    suspend fun switchCamera() {
        val capture = active ?: throw ChatMediaFailure("Нет активной видеозаписи")
        val next = selector(capture.selector === CameraSelector.DEFAULT_FRONT_CAMERA)
        if (!capture.provider.hasCamera(next)) throw ChatMediaFailure("Вторая камера недоступна")
        changeCameras(capture, next, capture.dual)
    }

    suspend fun setDual(enabled: Boolean) {
        val capture = active ?: throw ChatMediaFailure("Нет активной видеозаписи")
        if (capture.dual != enabled) changeCameras(capture, capture.selector, enabled)
    }

    private suspend fun changeCameras(capture: Capture, next: CameraSelector, dual: Boolean) {
        capture.changes.withLock {
            if (capture.finishing || capture.discarded) return
            val previous = capture.segment?.torchCamera
            val restoreTorch = previous?.cameraInfo?.torchState?.value == TorchState.ON
            closeSegment(capture)
            if (capture.finishing || capture.discarded) return
            try {
                startSegment(capture, next, dual)
                capture.selector = next
                capture.dual = dual
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (!capture.finishing && !capture.discarded) {
                    try {
                        startSegment(capture, capture.selector, capture.dual)
                        if (restoreTorch) setTorch(true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Already finalized segments can still be sent.
                    }
                }
                throw failure
            }
        }
    }

    suspend fun setTorch(enabled: Boolean) {
        val camera = active?.segment?.torchCamera
        if (camera == null) {
            if (enabled) throw ChatMediaFailure("Вспышка доступна с задней камерой")
            return
        }
        suspendCancellableCoroutine<Unit> { continuation ->
            val change = camera.cameraControl.enableTorch(enabled)
            change.addListener({
                if (continuation.isActive) {
                    try {
                        change.get()
                        continuation.resume(Unit)
                    } catch (_: Exception) {
                        continuation.resumeWithException(ChatMediaFailure("Не удалось изменить вспышку"))
                    }
                }
            }, main)
        }
    }

    fun setZoom(ratio: Float) {
        val capture = active ?: return
        if (capture.finishing || capture.discarded) return
        capture.zoom = ratio
        capture.segment?.let { applyZoom(it, ratio) }
    }

    private fun applyZoom(segment: Segment, ratio: Float) {
        segment.cameras.forEach { camera ->
            val limits = camera.cameraInfo.zoomState.value ?: return@forEach
            camera.cameraControl.setZoomRatio(ratio.coerceIn(limits.minZoomRatio, limits.maxZoomRatio))
        }
    }

    suspend fun finish(): ChatDraft {
        val capture = active ?: throw ChatMediaFailure("Нет активной видеозаписи")
        capture.finishing = true
        capture.segment?.recording?.stop()
        return try {
            capture.changes.withLock {
                closeSegment(capture)
                val parts = capture.files.toList()
                if (parts.isEmpty()) throw ChatMediaFailure("Не удалось сохранить видеозапись")
                if (parts.size == 1) return@withLock readDraft(parts.single().file, parts.single().dual)
                val output = File.createTempFile("video-note-joined-", ".mp4", activity.cacheDir).also { it.delete() }
                try {
                    joinAndroidNoteParts(activity, parts, output)
                    readDraft(output, dual = parts.any { it.dual })
                } finally {
                    output.delete()
                }
            }
        } finally {
            discard(capture)
        }
    }

    private suspend fun readDraft(file: File, dual: Boolean): ChatDraft =
        withContext(Dispatchers.IO) { videoNoteDraft(file.inputStream().use { it.readForChat() }, dual) }

    private suspend fun closeSegment(capture: Capture) {
        val segment = capture.segment ?: return
        segment.recording?.stop()
        segment.torchCamera?.cameraControl?.enableTorch(false)
        val ended = withTimeoutOrNull(5_000) { segment.finished.await() }
        val keep = ended == true && !capture.discarded && segment.file.length() > 0
        if (keep) capture.files.add(AndroidRecordedNotePart(segment.file, segment.dual))
        releaseSegment(capture, segment, keepFile = keep)
    }

    private fun releaseSegment(capture: Capture, segment: Segment, keepFile: Boolean) {
        if (!keepFile) {
            segment.discard = true
            segment.recording?.stop()
        }
        if (capture.segment === segment) {
            capture.segment = null
            if (active === capture) {
                capture.provider.unbindAll()
                previewView = null
            }
        }
        segment.effect?.close()
        if (!keepFile && (segment.recording == null || segment.finished.isCompleted)) segment.file.delete()
    }

    fun cancel() {
        active?.let(::discard)
    }

    private fun discard(capture: Capture) {
        if (capture.discarded) return
        capture.discarded = true
        capture.segment?.let { releaseSegment(capture, it, keepFile = false) }
        if (active === capture) active = null
        capture.files.forEach { it.file.delete() }
        capture.files.clear()
    }

    private fun selector(back: Boolean): CameraSelector =
        if (back) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
}

@Composable
internal fun AndroidVideoNotePlayer(
    draft: ChatDraft,
    modifier: Modifier,
    paused: Boolean,
    speed: Float,
    position: (Long) -> Unit,
    finished: (Boolean) -> Unit,
    fill: Boolean,
    seek: NoteSeekRequest?,
) {
    val context = LocalContext.current
    val callback by rememberUpdatedState(finished)
    val reportPosition by rememberUpdatedState(position)
    var path by remember(draft) { mutableStateOf<String?>(null) }
    var playerView by remember(draft) { mutableStateOf<VideoNoteTexture?>(null) }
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
            factory = { VideoNoteTexture(it, videoPath, fill) { success -> callback(success) }.also { playerView = it } },
            modifier = modifier,
            update = { it.updatePlayback(paused, speed) },
            onReset = null,
            onRelease = { it.close(); playerView = null },
        )
    }
    LaunchedEffect(playerView, seek) {
        val view = playerView ?: return@LaunchedEffect
        seek?.let { view.seek(it.positionMillis) }
    }
    LaunchedEffect(playerView, paused) {
        val view = playerView ?: return@LaunchedEffect
        reportPosition(view.position())
        while (!paused && isActive) {
            delay(NotePositionIntervalMillis)
            reportPosition(view.position())
        }
    }
}

private class VideoNoteTexture(
    context: Context,
    private val path: String,
    private val fill: Boolean,
    private val finished: (Boolean) -> Unit,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var ready = false
    private var paused = false
    private var speed = 1f
    private val seek = MediaPlayerSeek()

    init {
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
            audioVideo.setOnVideoSizeChangedListener { _, _, _ -> scaleVideo() }
            audioVideo.setOnPreparedListener {
                ready = true
                scaleVideo()
                seek.apply(it)
                if (!paused) it.playNoteAt(speed)
            }
            audioVideo.setOnSeekCompleteListener(seek::complete)
            audioVideo.setOnCompletionListener { finished(true) }
            audioVideo.setOnErrorListener { _, _, _ -> finished(false); true }
            audioVideo.prepareAsync()
        } catch (_: Exception) {
            close()
            finished(false)
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = scaleVideo()
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        close()
        return true
    }

    fun close() {
        ready = false
        seek.releasePlayer()
        player?.release()
        player = null
        surface?.release()
        surface = null
    }

    fun updatePlayback(paused: Boolean, speed: Float) {
        if (this.paused == paused && this.speed == speed) return
        this.paused = paused
        this.speed = speed
        if (ready) player?.let { if (paused) it.pause() else it.playNoteAt(speed) }
    }

    fun seek(positionMillis: Long) = seek.request(positionMillis, player.takeIf { ready })

    fun position(): Long = seek.position(player.takeIf { ready })

    private fun scaleVideo() {
        val video = player ?: return
        if (video.videoWidth == 0 || video.videoHeight == 0 || width == 0 || height == 0) return
        val ratio = (video.videoWidth.toFloat() / video.videoHeight) / (width.toFloat() / height)
        val inverseRatio = 1f / ratio
        val scaleX = if (fill) ratio.coerceAtLeast(1f) else ratio.coerceAtMost(1f)
        val scaleY = if (fill) inverseRatio.coerceAtLeast(1f) else inverseRatio.coerceAtMost(1f)
        setTransform(Matrix().apply { setScale(scaleX, scaleY, width / 2f, height / 2f) })
    }
}

internal class MediaPlayerSeek {
    private var target: Long? = null
    private var inFlight: Long? = null

    fun request(positionMillis: Long, player: MediaPlayer?) {
        target = positionMillis
        player?.let(::apply)
    }

    fun apply(player: MediaPlayer) {
        val position = target ?: return
        if (inFlight != null) return
        val time = position.coerceIn(0, (player.duration.toLong() - 1).coerceAtLeast(0))
        inFlight = position
        if (Build.VERSION.SDK_INT >= 26) player.seekTo(time, MediaPlayer.SEEK_CLOSEST)
        else {
            @Suppress("DEPRECATION")
            player.seekTo(time.toInt())
        }
    }

    fun complete(player: MediaPlayer) {
        if (target == inFlight) target = null
        inFlight = null
        apply(player)
    }

    fun position(player: MediaPlayer?): Long = target ?: player?.currentPosition?.toLong() ?: 0L

    fun reset() {
        target = null
        releasePlayer()
    }

    fun releasePlayer() { inFlight = null }
}
