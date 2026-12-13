package together.chat

import androidx.compose.runtime.Composable
import together.account.MapLocationSample
import together.account.RouteCoordinate

// Implemented by the native Mapbox Navigation SDK on each platform. Callbacks run on the UI thread.
interface PickupNavigation {
    fun requestRoute(
        origin: RouteCoordinate,
        destination: RouteCoordinate,
        result: (PickupNavigationRoute?, String?) -> Unit,
    )

    fun cancelRouteRequest()
    fun start(listener: PickupNavigationListener)
    fun stop()
    fun isVoiceMuted(): Boolean
    fun setVoiceMuted(muted: Boolean)
}

interface PickupNavigationListener {
    fun onRouteChanged(route: PickupNavigationRoute)
    fun onProgress(progress: PickupNavigationProgress)
    fun onLocation(position: RouteCoordinate, bearing: Double, fix: MapLocationSample)
    fun onReroute(status: PickupRerouteStatus)
    fun onArrival()
    fun onStopped()
    fun onFailure()
}

data class PickupNavigationRoute(
    val path: List<RouteCoordinate>,
    val distanceMeters: Double,
    val durationSeconds: Double,
)

data class PickupNavigationProgress(
    val distanceMeters: Double,
    val durationSeconds: Double,
    val maneuverDistanceMeters: Double,
    val street: String?,
    val instruction: String?,
    val maneuverType: String?,
    val maneuverDirection: String?,
)

enum class PickupRerouteStatus { Fetching, Finished, Failed }

@Composable
internal expect fun rememberPickupTripStart(start: () -> Unit): () -> Unit
