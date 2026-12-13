package together

import android.Manifest
import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import together.account.accentGradient
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.location.LocationListenerCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mapbox.bindgen.Value
import com.mapbox.common.MapboxOptions
import com.mapbox.common.MapboxCommonSettings
import com.mapbox.common.SettingsServiceFactory
import com.mapbox.common.SettingsServiceStorageType
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.MapInitOptions
import com.mapbox.maps.MapView
import com.mapbox.maps.ViewAnnotationAnchor
import com.mapbox.maps.plugin.animation.MapAnimationOptions.Companion.mapAnimationOptions
import com.mapbox.maps.plugin.animation.easeTo
import com.mapbox.maps.plugin.animation.flyTo
import com.mapbox.maps.plugin.annotation.annotations
import com.mapbox.maps.extension.style.layers.properties.generated.IconPitchAlignment
import com.mapbox.maps.extension.style.layers.properties.generated.IconRotationAlignment
import com.mapbox.maps.plugin.annotation.generated.PointAnnotationOptions
import com.mapbox.maps.plugin.annotation.generated.createPointAnnotationManager
import com.mapbox.maps.plugin.annotation.generated.CircleAnnotationOptions
import com.mapbox.maps.plugin.annotation.generated.PolylineAnnotationOptions
import com.mapbox.maps.plugin.annotation.generated.createCircleAnnotationManager
import com.mapbox.maps.plugin.annotation.generated.createPolylineAnnotationManager
import com.mapbox.maps.plugin.attribution.attribution
import com.mapbox.maps.plugin.compass.compass
import com.mapbox.android.gestures.MoveGestureDetector
import com.mapbox.android.gestures.RotateGestureDetector
import com.mapbox.android.gestures.StandardScaleGestureDetector
import com.mapbox.maps.plugin.gestures.OnMapClickListener
import com.mapbox.maps.plugin.gestures.OnMoveListener
import com.mapbox.maps.plugin.gestures.OnRotateListener
import com.mapbox.maps.plugin.gestures.OnScaleListener
import com.mapbox.maps.plugin.gestures.gestures
import com.mapbox.maps.plugin.logo.logo
import com.mapbox.maps.plugin.scalebar.scalebar
import com.mapbox.maps.viewannotation.ViewAnnotationUpdateMode
import com.mapbox.maps.viewannotation.annotationAnchor
import com.mapbox.maps.viewannotation.geometry
import com.mapbox.maps.viewannotation.viewAnnotationOptions
import kotlinx.coroutines.delay
import together.ui.SquircleShape
import together.ui.rememberAvatar
import together.account.MapLocationSample
import together.account.MapPointDetails
import together.account.MapRoute
import together.account.RouteCoordinate
import together.account.MapTracking

private fun hasLocationPermission(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun MapView.focusPeople(focus: together.account.MapFocus, bottomMargin: Float) {
    val density = resources.displayMetrics.density
    val padding = EdgeInsets(
        minOf(height * .28, 180.0 * density), 64.0 * density,
        minOf(height * .46, bottomMargin + 86.0 * density), 64.0 * density,
    )
    val point = focus.center.mapPoint()
    val other = focus.other
    val target = if (other != null) {
        mapboxMap.cameraForCoordinates(listOf(point, other.mapPoint()),
            CameraOptions.Builder().padding(padding).bearing(0.0).pitch(0.0).build(),
            EdgeInsets(0.0, 0.0, 0.0, 0.0), 16.0, null)
    } else CameraOptions.Builder().center(point).zoom(maxOf(mapboxMap.cameraState.zoom, 15.0))
        .padding(padding).bearing(0.0).pitch(0.0).build()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ValueAnimator.areAnimatorsEnabled()) {
        mapboxMap.setCamera(target)
    } else if (focus.trackingMove) {
        mapboxMap.easeTo(target, mapAnimationOptions { duration(900L) })
    } else {
        mapboxMap.flyTo(target, mapAnimationOptions { duration(950L) })
    }
}

@Composable
internal fun AndroidMap(
    modifier: Modifier, dark: Boolean, active: Boolean, demo: Boolean,
    name: String, avatar: ImageBitmap?, tracking: MapTracking,
) {
    val context = LocalContext.current
    val token = context.getString(R.string.mapbox_public_token)
    if (token.isBlank()) {
        LaunchedEffect(tracking.locateRequest) {
            if (tracking.viewport?.locating == true) tracking.viewport.unavailable("Карта недоступна")
        }
        if (active) Box(modifier.windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.Center) {
            Surface { Text("Для карты не задан токен Mapbox", Modifier.padding(16.dp)) }
        }
        return
    }

    val owner = LocalLifecycleOwner.current
    val isActive by rememberUpdatedState(active && !demo)
    val sendSample by rememberUpdatedState(tracking::publish)
    val partner = tracking.partner
    val viewport = tracking.viewport
    var styleDark by remember { mutableStateOf(dark) }
    var view by remember { mutableStateOf<MapView?>(null) }
    var permitted by remember { mutableStateOf(hasLocationPermission(context)) }
    var foreground by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var awaitingFix by remember(viewport) { mutableStateOf(false) }
    var localTracking by remember(viewport) { mutableStateOf(false) }
    var locateRequest by remember(viewport) { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val guiding = tracking.route?.guiding == true
    val panelMargin = (tracking.route?.panelHeightDp ?: 0.0).dp + 24.dp
    val attributionLeftMargin = with(density) { if (tracking.routePreview && tracking.pointSelection == null) 75.dp.toPx() else 104.dp.toPx() }
    val bottomMargin = (insets.getBottom(density) + with(density) {
        when {
            guiding -> maxOf(170.dp, panelMargin)
            tracking.routePreview && tracking.pointSelection == null -> maxOf(210.dp, panelMargin)
            !tracking.routePreview -> tracking.bottomInsetDp.dp + 10.dp
            else -> tracking.bottomInsetDp.dp
        }.roundToPx()
    }).toFloat()

    DisposableEffect(owner, context, viewport) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    permitted = hasLocationPermission(context)
                    foreground = true
                }
                Lifecycle.Event.ON_PAUSE -> {
                    foreground = false
                    if (!awaitingFix) viewport?.resetLocation()
                }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permitted = hasLocationPermission(context)
        if (!isActive) return@rememberLauncherForActivityResult
        if (permitted) {
            localTracking = true
            awaitingFix = true
        } else {
            awaitingFix = false
            viewport?.unavailable("Разреши доступ к геопозиции в настройках телефона.")
        }
    }
    LaunchedEffect(tracking.locateRequest, active, foreground) {
        if (active && foreground && !demo && tracking.locateRequest != locateRequest) {
            locateRequest = tracking.locateRequest
            permitted = hasLocationPermission(context)
            if (!permitted) {
                permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            } else {
                localTracking = true
                awaitingFix = true
            }
        }
    }

    val track = active && foreground && permitted && !demo && !tracking.routePreview && (localTracking || tracking.sharing)
    DisposableEffect(context, track, viewport, tracking.sharing) {
        if (!track) return@DisposableEffect onDispose {}
        val manager = context.getSystemService(LocationManager::class.java)
        val battery = context.getSystemService(BatteryManager::class.java)
        var previous: Location? = null
        val listener = LocationListenerCompat { fix ->
            if (!isActive || !foreground || !fix.hasAccuracy() || fix.accuracy < 0 ||
                System.currentTimeMillis() - fix.time !in -5_000L..30_000L) return@LocationListenerCompat
            val older = previous
            if (older != null && (fix.time <= older.time ||
                (fix.time - older.time < 10_000 && fix.accuracy > maxOf(100f, older.accuracy * 2)))) {
                return@LocationListenerCompat
            }
            previous = fix
            awaitingFix = false
            sendSample(MapLocationSample(
                fix.latitude, fix.longitude, fix.accuracy.toDouble(), fix.time,
                if (fix.hasSpeed()) fix.speed.toDouble() else -1.0,
                battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1,
            ))
        }
        val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val providers = if (fine) listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            else listOf(LocationManager.NETWORK_PROVIDER)
        for (provider in providers) {
            try {
                manager?.requestLocationUpdates(provider, 3_000L, 0f, listener, Looper.getMainLooper())
            } catch (_: IllegalArgumentException) {
                // The device does not offer this provider.
            } catch (_: SecurityException) {
                // The permission can be revoked while the effect is being started.
            }
        }
        onDispose { manager?.removeUpdates(listener) }
    }
    LaunchedEffect(active, track, viewport) {
        if (!active) {
            awaitingFix = false
            localTracking = false
        }
        if (!active || (!track && !awaitingFix && viewport?.locating == false)) viewport?.resetLocation()
    }
    LaunchedEffect(awaitingFix, foreground, active) {
        if (awaitingFix && foreground && active) {
            delay(12_000)
            awaitingFix = false
            localTracking = false
            viewport?.unavailable("Не удалось определить местоположение. Проверь, включена ли геолокация, и попробуй ещё раз.")
        }
    }

    Box(modifier) {
        AndroidView(
            modifier = Modifier.matchParentSize(),
            factory = { viewContext ->
                MapboxOptions.accessToken = token
                SettingsServiceFactory.getInstance(SettingsServiceStorageType.PERSISTENT)
                    .set(MapboxCommonSettings.LANGUAGE, Value("ru"))
                val options = MapInitOptions(
                    context = viewContext,
                    cameraOptions = CameraOptions.Builder()
                        .center(Point.fromLngLat(MapDefaults.longitude, MapDefaults.latitude))
                        .zoom(MapDefaults.zoom)
                        .build(),
                    styleUri = null,
                    textureView = true,
                )
                MapView(viewContext, options).apply {
                    view = this
                    logo.position = Gravity.BOTTOM or Gravity.START
                    attribution.position = Gravity.BOTTOM or Gravity.END
                    compass.enabled = false
                    scalebar.enabled = false
                    viewAnnotationManager.setViewAnnotationUpdateMode(ViewAnnotationUpdateMode.MAP_SYNCHRONIZED)
                    mapboxMap.loadStyle(MapDefaults.standardStyleJson(dark))
                }
            },
            onRelease = {
                it.onDestroy()
                if (view === it) view = null
            },
            update = {
                it.logo.marginBottom = bottomMargin
                it.attribution.marginBottom = bottomMargin
                val leading = guiding || !tracking.routePreview || tracking.pointSelection != null
                it.attribution.position = Gravity.BOTTOM or (if (leading) Gravity.START else Gravity.END)
                it.attribution.marginLeft = if (leading) attributionLeftMargin else 0f
                it.visibility = if (active) View.VISIBLE else View.INVISIBLE
                it.importantForAccessibility = if (active) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                if (styleDark != dark) {
                    styleDark = dark
                    it.mapboxMap.loadStyle(MapDefaults.standardStyleJson(dark))
                }
            },
        )

        val map = view
        val selection = tracking.pointSelection
        DisposableEffect(map, selection) {
            if (map == null || selection == null) return@DisposableEffect onDispose {}
            map.gestures.pitchEnabled = false
            map.mapboxMap.setCamera(
                CameraOptions.Builder().center(selection.initial.mapPoint()).zoom(selection.initialZoom).pitch(0.0).build()
            )
            val cameraChanges = map.mapboxMap.subscribeCameraChanged { event ->
                val center = event.cameraState.center
                selection.updateCenter(center.latitude(), center.longitude(), event.cameraState.zoom)
            }
            val mapTap = OnMapClickListener { point ->
                map.mapboxMap.setCamera(CameraOptions.Builder().center(point).build())
                true
            }
            map.gestures.addOnMapClickListener(mapTap)
            onDispose {
                cameraChanges.cancel()
                map.gestures.removeOnMapClickListener(mapTap)
            }
        }
        val route = tracking.route
        if (active && map != null && route != null) DrawPickupRoute(map, route, dark)
        val point = viewport?.fix?.let { Point.fromLngLat(it.longitude, it.latitude) }
        if (track && map != null && point != null) {
            MapLocationMarker(map, point, name, avatar, own = true, details = tracking.ownDetails)
        }
        if (active && foreground && !demo && map != null && partner != null) {
            val coordinate = Point.fromLngLat(partner.longitude, partner.latitude)
            MapLocationMarker(map, coordinate, partner.name, rememberAvatar(partner.avatarUrl), own = false,
                details = partner.details, onClick = viewport?.let { it::showPartnerInfo })
        }
        LaunchedEffect(map, tracking.focus) {
            val command = tracking.focus ?: return@LaunchedEffect
            if (isActive) map?.doOnLayout {
                if (isActive && viewport?.focus === command) map.focusPeople(command, bottomMargin)
            }
        }
        if (map != null && viewport != null) ExploreGestures(map, viewport::explored)
    }
}

private fun vehiclePointer(density: Float, color: Int): android.graphics.Bitmap {
    val pixels = (density * 40).toInt().coerceAtLeast(1)
    val image = android.graphics.Bitmap.createBitmap(pixels, pixels, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(image)
    canvas.scale(density, density)
    val arrow = android.graphics.Path().apply {
        moveTo(20f, 4f)
        lineTo(34f, 34f)
        lineTo(20f, 28f)
        lineTo(6f, 34f)
        close()
    }
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.FILL_AND_STROKE
        strokeJoin = android.graphics.Paint.Join.ROUND
        strokeWidth = 7f
        this.color = android.graphics.Color.WHITE
    }
    canvas.drawPath(arrow, paint)
    paint.color = color
    paint.strokeWidth = 1.5f
    canvas.drawPath(arrow, paint)
    return image
}

@Composable
private fun DrawPickupRoute(map: MapView, route: MapRoute, dark: Boolean) {
    val primary = MaterialTheme.colorScheme.primary
    val accent = (if (dark) lerp(primary, Color.White, .42f) else primary).toArgb()
    val outline = (if (dark) Color(0xFF171B29) else Color.White).toArgb()
    val lines = remember(map) { map.annotations.createPolylineAnnotationManager().apply { lineEmissiveStrength = 1.0 } }
    val dots = remember(map) { map.annotations.createCircleAnnotationManager().apply { circleEmissiveStrength = 1.0 } }
    DisposableEffect(map, lines, dots) {
        onDispose {
            map.annotations.removeAnnotationManager(lines)
            map.annotations.removeAnnotationManager(dots)
        }
    }

    LaunchedEffect(lines, route.path, accent) {
        lines.deleteAll()
        if (route.path.size >= 2) {
            val coordinates = route.path.map { it.mapPoint() }
            lines.create(PolylineAnnotationOptions().withPoints(coordinates).withLineColor(outline).withLineWidth(9.0))
            lines.create(PolylineAnnotationOptions().withPoints(coordinates).withLineColor(accent).withLineWidth(6.0))
        }
    }
    val showHeading = route.guiding && route.origin != null && route.bearing != null
    if (showHeading) {
        val cars = remember(map, primary) {
            map.annotations.createPointAnnotationManager().apply {
                iconAllowOverlap = true
                iconIgnorePlacement = true
                iconRotationAlignment = IconRotationAlignment.MAP
                iconPitchAlignment = IconPitchAlignment.VIEWPORT
                iconEmissiveStrength = 1.0
            }
        }
        val pointer = remember(cars) { vehiclePointer(map.resources.displayMetrics.density, primary.toArgb()) }
        DisposableEffect(cars) {
            onDispose { map.annotations.removeAnnotationManager(cars) }
        }
        LaunchedEffect(cars, route.origin, route.bearing) {
            val position = requireNotNull(route.origin).mapPoint()
            val heading = requireNotNull(route.bearing)
            val vehicle = cars.annotations.firstOrNull()
            if (vehicle == null) {
                cars.create(PointAnnotationOptions().withPoint(position).withIconImage(pointer).withIconRotate(heading))
            } else {
                vehicle.point = position
                vehicle.iconRotate = heading
                cars.update(vehicle)
            }
        }
    }
    LaunchedEffect(dots, route.origin.takeUnless { showHeading }, route.destination, accent) {
        dots.deleteAll()
        dots.create(CircleAnnotationOptions().withPoint(route.destination.mapPoint()).withCircleRadius(9.0)
            .withCircleColor(accent).withCircleStrokeColor(outline).withCircleStrokeWidth(3.0))
        route.origin?.takeUnless { showHeading }?.let { coordinate ->
            dots.create(CircleAnnotationOptions().withPoint(coordinate.mapPoint()).withCircleRadius(6.0)
                .withCircleColor(accent).withCircleStrokeColor(outline).withCircleStrokeWidth(2.5))
        }
    }
    if (route.following) ExploreGestures(map, route.onExplore)

    val followedPoint = route.origin.takeIf { route.following }
    LaunchedEffect(map, route.destination, route.path, route.guiding, followedPoint, route.bearing, route.panelHeightDp) {
        if (route.guiding && followedPoint == null) return@LaunchedEffect
        map.doOnLayout { view ->
            val padding = EdgeInsets(
                minOf(view.height * .18, 110.0 * view.resources.displayMetrics.density),
                view.width * .09,
                minOf(view.height * .6, maxOf(225.0, route.panelHeightDp + 60) * view.resources.displayMetrics.density),
                view.width * .09,
            )
            val camera = when {
                followedPoint != null -> CameraOptions.Builder().center(followedPoint.mapPoint())
                    .zoom(16.4)
                    .bearing(route.bearing ?: map.mapboxMap.cameraState.bearing)
                    .pitch(35.0)
                    .padding(EdgeInsets(view.height * .21, 0.0, view.height * .12, 0.0))
                    .build()
                route.path.size >= 2 -> map.mapboxMap.cameraForCoordinates((route.path + route.destination).map { it.mapPoint() },
                    CameraOptions.Builder().build(), padding, 16.0, null)
                else -> CameraOptions.Builder().center(route.destination.mapPoint())
                    .zoom(15.0).padding(padding).build()
            }
            if (followedPoint != null && (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled())) {
                map.mapboxMap.easeTo(camera, mapAnimationOptions { duration(700L) })
            } else {
                map.mapboxMap.setCamera(camera)
            }
        }
    }
}

@Composable
private fun ExploreGestures(map: MapView, onExplore: (() -> Unit)?) {
    val explore by rememberUpdatedState(onExplore)
    DisposableEffect(map) {
        val move = object : OnMoveListener {
            override fun onMoveBegin(detector: MoveGestureDetector) { explore?.invoke() }
            override fun onMove(detector: MoveGestureDetector) = false
            override fun onMoveEnd(detector: MoveGestureDetector) = Unit
        }
        val scale = object : OnScaleListener {
            override fun onScaleBegin(detector: StandardScaleGestureDetector) { explore?.invoke() }
            override fun onScale(detector: StandardScaleGestureDetector) = Unit
            override fun onScaleEnd(detector: StandardScaleGestureDetector) = Unit
        }
        val rotate = object : OnRotateListener {
            override fun onRotateBegin(detector: RotateGestureDetector) { explore?.invoke() }
            override fun onRotate(detector: RotateGestureDetector) = Unit
            override fun onRotateEnd(detector: RotateGestureDetector) = Unit
        }
        map.gestures.addOnMoveListener(move)
        map.gestures.addOnScaleListener(scale)
        map.gestures.addOnRotateListener(rotate)
        onDispose {
            map.gestures.removeOnMoveListener(move)
            map.gestures.removeOnScaleListener(scale)
            map.gestures.removeOnRotateListener(rotate)
        }
    }
}

private fun RouteCoordinate.mapPoint() = Point.fromLngLat(longitude, latitude)

@Composable
private fun MapLocationMarker(
    map: MapView, point: Point, name: String, avatar: ImageBitmap?, own: Boolean, details: MapPointDetails?,
    onClick: (() -> Unit)? = null,
) {
    val parent = rememberCompositionContext()
    val currentName by rememberUpdatedState(name)
    val currentAvatar by rememberUpdatedState(avatar)
    val currentDetails by rememberUpdatedState(details)
    val anchorOffset = with(LocalDensity.current) { 6.dp.toPx().toDouble() }
    val tap by rememberUpdatedState(onClick)
    val marker = remember(map, parent) {
        ComposeView(map.context).apply {
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            // Ask Mapbox to attach the ComposeView before measuring it.
            setTag(com.mapbox.maps.R.id.composeView, true)
            setParentCompositionContext(parent)
            setContent { LocationMarkerContent(currentName, currentAvatar, own, currentDetails, tap) }
        }
    }

    val manager = map.viewAnnotationManager
    DisposableEffect(manager, marker, anchorOffset) {
        manager.addViewAnnotation(marker, viewAnnotationOptions {
            geometry(point)
            allowOverlap(true)
            allowOverlapWithPuck(true)
            annotationAnchor {
                anchor(if (own) ViewAnnotationAnchor.TOP else ViewAnnotationAnchor.BOTTOM)
                offsetY(if (own) anchorOffset else -anchorOffset)
            }
        })
        onDispose {
            manager.removeViewAnnotation(marker)
            marker.disposeComposition()
        }
    }
    LaunchedEffect(manager, marker, point) {
        manager.updateViewAnnotation(marker, viewAnnotationOptions { geometry(point) })
    }
}

@Composable
private fun LocationMarkerContent(name: String, avatar: ImageBitmap?, own: Boolean, details: MapPointDetails?, onClick: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val pink = (colors.primary == Appearance.PinkLight.accent) == own
    val pointColor = if (pink) Color(0xFFE52364) else Color(0xFF255EED)
    val caption = if (own) "Я" else name
    Box(
        Modifier.size(136.dp, 104.dp)
            .then(if (onClick == null) Modifier else Modifier.clickable(
                onClickLabel = "Показать подробности", role = Role.Button, onClick = onClick,
            )).clearAndSetSemantics {
                contentDescription = listOfNotNull(caption, details?.activity, details?.accessibleBattery).joinToString(", ")
            },
        contentAlignment = Alignment.TopCenter,
    ) {
        Surface(Modifier.offset(y = if (own) 9.dp else 43.dp).size(52.dp),
            shape = SquircleShape(23.dp), shadowElevation = 4.dp) {
            Box(Modifier.padding(3.dp).clip(SquircleShape(20.dp)).background(accentGradient(pink)), Alignment.Center) {
                if (avatar != null) Image(avatar, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Text(name.trim().take(1).uppercase().ifEmpty { "Я" }, color = Color.White,
                    style = MaterialTheme.typography.titleLarge)
            }
        }
        Surface(Modifier.offset(y = if (own) 64.dp else if (details?.activity == null) 19.dp else 0.dp),
            shape = SquircleShape(10.dp), shadowElevation = 2.dp) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 3.dp).heightIn(max = 34.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(caption, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                details?.activity?.let {
                    Text(it, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        color = if (details.stale) colors.onSurfaceVariant else colors.onPrimaryContainer,
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        details?.batteryPercent?.let { level ->
            val fill = when {
                details.stale -> Color(0xFF52596C)
                level <= 20 -> Color(0xFFC42247)
                else -> Color(0xFF087654)
            }
            Box(Modifier.offset(x = 28.dp, y = if (own) 8.dp else 76.dp).size(39.dp, 18.dp)
                .background(fill, SquircleShape(7.dp)), contentAlignment = Alignment.Center) {
                Text("$level%", style = MaterialTheme.typography.labelSmall, color = Color.White,
                    maxLines = 1, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
        Box(Modifier.offset(y = if (own) 0.dp else 92.dp).size(12.dp)
            .background(colors.surface, CircleShape).padding(2.dp).background(pointColor, CircleShape))
    }
}
