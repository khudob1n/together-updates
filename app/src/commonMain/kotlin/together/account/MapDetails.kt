package together.account

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import together.Appearance
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import together.chat.formatChatTime
import together.ui.*
import kotlin.math.roundToInt

@Composable
internal fun ChargeBadge(percent: Int, stale: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val ink = when {
        stale -> colors.onSurfaceVariant
        percent <= 20 -> colors.error
        else -> colors.onPrimaryContainer
    }
    Row(Modifier.clearAndSetSemantics { contentDescription = "Заряд $percent%" },
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(19.dp, 11.dp)) {
            val u = size.width / 19f
            drawRoundRect(ink, Offset(u, u), Size(14.5f*u, 9*u), CornerRadius(2.5f*u), style = Stroke(1.5f*u))
            drawRoundRect(ink, Offset(17*u, 3.5f*u), Size(1.8f*u, 4*u), CornerRadius(u))
            if (percent > 0) drawRoundRect(ink, Offset(2.7f*u, 2.7f*u),
                Size(11.1f*u*percent/100, 5.6f*u), CornerRadius(1.2f*u))
        }
        Text("$percent%", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
            maxLines = 1, color = ink)
    }
}

@Composable
private fun Metric(label: String, modifier: Modifier, content: @Composable () -> Unit) {
    Column(modifier.padding(vertical = 13.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.heightIn(min = 22.dp), contentAlignment = Alignment.Center) { content() }
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun PartnerInfoSheet(
    point: PartnerMapPoint, viewport: MapViewport, distance: String?, photo: ImageBitmap?,
    appearance: Appearance, openChat: () -> Unit,
) {
    val details = point.details
    val colors = MaterialTheme.colorScheme
    TogetherSheet("На карте", onDismiss = viewport::closePartnerInfo) {
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            ProfilePortrait(point.name, photo, !appearance.pink)
            Column(Modifier.weight(1f)) {
                Text(point.name, style = MaterialTheme.typography.titleLarge, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(details.activity ?: "На карте", style = MaterialTheme.typography.titleSmall,
                    color = colors.onPrimaryContainer)
            }
            Text(formatChatTime(point.capturedAt), style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant, modifier = Modifier.clearAndSetSemantics {
                    contentDescription = "Обновлено в ${formatChatTime(point.capturedAt)}"
                })
        }
        if (distance != null || details.batteryPercent != null || point.accuracy != null) {
            Row(Modifier.fillMaxWidth().background(colors.surfaceVariant, SquircleShape(20.dp)),
                verticalAlignment = Alignment.CenterVertically) {
                if (distance != null) Metric("По прямой", Modifier.weight(1f)) {
                    Text(distance, style = MaterialTheme.typography.titleMedium)
                }
                details.batteryPercent?.let { level ->
                    Metric("Заряд", Modifier.weight(1f)) { ChargeBadge(level, details.stale) }
                }
                point.accuracy?.let {
                    Metric("Точность", Modifier.weight(1f)) {
                        Text("± ${it.roundToInt()} м", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
        if (!details.stale) {
            ModalButton(if (viewport.followingPartner) "Освободить карту" else "Следовать за меткой", {
                viewport.toggleFollow(point)
                viewport.closePartnerInfo()
            }, Modifier.fillMaxWidth())
        }
        ModalButton("Открыть чат", { viewport.closePartnerInfo(); openChat() }, Modifier.fillMaxWidth(), secondary = true)
    }
}

@Composable
internal fun MapHomeSettings(store: MapPartnerStore, pairId: String, close: () -> Unit, choose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val home = store.data.home
    val busy = store.savingSettings
    var deleting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    TogetherSheet(if (deleting) "Удалить дом?" else "Мой дом", onDismiss = close,
        onBack = { if (deleting) deleting = false else close() }, dismissEnabled = !busy) {
        if (error) Text("Не удалось удалить дом. Проверь подключение.", color = MaterialTheme.colorScheme.error)
        if (deleting) {
            ModalDescription("Сохранённая точка и время дома исчезнут. Доступ к геопозиции останется прежним.")
            ModalButton("Удалить", {
                scope.launch {
                    if (store.saveHome(pairId, null)) close() else error = true
                }
            }, Modifier.fillMaxWidth(), enabled = !busy, destructive = true)
            ModalButton("Отмена", { deleting = false; error = false }, Modifier.fillMaxWidth(), enabled = !busy, secondary = true)
        } else {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, SquircleShape(22.dp))
                .padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                MapPlaceArt(true, Modifier.size(56.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val own = store.data.ownDetails
                    Text(when {
                        home == null -> "Где твой дом?"
                        own?.atHome == true -> own.activity.orEmpty()
                        else -> "Дом сохранён"
                    }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Радиус 150 м", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            ModalDescription("Точка хранится в твоих настройках. Когда ты делишься геопозицией, партнёр видит, сколько времени ты дома.")
            ModalButton(if (home == null) "Выбрать дом на карте" else "Изменить точку дома", choose,
                Modifier.fillMaxWidth(), enabled = !busy)
            if (home != null) {
                TextButton(onClick = { deleting = true }, enabled = !busy) {
                    Text("Удалить дом", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
