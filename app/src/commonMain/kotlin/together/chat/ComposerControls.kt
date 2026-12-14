package together.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import together.ControlShape
import together.ui.KeyboardDismissButton

private const val MessageLengthLimit = 500
private val LimitMessageLength = InputTransformation {
    if (length > MessageLengthLimit) {
        val split = MessageLengthLimit
        val text = asCharSequence()
        val end = if (text[split - 1].isHighSurrogate() && text[split].isLowSurrogate()) split - 1 else split
        replace(end, length, "")
    }
}

@Composable
internal fun composerAccent(): Color {
    return MaterialTheme.colorScheme.onPrimaryContainer
}

@Composable
internal fun ComposerInput(state: TextFieldState, placeholder: String, modifier: Modifier, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val accent = composerAccent()
    val style = MaterialTheme.typography.bodyLarge
    var focused by remember { mutableStateOf(false) }

    BasicTextField(
        state = state,
        enabled = enabled,
        modifier = modifier.onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = placeholder },
        textStyle = style.copy(color = colors.onSurface),
        cursorBrush = SolidColor(accent),
        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 1, maxHeightInLines = 5),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        inputTransformation = LimitMessageLength,
        decorator = { inner ->
            Row(
                Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                    .background(if (focused) colors.secondaryContainer else colors.surface, ControlShape),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.weight(1f).padding(start = 13.dp, end = if (focused) 0.dp else 13.dp, top = 11.dp, bottom = 11.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (state.text.isEmpty()) {
                        Text(placeholder, Modifier.clearAndSetSemantics {}, style = style, color = colors.outline)
                    }
                    inner()
                }
                if (focused) KeyboardDismissButton()
            }
        },
    )
}

@Composable
internal fun ComposerButton(
    glyph: ChatGlyph,
    description: String,
    enabled: Boolean,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = composerAccent()
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp).semantics {
            role = Role.Button
            contentDescription = description
        },
        shape = ControlShape,
        color = if (primary && enabled) colors.primary else colors.secondaryContainer,
        contentColor = when {
            !enabled -> colors.onSurface.copy(alpha = .38f)
            primary -> colors.onPrimary
            else -> accent
        },
    ) {
        Box(contentAlignment = Alignment.Center) {
            ChatIcon(glyph, null)
        }
    }
}
