package together.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.ktor.http.encodeURLQueryComponent
import kotlinx.coroutines.CancellationException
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
    var error by remember { mutableStateOf<String?>(null) }
    val request = when (kind) {
        ChatRequestKind.Pickup -> if (address.isNotBlank() || point != null) {
            ChatRequest.Pickup(address.trim(), point, note.trim())
        } else null
        ChatRequestKind.Money -> requestAmountMinor(amount)?.let { ChatRequest.Money(it, currency, note.trim()) }
    }

    TogetherModal(
        kind.title,
        if (kind == ChatRequestKind.Pickup) Res.drawable.tab_map else Res.drawable.tab_profile,
        onDismiss = close,
        dismissEnabled = !sending,
        headerAction = {
            HeaderActionButton(
                Modifier, HeaderGlyph.Confirm, "отправить запрос", dark = colors.surface.luminance() < .5f,
                enabled = request != null && !sending && !locating, prominent = true,
            ) {
                if (request != null && !sending && !locating) {
                    sending = true
                    error = null
                    scope.launch {
                        try {
                            if (send(request)) close() else error = "не удалось отправить запрос, попробуй ещё раз"
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = "не удалось отправить запрос, попробуй ещё раз"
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
                label = { Text("адрес или место встречи") }, singleLine = true,
                shape = ControlShape, colors = filledInputColors(),
            )
            if (point == null) {
                ModalButton(
                    if (locating) "ищем геопозицию…" else "моя геопозиция",
                    {
                        if (locate != null && !locating) {
                            locating = true
                            error = null
                            scope.launch {
                                try {
                                    point = locate()
                                    if (point == null) error = "геопозиция недоступна, можно ввести адрес"
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    error = "геопозиция недоступна, можно ввести адрес"
                                } finally {
                                    locating = false
                                }
                            }
                        }
                    },
                    Modifier.fillMaxWidth(), enabled = !sending && !locating, secondary = true,
                )
            } else {
                ModalButton("геопозиция добавлена · убрать", { point = null }, Modifier.fillMaxWidth(),
                    enabled = !sending, secondary = true)
            }
        } else {
            TextField(
                amount, { amount = it.take(12) }, Modifier.fillMaxWidth(), enabled = !sending,
                label = { Text("сумма") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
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
            label = { Text("комментарий") }, maxLines = 3, shape = ControlShape, colors = filledInputColors(),
        )
        if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
internal fun ChatRequestWidget(request: ChatRequest) {
    val colors = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    var routeFailed by remember(request) { mutableStateOf(false) }
    Column(
        Modifier.widthIn(max = 244.dp).fillMaxWidth().padding(7.dp)
            .background(colors.background, ControlShape).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(34.dp).background(colors.secondaryContainer, ControlShape), contentAlignment = Alignment.Center) {
                val icon = when (request) {
                    is ChatRequest.Pickup -> "↗"
                    is ChatRequest.Money -> request.currency.symbol
                }
                Text(icon,
                    color = colors.onSecondaryContainer, style = MaterialTheme.typography.titleLarge)
            }
            Text(request.kind.title, style = MaterialTheme.typography.titleMedium)
        }
        when (request) {
            is ChatRequest.Money -> Text(request.amountLabel, style = MaterialTheme.typography.headlineSmall)
            is ChatRequest.Pickup -> Text(request.address.ifBlank { "точка встречи на карте" })
        }
        if (request.note.isNotBlank()) Text(request.note, style = MaterialTheme.typography.bodyMedium)
        if (request is ChatRequest.Pickup) {
            ModalButton(
                "маршрут", {
                    val destination = request.destination.encodeURLQueryComponent()
                    routeFailed = runCatching {
                        uriHandler.openUri("https://www.google.com/maps/dir/?api=1&destination=$destination&travelmode=driving")
                    }.isFailure
                }, Modifier.fillMaxWidth(),
            )
            if (routeFailed) Text("не удалось открыть карты", color = colors.error, style = MaterialTheme.typography.labelMedium)
        }
    }
}
