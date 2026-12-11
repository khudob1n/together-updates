package together

import android.Manifest
import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.location.Location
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
import com.mapbox.maps.ImageHolder
import com.mapbox.maps.MapInitOptions
import com.mapbox.maps.MapView
import com.mapbox.maps.ViewAnnotationAnchor
import com.mapbox.maps.plugin.LocationPuck2D
import com.mapbox.maps.plugin.animation.MapAnimationOptions.Companion.mapAnimationOptions
import com.mapbox.maps.plugin.animation.flyTo
import com.mapbox.maps.plugin.attribution.attribution
import com.mapbox.maps.plugin.compass.compass
import com.mapbox.maps.plugin.locationcomponent.OnIndicatorPositionChangedListener
import com.mapbox.maps.plugin.locationcomponent.location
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
import together.account.PartnerMapPoint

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
    name: String, avatar: ImageBitmap?, partner: PartnerMapPoint?, focusRequest: Int,
) {
    val context = LocalContext.current
    val token = context.getString(R.string.mapbox_public_token)
    if (token.isBlank()) {
        if (active) Box(modifier.windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.Center) {
            Surface { Text("для карты не задан токен mapbox", Modifier.padding(16.dp)) }
        }
        return
    }

    val owner = LocalLifecycleOwner.current
    val isActive by rememberUpdatedState(active)
    var styleDark by remember { mutableStateOf(dark) }
    var view by remember { mutableStateOf<MapView?>(null) }
    var permitted by remember { mutableStateOf(hasLocationPermission(context)) }
    var foreground by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var awaitingFix by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var position by remember { mutableStateOf<Point?>(null) }
    var station by remember { mutableStateOf<Point?>(null) }
    var arrivedAt by remember { mutableLongStateOf(0L) }
    var elapsedMinutes by remember { mutableLongStateOf(0L) }
    LaunchedEffect(arrivedAt, active, foreground) {
        while (arrivedAt != 0L && active && foreground) {
            elapsedMinutes = (SystemClock.elapsedRealtime() - arrivedAt) / 60_000
            delay(1_000)
        }
    }
    val shape = RoundedCornerShape(18.dp)
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val bottomMargin = (insets.getBottom(density) + with(density) { 90.dp.roundToPx() }).toFloat()

    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    permitted = hasLocationPermission(context)
                    foreground = true
                }
                Lifecycle.Event.ON_PAUSE -> {
                    foreground = false
                    view?.location?.enabled = false
                    position = null
                    station = null
                    arrivedAt = 0L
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
        else notice = "разреши доступ к геопозиции в настройках телефона"
    }
    LaunchedEffect(active) {
        if (!active) {
            awaitingFix = false
            notice = null
            position = null
            station = null
            arrivedAt = 0L
        }
    }
    LaunchedEffect(awaitingFix, foreground, active) {
        if (awaitingFix && foreground && active) {
            delay(12_000)
            awaitingFix = false
            notice = "не удалось определить местоположение. проверь, включена ли геолокация, и попробуй ещё раз."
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
                    // Keep the location provider active while the avatar replaces the default puck.
                    val transparent = ImageHolder.from(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
                    location.locationPuck = LocationPuck2D(
                        topImage = transparent,
                        bearingImage = transparent,
                        shadowImage = transparent,
                    )
                    location.addOnIndicatorPositionChangedListener(OnIndicatorPositionChangedListener { point ->
                        if (!isActive || !foreground || !permitted) return@OnIndicatorPositionChangedListener
                        position = point
                        val anchor = station
                        val distance = FloatArray(1)
                        if (anchor != null) {
                            Location.distanceBetween(
                                anchor.latitude(), anchor.longitude(), point.latitude(), point.longitude(), distance,
                            )
                        }
                        if (anchor == null || distance[0] > 45f) {
                            station = point
                            arrivedAt = SystemClock.elapsedRealtime()
                            elapsedMinutes = 0L
                        }
                        if (awaitingFix) {
                            centerOnLocation(point)
                            awaitingFix = false
                            notice = null
                        }
                    })
                    mapboxMap.loadStyle(MapDefaults.standardStyleJson(dark))
                }
            },
            onRelease = {
                it.location.enabled = false
                it.onDestroy()
                if (view === it) view = null
            },
            update = {
                it.logo.marginBottom = bottomMargin
                it.attribution.marginBottom = bottomMargin
                it.visibility = if (active) View.VISIBLE else View.INVISIBLE
                it.importantForAccessibility = if (active) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                if (styleDark != dark) {
                    styleDark = dark
                    it.mapboxMap.loadStyle(MapDefaults.standardStyleJson(dark))
                }
                val showLocation = active && foreground && permitted && !demo
                if (it.location.enabled != showLocation) it.location.enabled = showLocation
            },
        )

        val map = view
        val point = position
        if (active && foreground && permitted && !demo && map != null && point != null) {
            MapLocationMarker(map, point, name, avatar, elapsedMinutes)
        }
        if (active && foreground && !demo && map != null && partner != null) {
            val coordinate = Point.fromLngLat(partner.longitude, partner.latitude)
            MapLocationMarker(map, coordinate, partner.name, rememberAvatar(partner.avatarUrl), minutes = null)
        }
        LaunchedEffect(focusRequest) {
            if (focusRequest > 0 && partner != null) {
                map?.centerOnLocation(Point.fromLngLat(partner.longitude, partner.latitude))
            }
        }

        if (active && !demo) Column(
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
                    contentDescription = "моё местоположение"
                    role = Role.Button
                    if (awaitingFix) stateDescription = "ищу местоположение"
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

@Composable
private fun MapLocationMarker(map: MapView, point: Point, name: String, avatar: ImageBitmap?, minutes: Long?) {
    val parent = rememberCompositionContext()
    val currentName by rememberUpdatedState(name)
    val currentAvatar by rememberUpdatedState(avatar)
    val currentMinutes by rememberUpdatedState(minutes)
    val anchorOffset = with(LocalDensity.current) { 22.dp.toPx().toDouble() }
    val marker = remember(map, parent) {
        ComposeView(map.context).apply {
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            // Ask Mapbox to attach the ComposeView before measuring it.
            setTag(com.mapbox.maps.R.id.composeView, true)
            setParentCompositionContext(parent)
            setContent { LocationMarkerContent(currentName, currentAvatar, currentMinutes) }
        }
    }

    val manager = map.viewAnnotationManager
    DisposableEffect(manager, marker, anchorOffset) {
        manager.addViewAnnotation(marker, viewAnnotationOptions {
            geometry(point)
            allowOverlap(true)
            allowOverlapWithPuck(true)
            annotationAnchor {
                anchor(if (minutes == null) ViewAnnotationAnchor.BOTTOM else ViewAnnotationAnchor.TOP)
                if (minutes != null) offsetY(anchorOffset)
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
private fun LocationMarkerContent(name: String, avatar: ImageBitmap?, minutes: Long?) {
    Column(
        modifier = Modifier.width(if (minutes == null) 118.dp else 92.dp).semantics {
            contentDescription = if (minutes == null) "метка партнёра: $name" else "моя метка на карте"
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
            val label = if (minutes == null) name else if (minutes < 1) "< 1 мин"
            else if (minutes < 60) "$minutes мин"
            else "${minutes / 60} ч ${minutes % 60} мин"
            Text(label, Modifier.padding(horizontal = 5.dp, vertical = 2.dp), maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall)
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
