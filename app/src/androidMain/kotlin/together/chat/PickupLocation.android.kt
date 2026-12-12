package together.chat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.location.LocationListenerCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import together.R

@Composable
internal actual fun pickupMapToken(): String? =
    LocalContext.current.getString(R.string.mapbox_public_token).takeIf { it.startsWith("pk.") }

private val locationPermissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

@Composable
internal actual fun rememberPickupLocation(): suspend () -> PickupPoint? {
    val context = LocalContext.current
    val permission = remember { PickupPermission() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permission.pending?.complete(Unit)
    }
    return remember(context, launcher) {
        suspend {
            if (locationPermissions.none { context.hasPermission(it) }) {
                val result = CompletableDeferred<Unit>()
                permission.pending = result
                try {
                    launcher.launch(locationPermissions)
                    result.await()
                } finally {
                    permission.pending = null
                }
            }
            withTimeoutOrNull(12_000) { context.pickupPosition() }
        }
    }
}

private class PickupPermission(var pending: CompletableDeferred<Unit>? = null)

private fun Context.hasPermission(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

private suspend fun Context.pickupPosition(): PickupPoint? {
    val manager = getSystemService(LocationManager::class.java) ?: return null
    val providers = when {
        hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) -> listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION) -> listOf(LocationManager.NETWORK_PROVIDER)
        else -> return null
    }
    return suspendCancellableCoroutine { result ->
        lateinit var listener: LocationListenerCompat
        listener = LocationListenerCompat { fix ->
            val point = PickupPoint.create(fix.latitude, fix.longitude)
            if (result.isActive && point != null && fix.hasAccuracy() && fix.accuracy >= 0f &&
                System.currentTimeMillis() - fix.time in -5_000L..30_000L) {
                manager.removeUpdates(listener)
                result.resume(point)
            }
        }
        var started = false
        for (provider in providers) {
            try {
                if (manager.isProviderEnabled(provider)) {
                    manager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                    started = true
                }
            } catch (_: IllegalArgumentException) {
                // This device does not offer the provider.
            } catch (_: SecurityException) {
                // Location access may have been revoked.
            }
        }
        result.invokeOnCancellation { manager.removeUpdates(listener) }
        if (!started && result.isActive) result.resume(null)
    }
}

@Composable
internal actual fun rememberPickupTripStart(start: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val currentStart = rememberUpdatedState(start)
    val preference = remember(context) { context.getSharedPreferences("pickupNavigation", Context.MODE_PRIVATE) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        currentStart.value()
    }
    return {
        if (Build.VERSION.SDK_INT >= 33 && !context.hasPermission(Manifest.permission.POST_NOTIFICATIONS) &&
            !preference.getBoolean("askedForNotifications", false)
        ) {
            preference.edit().putBoolean("askedForNotifications", true).apply()
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            currentStart.value()
        }
    }
}
