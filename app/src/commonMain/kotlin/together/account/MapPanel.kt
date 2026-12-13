@file:OptIn(kotlin.time.ExperimentalTime::class)

package together.account

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import together.Appearance
import together.ControlShape
import together.chat.distanceLabel
import together.ui.*
import kotlin.math.*
import kotlin.time.Clock

private fun PartnerMapPoint.distanceTo(fix: MapLocationSample?): String? =
    fix?.takeIf { it.accuracyMeters in 0.0..100.0 && accuracy != null && accuracy <= 100 }?.let {
        val lat = latitude * PI / 180
        val from = it.latitude * PI / 180
        val h = sin((lat - from) / 2).pow(2) + cos(from) * cos(lat) * sin((longitude - it.longitude) * PI / 360).pow(2)
        val meters = 12_742_000 * asin(sqrt(h.coerceIn(0.0, 1.0)))
        if (meters < 50) "Рядом" else distanceLabel(meters)
    }

@Composable
internal fun BoxScope.MapPanel(
    store: MapPartnerStore, account: Account, appearance: Appearance, photo: ImageBitmap?,
    tabBarSpace: Dp, tripActive: Boolean, sharingTrip: Boolean,
    onInset: (Dp) -> Unit, openChat: () -> Unit, openRoute: (PartnerMapPoint) -> Unit,
) {
    val partner = store.data
    val viewport = store.viewport
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val point = partner.point
    val fix = viewport.fix
    val distance = point?.distanceTo(fix)
    var accessSheet by remember(partner.pairId) { mutableStateOf(false) }
    var pairing by remember { mutableStateOf(false) }

    LaunchedEffect(viewport, fix) {
        if (fix != null) {
            delay((fix.capturedAtMillis + 30_000 - Clock.System.now().toEpochMilliseconds()).coerceAtLeast(0))
            if (viewport.fix == fix && !viewport.locating) viewport.resetLocation()
        }
    }
    val error = viewport.error
    LaunchedEffect(viewport, error, accessSheet) {
        if (error != null && !accessSheet) {
            delay(7_000)
            viewport.dismissError()
        }
    }
    if (viewport.followingPartner) {
        Surface(onClick = viewport::explored, shape = ControlShape, shadowElevation = 2.dp,
            color = colors.primary, contentColor = colors.onPrimary,
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 86.dp)
                .heightIn(min = 44.dp).semantics { role = Role.Button }) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MapIcon(MapGlyph.Fit, colors.onPrimary, Modifier.size(18.dp))
                Text("Метка в центре · Остановить", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    Column(
        Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(bottom = tabBarSpace, start = 16.dp, end = 16.dp).widthIn(max = 520.dp).fillMaxWidth(),
        horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (error != null && !accessSheet) {
            Surface(shape = ControlShape, shadowElevation = 2.dp) {
                Text(error, Modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = colors.onSurface, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (point != null && fix != null) {
                MapButton("Показать обоих", onClick = {
                    if (point.valid()) viewport.center(point.coordinate(), RouteCoordinate(fix.latitude, fix.longitude))
                }) { MapIcon(MapGlyph.Fit, colors.onPrimaryContainer, Modifier.size(24.dp)) }
            }
            MapButton("Моё местоположение", viewport.locating, viewport::locate) {
                LocateGlyph(colors.primary, appearance.dark)
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth().onSizeChanged {
                onInset(tabBarSpace + with(density) { it.height.toDp() } + 12.dp)
            },
            shape = SquircleShape(28.dp), shadowElevation = 4.dp,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val compact = maxWidth < 345.dp || density.fontScale > 1.1f
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val unpaired = partner.status == MapStatus.Unpaired
                        val offline = partner.status == MapStatus.Offline
                        val title = when (partner.status) {
                            MapStatus.Loading -> "Загружаем карту"
                            MapStatus.Unpaired -> "Добавить партнёра"
                            MapStatus.Offline -> "Нет свежих данных"
                            else -> partner.name
                        }
                        val detail = when (partner.status) {
                            MapStatus.Loading -> "Получаем данные пары"
                            MapStatus.Unpaired -> "Приглашение по коду или ссылке"
                            MapStatus.Hidden -> "Не делится геопозицией"
                            MapStatus.Waiting -> "Ждём геопозицию"
                            MapStatus.Offline -> "Не удалось обновить карту"
                            MapStatus.Ready -> listOfNotNull(distance, point?.details?.activity)
                                .joinToString(" · ").ifEmpty { "На карте" }
                        }
                        val action = when {
                            point != null -> Modifier.semantics {
                                contentDescription = "$title, $detail"
                            }.clickable(onClickLabel = "Подробнее о геопозиции", role = Role.Button) {
                                if (point.valid()) {
                                    if (!viewport.followingPartner) viewport.center(point.coordinate())
                                    viewport.showPartnerInfo()
                                }
                            }
                            unpaired -> Modifier.clickable(role = Role.Button) { pairing = true }
                            else -> Modifier
                        }
                        Row(Modifier.weight(1f).clip(ControlShape).then(action).padding(2.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            when {
                                partner.status == MapStatus.Loading -> Box(Modifier.size(46.dp), Alignment.Center) {
                                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                                }
                                unpaired || offline -> Symbol(TogetherSymbol.Pin, Modifier.size(46.dp))
                                else -> ProfilePortrait(partner.name, photo, !appearance.pink)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                    Text(title, Modifier.weight(1f, fill = false), fontWeight = FontWeight.ExtraBold,
                                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    point?.details?.batteryPercent?.let { ChargeBadge(it, point.details.stale) }
                                }
                                Text(detail, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            if (unpaired) ProfileIcon(ProfileGlyph.Chevron, colors.onSurfaceVariant, Modifier.size(20.dp))
                        }
                        when {
                            point != null && !tripActive -> {
                                Surface(
                                    onClick = { openRoute(point) }, shape = ControlShape,
                                    color = colors.primary, contentColor = colors.onPrimary,
                                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics {
                                        role = Role.Button
                                        if (compact) contentDescription = "Маршрут к партнёру"
                                    },
                                ) {
                                    Row(Modifier.padding(horizontal = 13.dp), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        MapIcon(MapGlyph.Route, colors.onPrimary, Modifier.size(21.dp))
                                        if (!compact) Text("Маршрут", style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            offline -> MapButton("Обновить карту", store.refreshing, { scope.launch { store.refresh() } }) {
                                ProfileIcon(ProfileGlyph.Refresh, colors.onPrimaryContainer, Modifier.size(24.dp))
                            }
                            partner.pairId != null && point == null -> MapButton("Открыть чат", onClick = openChat) {
                                Symbol(TogetherSymbol.Chat, Modifier.size(30.dp))
                            }
                        }
                    }
                }
                if (partner.pairId != null) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = Dp.Hairline)
                    val state = when {
                        store.changingSharing -> "Сохраняем…"
                        partner.status == MapStatus.Offline -> "Нет связи"
                        !partner.sharing -> "Скрыта"
                        tripActive && !sharingTrip -> "На паузе"
                        !sharingTrip && fix == null -> "Нет сигнала"
                        partner.ownDetails == null -> "Обновляем…"
                        store.background.running -> "В фоне"
                        else -> "Включена"
                    }
                    Row(
                        Modifier.clickable(role = Role.Button, onClickLabel = "Настроить доступ") {
                            viewport.dismissError()
                            accessSheet = true
                        }.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 18.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        MapIcon(if (partner.sharing) MapGlyph.Visible else MapGlyph.Hidden, colors.onPrimaryContainer, Modifier.size(22.dp))
                        Text("Моя геопозиция", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold)
                        Text(state, Modifier.widthIn(max = 146.dp), style = MaterialTheme.typography.labelLarge,
                            color = colors.onPrimaryContainer)
                        ProfileIcon(ProfileGlyph.Chevron, colors.onSurfaceVariant, Modifier.size(17.dp))
                    }
                }
            }
        }
    }
    if (viewport.partnerInfo && point != null) PartnerInfoSheet(point, viewport, distance, photo, appearance, openChat)
    if (accessSheet && partner.pairId != null) {
        SharingSettings(store, partner.pairId, tripActive) { accessSheet = false }
    }
    if (pairing) PairSettings(account, appearance, false, partner.name, photo, null, null,
        openChat = { pairing = false; openChat() }, onDismiss = { pairing = false })
}

@Composable
private fun SharingSettings(store: MapPartnerStore, pairId: String, tripActive: Boolean, close: () -> Unit) {
    val viewport = store.viewport
    val enabled = store.data.sharing
    val background = store.background
    var includeBackground by remember(pairId) { mutableStateOf(false) }
    val tracking = if (enabled) background.running else includeBackground
    var includeBattery by remember(pairId) { mutableStateOf(store.data.shareBattery != false) }
    val battery = if (enabled) store.data.shareBattery == true else includeBattery
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val busy = checking || store.savingSettings || (!enabled && viewport.locating)
    TogetherSheet("Моя геопозиция", onDismiss = close, dismissEnabled = !store.savingSettings) {
        ModalDescription(if (enabled) "Партнёр видит последнюю точку до 15 минут. Если скрыть геопозицию, она исчезнет сразу."
            else "Партнёр увидит твою точку, скорость или время на месте. Последняя точка видна до 15 минут.")
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, SquircleShape(23.dp))) {
            Row(Modifier.fillMaxWidth().clip(ControlShape).toggleable(tracking, enabled = !busy, role = Role.Switch) { next ->
                error = null
                if (enabled) store.setBackground(next) else includeBackground = next
            }.padding(horizontal = 14.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Делиться в фоне", style = MaterialTheme.typography.titleSmall)
                    Text(if (tracking) "Даже с заблокированным экраном. На месте обновляем реже."
                        else "Пока выключено, точка обновляется только на открытой карте.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = tracking, enabled = !busy, onCheckedChange = null)
            }
            HorizontalDivider(Modifier.padding(horizontal = 14.dp), thickness = Dp.Hairline)
            Row(Modifier.fillMaxWidth().clip(ControlShape).toggleable(battery, enabled = !busy, role = Role.Switch) { next ->
                if (!enabled) includeBattery = next
                else scope.launch {
                    error = null
                    if (!store.setBattery(pairId, next)) error = "Не удалось изменить показ заряда."
                }
            }.padding(horizontal = 14.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Показывать заряд", style = MaterialTheme.typography.titleSmall)
                    Text(when {
                        enabled && store.data.shareBattery == null -> "Сейчас виден только при 20% и ниже"
                        battery -> "Партнёр увидит процент заряда"
                        else -> "Заряд скрыт"
                    }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = battery, enabled = !busy, onCheckedChange = null)
            }
        }
        Text(when {
            tripActive -> "В поездке показ машины включается отдельно."
            tracking && store.data.home == null -> "Чтобы считать время дома, укажи дом на карте."
            tracking -> "Время дома уточняется при каждом замере. В поездке показ машины включается отдельно."
            else -> "Включи фоновый режим, чтобы учитывать время дома при заблокированном экране."
        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        (error ?: background.error ?: viewport.error)?.let {
            Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium)
        }
        ModalButton(when {
            checking || (!enabled && viewport.locating) -> "Ищем геопозицию…"
            busy -> "Сохраняем…"
            enabled -> "Скрыть геопозицию"
            else -> "Делиться геопозицией"
        }, onClick = {
            scope.launch {
                error = null
                if (!enabled) {
                    checking = true
                    val ready = viewport.readyToShare()
                    checking = false
                    if (!ready) {
                        error = viewport.error ?: "Не удалось получить геопозицию. Попробуй ещё раз."
                        return@launch
                    }
                }
                val startInBackground = !enabled && includeBackground
                if (store.changeSharing(pairId, !enabled, includeBattery)) {
                    if (startInBackground) store.setBackground(true)
                    if (!startInBackground || background.running) close()
                } else error = "Не удалось изменить доступ. Проверь подключение и повтори."
            }
        }, modifier = Modifier.fillMaxWidth(), enabled = !busy)
    }
}

@Composable
internal fun MapButton(label: String, busy: Boolean = false, onClick: () -> Unit, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.size(50.dp).semantics {
            role = Role.Button
            contentDescription = label
            if (busy) stateDescription = "Загрузка"
        }, onClick = onClick, enabled = !busy, shape = SquircleShape(19.dp),
        border = BorderStroke(1.dp, colors.outlineVariant), shadowElevation = 3.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            else content()
        }
    }
}

private enum class MapGlyph { Route, Fit, Visible, Hidden }

@Composable
private fun MapIcon(glyph: MapGlyph, tint: Color, modifier: Modifier) {
    Canvas(modifier) {
        scale(size.width / 24f, size.height / 24f, Offset.Zero) {
            val stroke = Stroke(width = 2.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val path = Path().apply {
                when (glyph) {
                    MapGlyph.Route -> {
                        moveTo(5f, 20f)
                        lineTo(5f, 12f)
                        quadraticTo(5f, 8f, 9f, 8f)
                        lineTo(20f, 8f)
                        moveTo(15f, 3f)
                        lineTo(20f, 8f)
                        lineTo(15f, 13f)
                    }
                    MapGlyph.Fit -> {
                        moveTo(3f, 8f); lineTo(3f, 5f); quadraticTo(3f, 3f, 5f, 3f); lineTo(8f, 3f)
                        moveTo(16f, 3f); lineTo(19f, 3f); quadraticTo(21f, 3f, 21f, 5f); lineTo(21f, 8f)
                        moveTo(21f, 16f); lineTo(21f, 19f); quadraticTo(21f, 21f, 19f, 21f); lineTo(16f, 21f)
                        moveTo(8f, 21f); lineTo(5f, 21f); quadraticTo(3f, 21f, 3f, 19f); lineTo(3f, 16f)
                        drawCircle(tint, 2.2f, Offset(8.5f, 12f))
                        drawCircle(tint, 2.2f, Offset(15.5f, 12f))
                    }
                    MapGlyph.Visible -> {
                        moveTo(2f, 12f)
                        cubicTo(7f, 3f, 17f, 3f, 22f, 12f)
                        cubicTo(17f, 21f, 7f, 21f, 2f, 12f)
                        addOval(Rect(9f, 9f, 15f, 15f))
                    }
                    MapGlyph.Hidden -> {
                        moveTo(4f, 4f); lineTo(20f, 20f)
                        moveTo(10f, 5.5f); quadraticTo(17f, 4f, 22f, 12f); lineTo(19.5f, 15f)
                        moveTo(6f, 7f); quadraticTo(3f, 10f, 2f, 12f); quadraticTo(7f, 20f, 15f, 18f)
                    }
                }
            }
            drawPath(path, tint, style = stroke)
        }
    }
}

@Composable
internal fun LocateGlyph(accent: Color, dark: Boolean) {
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
