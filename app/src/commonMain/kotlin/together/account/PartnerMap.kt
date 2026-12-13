@file:OptIn(kotlin.time.ExperimentalTime::class)

package together.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Instant

data class PartnerMapPoint(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val avatarUrl: String?,
    val details: MapPointDetails,
    val capturedAt: Long,
    val expiresAt: Long,
    val accuracy: Double?,
) {
    fun coordinate() = RouteCoordinate(latitude, longitude)
    fun valid() = expiresAt > Clock.System.now().toEpochMilliseconds()
}

data class MapPointDetails(val activity: String?, val lowBattery: String?)

data class MapLocationSample(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Double,
    val capturedAtMillis: Long,
    val speedMetersPerSecond: Double,
    val batteryPercent: Int,
)

data class RouteCoordinate(val latitude: Double, val longitude: Double)

class MapPointSelection(val initial: RouteCoordinate) {
    var center: RouteCoordinate = initial
        private set

    fun updateCenter(latitude: Double, longitude: Double) {
        val wrappedLongitude = (longitude % 360 + 540) % 360 - 180
        center = RouteCoordinate(latitude, wrappedLongitude)
    }
}

data class MapRoute(
    val destination: RouteCoordinate,
    val origin: RouteCoordinate? = null,
    val path: List<RouteCoordinate> = emptyList(),
    val following: Boolean = false,
    val guiding: Boolean = false,
    val bearing: Double? = null,
    val onExplore: (() -> Unit)? = null,
    val panelHeightDp: Double = 0.0,
)

// Each focus command is consumed once. Receiving new coordinates must not undo a pan.
class MapFocus(val center: RouteCoordinate, val other: RouteCoordinate? = null)

class MapViewport {
    var focus by mutableStateOf<MapFocus?>(null)
        private set
    var locateRequest by mutableIntStateOf(0)
        private set
    var locating by mutableStateOf(false)
        private set
    var fix by mutableStateOf<MapLocationSample?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var untouched = true
    private var centerOnFix = false
    private var pendingShare: CompletableDeferred<Boolean>? = null

    fun explored() {
        untouched = false
        centerOnFix = false
    }

    internal fun initial(point: PartnerMapPoint?) {
        if (untouched && point != null && point.valid()) center(point.coordinate())
    }

    internal fun center(point: RouteCoordinate, other: RouteCoordinate? = null) {
        explored()
        focus = MapFocus(point, other)
    }

    private fun freshFix() = fix?.takeIf {
        Clock.System.now().toEpochMilliseconds() - it.capturedAtMillis in -5_000L..30_000L
    }

    internal fun locate() {
        error = null
        val current = freshFix()
        if (current != null) {
            center(RouteCoordinate(current.latitude, current.longitude))
            return
        }
        explored()
        centerOnFix = pendingShare == null
        locating = true
        locateRequest++
    }

    // Only the explicit sharing action waits for a fix. Centering alone never changes access.
    internal suspend fun readyToShare(): Boolean {
        if (freshFix() != null) return true
        if (locating) return false
        val pending = CompletableDeferred<Boolean>()
        pendingShare = pending
        return try {
            locate()
            withTimeoutOrNull(30_000) { pending.await() } ?: false
        } finally {
            pendingShare = null
            locating = false
        }
    }

    fun receive(sample: MapLocationSample) {
        fix = sample
        error = null
        if (centerOnFix || untouched) {
            center(RouteCoordinate(sample.latitude, sample.longitude))
        }
        locating = false
        pendingShare?.complete(true)
    }

    fun unavailable(message: String) {
        error = message
        resetLocation()
    }

    fun resetLocation() {
        centerOnFix = false
        locating = false
        fix = null
        pendingShare?.complete(false)
    }

    internal fun dismissError() { error = null }
}

data class MapTracking(
    val partner: PartnerMapPoint? = null,
    val ownDetails: MapPointDetails? = null,
    val sharing: Boolean = false,
    val viewport: MapViewport? = null,
    val locateRequest: Int = viewport?.locateRequest ?: 0,
    val focus: MapFocus? = viewport?.focus,
    val hasLocalFix: Boolean = viewport?.fix != null,
    val bottomInsetDp: Double = 90.0,
    private val onLocation: (MapLocationSample) -> Unit = {},
    val routePreview: Boolean = false,
    val route: MapRoute? = null,
    val pointSelection: MapPointSelection? = null,
) {
    fun publish(sample: MapLocationSample) {
        viewport?.receive(sample)
        if (sharing) onLocation(sample)
    }
}

internal enum class MapStatus { Loading, Unpaired, Hidden, Waiting, Ready, Offline }

internal data class MapPartner(
    val status: MapStatus = MapStatus.Loading,
    val pairId: String? = null,
    val name: String = "Партнёр",
    val sharing: Boolean = false,
    val ownDetails: MapPointDetails? = null,
    val point: PartnerMapPoint? = null,
)

private fun JsonObject.timestamp(key: String): Long? =
    text(key)?.let { time -> runCatching { Instant.parse(time).toEpochMilliseconds() }.getOrNull() }

private fun JsonObject.details(): MapPointDetails {
    val speed = text("speed_mps")?.toDoubleOrNull()?.takeIf { it in .8..150.0 }
    val captured = timestamp("captured_at")
    val since = timestamp("area_since")
    val minutes = if (captured != null && since != null) ((captured - since).coerceAtLeast(0) / 60_000) else null
    val age = captured?.let { Clock.System.now().toEpochMilliseconds() - it }
    val activity = when {
        age != null && age >= 60_000 -> "Обновлено ${age / 60_000} мин назад"
        speed != null && age != null && age <= 45_000 ->
            "${(speed * 3.6).roundToInt()} км/ч"
        speed != null || minutes == null -> null
        minutes < 1 -> "Только что"
        minutes < 60 -> "На месте $minutes мин"
        else -> "На месте ${minutes / 60} ч ${minutes % 60} мин"
    }
    val lowBattery = text("battery_percent")?.toIntOrNull()?.takeIf { it in 0..20 }?.let { "Заряд $it%" }
    return MapPointDetails(activity, lowBattery)
}

private fun JsonObject?.freshLocation(): JsonObject? {
    val location = this ?: return null
    val point = location.get("location") as? JsonObject ?: return null
    val expiresAt = point.timestamp("expires_at") ?: return null
    return point.takeIf { location.text("status") == "available" && expiresAt > Clock.System.now().toEpochMilliseconds() }
}

internal fun JsonObject.mapPartner(): MapPartner {
    val pair = this["pair"] as? JsonObject ?: return MapPartner(MapStatus.Unpaired)
    val pairId = pair.text("id") ?: return MapPartner(MapStatus.Unpaired)
    val partner = pair["partner"] as? JsonObject
    val location = this["partner_location"] as? JsonObject
    val base = MapPartner(
        status = MapStatus.Waiting,
        pairId = pairId,
        name = partner?.text("name")?.trim()?.takeIf(String::isNotEmpty) ?: "Партнёр",
        sharing = text("location_sharing") == "true",
        ownDetails = (this["my_location"] as? JsonObject).freshLocation()?.details(),
    )
    if (location?.text("status") == "not_sharing") {
        return base.copy(status = MapStatus.Hidden)
    }
    val point = location.freshLocation()
    val latitude = point?.text("lat")?.toDoubleOrNull()
    val longitude = point?.text("lon")?.toDoubleOrNull()
    if (point == null || latitude == null || latitude !in -90.0..90.0 ||
        longitude == null || longitude !in -180.0..180.0) {
        return base
    }
    return base.copy(status = MapStatus.Ready, point = PartnerMapPoint(
        base.name, latitude, longitude, partner?.text("avatar_url"), point.details(),
        point.timestamp("captured_at") ?: return base, point.timestamp("expires_at") ?: return base,
        point.text("accuracy_m")?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 },
    ))
}

internal class MapPartnerStore(private val account: Account) {
    var data by mutableStateOf(MapPartner())
        private set
    var changingSharing by mutableStateOf(false)
        private set
    val viewport = MapViewport()
    var refreshing by mutableStateOf(false)
        private set
    private val lock = Mutex()
    private val samples = MutableStateFlow<MapLocationSample?>(null)

    suspend fun refresh() = lock.withLock {
        val next = try {
            refreshing = true
            withTimeoutOrNull(8_000) { account.readMapPartner() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            refreshing = false
        } ?: data.copy(status = MapStatus.Offline, point = null, ownDetails = null)
        if (next.pairId != data.pairId || !next.sharing) clearSamples()
        data = next
    }

    fun expire(point: PartnerMapPoint) {
        if (data.point?.expiresAt == point.expiresAt && !point.valid()) {
            data = data.copy(status = MapStatus.Waiting, point = null)
        }
    }

    suspend fun changeSharing(pairId: String, enabled: Boolean): Boolean {
        if (changingSharing || data.pairId != pairId) return false
        changingSharing = true
        clearSamples()
        return try {
            lock.withLock {
                if (data.pairId != pairId) return@withLock false
                account.setMapSharing(pairId, enabled)
                data = data.copy(sharing = enabled, ownDetails = data.ownDetails.takeIf { enabled })
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            changingSharing = false
        }
    }

    fun offer(sample: MapLocationSample) {
        if (data.sharing && !changingSharing && samples.subscriptionCount.value > 0) samples.value = sample
    }

    fun clearSamples() { samples.value = null }

    suspend fun publish(pairId: String) {
        samples.filterNotNull().collect { sample ->
            if (data.pairId != pairId || !data.sharing || changingSharing) return@collect
            if (Clock.System.now().toEpochMilliseconds() - sample.capturedAtMillis !in -5_000L..30_000L) return@collect
            try {
                account.publishMapLocation(pairId, sample)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A fresh fix will be sent again while the map and sharing are active.
            }
            delay(4_000)
        }
    }
}

@Composable
internal fun rememberMapPartner(account: Account, active: Boolean, sendLocation: Boolean): MapPartnerStore {
    val store = remember(account, account.signedInEmail, account.pair?.text("id")) { MapPartnerStore(account) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(store, lifecycle, active) {
        if (active) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                store.refresh()
                delay(3_000)
            }
        }
    }
    val point = store.data.point
    LaunchedEffect(store, point?.expiresAt) {
        if (point != null) {
            delay((point.expiresAt - Clock.System.now().toEpochMilliseconds()).coerceAtLeast(0L))
            store.expire(point)
        }
    }
    val pairId = store.data.pairId
    val publishing = active && sendLocation && store.data.sharing && !store.changingSharing &&
        store.data.status != MapStatus.Offline
    LaunchedEffect(store, lifecycle, pairId, publishing) {
        if (pairId != null && publishing) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try { store.publish(pairId) } finally { store.clearSamples() }
        }
    }
    return store
}
