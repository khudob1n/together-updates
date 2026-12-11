package together.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun androidChatPhoto(bytes: ByteArray, maxDimension: Int): ImageBitmap? {
    val bitmap = if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            val scale = (maxDimension.toFloat() / maxOf(width, height)).coerceAtMost(1f)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
        }
    } else {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val longestSide = maxOf(options.outWidth, options.outHeight)
        if (longestSide <= 0) return null
        var sample = 1
        while (longestSide / sample > maxDimension) sample *= 2
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
    return bitmap?.asImageBitmap()
}

internal suspend fun inspectAndroidNote(file: File, video: Boolean): ChatAttachmentPreview {
    val metadata = MediaMetadataRetriever()
    try {
        metadata.setDataSource(file.absolutePath)
        val duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        if (!video) {
            val waveform = try {
                if (duration in 1..Long.MAX_VALUE / 1_000) readWaveform(file, duration * 1_000) else emptyList()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            return ChatAttachmentPreview(duration, waveform)
        }
        val time = minOf(duration * 200, 200_000L)
        val frame = if (Build.VERSION.SDK_INT >= 27) {
            metadata.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 384, 384)
        } else {
            metadata.getFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.scaledCover()
        }
        return ChatAttachmentPreview(duration, frame = frame?.asImageBitmap())
    } finally {
        metadata.release()
    }
}

private fun Bitmap.scaledCover(): Bitmap {
    val scale = 384f / maxOf(width, height)
    if (scale >= 1f) return this
    return Bitmap.createScaledBitmap(this, (width * scale).toInt().coerceAtLeast(1),
        (height * scale).toInt().coerceAtLeast(1), true).also { if (it !== this) recycle() }
}

private suspend fun readWaveform(file: File, durationUs: Long): List<Float> {
    val input = MediaExtractor()
    try {
        input.setDataSource(file.absolutePath)
        val index = (0 until input.trackCount).firstOrNull {
            input.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: return emptyList()
        val format = input.getTrackFormat(index)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: return emptyList()
        input.selectTrack(index)
        val decoder = MediaCodec.createDecoderByType(mime)
        try {
            decoder.configure(format, null, null, 0)
            decoder.start()
            return decodeWaveform(input, decoder, format, durationUs)
        } finally {
            decoder.release()
        }
    } finally {
        input.release()
    }
}

private suspend fun decodeWaveform(
    input: MediaExtractor, decoder: MediaCodec, format: MediaFormat, durationUs: Long,
): List<Float> {
    val peaks = IntArray(VoiceWaveformBars)
    val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    if (sampleRate <= 0 || channels <= 0) return emptyList()
    val info = MediaCodec.BufferInfo()
    var inputDone = false
    var idle = 0
    while (idle < 200) {
        currentCoroutineContext().ensureActive()
        if (!inputDone) {
            val slot = decoder.dequeueInputBuffer(3_000)
            if (slot >= 0) {
                val buffer = checkNotNull(decoder.getInputBuffer(slot))
                buffer.clear()
                val count = input.readSampleData(buffer, 0)
                inputDone = count < 0
                decoder.queueInputBuffer(slot, 0, count.coerceAtLeast(0), input.sampleTime.coerceAtLeast(0),
                    if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                if (!inputDone) input.advance()
            }
        }
        val slot = decoder.dequeueOutputBuffer(info, 5_000)
        if (slot < 0) {
            idle++
            continue
        }
        idle = 0
        val pcm = decoder.getOutputBuffer(slot)?.let {
            it.position(info.offset)
            it.limit(info.offset + info.size)
            it.order(ByteOrder.nativeOrder()).asShortBuffer()
        }
        if (pcm != null) {
            for (sample in 0 until pcm.limit() step 4 * channels) {
                val time = info.presentationTimeUs + (sample / channels) * 1_000_000L / sampleRate
                val bar = ((time * peaks.size) / durationUs).toInt().coerceIn(peaks.indices)
                peaks[bar] = maxOf(peaks[bar], abs(pcm[sample].toInt()))
            }
        }
        decoder.releaseOutputBuffer(slot, false)
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
    }
    val max = peaks.maxOrNull()?.coerceAtLeast(1) ?: 1
    return peaks.map { it.toFloat() / max }
}
