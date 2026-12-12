package together.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import together.CardShape
import together.HeaderActionButton
import together.HeaderGlyph
import together.MapDefaults
import together.ScreenBackHandler
import together.account.MapPointSelection
import together.account.RouteCoordinate
import together.screenEdgeFade

internal class PickupPointPicker(val initial: PickupPoint?, val complete: (PickupPoint?) -> Unit)

@Composable
internal fun PickupPointPickerScreen(
    picker: PickupPointPicker,
    dark: Boolean,
    map: @Composable (Modifier, MapPointSelection) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val locate = rememberPickupLocation()
    val scope = rememberCoroutineScope()
    var locating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var selection by remember(picker) {
        mutableStateOf(MapPointSelection(
            picker.initial?.let { RouteCoordinate(it.latitude, it.longitude) }
                ?: RouteCoordinate(MapDefaults.latitude, MapDefaults.longitude),
        ))
    }

    ScreenBackHandler(enabled = true) { picker.complete(null) }
    Box(Modifier.fillMaxSize().background(colors.background).semantics { paneTitle = "Точка встречи" }) {
        map(Modifier.matchParentSize(), selection)
        // The pin's tip marks the camera center. The map receives touches through the pin.
        Canvas(Modifier.align(Alignment.Center).offset(y = (-19).dp).size(38.dp)) {
            scale(size.width / 38f, size.height / 38f, pivot = Offset.Zero) {
                val pin = Path().apply {
                    moveTo(19f, 38f)
                    cubicTo(14f, 31f, 5f, 23f, 5f, 16f)
                    cubicTo(5f, 8f, 11f, 2f, 19f, 2f)
                    cubicTo(27f, 2f, 33f, 8f, 33f, 16f)
                    cubicTo(33f, 23f, 24f, 31f, 19f, 38f)
                    close()
                }
                drawPath(pin, colors.primary)
                drawPath(pin, colors.surface, style = Stroke(width = 2f, join = StrokeJoin.Round))
                drawCircle(colors.onPrimary, 4f, Offset(19f, 16f))
            }
        }
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().background(screenEdgeFade(colors.background))
                .statusBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp).height(48.dp),
        ) {
            HeaderActionButton(Modifier.align(Alignment.CenterStart), HeaderGlyph.Back, "Назад", dark) {
                picker.complete(null)
            }
            Text(
                "Точка встречи", Modifier.align(Alignment.Center).padding(horizontal = 52.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
            )
            HeaderActionButton(
                Modifier.align(Alignment.CenterEnd), HeaderGlyph.Confirm, "Подтвердить точку", dark,
                enabled = !locating, prominent = true,
            ) {
                val center = selection.center
                picker.complete(PickupPoint(center.latitude, center.longitude))
            }
        }
        Surface(
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp).widthIn(max = 420.dp).fillMaxWidth(),
            shape = CardShape, color = colors.surface,
        ) {
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (error) "Не удалось определить геопозицию. Можно выбрать точку вручную."
                    else "Нажмите на карту или передвиньте её, чтобы выбрать точку встречи.",
                    style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                )
                TextButton(enabled = !locating, onClick = {
                    locating = true
                    error = false
                    scope.launch {
                        try {
                            val position = locate()
                            if (position == null) error = true
                            else selection = MapPointSelection(RouteCoordinate(position.latitude, position.longitude))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = true
                        } finally {
                            locating = false
                        }
                    }
                }) {
                    Text(if (locating) "Ищем геопозицию…" else "Моя геопозиция")
                }
            }
        }
    }
}
