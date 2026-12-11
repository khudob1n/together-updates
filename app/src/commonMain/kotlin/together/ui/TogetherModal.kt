@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package together.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import together.ControlShape
import together.HeaderActionButton
import together.HeaderGlyph

internal val ModalShape = SquircleShape(32.dp)

@Composable
internal fun TogetherModal(
    title: String,
    icon: DrawableResource,
    onDismiss: () -> Unit,
    destructive: Boolean = false,
    dismissEnabled: Boolean = true,
    bodyPadding: Dp = 22.dp,
    headerAction: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .5f
    val badgeInk = when {
        destructive -> colors.error
        dark -> lerp(colors.primary, colors.onPrimary, .38f)
        else -> colors.primary
    }
    val accentSurface = if (destructive) lerp(colors.surface, colors.error, .13f) else colors.secondaryContainer
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = dismissEnabled,
            dismissOnClickOutside = dismissEnabled,
            usePlatformDefaultWidth = false,
        ),
    ) {
        var entered by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { entered = true }
        val progress by animateFloatAsState(if (entered) 1f else 0f, tween(180), label = "Modal entrance")
        Surface(
            modifier = Modifier.safeDrawingPadding().imePadding()
                .padding(horizontal = 12.dp, vertical = 16.dp).widthIn(max = 420.dp).fillMaxWidth()
                .graphicsLayer {
                    alpha = progress
                    translationY = 10.dp.toPx() * (1f - progress)
                }
                .semantics { paneTitle = title },
            shape = ModalShape,
            color = colors.surface,
        ) {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.fillMaxWidth().background(
                        Brush.verticalGradient(listOf(lerp(colors.surface, accentSurface, .72f), colors.surface)),
                    ),
                ) {
                    HeaderActionButton(
                        Modifier.align(Alignment.TopStart).padding(10.dp),
                        HeaderGlyph.Back, "закрыть окно", dark, enabled = dismissEnabled, onClick = onDismiss,
                    )
                    if (headerAction != null) {
                        Box(Modifier.align(Alignment.TopEnd).padding(10.dp)) { headerAction() }
                    }
                    Column(
                        Modifier.fillMaxWidth().padding(start = 62.dp, end = 62.dp, top = 18.dp, bottom = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Box(
                            Modifier.size(46.dp).background(accentSurface, ControlShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(painterResource(icon), null, Modifier.size(27.dp), colorFilter = accentIconTint(badgeInk, vivid = true))
                        }
                        Text(
                            title, Modifier.semantics { heading() }, textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                }
                Column(
                    Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(horizontal = bodyPadding).padding(bottom = if (actions == null) 20.dp else 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = content,
                )
                if (actions != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        content = actions,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ModalDescription(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

@Composable
internal fun ModalButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    secondary: Boolean = false,
    destructive: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val (fill, ink) = when {
        destructive -> lerp(colors.surface, colors.error, .14f) to colors.error
        secondary -> colors.secondaryContainer to colors.onSecondaryContainer
        else -> colors.primary to colors.onPrimary
    }
    Button(
        onClick = onClick, modifier = modifier.heightIn(min = 46.dp), enabled = enabled, shape = ControlShape,
        colors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = ink),
    ) {
        Text(label, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun TogetherDateModal(
    title: String,
    icon: DrawableResource,
    state: DatePickerState,
    onDismiss: () -> Unit,
    onSelect: (Long) -> Unit,
) {
    TogetherModal(
        title, icon, onDismiss, bodyPadding = 0.dp,
        actions = {
            ModalButton("отмена", onDismiss, Modifier.weight(1f), secondary = true)
            ModalButton(
                "выбрать", { state.selectedDateMillis?.let(onSelect) }, Modifier.weight(1f),
                enabled = state.selectedDateMillis != null,
            )
        },
    ) {
        DatePicker(state = state, title = null, colors = DatePickerDefaults.colors(containerColor = Color.Transparent))
    }
}
