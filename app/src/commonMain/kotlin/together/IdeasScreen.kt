package together

import androidx.compose.ui.graphics.luminance
import together.resources.Res
import together.resources.tab_ideas
import together.ui.ModalButton
import together.ui.ModalDescription
import together.ui.TogetherModal
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import together.account.PairContentStore
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import together.ui.SquircleShape

@Composable
internal expect fun ScreenBackHandler(enabled: Boolean, onBack: () -> Unit)

@Composable
internal fun Ideas(
    shared: PairContentStore?,
    accountKey: String,
    openFolderId: Long?,
    onFolderChange: (Long?) -> Unit,
    creating: Boolean,
    onCreateDismiss: () -> Unit,
    topSpace: Dp,
    bottomSpace: Dp,
    border: BorderStroke,
) {
    val storage = rememberIdeaFolderStorage()
    var localFolders by remember(storage, accountKey) { mutableStateOf(storage.load(accountKey)) }
    var deleting by rememberSaveable(accountKey) { mutableStateOf(false) }
    val folders = shared?.data?.folders.orEmpty() + localFolders
    val pairId = shared?.data?.pairId
    val scope = rememberCoroutineScope()
    val folder = folders.firstOrNull { it.id == openFolderId }

    LaunchedEffect(openFolderId, folder?.id) {
        if (openFolderId != null && folder == null) onFolderChange(null)
    }

    fun save(updated: List<IdeaFolder>) {
        storage.save(accountKey, updated)
        localFolders = updated
    }

    ScreenBackHandler(enabled = folder != null && !creating && !deleting) { onFolderChange(null) }
    if (folder == null) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(126.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = topSpace, bottom = bottomSpace + 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (folders.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("Пока нет папок", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(folders, key = { it.id }) { item ->
                FolderCard(item, border, showOwnership = pairId != null) { onFolderChange(item.id) }
            }
        }
    } else {
        ListWithEntry(
            topSpace, bottomSpace, "Новая идея",
            add = { idea ->
                if (folder.id < 0 && shared != null && pairId != null) {
                    shared.edit(pairId, "idea.add", idea, -folder.id)
                } else {
                    save(localFolders.map { if (it.id == folder.id) it.copy(ideas = it.ideas + idea) else it })
                    true
                }
            },
        ) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(folder.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold)
                    TextButton(onClick = { deleting = true }) { Text("Удалить папку", color = MaterialTheme.colorScheme.error) }
                }
            }
            if (folder.ideas.isEmpty()) {
                item { Text("Пока нет идей", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(folder.ideas) { idea -> ProfileSection(null, outlined = true) { Text(idea) } }
        }
    }

    if (creating) {
        FolderNameDialog(onDismiss = onCreateDismiss, saving = shared?.saving == true) { name ->
            if (shared != null && pairId != null) {
                scope.launch { if (shared.edit(pairId, "folder.add", name)) onCreateDismiss() }
            } else {
                val id = (localFolders.maxOfOrNull { it.id } ?: 0) + 1
                save(localFolders + IdeaFolder(id, name, emptyList()))
                onCreateDismiss()
            }
        }
    }
    if (deleting && folder != null) {
        val saving = shared?.saving == true
        val dismiss = { deleting = false }
        TogetherModal(
            "Удалить папку?", Res.drawable.tab_ideas, dismiss, destructive = true, dismissEnabled = !saving,
            actions = {
                ModalButton("Отмена", dismiss, Modifier.weight(1f), enabled = !saving, secondary = true)
                ModalButton("Удалить", {
                    scope.launch {
                        if (folder.id < 0 && shared != null && pairId != null) {
                            if (!shared.edit(pairId, "folder.remove", id = -folder.id)) return@launch
                        } else save(localFolders.filterNot { it.id == folder.id })
                        onFolderChange(null)
                        dismiss()
                    }
                }, Modifier.weight(1f), enabled = !saving, destructive = true)
            },
        ) {
            ModalDescription("«${folder.name}» и все идеи внутри будут удалены.")
        }
    }
}

internal enum class HeaderGlyph { Back, Add, AddFolder, Confirm, Locate, SoundOn, SoundOff }

@Composable
internal fun HeaderActionButton(
    modifier: Modifier,
    glyph: HeaderGlyph,
    label: String,
    dark: Boolean,
    enabled: Boolean = true,
    prominent: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val filled = prominent && enabled
    val tint = when {
        filled -> colors.onPrimary
        dark -> lerp(colors.primary, colors.onPrimary, .38f)
        else -> colors.primary
    }
    val mirrorArrow = glyph == HeaderGlyph.Back && LocalLayoutDirection.current == LayoutDirection.Rtl
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(48.dp).semantics {
            contentDescription = label
            role = Role.Button
        },
        shape = SquircleShape(16.dp),
        color = if (filled) colors.primary else colors.secondaryContainer,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(24.dp)) {
                scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
                    scale(scaleX = if (mirrorArrow) -1f else 1f, scaleY = 1f, pivot = Offset(12f, 12f)) {
                        val icon = Path().apply {
                            when (glyph) {
                                HeaderGlyph.Back -> {
                                    moveTo(11f, 5f)
                                    lineTo(4f, 12f)
                                    lineTo(11f, 19f)
                                    moveTo(4f, 12f)
                                    lineTo(20f, 12f)
                                }
                                HeaderGlyph.Add -> {
                                    moveTo(12f, 5f)
                                    lineTo(12f, 19f)
                                    moveTo(5f, 12f)
                                    lineTo(19f, 12f)
                                }
                                HeaderGlyph.AddFolder -> {
                                    moveTo(4f, 5f)
                                    lineTo(9f, 5f)
                                    lineTo(12f, 8f)
                                    lineTo(20f, 8f)
                                    quadraticTo(22f, 8f, 22f, 10f)
                                    lineTo(22f, 18f)
                                    quadraticTo(22f, 20f, 20f, 20f)
                                    lineTo(4f, 20f)
                                    quadraticTo(2f, 20f, 2f, 18f)
                                    lineTo(2f, 7f)
                                    quadraticTo(2f, 5f, 4f, 5f)
                                    moveTo(12f, 11.5f)
                                    lineTo(12f, 16.5f)
                                    moveTo(9.5f, 14f)
                                    lineTo(14.5f, 14f)
                                }
                                HeaderGlyph.SoundOn, HeaderGlyph.SoundOff -> {
                                    moveTo(4f, 9f)
                                    lineTo(8f, 9f)
                                    lineTo(13f, 5f)
                                    lineTo(13f, 19f)
                                    lineTo(8f, 15f)
                                    lineTo(4f, 15f)
                                    close()
                                    if (glyph == HeaderGlyph.SoundOn) {
                                        moveTo(16f, 9f)
                                        quadraticTo(19f, 12f, 16f, 15f)
                                        moveTo(19f, 6f)
                                        quadraticTo(25f, 12f, 19f, 18f)
                                    } else {
                                        moveTo(16f, 10f)
                                        lineTo(20f, 14f)
                                        moveTo(20f, 10f)
                                        lineTo(16f, 14f)
                                    }
                                }
                                HeaderGlyph.Locate -> {
                                    addOval(Rect(5f, 5f, 19f, 19f))
                                    addOval(Rect(10f, 10f, 14f, 14f))
                                    moveTo(12f, 2f)
                                    lineTo(12f, 5f)
                                    moveTo(12f, 19f)
                                    lineTo(12f, 22f)
                                    moveTo(2f, 12f)
                                    lineTo(5f, 12f)
                                    moveTo(19f, 12f)
                                    lineTo(22f, 12f)
                                }
                                HeaderGlyph.Confirm -> {
                                    moveTo(5f, 12f)
                                    lineTo(10f, 17f)
                                    lineTo(19f, 7f)
                                }
                            }
                        }
                        drawPath(icon, if (enabled) tint else colors.onSurfaceVariant.copy(alpha = .45f),
                            style = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderNameDialog(onDismiss: () -> Unit, saving: Boolean, create: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    TogetherModal(
        "Новая папка", Res.drawable.tab_ideas, onDismiss, dismissEnabled = !saving,
        headerAction = {
            HeaderActionButton(
                Modifier, HeaderGlyph.Confirm, "Создать папку", dark,
                enabled = !saving && name.isNotBlank(), prominent = true,
            ) { create(name.trim()) }
        },
    ) {
        TextField(
            value = name,
            onValueChange = { name = it.take(64) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Название папки") },
            singleLine = true,
            shape = ControlShape,
            colors = filledInputColors(),
        )
    }
}

@Composable
private fun FolderCard(folder: IdeaFolder, border: BorderStroke, showOwnership: Boolean, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = open,
        shape = CardShape,
        border = border,
        color = colors.surface,
        modifier = Modifier.fillMaxWidth().heightIn(min = 132.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Surface(shape = SquircleShape(14.dp), color = colors.secondaryContainer) {
                Canvas(Modifier.padding(8.dp).size(24.dp)) {
                    val w = size.width
                    val h = size.height
                    val tab = Path().apply {
                        moveTo(w * .06f, h * .33f)
                        quadraticTo(w * .06f, h * .19f, w * .18f, h * .19f)
                        lineTo(w * .43f, h * .19f)
                        lineTo(w * .55f, h * .32f)
                        lineTo(w * .80f, h * .32f)
                        quadraticTo(w * .94f, h * .32f, w * .94f, h * .46f)
                        lineTo(w * .94f, h * .75f)
                        quadraticTo(w * .94f, h * .88f, w * .81f, h * .88f)
                        lineTo(w * .19f, h * .88f)
                        quadraticTo(w * .06f, h * .88f, w * .06f, h * .75f)
                        close()
                    }
                    drawPath(tab, Brush.verticalGradient(
                        listOf(lerp(colors.primary, colors.onPrimary, .38f), colors.primary),
                    ))
                }
            }
            Text(
                folder.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            val count = ideaCount(folder.ideas.size)
            val detail = when {
                !showOwnership -> count
                folder.id < 0 -> "Общая · $count"
                else -> "На устройстве · $count"
            }
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

private fun ideaCount(count: Int): String {
    val noun = when {
        count % 100 in 11..14 -> "идей"
        count % 10 == 1 -> "идея"
        count % 10 in 2..4 -> "идеи"
        else -> "идей"
    }
    return "$count $noun"
}
