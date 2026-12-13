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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
import together.ui.Avatar
import together.ui.AvatarShape
import together.ui.rememberAvatar
import together.account.MapLocationSample
import together.account.MapPointDetails
import together.account.MapRoute
import together.account.RouteCoordinate
import together.account.MapTracking

private fun hasLocationPermission(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun MapView.centerOnLocation(point: Point) {
    val zoom = maxOf(mapboxMap.cameraState.zoom, 15.0)
    val target = CameraOptions.Builder().center(point).zoom(zoom).build()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ValueAnimator.areAnimatorsEnabled()) {
        mapboxMap.setCamera(target)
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
        if (active) Box(modifier.windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.Center) {
            Surface { Text("Для карты не задан токен Mapbox", Modifier.padding(16.dp)) }
        }
        return
    }

    val owner = LocalLifecycleOwner.current
    val isActive by rememberUpdatedState(active && !demo)
    val sendSample by rememberUpdatedState(tracking::publish)
    val sharing by rememberUpdatedState(tracking.sharing)
    val partner = tracking.partner
    val focusRequest = tracking.focusRequest
    var styleDark by remember { mutableStateOf(dark) }
    var view by remember { mutableStateOf<MapView?>(null) }
    var permitted by remember { mutableStateOf(hasLocationPermission(context)) }
    var foreground by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var awaitingFix by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var position by remember { mutableStateOf<Point?>(null) }
    var permissionRequest by remember { mutableIntStateOf(0) }
    val shape = RoundedCornerShape(18.dp)
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val guiding = tracking.route?.guiding == true
    val panelMargin = (tracking.route?.panelHeightDp ?: 0.0).dp + 24.dp
    val attributionLeftMargin = with(density) { 75.dp.toPx() }
    val bottomMargin = (insets.getBottom(density) + with(density) {
        when {
            guiding -> maxOf(170.dp, panelMargin)
            tracking.routePreview && tracking.pointSelection == null -> maxOf(210.dp, panelMargin)
            else -> 90.dp
        }.roundToPx()
    }).toFloat()

    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    permitted = hasLocationPermission(context)
                    foreground = true
                }
                Lifecycle.Event.ON_PAUSE -> {
                    foreground = false
                    position = null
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
        if (permitted) awaitingFix = true
        else notice = "Разреши доступ к геопозиции в настройках телефона"
    }
    LaunchedEffect(tracking.permissionRequest, active, foreground) {
        if (active && foreground && !demo && tracking.permissionRequest != permissionRequest) {
            permissionRequest = tracking.permissionRequest
            permitted = hasLocationPermission(context)
            if (!permitted) permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    DisposableEffect(context, active, foreground, permitted, demo, tracking.sharing, tracking.routePreview) {
        if (!active || !foreground || !permitted || demo || tracking.routePreview) return@DisposableEffect onDispose {}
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
            val point = Point.fromLngLat(fix.longitude, fix.latitude)
            position = point
            if (awaitingFix) {
                view?.centerOnLocation(point)
                awaitingFix = false
                notice = null
            }
            if (sharing) sendSample(MapLocationSample(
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
    LaunchedEffect(active) {
        if (!active) {
            awaitingFix = false
            notice = null
            position = null
        }
    }
    LaunchedEffect(awaitingFix, foreground, active) {
        if (awaitingFix && foreground && active) {
            delay(12_000)
            awaitingFix = false
            notice = "Не удалось определить местоположение. Проверь, включена ли геолокация, и попробуй ещё раз."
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
                it.attribution.position = Gravity.BOTTOM or (if (guiding) Gravity.START else Gravity.END)
                it.attribution.marginLeft = if (guiding) attributionLeftMargin else 0f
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
            map.mapboxMap.setCamera(
                CameraOptions.Builder().center(selection.initial.mapPoint()).zoom(15.0).build()
            )
            val cameraChanges = map.mapboxMap.subscribeCameraChanged { event ->
                val center = event.cameraState.center
                selection.updateCenter(center.latitude(), center.longitude())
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
        val point = position
        if (active && foreground && permitted && !demo && map != null && point != null) {
            MapLocationMarker(map, point, name, avatar, own = true, details = tracking.ownDetails)
        }
        if (active && foreground && !demo && map != null && partner != null) {
            val coordinate = Point.fromLngLat(partner.longitude, partner.latitude)
            MapLocationMarker(map, coordinate, partner.name, rememberAvatar(partner.avatarUrl), own = false, details = partner.details)
        }
        LaunchedEffect(focusRequest) {
            if (focusRequest > 0 && partner != null) {
                map?.centerOnLocation(Point.fromLngLat(partner.longitude, partner.latitude))
            }
        }

        if (active && !demo && !tracking.routePreview) Column(
            modifier = Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(end = 16.dp, start = 16.dp, bottom = 132.dp).widthIn(max = 280.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            notice?.let {
                Surface(
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    shape = shape,
                    color = MaterialTheme.colorScheme.surface,
                ) { Text(it, Modifier.padding(12.dp)) }
            }
            Surface(
                onClick = {
                    notice = null
                    permitted = hasLocationPermission(context)
                    if (!permitted) {
                        permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    } else {
                        val point = position
                        if (point != null) {
                            view?.centerOnLocation(point)
                        } else {
                            awaitingFix = true
                        }
                    }
                },
                enabled = !awaitingFix,
                modifier = Modifier.size(48.dp).semantics {
                    contentDescription = "Моё местоположение"
                    role = Role.Button
                    if (awaitingFix) stateDescription = "Ищу местоположение"
                },
                shape = SquircleShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = .32f)),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 2.dp,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (awaitingFix) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    } else {
                        LocateGlyph(MaterialTheme.colorScheme.primary, dark)
                    }
                }
            }
        }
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
    val explore by rememberUpdatedState(route.onExplore)
    DisposableEffect(map, route.following) {
        if (!route.following) return@DisposableEffect onDispose {}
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

private fun RouteCoordinate.mapPoint() = Point.fromLngLat(longitude, latitude)

@Composable
private fun MapLocationMarker(
    map: MapView, point: Point, name: String, avatar: ImageBitmap?, own: Boolean, details: MapPointDetails?,
) {
    val parent = rememberCompositionContext()
    val currentName by rememberUpdatedState(name)
    val currentAvatar by rememberUpdatedState(avatar)
    val currentDetails by rememberUpdatedState(details)
    val anchorOffset = with(LocalDensity.current) { 22.dp.toPx().toDouble() }
    val marker = remember(map, parent) {
        ComposeView(map.context).apply {
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            // Ask Mapbox to attach the ComposeView before measuring it.
            setTag(com.mapbox.maps.R.id.composeView, true)
            setParentCompositionContext(parent)
            setContent { LocationMarkerContent(currentName, currentAvatar, own, currentDetails) }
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
                if (own) offsetY(anchorOffset)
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
private fun LocationMarkerContent(name: String, avatar: ImageBitmap?, own: Boolean, details: MapPointDetails?) {
    Column(
        modifier = Modifier.width(124.dp).semantics {
            contentDescription = if (own) "Моя метка на карте" else "Метка партнёра: $name"
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Surface(
            shape = AvatarShape,
            border = BorderStroke(2.dp, MaterialTheme.colorScheme.surface),
            shadowElevation = 2.dp,
        ) { Avatar(name, avatar, Modifier.size(44.dp)) }
        Surface(shape = SquircleShape(9.dp), shadowElevation = 2.dp) {
            val label = if (own) details?.activity ?: name else name
            Text(label, Modifier.padding(horizontal = 5.dp, vertical = 2.dp), maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall)
        }
        if (!own) details?.activity?.let { label ->
            Surface(shape = SquircleShape(9.dp), shadowElevation = 2.dp) {
                Text(label, Modifier.padding(horizontal = 5.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
            }
        }
        details?.lowBattery?.let { battery ->
            Surface(shape = SquircleShape(9.dp), shadowElevation = 2.dp) {
                Text(battery, Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun LocateGlyph(accent: Color, dark: Boolean) {
    Canvas(Modifier.size(26.dp)) {
        fun x(value: Float) = size.width * value / 24f
        fun y(value: Float) = size.height * value / 24f
        val arrow = Path().apply {
            moveTo(x(19.1f), y(3.1f))
            cubicTo(x(20.3f), y(2.6f), x(21.4f), y(3.7f), x(20.9f), y(4.9f))
            lineTo(x(14.5f), y(20.1f))
            cubicTo(x(14.0f), y(21.3f), x(12.3f), y(21.2f), x(11.9f), y(20.0f))
            lineTo(x(9.8f), y(14.2f))
            lineTo(x(4.0f), y(12.1f))
            cubicTo(x(2.8f), y(11.7f), x(2.7f), y(10.0f), x(3.9f), y(9.5f))
            close()
        }
        drawPath(
            arrow,
            Brush.linearGradient(
                .0f to lerp(accent, Color.White, .67f),
                .50f to lerp(accent, Color.White, if (dark) .30f else .10f),
                1f to lerp(accent, Color.Black, if (dark) .04f else .25f),
                start = Offset(x(3f), y(4f)),
                end = Offset(x(19f), y(23f)),
            ),
        )
    }
}
