package together.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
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

@Composable
internal fun PickupRouteScreen(
    pickup: ChatRequest.Pickup,
    dark: Boolean,
    close: () -> Unit,
    map: @Composable (Modifier, MapRoute?) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val locate = rememberPickupLocation()
    val token = pickupMapToken()
    val http = remember { HttpClient { install(HttpTimeout) { requestTimeoutMillis = 10_000 } } }
    DisposableEffect(http) { onDispose { http.close() } }
    val service = remember(http, token) { token?.let { PickupRouting(http, it) } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var meeting by remember(pickup) {
        mutableStateOf(pickup.point?.let { MeetingPoint(it.routeCoordinate(), pickup.address.ifBlank { "точка встречи" }) })
    }
    var addressConfirmed by remember(pickup) { mutableStateOf(pickup.point != null) }
    var origin by remember(pickup) { mutableStateOf<RouteCoordinate?>(null) }
    var route by remember(pickup) { mutableStateOf<DrivingRoute?>(null) }
    var loading by remember { mutableStateOf("строим маршрут") }
    var error by remember { mutableStateOf<String?>(null) }
    var following by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val destination = meeting
    ScreenBackHandler(enabled = true, onBack = close)

    LaunchedEffect(pickup, service, addressConfirmed, attempt) {
        error = null
        if (service == null) {
            error = "маршрут недоступен: карта не настроена"
            return@LaunchedEffect
        }
        try {
            if (!addressConfirmed) {
                loading = "ищем адрес на карте"
                meeting = service.findAddress(pickup.address)
            } else {
                val target = meeting ?: return@LaunchedEffect
                loading = "определяем твоё местоположение"
                val position = locate()?.routeCoordinate()
                    ?: throw ChatMediaFailure("не удалось определить местоположение. проверь доступ к геопозиции")
                origin = position
                loading = "строим маршрут"
                route = service.drive(position, target.position)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = (failure as? ChatMediaFailure)?.message ?: "не удалось построить маршрут. попробуй ещё раз"
        }
    }

    LaunchedEffect(following, destination, service, lifecycle) {
        if (!following || destination == null || service == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var lastRequestOrigin = origin
            while (isActive) {
                delay(12_000)
                try {
                    val position = locate()?.routeCoordinate() ?: continue
                    origin = position
                    val previous = lastRequestOrigin
                    if (previous != null && previous.distanceTo(position) < 60) continue
                    val updated = service.drive(position, destination.position)
                    route = updated
                    lastRequestOrigin = position
                    error = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error = "не удалось обновить маршрут"
                }
            }
        }
    }

    val currentRoute = route
    val routeMap = destination?.let { MapRoute(it.position, origin, currentRoute?.path.orEmpty(), following) }
    Box(Modifier.fillMaxSize().background(colors.background).semantics { paneTitle = "маршрут" }) {
        map(Modifier.matchParentSize(), routeMap)
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().background(screenEdgeFade(colors.background))
                .statusBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp).height(48.dp),
        ) {
            HeaderActionButton(Modifier.align(Alignment.CenterStart), HeaderGlyph.Back, "назад в чат", dark, onClick = close)
            Text(
                "маршрут", Modifier.align(Alignment.Center).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
            )
        }
        Surface(
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 16.dp).widthIn(max = 420.dp).fillMaxWidth(),
            shape = CardShape, color = colors.surface,
        ) {
            Column(
                Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(destination?.label ?: pickup.address.ifBlank { "точка встречи" }, style = MaterialTheme.typography.titleMedium)
                when {
                    currentRoute != null -> {
                        Text(
                            "${distanceLabel(currentRoute.distanceMeters)} · ${durationLabel(currentRoute.durationSeconds)}",
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        if (following) currentRoute.nextInstruction?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodyMedium) }
                        ModalButton(
                            if (following) "показать весь маршрут" else "вести по маршруту",
                            { following = !following }, Modifier.fillMaxWidth(), secondary = following,
                        )
                    }
                    error != null -> {
                        Text(checkNotNull(error), color = colors.error, style = MaterialTheme.typography.bodyMedium)
                        if (service != null) ModalButton("попробовать ещё раз", { attempt++ }, Modifier.fillMaxWidth())
                    }
                    destination != null && !addressConfirmed -> {
                        Text("это нужный адрес?", style = MaterialTheme.typography.bodyMedium)
                        ModalButton("построить маршрут", { addressConfirmed = true }, Modifier.fillMaxWidth())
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

private fun distanceLabel(meters: Double): String {
    if (meters < 1_000) return "${meters.roundToInt()} м"
    val tenths = (meters / 100).roundToInt()
    return if (tenths % 10 == 0) "${tenths / 10} км" else "${tenths / 10},${tenths % 10} км"
}

private fun durationLabel(seconds: Double): String {
    val minutes = ceil(seconds / 60).toInt().coerceAtLeast(1)
    if (minutes < 60) return "$minutes мин"
    return "${minutes / 60} ч ${minutes % 60} мин"
}
