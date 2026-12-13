package together.account

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import together.MainActivity
import together.R

private const val CHANNEL = "together.shared_location"
private const val NOTIFICATION = 57121
private const val STOP = "app.together.mobile.STOP_BACKGROUND_LOCATION"
private const val ACCESS_ERROR = "Включи точную геопозицию для Together в настройках Android."
private const val START_ERROR = "Не удалось запустить фоновый режим. Открой карту и попробуй ещё раз."

private fun Context.canLocate() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
        getSystemService(LocationManager::class.java)?.let { LocationManagerCompat.isLocationEnabled(it) } == true

// One process-wide session. Service restarts and boot broadcasts never grant location access.
internal class AndroidBackgroundLocation private constructor(private val context: Context) : BackgroundLocationSource {
    companion object {
        private var controller: BackgroundSharing? = null
        internal var sink: BackgroundLocationSink? = null
            private set

        fun controller(context: Context): BackgroundSharing = controller
            ?: BackgroundSharing(AndroidBackgroundLocation(context.applicationContext)).also { controller = it }
    }

    private val preferences = context.getSharedPreferences("together_map", Context.MODE_PRIVATE)
    override fun readOptIn(): String? = preferences.getString("background_owner", null)
    override fun writeOptIn(key: String?) { preferences.edit().putString("background_owner", key).apply() }

    override fun start(sink: BackgroundLocationSink): String? {
        if (!context.canLocate()) return ACCESS_ERROR
        Companion.sink = sink
        return try {
            ContextCompat.startForegroundService(context, Intent(context, MapLocationService::class.java))
            null
        } catch (_: RuntimeException) {
            Companion.sink = null
            START_ERROR
        }
    }

    override fun stop() {
        Companion.sink = null
        context.stopService(Intent(context, MapLocationService::class.java))
    }
}

class MapLocationService : Service() {
    private val manager by lazy { getSystemService(LocationManager::class.java)!! }
    private val handler = Handler(Looper.getMainLooper())
    private var subscribed = false
    private var lastAccurate = 0L
    private var listenerOwner: BackgroundLocationSink? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val sink = AndroidBackgroundLocation.sink
        if (intent?.action == STOP || sink == null || !canLocate()) {
            sink?.stopped(if (intent?.action == STOP) null else ACCESS_ERROR)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
            ServiceCompat.startForeground(this, NOTIFICATION, notification(), type)
            listenerOwner = sink
            if (!subscribed) subscribe()
        } catch (_: RuntimeException) {
            sink.stopped(START_ERROR)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)!!.createNotificationChannel(
                NotificationChannel(CHANNEL, "Геопозиция в фоне", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_shared_location)
            .setContentTitle("Геопозиция в фоне")
            .setContentText("Together обновляет твою точку для партнёра")
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Выключить фон", stop)
            .build()
    }

    private val monitor = LocationListenerCompat { update(it) }
    private val probe = LocationListenerCompat {
        if (update(it)) finishProbe()
    }

    private fun update(fix: Location): Boolean {
        if (!fix.hasAccuracy() || fix.accuracy !in 0f..100f ||
            SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos !in 0L..60_000_000_000L) return false
        lastAccurate = fix.elapsedRealtimeNanos / 1_000_000L
        listenerOwner?.location(MapLocationSample(
            fix.latitude, fix.longitude, fix.accuracy.toDouble(), fix.time,
            if (fix.hasSpeed()) fix.speed.toDouble() else -1.0,
            getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1,
        ))
        return true
    }

    @SuppressLint("MissingPermission")
    private fun subscribe() {
        val providers = manager.allProviders
        val primary = when {
            Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in providers -> LocationManager.FUSED_PROVIDER
            LocationManager.NETWORK_PROVIDER in providers -> LocationManager.NETWORK_PROVIDER
            else -> null
        }
        if (primary != null) {
            val request = LocationRequestCompat.Builder(120_000L)
                .setMinUpdateIntervalMillis(30_000L)
                .setQuality(LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY)
                .build()
            LocationManagerCompat.requestLocationUpdates(manager, primary, request, monitor, Looper.getMainLooper())
        }
        if (LocationManager.PASSIVE_PROVIDER in providers) {
            manager.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 30_000L, 40f, monitor, Looper.getMainLooper())
        }
        subscribed = true
        handler.postDelayed(checkSignal, 60_000L)
    }

    // Only fall back to a short GNSS fix if passive/network measurements weren't usable.
    // No wake locks, exact alarms or continuous GPS requests.
    private val checkSignal = object : Runnable {
        @SuppressLint("MissingPermission")
        override fun run() {
            if (!canLocate()) {
                listenerOwner?.stopped(ACCESS_ERROR)
                return
            }
            if (lastAccurate == 0L || SystemClock.elapsedRealtime() - lastAccurate > 5 * 60_000L) {
                try {
                    if (manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                        val request = LocationRequestCompat.Builder(3_000L).setDurationMillis(16_000L)
                            .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY).build()
                        LocationManagerCompat.requestLocationUpdates(manager, LocationManager.GPS_PROVIDER, request,
                            probe, Looper.getMainLooper())
                        handler.postDelayed({ finishProbe() }, 16_000L)
                    }
                } catch (_: SecurityException) {
                    listenerOwner?.stopped(ACCESS_ERROR)
                    return
                } catch (_: IllegalArgumentException) {
                    // A provider can disappear when location settings change.
                }
            }
            handler.postDelayed(this, 6 * 60_000L)
        }
    }

    private fun finishProbe() { runCatching { manager.removeUpdates(probe) } }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { manager.removeUpdates(monitor) }
        finishProbe()
        listenerOwner?.takeIf { it === AndroidBackgroundLocation.sink }?.stopped("Android остановил фоновую передачу.")
        listenerOwner = null
        super.onDestroy()
    }
}
