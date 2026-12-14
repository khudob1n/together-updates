package together.chat

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import together.*
import together.account.*
import together.ui.*
import kotlin.math.*
import together.ui.keyboardDismissIcon

internal class PickupPointPicker(val initial: PickupPoint?, val home: Boolean = false, val complete: (PickupPoint?) -> Unit)

@Composable
internal fun PickupPointPickerScreen(
    picker: PickupPointPicker,
    dark: Boolean,
    map: @Composable (Modifier, MapPointSelection) -> Unit,
) {
    val title = if (picker.home) "Мой дом" else "Точка встречи"
    val colors = MaterialTheme.colorScheme
    val locate = rememberPickupLocation()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val token = pickupMapToken()
    val http = remember { HttpClient { install(HttpTimeout) { requestTimeoutMillis = 6_000 } } }
    DisposableEffect(http) { onDispose { http.close() } }
    val service = remember(http, token) { token?.let { PickupRouting(http, it) } }
    val defaultZoom = if (picker.home) 15.0 else 16.5
    var selection by remember(picker) {
        mutableStateOf(MapPointSelection(
            picker.initial?.routeCoordinate() ?: RouteCoordinate(MapDefaults.latitude, MapDefaults.longitude),
            defaultZoom, picker.initial != null,
        ))
    }
    var searching by remember { mutableStateOf(false) }
    var locating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var address by remember(selection) { mutableStateOf<String?>(null) }
    val current = selection
    val selected = current.selected
    val precise = current.zoom >= 13.0
    val canSave = service != null && selected && precise && !current.moving && !locating
    fun moveTo(position: RouteCoordinate, zoom: Double = defaultZoom, chosen: Boolean = true) {
        error = null
        selection = MapPointSelection(position, zoom, chosen).also { it.bottomInset = current.bottomInset }
    }
    LaunchedEffect(current, current.revision) {
        address = null
        if (current.moving) {
            error = null
            delay(180)
            current.moving = false
        }
        if (!selected || !precise || service == null) return@LaunchedEffect
        delay(500)
        val center = current.center
        try {
            val result = service.addressAt(center)
            if (selection === current && center == current.center) address = result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The camera center remains usable when the address service is offline.
        }
    }

    ScreenBackHandler(enabled = !searching) { picker.complete(null) }
    Box(Modifier.fillMaxSize().background(colors.background).semantics { paneTitle = title }) {
        map(Modifier.matchParentSize(), current)
        if (picker.home) HomeRadius(current)
        PickerPin(picker.home, current.moving)
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(screenEdgeFade(colors.background))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
            .padding(horizontal = 16.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.widthIn(max = 520.dp).fillMaxWidth().heightIn(min = 48.dp)) {
                HeaderActionButton(Modifier.align(Alignment.CenterStart), HeaderGlyph.Back, "Назад", dark) {
                    picker.complete(null)
                }
                Text(title, Modifier.align(Alignment.Center).padding(horizontal = 54.dp).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center, maxLines = 2)
                HeaderActionButton(Modifier.align(Alignment.CenterEnd), HeaderGlyph.Confirm,
                    if (picker.home) "Сохранить дом" else "Подтвердить точку", dark,
                    enabled = canSave, prominent = true) {
                    if (canSave) picker.complete(PickupPoint(current.center.latitude, current.center.longitude))
                }
            }
            if (service != null) Surface(
                onClick = { searching = true }, enabled = !locating, shape = ControlShape, shadowElevation = 2.dp,
                border = BorderStroke(1.dp, colors.outlineVariant),
                modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth().heightIn(min = 50.dp).semantics { role = Role.Button },
            ) {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Canvas(Modifier.size(20.dp)) {
                        val width = 2.2.dp.toPx()
                        drawCircle(colors.onPrimaryContainer, size.width * .33f, Offset(size.width * .4f, size.height * .4f),
                            style = Stroke(width))
                        drawLine(colors.onPrimaryContainer, Offset(size.width * .65f, size.height * .65f),
                            Offset(size.width * .94f, size.height * .94f), width, StrokeCap.Round)
                    }
                    Text("Поиск по адресу", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp, vertical = 12.dp).widthIn(max = 520.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (service != null) {
                ZoomButtons(current.zoom) { delta ->
                    moveTo(current.center, (current.zoom + delta).coerceIn(2.0, 20.0), selected)
                }
                MapButton("Моя геопозиция", locating, onClick = {
                    error = null
                    locating = true
                    val revision = current.revision
                    scope.launch {
                        try {
                            val position = locate()
                            if (selection === current && revision == current.revision) {
                                if (position == null) error = "Не удалось найти тебя. Выбери точку вручную."
                                else moveTo(position.routeCoordinate())
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = "Геопозиция недоступна. Выбери точку вручную."
                        } finally {
                            locating = false
                        }
                    }
                }) { LocateGlyph(colors.primary, dark) }
            }
            Surface(
                modifier = Modifier.fillMaxWidth().onSizeChanged {
                    current.bottomInset = with(density) { it.height.toDp().value.toDouble() } + 32
                }, shape = SquircleShape(26.dp), border = BorderStroke(1.dp, colors.outlineVariant), shadowElevation = 4.dp,
            ) {
                Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    MapPlaceArt(picker.home, Modifier.size(48.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        val text = when {
                            service == null -> "Карта недоступна"
                            locating -> "Ищем геопозицию…"
                            !precise -> "Приблизь карту"
                            !selected -> if (picker.home) "Где твой дом?" else "Где встретимся?"
                            current.moving -> "Уточни точку"
                            else -> address ?: "Точка выбрана"
                        }
                        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val hint = error ?: when {
                            service == null -> "Вернись назад и попробуй позже"
                            !precise -> "Нужен более точный масштаб"
                            !selected || current.moving -> "Коснись карты или сдвинь её под меткой"
                            address == null -> current.center.label()
                            picker.home -> "Радиус дома · 150 м"
                            else -> "Точка встречи под меткой"
                        }
                        Text(hint, color = if (error == null) colors.onSurfaceVariant else colors.error,
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
    if (searching && service != null) AddressSearch(service, current.center, close = { searching = false }) {
        searching = false
        moveTo(it)
    }
}

private fun RouteCoordinate.label(): String {
    fun degrees(value: Double): String {
        val fixed = (abs(value) * 100000).roundToInt()
        return (if (value < 0) "−" else "") + (fixed / 100000) + "." + (fixed % 100000).toString().padStart(5, '0')
    }
    return "${degrees(latitude)}, ${degrees(longitude)}"
}

@Composable
private fun BoxScope.PickerPin(home: Boolean, moving: Boolean) {
    val colors = MaterialTheme.colorScheme
    val rise by animateDpAsState(if (moving) 11.dp else 0.dp)
    Canvas(Modifier.align(Alignment.Center).size(28.dp)) {
        drawCircle(colors.primary.copy(alpha = .16f))
        drawCircle(Color.White, 7.dp.toPx())
        drawCircle(colors.primary, 4.5.dp.toPx())
    }
    Box(Modifier.align(Alignment.Center).offset(y = -39.dp - rise).size(58.dp)
        .shadow(8.dp, SquircleShape(24.dp)).background(colors.surface, SquircleShape(24.dp)).padding(3.dp)) {
        MapPlaceArt(home, Modifier.fillMaxSize())
    }
}

@Composable
private fun HomeRadius(selection: MapPointSelection) {
    val tint = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize()) {
        // Mapbox uses 512 logical pixels at zoom zero. The picker stays north-up and flat.
        val metersPerDp = 40_075_016.69 * cos(selection.center.latitude * PI / 180) / (512 * 2.0.pow(selection.zoom))
        val radius = (150 / metersPerDp).toFloat() * density
        if (radius.isFinite() && radius in 3f..size.maxDimension) {
            drawCircle(tint.copy(alpha = .105f), radius)
            drawCircle(tint.copy(alpha = .64f), radius, style = Stroke(1.5.dp.toPx()))
        }
    }
}

@Composable
private fun ZoomButtons(zoom: Double, change: (Double) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = SquircleShape(19.dp), shadowElevation = 2.dp, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            listOf(1.0, -1.0).forEach { delta ->
                val plus = delta > 0
                val enabled = if (plus) zoom < 20.0 else zoom > 2.0
                val tint = colors.onPrimaryContainer.copy(alpha = if (enabled) 1f else .38f)
                if (!plus) HorizontalDivider(Modifier.width(26.dp))
                Box(Modifier.size(50.dp).clickable(enabled, role = Role.Button) { change(delta) }
                    .semantics { contentDescription = if (plus) "Приблизить" else "Отдалить" }, Alignment.Center) {
                    Canvas(Modifier.size(18.dp)) {
                        val width = 2.2.dp.toPx()
                        drawLine(tint, Offset(0f, center.y), Offset(size.width, center.y), width, StrokeCap.Round)
                        if (plus) drawLine(tint, Offset(center.x, 0f), Offset(center.x, size.height), width, StrokeCap.Round)
                    }
                }
            }
        }
    }
}

@Composable
private fun AddressSearch(
    service: PickupRouting, near: RouteCoordinate, close: () -> Unit, select: (RouteCoordinate) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<MeetingPoint>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun search() {
        if (query.isBlank() || busy) return
        manager.clearFocus()
        busy = true
        error = null
        scope.launch {
            try {
                results = service.search(query.trim(), near)
                if (results.isEmpty()) error = "Ничего не нашли. Попробуй добавить город."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Поиск недоступен. Попробуй ещё раз или выбери точку на карте."
            } finally {
                busy = false
            }
        }
    }
    TogetherSheet("Поиск по адресу", onDismiss = close) {
        val addressInput = remember { MutableInteractionSource() }
        TextField(query, { query = it.take(180); results = emptyList(); error = null },
            interactionSource = addressInput, trailingIcon = keyboardDismissIcon(addressInput),
            modifier = Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
            enabled = !busy, placeholder = { Text("Город, улица, дом") }, shape = ControlShape, colors = filledInputColors(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }))
        LaunchedEffect(Unit) { focus.requestFocus() }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        results.forEach { result ->
            Row(Modifier.fillMaxWidth().clip(ControlShape).clickable(role = Role.Button) { select(result.position) }
                .heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol(TogetherSymbol.Pin, Modifier.size(28.dp))
                Text(result.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                ProfileIcon(ProfileGlyph.Chevron, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(18.dp))
            }
        }
        if (results.isEmpty()) ModalButton(if (busy) "Ищем…" else "Найти", ::search, Modifier.fillMaxWidth(),
            enabled = query.isNotBlank() && !busy)
    }
}
