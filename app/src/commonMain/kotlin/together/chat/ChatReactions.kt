package together.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import together.ControlShape
import together.ui.SquircleShape

@Composable
internal fun ChatReactionPicker(
    mine: Boolean,
    current: String?,
    dismiss: () -> Unit,
    react: (String?) -> Unit,
    actions: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    val position = remember(mine, gap) { ReactionPickerPosition(mine, gap) }
    Popup(position, onDismissRequest = dismiss, properties = PopupProperties(focusable = true)) {
        var entered by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { entered = true }
        val progress by animateFloatAsState(if (entered) 1f else 0f, tween(150), label = "Reaction picker")
        Surface(
            modifier = Modifier.graphicsLayer {
                alpha = progress
                scaleX = .92f + .08f * progress
                scaleY = scaleX
            },
            shape = SquircleShape(23.dp),
            color = colors.surface,
            shadowElevation = 6.dp,
        ) {
            Column(Modifier.width(IntrinsicSize.Max)) {
                Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    chatReactions.forEach { (emoji, name) ->
                        val selected = emoji == current
                        Box(
                            Modifier.size(44.dp).clip(ControlShape)
                                .then(if (selected) Modifier.background(colors.secondaryContainer) else Modifier)
                                .selectable(selected = selected, role = Role.Button, onClick = {
                                    react(emoji.takeUnless { selected })
                                })
                                .semantics { contentDescription = if (selected) "убрать реакцию $name" else "реакция $name" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(emoji, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.headlineSmall)
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 10.dp), color = colors.outline.copy(alpha = .16f))
                Column(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), content = actions)
            }
        }
    }
}

@Composable
internal fun ChatMessageMenuAction(label: String, onClick: () -> Unit, destructive: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp)) {
        Text(label, Modifier.fillMaxWidth(), color = if (destructive) colors.error else colors.onSurface,
            style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun ChatReactionPills(
    reactions: List<ChatReaction>,
    modifier: Modifier,
    react: (String?) -> Unit,
    overlay: Boolean = false,
    compact: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val accent = composerAccent()
    val minSize = if (compact) Dp.Unspecified else LocalMinimumInteractiveComponentSize.current
    val pillPadding = if (compact) Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        else Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
    val emojiStyle = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides minSize) {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            reactions.forEach { reaction ->
                val name = chatReactions[reaction.emoji] ?: reaction.emoji
                Surface(
                    onClick = { react(reaction.emoji.takeUnless { reaction.mine }) },
                    modifier = Modifier.semantics {
                        contentDescription = "$name, ${reaction.count}"
                        if (reaction.mine) stateDescription = "твоя реакция"
                    },
                    shape = SquircleShape(13.dp),
                    color = when {
                        overlay && reaction.mine -> lerp(colors.secondaryContainer, colors.primary, .22f)
                        overlay -> lerp(colors.surface, colors.primary, .10f)
                        reaction.mine -> colors.secondaryContainer
                        else -> colors.surface
                    },
                ) {
                    Row(
                        pillPadding.clearAndSetSemantics {},
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(reaction.emoji, style = emojiStyle)
                        if (reaction.count > 1) {
                            Text(reaction.count.toString(), color = if (reaction.mine) accent else colors.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

private class ReactionPickerPosition(private val mine: Boolean, private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val alignRight = mine == (layoutDirection == LayoutDirection.Ltr)
        val horizontal = if (alignRight) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val above = anchorBounds.top - gap - popupContentSize.height
        val vertical = if (above >= gap) above else anchorBounds.bottom + gap
        return IntOffset(
            horizontal.coerceIn(gap, (windowSize.width - popupContentSize.width - gap).coerceAtLeast(gap)),
            vertical.coerceIn(gap, (windowSize.height - popupContentSize.height - gap).coerceAtLeast(gap)),
        )
    }
}
