@file:OptIn(kotlin.time.ExperimentalTime::class)

package together.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import together.CardShape
import together.HeaderActionButton
import together.HeaderGlyph
import together.ScreenBackHandler
import together.account.MapRoute
import together.account.RouteCoordinate
import together.screenEdgeFade
import together.ui.ModalButton
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

@Composable
internal fun PickupRouteScreen(
    pickup: ChatRequest.Pickup,
    navigation: PickupNavigation,
    shareTrip: (() -> PickupTripReporter)?,
    dark: Boolean,
    close: () -> Unit,
    map: @Composable (Modifier, MapRoute?) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    var panelHeight by remember { mutableIntStateOf(0) }
    var reporter by remember(navigation) { mutableStateOf<PickupTripReporter?>(null) }
    val locate = rememberPickupLocation()
    val token = pickupMapToken()
    val http = remember { HttpClient { install(HttpTimeout) { requestTimeoutMillis = 10_000 } } }
    DisposableEffect(http) { onDispose { http.close() } }
    DisposableEffect(navigation) {
        onDispose {
            reporter?.finish(arrived = false)
            navigation.cancelRouteRequest()
            navigation.stop()
        }
    }
    val service = remember(http, token) { token?.let { PickupRouting(http, it) } }
    var meeting by remember(pickup) {
        mutableStateOf(pickup.point?.let { MeetingPoint(it.routeCoordinate(), pickup.address.ifBlank { "Точка встречи" }) })
    }
    var addressConfirmed by remember(pickup) { mutableStateOf(pickup.point != null) }
    var origin by remember(pickup) { mutableStateOf<RouteCoordinate?>(null) }
    var course by remember(pickup) { mutableStateOf<Double?>(null) }
    var route by remember(pickup) { mutableStateOf<PickupNavigationRoute?>(null) }
    var progress by remember(pickup) { mutableStateOf<PickupNavigationProgress?>(null) }
    var eta by remember(pickup) { mutableStateOf<Instant?>(null) }
    var loading by remember(pickup) { mutableStateOf("Строим маршрут") }
    var error by remember(pickup) { mutableStateOf<String?>(null) }
    var guiding by remember(pickup) { mutableStateOf(false) }
    var voiceMuted by remember(navigation) { mutableStateOf(navigation.isVoiceMuted()) }
    var following by remember(pickup) { mutableStateOf(false) }
    var arrived by remember(pickup) { mutableStateOf(false) }
    var reroute by remember(pickup) { mutableStateOf(PickupRerouteStatus.Finished) }
    var lastFix by remember(pickup) { mutableStateOf<TimeMark?>(null) }
    var locationConfirmed by remember(pickup) { mutableStateOf(false) }
    var attempt by remember(pickup) { mutableIntStateOf(0) }
    val destination = meeting
    val exit = {
        reporter?.finish(arrived = false)
        navigation.stop()
        close()
    }
    ScreenBackHandler(enabled = true, onBack = exit)

    LaunchedEffect(pickup, navigation, service, addressConfirmed, attempt) {
        error = null
        if (service == null) {
            error = "Маршрут недоступен. Карта не настроена"
            return@LaunchedEffect
        }
        try {
            if (!addressConfirmed) {
                loading = "Ищем адрес на карте"
                meeting = service.findAddress(pickup.address)
            } else {
                val target = meeting ?: return@LaunchedEffect
                loading = "Определяем твоё местоположение"
                val position = locate()?.routeCoordinate()
                    ?: throw ChatMediaFailure("Не удалось определить местоположение. Проверь доступ к геопозиции")
                origin = position
                loading = "Строим маршрут"
                val preview = navigation.preview(position, target.position)
                route = preview
                eta = arrivalTime(preview.durationSeconds)
            }
        } catch (cancelled: CancellationException) {
            navigation.cancelRouteRequest()
            throw cancelled
        } catch (failure: Exception) {
            error = (failure as? ChatMediaFailure)?.message ?: "Не удалось построить маршрут. Попробуй ещё раз"
        }
    }

    LaunchedEffect(guiding, lastFix) {
        val fix = lastFix ?: return@LaunchedEffect
        if (guiding) {
            delay((8.seconds - fix.elapsedNow()).coerceAtLeast(0.seconds))
            if (lastFix == fix) {
                locationConfirmed = false
                reporter?.progress(null)
            }
        }
    }

    fun updateRoute(updated: PickupNavigationRoute) {
        if (!guiding) return
        route = updated
        progress = null
        eta = arrivalTime(updated.durationSeconds)
    }

    fun updateProgress(updated: PickupNavigationProgress) {
        progress = updated
        eta = arrivalTime(updated.durationSeconds)
        if (reroute != PickupRerouteStatus.Fetching) reporter?.progress(eta?.toEpochMilliseconds())
    }

    fun start() {
        val preview = route ?: return
        if (guiding) return
        eta = arrivalTime(preview.durationSeconds)
        reporter = shareTrip?.invoke()
        guiding = true
        following = true
        lastFix = null
        progress = null
        reroute = PickupRerouteStatus.Finished
        locationConfirmed = false
        navigation.start(object : PickupNavigationListener {
            override fun onRouteChanged(route: PickupNavigationRoute) {
                updateRoute(route)
            }

            override fun onProgress(progress: PickupNavigationProgress) {
                if (!guiding || !locationConfirmed) return
                updateProgress(progress)
            }

            override fun onLocation(position: RouteCoordinate, bearing: Double) {
                if (!guiding) return
                if (lastFix == null) reporter?.progress(eta?.toEpochMilliseconds())
                origin = position
                if (bearing in 0.0..360.0) course = bearing
                lastFix = TimeSource.Monotonic.markNow()
                locationConfirmed = true
            }

            override fun onReroute(status: PickupRerouteStatus) {
                if (!guiding) return
                reroute = status
                if (status == PickupRerouteStatus.Fetching) reporter?.progress(null)
            }

            override fun onArrival() {
                if (!guiding) return
                guiding = false
                following = false
                arrived = true
                reporter?.finish(arrived = true)
                navigation.stop()
            }

            override fun onStopped() {
                if (guiding) exit()
            }

            override fun onFailure() {
                if (!guiding) return
                reporter?.finish(arrived = false)
                guiding = false
                following = false
                navigation.stop()
                route = null
                error = "Не удалось начать ведение. Построй маршрут ещё раз"
            }
        })
    }

    val startTrip = rememberPickupTripStart(::start)
    val currentRoute = route
    val currentProgress = progress
    val explore = remember { { following = false } }
    val routeMap = destination?.let {
        MapRoute(it.position, origin, currentRoute?.path.orEmpty(), following, guiding || arrived, course, explore,
            panelHeightDp = panelHeight.toDouble() / density.density)
    }
    Box(Modifier.fillMaxSize().background(colors.background).semantics { paneTitle = "Маршрут" }) {
        map(Modifier.matchParentSize(), routeMap)
        if (guiding) {
            val status = when {
                !locationConfirmed -> "Местоположение уточняется"
                reroute == PickupRerouteStatus.Fetching -> "Перестраиваем маршрут"
                reroute == PickupRerouteStatus.Failed -> "Не удалось перестроить маршрут"
                currentProgress?.instruction == null && currentProgress?.maneuverType != "arrive" -> "Определяем следующий манёвр"
                else -> null
            }
            Row(
                Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(16.dp).widthIn(max = 420.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                ManeuverCard(currentProgress, status, Modifier.weight(1f))
                HeaderActionButton(
                    Modifier,
                    if (voiceMuted) HeaderGlyph.SoundOff else HeaderGlyph.SoundOn,
                    if (voiceMuted) "Включить голосовые подсказки" else "Выключить голосовые подсказки",
                    dark,
                ) {
                    voiceMuted = !voiceMuted
                    navigation.setVoiceMuted(voiceMuted)
                }
            }
        } else {
            Box(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().background(screenEdgeFade(colors.background))
                    .statusBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp).height(48.dp),
            ) {
                HeaderActionButton(Modifier.align(Alignment.CenterStart), HeaderGlyph.Back, "Назад в чат", dark, onClick = exit)
                Text(
                    "Маршрут", Modifier.align(Alignment.Center).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
                )
            }
        }
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                .padding(16.dp).widthIn(max = 420.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (guiding && !following) {
                HeaderActionButton(Modifier.align(Alignment.End), HeaderGlyph.Locate, "Вернуться к машине", dark) {
                    following = true
                }
            }
            Surface(Modifier.onSizeChanged { panelHeight = it.height }, shape = CardShape, color = colors.surface) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val meetingLabel = destination?.label ?: pickup.address.ifBlank { "Точка встречи" }
                    if ((guiding || arrived) && reporter?.delayed == true) {
                        Text("Не удалось обновить статус в чате", style = MaterialTheme.typography.bodySmall)
                    }
                    when {
                        arrived -> {
                            Text(
                                "Вы на месте",
                                Modifier.semantics {
                                    heading()
                                    liveRegion = LiveRegionMode.Polite
                                },
                                style = MaterialTheme.typography.headlineSmall,
                            )
                            Text(meetingLabel, style = MaterialTheme.typography.bodyMedium)
                            MeetingNote(pickup.note)
                            ModalButton("Вернуться в чат", exit, Modifier.fillMaxWidth())
                        }
                        guiding && currentRoute != null -> {
                            TripMetrics(eta, currentProgress?.distanceMeters ?: currentRoute.distanceMeters, null)
                            MeetingNote(pickup.note, maxLines = 2)
                            ModalButton("Завершить поездку", exit, Modifier.fillMaxWidth(), secondary = true)
                        }
                        else -> {
                            Text(meetingLabel, style = MaterialTheme.typography.titleMedium)
                            MeetingNote(pickup.note)
                            when {
                                currentRoute != null -> {
                                    TripMetrics(eta, currentRoute.distanceMeters, currentRoute.durationSeconds)
                                    if (shareTrip != null) Text(
                                        "Партнёр увидит статус поездки и время прибытия",
                                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                                    )
                                    ModalButton("Поехали", startTrip, Modifier.fillMaxWidth())
                                }
                                error != null -> {
                                    Text(checkNotNull(error), color = colors.error, style = MaterialTheme.typography.bodyMedium)
                                    if (service != null) ModalButton("Попробовать ещё раз", { attempt++ }, Modifier.fillMaxWidth())
                                }
                                destination != null && !addressConfirmed -> {
                                    Text("Это нужный адрес?", style = MaterialTheme.typography.bodyMedium)
                                    ModalButton("Построить маршрут", { addressConfirmed = true }, Modifier.fillMaxWidth())
                                }
                                else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Text(loading, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MeetingNote(note: String, maxLines: Int = 4) {
    if (note.isNotBlank()) Text(
        note, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private suspend fun PickupNavigation.preview(origin: RouteCoordinate, destination: RouteCoordinate): PickupNavigationRoute =
    suspendCancellableCoroutine { continuation ->
        requestRoute(origin, destination) { route, error ->
            if (continuation.isActive) {
                continuation.resumeWith(route?.let { Result.success(it) }
                    ?: Result.failure(ChatMediaFailure(error ?: "Автомобильный маршрут не найден")))
            }
        }
    }

@Composable
private fun TripMetrics(eta: Instant?, meters: Double, duration: Double?) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Прибытие", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(eta?.let(::arrivalLabel) ?: "—", style = MaterialTheme.typography.headlineSmall)
        }
        Column(Modifier.weight(1f)) {
            Text(
                if (duration == null) "Осталось" else "Расстояние",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(distanceLabel(meters), style = MaterialTheme.typography.headlineSmall)
        }
        if (duration != null) Column(Modifier.weight(1f)) {
            Text("В пути", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(durationLabel(duration), style = MaterialTheme.typography.headlineSmall)
        }
    }
}

@Composable
private fun ManeuverCard(progress: PickupNavigationProgress?, status: String?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier, shape = CardShape, color = colors.surface) {
        if (status != null) {
            Text(status, Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleMedium)
        } else if (progress != null) {
            Row(
                Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ManeuverArrow(progress)
                Column {
                    Text(distanceLabel(progress.maneuverDistanceMeters), style = MaterialTheme.typography.headlineSmall)
                    val street = progress.street?.takeIf { it.isNotBlank() }
                    Text(
                        if (progress.maneuverType == "arrive") "До точки встречи" else street ?: progress.instruction.orEmpty(),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ManeuverArrow(progress: PickupNavigationProgress) {
    val color = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.size(44.dp).semantics {
        if (progress.maneuverType != "arrive") progress.instruction?.let { contentDescription = it }
    }) {
        scale(size.width / 44, size.height / 44, pivot = Offset.Zero) {
            val right = progress.maneuverDirection?.contains("right") == true
            scale(if (right) -1f else 1f, 1f, pivot = Offset(22f, 22f)) {
                val path = Path()
                fun arrow(x: Float, y: Float, leftX: Float, leftY: Float, rightX: Float, rightY: Float) {
                    path.moveTo(leftX, leftY)
                    path.lineTo(x, y)
                    path.lineTo(rightX, rightY)
                }
                when {
                    progress.maneuverType == "arrive" -> {
                        path.moveTo(12f, 37f)
                        path.lineTo(12f, 7f)
                        path.lineTo(33f, 7f)
                        path.lineTo(27f, 16f)
                        path.lineTo(33f, 24f)
                        path.lineTo(12f, 24f)
                    }
                    progress.maneuverDirection == "uturn" -> {
                        path.moveTo(33f, 36f)
                        path.lineTo(33f, 17f)
                        path.cubicTo(33f, 4f, 12f, 4f, 12f, 17f)
                        path.lineTo(12f, 27f)
                        arrow(12f, 27f, 5f, 20f, 19f, 20f)
                    }
                    progress.maneuverType in setOf("roundabout", "rotary", "roundabout turn") -> {
                        path.moveTo(22f, 39f)
                        path.lineTo(22f, 31f)
                        path.cubicTo(40f, 31f, 40f, 8f, 22f, 8f)
                        path.cubicTo(11f, 8f, 10f, 15f, 10f, 20f)
                        path.lineTo(4f, 20f)
                        arrow(4f, 20f, 9f, 15f, 9f, 25f)
                    }
                    progress.maneuverDirection?.startsWith("slight") == true -> {
                        path.moveTo(29f, 36f)
                        path.lineTo(29f, 25f)
                        path.lineTo(13f, 9f)
                        arrow(13f, 9f, 13f, 19f, 23f, 9f)
                    }
                    progress.maneuverDirection?.startsWith("sharp") == true -> {
                        path.moveTo(32f, 36f)
                        path.lineTo(32f, 10f)
                        path.lineTo(10f, 24f)
                        arrow(10f, 24f, 11f, 15f, 19f, 25f)
                    }
                    progress.maneuverDirection in setOf("left", "right") -> {
                        path.moveTo(30f, 36f)
                        path.lineTo(30f, 20f)
                        path.quadraticTo(30f, 15f, 25f, 15f)
                        path.lineTo(8f, 15f)
                        arrow(8f, 15f, 16f, 7f, 16f, 23f)
                    }
                    else -> {
                        path.moveTo(22f, 36f)
                        path.lineTo(22f, 8f)
                        arrow(22f, 8f, 13f, 17f, 31f, 17f)
                    }
                }
                drawPath(path, color, style = Stroke(width = 3.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

private fun arrivalTime(seconds: Double): Instant = Clock.System.now() + seconds.seconds

private fun arrivalLabel(eta: Instant): String {
    val time = eta.toLocalDateTime(TimeZone.currentSystemDefault())
    return "${time.hour}:${time.minute.toString().padStart(2, '0')}"
}

private fun distanceLabel(meters: Double): String {
    if (meters < 1_000) return "${meters.roundToInt()} м"
    val tenths = (meters / 100).roundToInt()
    return if (tenths % 10 == 0) "${tenths / 10} км" else "${tenths / 10},${tenths % 10} км"
}

internal fun durationLabel(seconds: Double): String {
    val minutes = ceil(seconds / 60).toInt().coerceAtLeast(1)
    if (minutes < 60) return "$minutes мин"
    return "${minutes / 60} ч ${minutes % 60} мин"
}
