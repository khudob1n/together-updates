package together.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import together.ControlShape
import together.HeaderActionButton
import together.HeaderGlyph
import together.filledInputColors
import together.resources.Res
import together.resources.tab_map
import together.resources.tab_profile
import together.ui.ModalButton
import together.ui.TogetherModal

@Composable
internal expect fun rememberPickupLocation(): suspend () -> PickupPoint?

@Composable
internal fun ChatRequestDialog(
    kind: ChatRequestKind,
    close: () -> Unit,
    send: suspend (ChatRequest) -> Boolean,
    pickPoint: (PickupPoint?, (PickupPoint?) -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val locate = if (kind == ChatRequestKind.Pickup) rememberPickupLocation() else null
    val colors = MaterialTheme.colorScheme
    var note by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var point by remember { mutableStateOf<PickupPoint?>(null) }
    var amount by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf(RequestCurrency.RUB) }
    var locating by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var pickingPoint by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val request = when (kind) {
        ChatRequestKind.Pickup -> if (address.isNotBlank() || point != null) {
            ChatRequest.Pickup(address.trim(), point, note.trim())
        } else null
        ChatRequestKind.Money -> requestAmountMinor(amount)?.let { ChatRequest.Money(it, currency, note.trim()) }
    }

    if (pickingPoint) return
    TogetherModal(
        kind.title,
        if (kind == ChatRequestKind.Pickup) Res.drawable.tab_map else Res.drawable.tab_profile,
        onDismiss = close,
        dismissEnabled = !sending,
        headerAction = {
            HeaderActionButton(
                Modifier, HeaderGlyph.Confirm, "Отправить запрос", dark = colors.surface.luminance() < .5f,
                enabled = request != null && !sending && !locating, prominent = true,
            ) {
                if (request != null && !sending && !locating) {
                    sending = true
                    error = null
                    scope.launch {
                        try {
                            if (send(request)) close() else error = "Не удалось отправить запрос, попробуй ещё раз"
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = "Не удалось отправить запрос, попробуй ещё раз"
                        } finally {
                            sending = false
                        }
                    }
                }
            }
        },
    ) {
        if (kind == ChatRequestKind.Pickup) {
            TextField(
                address, { address = it.take(180) }, Modifier.fillMaxWidth(), enabled = !sending,
                label = { Text("Адрес или место встречи") }, singleLine = true,
                shape = ControlShape, colors = filledInputColors(),
            )
            ModalButton(
                if (point == null) "Указать точку на карте" else "Изменить точку на карте",
                {
                    error = null
                    pickingPoint = true
                    pickPoint(point) { selected ->
                        if (selected != null) point = selected
                        pickingPoint = false
                    }
                },
                Modifier.fillMaxWidth(), enabled = !sending && !locating, secondary = true,
            )
            if (point == null) {
                ModalButton(
                    if (locating) "Ищем геопозицию…" else "Моя геопозиция",
                    {
                        if (locate != null && !locating) {
                            locating = true
                            error = null
                            scope.launch {
                                try {
                                    point = locate()
                                    if (point == null) error = "Геопозиция недоступна, можно ввести адрес"
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    error = "Геопозиция недоступна, можно ввести адрес"
                                } finally {
                                    locating = false
                                }
                            }
                        }
                    },
                    Modifier.fillMaxWidth(), enabled = !sending && !locating, secondary = true,
                )
            } else {
                ModalButton("Убрать точку встречи", { point = null }, Modifier.fillMaxWidth(),
                    enabled = !sending, secondary = true)
            }
        } else {
            TextField(
                amount, { amount = it.take(12) }, Modifier.fillMaxWidth(), enabled = !sending,
                label = { Text("Сумма") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                shape = ControlShape, colors = filledInputColors(),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (option in RequestCurrency.entries) {
                    FilterChip(
                        selected = option == currency, onClick = { currency = option }, enabled = !sending,
                        modifier = Modifier.weight(1f), label = { Text(option.name) }, shape = ControlShape, border = null,
                    )
                }
            }
        }
        TextField(
            note, { note = it.take(240) }, Modifier.fillMaxWidth(), enabled = !sending,
            label = { Text("Комментарий") }, maxLines = 3, shape = ControlShape, colors = filledInputColors(),
        )
        if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
internal fun ChatRequestWidget(request: ChatRequest, mine: Boolean, trip: PickupTrip?, onRoute: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = composerAccent()
    val openRoute = onRoute.takeIf { request is ChatRequest.Pickup }
    val detail = when (request) {
        is ChatRequest.Money -> request.amountLabel
        is ChatRequest.Pickup -> request.address.ifBlank { "Точка встречи на карте" }
    }
    val routeAction = if (openRoute == null) Modifier else Modifier.semantics {
        customActions = listOf(CustomAccessibilityAction("Открыть маршрут") {
            openRoute()
            true
        })
    }
    val iconSize = 36.dp
    val iconGap = 8.dp
    val detailIndent = iconSize + iconGap
    Column(
        Modifier.widthIn(max = 268.dp).fillMaxWidth().then(routeAction)
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(iconGap), verticalAlignment = Alignment.Top) {
            Box(
                Modifier.size(iconSize).background(colors.primary.copy(alpha = .12f), ControlShape),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(20.dp)) {
                    scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
                        val stroke = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        when (request.kind) {
                            ChatRequestKind.Pickup -> {
                                val pin = Path().apply {
                                    moveTo(12f, 21f)
                                    cubicTo(9f, 18f, 5f, 14f, 5f, 10f)
                                    cubicTo(5f, 6f, 8f, 3f, 12f, 3f)
                                    cubicTo(16f, 3f, 19f, 6f, 19f, 10f)
                                    cubicTo(19f, 14f, 15f, 18f, 12f, 21f)
                                    close()
                                }
                                drawPath(pin, accent, style = stroke)
                                drawCircle(accent, 2.2f, Offset(12f, 10f), style = stroke)
                            }
                            ChatRequestKind.Money -> {
                                drawRoundRect(accent, Offset(3f, 5f), Size(18f, 14f), CornerRadius(3f), style = stroke)
                                drawRoundRect(accent, Offset(14f, 9f), Size(7f, 6f), CornerRadius(2f), style = stroke)
                                drawCircle(accent, 1f, Offset(17.5f, 12f))
                            }
                        }
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(request.kind.title, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Text(detail, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
        }
        if (request.note.isNotBlank()) {
            Text(
                request.note, Modifier.padding(start = detailIndent),
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
            )
        }
        if (openRoute != null) {
            if (trip != null) PickupStatus(trip, mine, Modifier.padding(start = detailIndent))
            FilledTonalButton(
                onClick = openRoute,
                modifier = Modifier.fillMaxWidth().padding(start = detailIndent),
                shape = ControlShape,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = colors.primary.copy(alpha = .12f), contentColor = accent,
                ),
            ) {
                Text("Открыть маршрут")
            }
        }
    }
}

@Composable
private fun PickupStatus(trip: PickupTrip, mine: Boolean, modifier: Modifier) {
    var now by remember(trip) { mutableLongStateOf(chatNowMillis()) }
    LaunchedEffect(trip) {
        while (trip.state == PickupState.Driving && now - trip.updatedAt < 120_000) {
            delay(10_000)
            now = chatNowMillis()
        }
    }
    val label = when (trip.state) {
        PickupState.Arrived -> if (mine) "Партнёр на месте" else "Вы на месте"
        PickupState.Cancelled -> "Поездка отменена"
        PickupState.Driving -> {
            val eta = trip.etaMillis
            val driving = if (mine) "Уже в пути" else "Вы в пути"
            when {
                now - trip.updatedAt >= 120_000 -> "Статус давно не обновлялся"
                eta == null || eta < now - 60_000 -> "Время прибытия уточняется"
                eta <= now + 60_000 -> if (mine) "Уже рядом" else "Вы почти на месте"
                else -> "$driving · ${formatChatTime(eta)}\nЧерез ${durationLabel((eta - now) / 1000.0)}"
            }
        }
    }
    Text(label, modifier, style = MaterialTheme.typography.titleSmall, color = composerAccent())
}
