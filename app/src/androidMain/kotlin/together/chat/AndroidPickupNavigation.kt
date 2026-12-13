package together.chat

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.os.BatteryManager
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.mapbox.api.directions.v5.DirectionsCriteria
import com.mapbox.api.directions.v5.models.RouteOptions
import com.mapbox.common.MapboxOptions
import com.mapbox.common.location.Location
import com.mapbox.geojson.Point
import com.mapbox.geojson.utils.PolylineUtils
import com.mapbox.navigation.base.ExperimentalMapboxNavigationAPI
import com.mapbox.navigation.base.extensions.applyDefaultNavigationOptions
import com.mapbox.navigation.base.options.NavigationOptions
import com.mapbox.navigation.base.route.NavigationRoute
import com.mapbox.navigation.base.route.NavigationRouterCallback
import com.mapbox.navigation.base.route.RouterFailure
import com.mapbox.navigation.base.route.RouterOrigin
import com.mapbox.navigation.base.trip.model.RouteLegProgress
import com.mapbox.navigation.base.trip.model.RouteProgress
import com.mapbox.navigation.core.MapboxNavigation
import com.mapbox.navigation.core.MapboxNavigationProvider
import com.mapbox.navigation.core.arrival.ArrivalObserver
import com.mapbox.navigation.core.directions.session.RoutesObserver
import com.mapbox.navigation.core.reroute.RerouteStateV2
import com.mapbox.navigation.core.reroute.RerouteController.RerouteStateV2Observer
import com.mapbox.navigation.core.trip.session.LocationMatcherResult
import com.mapbox.navigation.core.trip.session.LocationObserver
import com.mapbox.navigation.core.trip.session.RouteProgressObserver
import com.mapbox.navigation.core.trip.session.TripSessionState
import com.mapbox.navigation.core.trip.session.TripSessionStateObserver
import com.mapbox.navigation.core.trip.session.VoiceInstructionsObserver
import com.mapbox.navigation.voice.api.MapboxSpeechApi
import com.mapbox.navigation.voice.api.MapboxVoiceInstructionsPlayer
import together.R
import together.account.MapLocationSample
import together.account.RouteCoordinate

@OptIn(ExperimentalMapboxNavigationAPI::class)
internal class AndroidPickupNavigation(private val context: Context) : PickupNavigation {
    private val preferences = context.getSharedPreferences("pickupNavigation", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private var tripStarted = false
    private var speech: MapboxSpeechApi? = null
    private var voicePlayer: MapboxVoiceInstructionsPlayer? = null
    private var speechGeneration = 0

    private var sdk: MapboxNavigation? = null
    private var previewRoute: NavigationRoute? = null
    private var requestedRoute: Long? = null
    private var requestGeneration = 0
    private var activeRouteId: String? = null
    private var listener: PickupNavigationListener? = null

    override fun requestRoute(
        origin: RouteCoordinate,
        destination: RouteCoordinate,
        result: (PickupNavigationRoute?, String?) -> Unit,
    ) {
        cancelRouteRequest()
        previewRoute = null
        val navigation = sdk ?: try {
            MapboxOptions.accessToken = context.getString(R.string.mapbox_public_token)
            MapboxNavigationProvider.create(NavigationOptions.Builder(context).build()).also { sdk = it }
        } catch (_: RuntimeException) {
            result(null, "Навигация временно недоступна")
            return
        }
        val generation = requestGeneration
        val options = RouteOptions.builder().applyDefaultNavigationOptions()
            .coordinatesList(listOf(origin.point(), destination.point()))
            .geometries(DirectionsCriteria.GEOMETRY_POLYLINE6)
            .alternatives(false)
            .language("ru")
            .voiceUnits("metric")
            .build()

        requestedRoute = navigation.requestRoutes(options, object : NavigationRouterCallback {
            override fun onRoutesReady(routes: List<NavigationRoute>, @RouterOrigin routerOrigin: String) {
                if (generation != requestGeneration) return
                requestedRoute = null
                val primary = routes.firstOrNull()
                val preview = primary?.toPickupRoute()
                if (preview != null) previewRoute = primary
                result(preview, if (preview == null) "Автомобильный маршрут не найден" else null)
            }

            override fun onFailure(reasons: List<RouterFailure>, routeOptions: RouteOptions) {
                if (generation != requestGeneration) return
                requestedRoute = null
                result(null, "Не удалось построить маршрут. Попробуй ещё раз")
            }

            override fun onCanceled(routeOptions: RouteOptions, @RouterOrigin routerOrigin: String) {
                if (generation != requestGeneration) return
                requestedRoute = null
                result(null, "Не удалось построить маршрут. Попробуй ещё раз")
            }
        })
    }

    override fun cancelRouteRequest() {
        requestGeneration++
        val request = requestedRoute
        requestedRoute = null
        if (request != null) sdk?.cancelRouteRequest(request)
    }

    @SuppressLint("MissingPermission")
    override fun start(listener: PickupNavigationListener) {
        val navigation = sdk
        val route = previewRoute
        if (navigation == null || route == null || !hasLocationPermission()) {
            listener.onFailure()
            return
        }
        if (this.listener != null) return
        this.listener = listener
        activeRouteId = route.id
        speech = MapboxSpeechApi(context, "ru-RU")
        voicePlayer = MapboxVoiceInstructionsPlayer(context, "ru-RU")
        navigation.registerVoiceInstructionsObserver(voiceObserver)
        navigation.registerTripSessionStateObserver(tripObserver)
        navigation.registerLocationObserver(locationObserver)
        navigation.registerRouteProgressObserver(progressObserver)
        navigation.registerRoutesObserver(routesObserver)
        navigation.registerArrivalObserver(arrivalObserver)
        navigation.getRerouteController()?.registerRerouteStateV2Observer(rerouteObserver)
        navigation.setNavigationRoutes(listOf(route), callback = { result ->
            if (this.listener !== listener) return@setNavigationRoutes
            if (result.isError || !hasLocationPermission()) {
                listener.onFailure()
            } else {
                try {
                    navigation.startTripSession(withForegroundService = true)
                } catch (_: RuntimeException) {
                    listener.onFailure()
                }
            }
        })
    }

    override fun stop() {
        val navigation = sdk ?: return
        cancelRouteRequest()
        listener = null
        activeRouteId = null
        previewRoute = null
        latestRaw = null
        lastRawTimestamp = null
        sdk = null
        tripStarted = false
        navigation.unregisterTripSessionStateObserver(tripObserver)
        navigation.unregisterVoiceInstructionsObserver(voiceObserver)
        stopVoice()
        voicePlayer?.shutdown()
        voicePlayer = null
        speech = null
        navigation.unregisterLocationObserver(locationObserver)
        navigation.unregisterRouteProgressObserver(progressObserver)
        navigation.unregisterRoutesObserver(routesObserver)
        navigation.unregisterArrivalObserver(arrivalObserver)
        navigation.getRerouteController()?.unregisterRerouteStateV2Observer(rerouteObserver)
        navigation.stopTripSession()
        MapboxNavigationProvider.destroy()
    }

    override fun isVoiceMuted(): Boolean = preferences.getBoolean("voiceMuted", false)

    override fun setVoiceMuted(muted: Boolean) {
        preferences.edit().putBoolean("voiceMuted", muted).apply()
        if (muted) stopVoice()
    }

    private fun stopVoice() {
        speechGeneration++
        speech?.cancel()
        voicePlayer?.clear()
    }

    private val voiceObserver = VoiceInstructionsObserver { instruction ->
        val generator = speech ?: return@VoiceInstructionsObserver
        val player = voicePlayer ?: return@VoiceInstructionsObserver
        if (isVoiceMuted()) return@VoiceInstructionsObserver

        val generation = ++speechGeneration
        generator.cancel()
        generator.generate(instruction) { result ->
            val announcement = result.value?.announcement ?: result.error?.fallback ?: return@generate
            if (generation == speechGeneration) {
                player.play(announcement) { generator.clean(it) }
            } else {
                generator.clean(announcement)
            }
        }
    }

    private val tripObserver = TripSessionStateObserver { state ->
        if (state == TripSessionState.STARTED) {
            tripStarted = true
        } else if (tripStarted) {
            tripStarted = false
            stopVoice()
            val stopped = listener
            main.post {
                if (listener === stopped) stopped?.onStopped()
            }
        }
    }

    private fun hasLocationPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private var latestRaw: Location? = null
    private var lastRawTimestamp: Long? = null
    private val locationObserver = object : LocationObserver {
        override fun onNewRawLocation(rawLocation: Location) {
            latestRaw = rawLocation
        }

        override fun onNewLocationMatcherResult(locationMatcherResult: LocationMatcherResult) {
            val raw = latestRaw ?: return
            val timestamp = raw.monotonicTimestamp ?: return
            val ageNanos = SystemClock.elapsedRealtimeNanos() - timestamp
            val accuracy = raw.horizontalAccuracy ?: return
            if (timestamp == lastRawTimestamp || ageNanos !in -1_000_000_000L..5_000_000_000L ||
                accuracy !in 0.0..65.0
            ) return
            lastRawTimestamp = timestamp
            val location = locationMatcherResult.enhancedLocation
            val fix = MapLocationSample(
                raw.latitude, raw.longitude, accuracy, System.currentTimeMillis() - ageNanos / 1_000_000,
                raw.speed ?: -1.0, context.getSystemService(BatteryManager::class.java)
                    ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1,
            )
            listener?.onLocation(RouteCoordinate(location.latitude, location.longitude), location.bearing ?: -1.0, fix)
        }
    }

    private val routesObserver = RoutesObserver { update ->
        val route = update.navigationRoutes.firstOrNull()
        if (route != null && route.id != activeRouteId) {
            activeRouteId = route.id
            route.toPickupRoute()?.let { listener?.onRouteChanged(it) }
        }
    }

    private val progressObserver = RouteProgressObserver { progress ->
        if (progress.navigationRoute.id == activeRouteId) {
            val leg = progress.currentLegProgress
            val current = leg?.currentStepProgress
            val step = leg?.upcomingStep ?: current?.step?.takeIf { it.maneuver().type() == "arrive" }
            val maneuver = step?.maneuver()
            listener?.onProgress(PickupNavigationProgress(
                progress.distanceRemaining.toDouble().coerceAtLeast(0.0),
                progress.durationRemaining.coerceAtLeast(0.0),
                (current?.distanceRemaining?.toDouble() ?: 0.0).coerceAtLeast(0.0),
                step?.name().takeUnless { maneuver?.type() == "arrive" },
                maneuver?.instruction(),
                maneuver?.type(),
                maneuver?.modifier(),
            ))
        }
    }

    private val rerouteObserver = RerouteStateV2Observer { state ->
        val status = when (state) {
            is RerouteStateV2.FetchingRoute -> {
                stopVoice()
                PickupRerouteStatus.Fetching
            }
            is RerouteStateV2.Failed -> PickupRerouteStatus.Failed
            is RerouteStateV2.Idle, is RerouteStateV2.Interrupted, is RerouteStateV2.RouteFetched -> PickupRerouteStatus.Finished
            else -> null
        }
        if (status != null) listener?.onReroute(status)
    }

    private val arrivalObserver = object : ArrivalObserver {
        override fun onWaypointArrival(routeProgress: RouteProgress) = Unit
        override fun onNextRouteLegStart(routeLegProgress: RouteLegProgress) = Unit
        override fun onFinalDestinationArrival(routeProgress: RouteProgress) {
            if (routeProgress.navigationRoute.id == activeRouteId) listener?.onArrival()
        }
    }
}

private fun RouteCoordinate.point() = Point.fromLngLat(longitude, latitude)

private fun NavigationRoute.toPickupRoute(): PickupNavigationRoute? {
    val route = directionsRoute
    val geometry = route.geometry() ?: return null
    val path = PolylineUtils.decode(geometry, 6).map { RouteCoordinate(it.latitude(), it.longitude()) }
    return PickupNavigationRoute(path, route.distance(), route.duration()).takeIf { path.size >= 2 }
}
