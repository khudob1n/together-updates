@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package together.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreLocation.*
import platform.Foundation.NSError
import platform.Foundation.NSBundle
import platform.Foundation.timeIntervalSince1970
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.math.abs

@Composable
internal actual fun pickupMapToken(): String? =
    (NSBundle.mainBundle.objectForInfoDictionaryKey("MBXAccessToken") as? String)?.takeIf { it.startsWith("pk.") }

@Composable
internal actual fun rememberPickupLocation(): suspend () -> PickupPoint? = remember {
    suspend { withTimeoutOrNull(15_000) { locatePickup() } }
}

private suspend fun locatePickup(): PickupPoint? = suspendCancellableCoroutine { result ->
    val delegate = PickupDelegate(CLLocationManager(), result)
    result.invokeOnCancellation { delegate.cancel() }
    delegate.start()
}

private class PickupDelegate(
    private val manager: CLLocationManager,
    private val result: CancellableContinuation<PickupPoint?>,
) : NSObject(), CLLocationManagerDelegateProtocol {
    fun start() {
        if (!result.isActive) return
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.delegate = this
        if (manager.authorizationStatus == kCLAuthorizationStatusNotDetermined) manager.requestWhenInUseAuthorization()
        else locationManagerDidChangeAuthorization(manager)
    }

    fun cancel() {
        manager.stopUpdatingLocation()
        manager.delegate = null
    }

    private fun finish(point: PickupPoint?) {
        cancel()
        if (result.isActive) result.resume(point)
    }

    override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
        when (manager.authorizationStatus) {
            kCLAuthorizationStatusAuthorizedAlways, kCLAuthorizationStatusAuthorizedWhenInUse -> manager.startUpdatingLocation()
            kCLAuthorizationStatusDenied, kCLAuthorizationStatusRestricted -> finish(null)
        }
    }

    override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
        val now = chatNowMillis() / 1000.0
        val fix = didUpdateLocations.filterIsInstance<CLLocation>().lastOrNull {
            it.horizontalAccuracy >= 0 && abs(it.timestamp.timeIntervalSince1970 - now) <= 30
        } ?: return
        val point = fix.coordinate.useContents { PickupPoint.create(latitude, longitude) }
        if (point != null) finish(point)
    }

    override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) {
        if (didFailWithError.code == kCLErrorDenied.toLong()) finish(null)
    }
}

@Composable
internal actual fun rememberPickupTripStart(start: () -> Unit): () -> Unit = start
