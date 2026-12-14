package together

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.lazy.LazyColumn
import together.ui.EmptyState
import together.ui.Symbol
import together.ui.TogetherSymbol
import together.ui.ModalButton
import together.ui.ModalDescription
import together.ui.TogetherAlert
import together.ui.TogetherSheet
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import together.ui.keyboardDismissIcon

@Composable
internal expect fun ScreenBackHandler(enabled: Boolean, onBack: () -> Unit)

@Composable
internal fun Ideas(
    shared: PairContentStore?,
    accountKey: String,
    openFolderId: Long?,
    onFolderChange: (IdeaFolder?) -> Unit,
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
                    EmptyState(TogetherSymbol.Bulb, "Здесь будут ваши идеи", "Создайте первую папку кнопкой вверху справа")
                }
            }
            items(folders, key = { it.id }) { item ->
                FolderCard(item, border, showOwnership = pairId != null) { onFolderChange(item) }
            }
        }
    } else {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = topSpace, bottom = bottomSpace + 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (folder.ideas.isEmpty()) {
                item { EmptyState(TogetherSymbol.Bulb, "Пока нет идей", "Нажмите «+», чтобы записать первую") }
            }
            items(folder.ideas) { idea -> ProfileSection(null, outlined = true) { Text(idea) } }
            item {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TextButton(onClick = { deleting = true }) {
                        Text("Удалить папку", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    if (creating && folder != null) {
        IdeaEntryDialog(idea = true, onDismiss = onCreateDismiss, saving = shared?.saving == true) { idea ->
            if (folder.id < 0 && shared != null && pairId != null) {
                scope.launch { if (shared.edit(pairId, "idea.add", idea, -folder.id)) onCreateDismiss() }
            } else {
                save(localFolders.map { if (it.id == folder.id) it.copy(ideas = it.ideas + idea) else it })
                onCreateDismiss()
            }
        }
    } else if (creating && openFolderId == null) {
        IdeaEntryDialog(idea = false, onDismiss = onCreateDismiss, saving = shared?.saving == true) { name ->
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
        TogetherAlert(
            "Удалить папку?", dismiss, dismissEnabled = !saving,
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

@Composable
private fun IdeaEntryDialog(idea: Boolean, onDismiss: () -> Unit, saving: Boolean, create: (String) -> Unit) {
    var name by rememberSaveable(idea) { mutableStateOf("") }
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    TogetherSheet(
        if (idea) "Новая идея" else "Новая папка", onDismiss, dismissEnabled = !saving,
        headerAction = {
            HeaderActionButton(
                Modifier, HeaderGlyph.Confirm, if (idea) "Добавить идею" else "Создать папку", dark,
                enabled = !saving && name.isNotBlank(), prominent = true,
            ) { create(name.trim()) }
        },
    ) {
        val nameInput = remember { MutableInteractionSource() }
        TextField(
            interactionSource = nameInput, trailingIcon = keyboardDismissIcon(nameInput),
            value = name,
            onValueChange = { name = it.take(if (idea) 500 else 64) },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = if (idea) "Идея" else "Название папки" },
            label = { Text(if (idea) "Идея" else "Название папки") },
            singleLine = !idea, maxLines = if (idea) 6 else 1,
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
            Symbol(TogetherSymbol.Folder, Modifier.size(48.dp))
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
