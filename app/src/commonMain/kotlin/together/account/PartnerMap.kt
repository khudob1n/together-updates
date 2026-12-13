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

data class MapPointDetails(
    val activity: String?,
    val batteryPercent: Int?,
    val atHome: Boolean,
    val stale: Boolean,
) {
    val batteryLabel get() = batteryPercent?.let { "$it%" }
    val accessibleBattery get() = batteryLabel?.let { "Заряд $it" }
}

data class MapLocationSample(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Double,
    val capturedAtMillis: Long,
    val speedMetersPerSecond: Double,
    val batteryPercent: Int,
)

data class RouteCoordinate(val latitude: Double, val longitude: Double)

class MapPointSelection(
    val initial: RouteCoordinate,
    val initialZoom: Double,
    chosen: Boolean,
) {
    var center by mutableStateOf(initial)
        private set
    var zoom by mutableStateOf(initialZoom)
        private set
    var selected by mutableStateOf(chosen)
        private set
    var bottomInset by mutableStateOf(115.0)
    var moving by mutableStateOf(false)
    internal var revision by mutableIntStateOf(0)
        private set

    fun updateCenter(latitude: Double, longitude: Double, zoom: Double) {
        if (!latitude.isFinite() || !longitude.isFinite() || !zoom.isFinite()) return
        val wrapped = if (longitude in -180.0..180.0) longitude else (longitude % 360 + 540) % 360 - 180
        if (kotlin.math.abs(latitude - center.latitude) < 1e-8 &&
            kotlin.math.abs(wrapped - center.longitude) < 1e-8 && kotlin.math.abs(zoom - this.zoom) < .001) return
        center = RouteCoordinate(latitude, wrapped)
        this.zoom = zoom
        selected = true
        moving = true
        revision++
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
class MapFocus(val center: RouteCoordinate, val other: RouteCoordinate? = null, val trackingMove: Boolean = false)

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
    var followingPartner by mutableStateOf(false)
        private set
    var partnerInfo by mutableStateOf(false)
        private set
    private var untouched = true
    private var centerOnFix = false
    private var pendingShare: CompletableDeferred<Boolean>? = null

    fun showPartnerInfo() { partnerInfo = true }
    internal fun closePartnerInfo() { partnerInfo = false }

    fun explored() {
        followingPartner = false
        untouched = false
        centerOnFix = false
    }

    internal fun toggleFollow(point: PartnerMapPoint) {
        if (followingPartner) {
            explored()
        } else if (point.valid() && !point.details.stale) {
            center(point.coordinate())
            followingPartner = true
        }
    }

    internal fun updatePartner(point: PartnerMapPoint?) {
        if (point == null || !point.valid()) {
            closePartnerInfo()
            followingPartner = false
            return
        }
        if (point.details.stale) followingPartner = false
        if (untouched) center(point.coordinate())
        else if (followingPartner && focus?.center != point.coordinate()) {
            focus = MapFocus(point.coordinate(), trackingMove = true)
        }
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
    val home: RouteCoordinate? = null,
    val shareBattery: Boolean? = null,
    val sharingSince: Long? = null,
)

private fun JsonObject.timestamp(key: String): Long? =
    text(key)?.let { time -> runCatching { Instant.parse(time).toEpochMilliseconds() }.getOrNull() }

private fun stayDuration(minutes: Long) = when {
    minutes < 60 -> "$minutes мин"
    minutes % 60 == 0L -> "${minutes / 60} ч"
    else -> "${minutes / 60} ч ${minutes % 60} мин"
}

private fun JsonObject.details(): MapPointDetails {
    val captured = timestamp("captured_at")
    val age = captured?.let { (Clock.System.now().toEpochMilliseconds() - it).coerceAtLeast(0) }
    val accurate = text("accuracy_m")?.toDoubleOrNull()?.let { it in 0.0..100.0 } == true
    val speed = text("speed_mps")?.toDoubleOrNull()?.takeIf { it in .8..150.0 }
    val home = timestamp("home_since")?.takeIf { captured != null && it <= captured }
    val since = home ?: timestamp("area_since")
    val monitored = home != null && text("home_monitored") == "true" && accurate && speed == null
    val until = if (monitored) Clock.System.now().toEpochMilliseconds() else captured
    val minutes = if (until != null && since != null) (until - since).coerceAtLeast(0) / 60_000 else null
    val stale = age == null || age >= 60_000
    val activity = when {
        age == null -> null
        stale && monitored && minutes != null -> "Дома ≈ ${stayDuration(minutes)}"
        stale -> "Обновлено ${age / 60_000} мин назад"
        !accurate -> "Примерная точка"
        speed != null && age <= 45_000 -> "${(speed * 3.6).roundToInt()} км/ч"
        speed != null || minutes == null -> null
        home != null -> if (minutes < 1) "Дома · сейчас" else "Дома ${stayDuration(minutes)}"
        minutes < 1 -> "Только что"
        else -> "На месте ${stayDuration(minutes)}"
    }
    return MapPointDetails(
        activity, text("battery_percent")?.toIntOrNull()?.takeIf { it in 0..100 },
        home != null && (!stale || monitored) && accurate && speed == null, stale,
    )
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
    val home = this["my_home"] as? JsonObject
    val homeLat = home?.text("lat")?.toDoubleOrNull()
    val homeLon = home?.text("lon")?.toDoubleOrNull()
    val base = MapPartner(
        status = MapStatus.Waiting,
        pairId = pairId,
        name = partner?.text("name")?.trim()?.takeIf(String::isNotEmpty) ?: "Партнёр",
        sharing = text("location_sharing") == "true",
        sharingSince = text("sharing_since")?.toLongOrNull(),
        home = if (homeLat != null && homeLat in -90.0..90.0 && homeLon != null && homeLon in -180.0..180.0)
            RouteCoordinate(homeLat, homeLon) else null,
        shareBattery = text("share_battery")?.toBooleanStrictOrNull(),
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
    val background get() = account.background
    fun setBackground(enabled: Boolean) {
        if (enabled) account.syncBackground(data, enable = true) else background.stop()
    }

    var data by mutableStateOf(MapPartner())
        private set
    var changingSharing by mutableStateOf(false)
        private set
    var savingSettings by mutableStateOf(false)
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
        if (next.status != MapStatus.Offline) account.syncBackground(next)
    }

    fun expire(point: PartnerMapPoint) {
        if (data.point?.expiresAt == point.expiresAt && !point.valid()) {
            data = data.copy(status = MapStatus.Waiting, point = null)
        }
    }

    suspend fun saveHome(pairId: String, point: RouteCoordinate?) = updateSettings(pairId) {
        account.saveMapSettings(pairId, home = point)
        data = data.copy(home = point, ownDetails = null)
    }

    suspend fun setBattery(pairId: String, enabled: Boolean) = updateSettings(pairId) {
        account.saveMapSettings(pairId, battery = enabled)
        data = data.copy(shareBattery = enabled, ownDetails = data.ownDetails?.copy(batteryPercent = null))
        account.syncBackground(data)
    }

    suspend fun changeSharing(pairId: String, enabled: Boolean, battery: Boolean) = updateSettings(pairId, changesAccess = true) {
        if (!enabled) background.stop()
        val since = account.setMapSharing(pairId, enabled, battery)
        data = data.copy(sharing = enabled, sharingSince = since, ownDetails = null,
            shareBattery = if (enabled) battery else data.shareBattery?.takeUnless { it })
    }

    private suspend fun updateSettings(
        pairId: String, changesAccess: Boolean = false, save: suspend () -> Unit,
    ): Boolean {
        if (savingSettings || data.pairId != pairId) return false
        savingSettings = true
        changingSharing = changesAccess
        if (changesAccess) clearSamples()
        return try {
            lock.withLock {
                if (data.pairId != pairId) return@withLock false
                save()
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            changingSharing = false
            savingSettings = false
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
                val includeBattery = data.shareBattery ?: (sample.batteryPercent <= 20)
                account.publishMapLocation(pairId, if (includeBattery) sample else sample.copy(batteryPercent = -1))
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
