package together.chat

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

@OptIn(UnstableApi::class)
internal suspend fun joinAndroidNoteParts(activity: ComponentActivity, parts: List<AndroidRecordedNotePart>, output: File) {
    val frame = Presentation.createForWidthAndHeight(480, 480, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
    val dualNote = parts.any { it.dual }
    val items = parts.map { part ->
        val effects = if (dualNote && !part.dual) listOf(AndroidVideoNoteCircles(false), frame) else listOf(frame)
        EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(part.file))).setEffects(Effects(emptyList(), effects)).build()
    }
    val composition = Composition.Builder(EditedMediaItemSequence.Builder(items).build()).build()
    suspendCancellableCoroutine<Unit> { continuation ->
        val encoder = DefaultEncoderFactory.Builder(activity).setRequestedVideoEncoderSettings(
            VideoEncoderSettings.Builder().setBitrate(1_750_000).build(),
        ).build()
        val transformer = Transformer.Builder(activity)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoder)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    if (continuation.isActive) continuation.resume(Unit)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exception: ExportException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(ChatMediaFailure("Не удалось объединить фрагменты видеозаписи"))
                    }
                }
            }).build()
        continuation.invokeOnCancellation { activity.runOnUiThread { transformer.cancel() } }
        transformer.start(composition, output.absolutePath)
    }
}

internal data class AndroidRecordedNotePart(val file: File, val dual: Boolean)
