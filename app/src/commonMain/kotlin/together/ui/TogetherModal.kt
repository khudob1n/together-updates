@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package together.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import together.ControlShape
import together.HeaderActionButton
import together.HeaderGlyph

internal val ModalShape = SquircleShape(32.dp)

/** Editing and choosing happen in a sheet. The header stays above scrolling fields. */
@Composable
internal fun TogetherSheet(
    title: String,
    onDismiss: () -> Unit,
    dismissEnabled: Boolean = true,
    onBack: () -> Unit = onDismiss,
    bodyPadding: Dp = 18.dp,
    headerInset: Dp = 56.dp,
    headerAction: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val canDismiss by rememberUpdatedState(dismissEnabled)
    val state = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || canDismiss },
    )
    ModalBottomSheet(
        onDismissRequest = { if (canDismiss) onDismiss() },
        sheetState = state,
        sheetMaxWidth = 520.dp,
        shape = ModalShape,
        containerColor = colors.surface,
        scrimColor = colors.scrim.copy(alpha = .42f),
        dragHandle = null,
    ) {
        Column(
            Modifier.fillMaxWidth().dismissKeyboardOnBackgroundTap().semantics { paneTitle = title },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.padding(top = 8.dp).size(36.dp, 4.dp)
                .background(colors.outline.copy(alpha = .32f), SquircleShape(2.dp)))
            Box(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 14.dp)
                    .heightIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                HeaderActionButton(
                    Modifier.align(Alignment.CenterStart), HeaderGlyph.Back, "Назад",
                    colors.surface.luminance() < .5f, enabled = dismissEnabled, onClick = onBack,
                )
                Text(
                    title, Modifier.padding(horizontal = headerInset).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
                )
                if (headerAction != null) {
                    Box(Modifier.align(Alignment.CenterEnd)) { headerAction() }
                }
            }
            Column(
                Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = bodyPadding).padding(bottom = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
    }
}

/** A decision has a title and explicit actions. Cancel is the only visible dismissal. */
@Composable
internal fun TogetherAlert(
    title: String,
    onDismiss: () -> Unit,
    dismissEnabled: Boolean = true,
    actions: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = { if (dismissEnabled) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = dismissEnabled,
            dismissOnClickOutside = dismissEnabled,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            modifier = Modifier.safeDrawingPadding().imePadding().padding(horizontal = 22.dp, vertical = 16.dp)
                .widthIn(max = 364.dp).fillMaxWidth().semantics { paneTitle = title },
            shape = ModalShape,
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(
                    Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(top = 8.dp, bottom = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        title, Modifier.padding(horizontal = 4.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
                    )
                    content()
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    content = actions,
                )
            }
        }
    }
}

@Composable
internal fun ModalDescription(text: String) {
    Text(text, Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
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
        destructive -> colors.error to colors.onError
        secondary -> lerp(colors.surface, colors.onSurface, .075f) to colors.onSurface
        else -> colors.primary to colors.onPrimary
    }
    Button(
        onClick = onClick, modifier = modifier.heightIn(min = 48.dp), enabled = enabled, shape = ControlShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = fill, contentColor = ink,
            disabledContainerColor = lerp(colors.surface, colors.onSurface, .09f),
            disabledContentColor = lerp(colors.surface, colors.onSurface, .62f),
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(label, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun TogetherDateModal(
    title: String,
    state: DatePickerState,
    onDismiss: () -> Unit,
    onSelect: (Long) -> Unit,
) {
    TogetherSheet(
        title, onDismiss, bodyPadding = 0.dp,
        headerAction = {
            HeaderActionButton(
                Modifier, HeaderGlyph.Confirm, "Выбрать дату", MaterialTheme.colorScheme.surface.luminance() < .5f,
                enabled = state.selectedDateMillis != null, prominent = true,
            ) { state.selectedDateMillis?.let(onSelect) }
        },
    ) {
        DatePicker(state = state, title = null, colors = DatePickerDefaults.colors(containerColor = Color.Transparent))
    }
}
