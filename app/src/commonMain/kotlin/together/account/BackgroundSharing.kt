@file:OptIn(kotlin.time.ExperimentalTime::class, kotlin.uuid.ExperimentalUuidApi::class)

package together.account

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ktor.http.HttpMethod
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.*
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

// Native sources call the sink on the main thread. The OS indicator lives for this session only.
interface BackgroundLocationSource {
    fun readOptIn(): String?
    fun writeOptIn(key: String?)
    fun start(sink: BackgroundLocationSink): String?
    fun stop()
}

interface BackgroundLocationSink {
    fun location(sample: MapLocationSample)
    fun stopped(reason: String?)
}

internal suspend fun TogetherApi.sendFix(
    token: String, pairId: String, sample: MapLocationSample, watchId: String? = null, sharingSince: Long? = null,
) = request("me/location", HttpMethod.Put, token, buildJsonObject {
    put("pair_id", pairId)
    put("lat", sample.latitude)
    put("lon", sample.longitude)
    put("accuracy_m", sample.accuracyMeters)
    put("captured_at", Instant.fromEpochMilliseconds(sample.capturedAtMillis).toString())
    sample.speedMetersPerSecond.takeIf { it in 0.0..150.0 }?.let { put("speed_mps", it) }
    sample.batteryPercent.takeIf { it in 0..100 }?.let { put("battery_percent", it) }
    if (watchId != null) {
        put("watch_id", watchId)
        put("sharing_since", requireNotNull(sharingSince))
    }
})

private fun MapLocationSample.distanceFrom(other: MapLocationSample): Double {
    val lat = latitude * PI / 180
    val from = other.latitude * PI / 180
    val h = sin((lat - from) / 2).pow(2) + cos(from) * cos(lat) * sin((longitude - other.longitude) * PI / 360).pow(2)
    return 12_742_000 * asin(sqrt(h.coerceIn(0.0, 1.0)))
}

// This session outlives the map and its RESUMED collectors. Persist only consent, never fixes or credentials.
internal class BackgroundSharing(private val source: BackgroundLocationSource) {
    private var owner = source.readOptIn()
    val shouldRestore get() = owner != null
    var running by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var current: Monitor? = null
    private var paused = false

    fun sync(device: String?, token: String?, state: MapPartner, enable: Boolean = false) {
        val since = state.sharingSince
        val pair = state.pairId
        if (!state.sharing || token == null || device == null || pair == null || since == null) {
            if (owner != null) stop()
            if (enable) error = "Не удалось подтвердить доступ. Обнови карту."
            return
        }
        val key = "$device:$pair:$since"
        if (owner != null && owner != key) stop()
        if (!enable && owner != key) return
        current?.let { it.battery = state.shareBattery; return }
        val monitor = Monitor(token, pair, since, state.shareBattery)
        current = monitor
        val problem = source.start(monitor)
        if (problem != null) {
            stop(problem)
            return
        }
        if (current !== monitor) return
        if (owner != key) source.writeOptIn(key)
        owner = key
        error = null
        running = true
    }

    fun stop(message: String? = null) {
        val monitor = current
        current = null
        running = false
        error = message
        if (owner != null) source.writeOptIn(null)
        owner = null
        monitor?.cancel()
        if (monitor != null) source.stop()
    }

    fun pauseForRoute(value: Boolean) {
        if (paused == value) return
        paused = value
        current?.interrupt()
    }

    fun foreground(pairId: String, sample: MapLocationSample): Boolean {
        val monitor = current?.takeIf { it.pairId == pairId } ?: return false
        monitor.offer(sample, preciseSource = true)
        return true
    }

    private inner class Monitor(
        token: String, val pairId: String, since: Long, var battery: Boolean?,
    ) : BackgroundLocationSink {
        private var run = Uuid.random().toString()
        private var last: MapLocationSample? = null
        private var lastAttempt = 0L
        private val queue = Channel<MapLocationSample>(Channel.CONFLATED)
        private val job = CoroutineScope(Dispatchers.Main.immediate).launch {
            val api = TogetherApi()
            try {
                for (fix in queue) {
                    if (current !== this@Monitor || paused || !fresh(fix)) continue
                    val watch = run
                    val show = battery ?: (fix.batteryPercent <= 20)
                    val point = if (show) fix else fix.copy(batteryPercent = -1)
                    try {
                        val response = api.sendFix(token, pairId, point, watch, since)
                        if (watch == run && response.text("accepted") == "true") last = fix
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: ApiFailure) {
                        if (failure.status in listOf(401, 403, 409)) {
                            stopped("Фоновая передача остановлена. Проверь доступ к геопозиции.")
                            break
                        }
                    } catch (_: Exception) {
                        // Never replay a trail of old points on reconnection.
                    }
                }
            } finally { api.close() }
        }

        fun interrupt() {
            run = Uuid.random().toString()
            last = null
            lastAttempt = 0
            queue.tryReceive()
        }

        fun cancel() {
            queue.cancel()
            job.cancel()
        }

        override fun stopped(reason: String?) {
            if (current === this) stop(reason)
        }

        private fun fresh(fix: MapLocationSample) =
            Clock.System.now().toEpochMilliseconds() - fix.capturedAtMillis in -5_000L..60_000L

        override fun location(sample: MapLocationSample) = offer(sample, preciseSource = false)

        fun offer(sample: MapLocationSample, preciseSource: Boolean) {
            if (current !== this || paused || !fresh(sample) || sample.accuracyMeters !in 0.0..100.0 ||
                sample.latitude !in -90.0..90.0 || sample.longitude !in -180.0..180.0) return
            val elapsed = sample.capturedAtMillis - lastAttempt
            if (elapsed < if (preciseSource) 2_500 else 20_000) return
            val prior = last
            if (prior != null && !preciseSource) {
                val moved = sample.distanceFrom(prior) > max(45.0, max(prior.accuracyMeters, sample.accuracyMeters))
                val moving = sample.speedMetersPerSecond >= .8 || prior.speedMetersPerSecond >= .8
                if (!moved && !moving && sample.capturedAtMillis - prior.capturedAtMillis < 5 * 60_000) return
            }
            lastAttempt = sample.capturedAtMillis
            queue.trySend(sample)
        }
    }
}
