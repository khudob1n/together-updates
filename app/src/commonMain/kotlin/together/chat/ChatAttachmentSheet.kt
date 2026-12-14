package together.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import together.ControlShape
import together.TogetherTabs
import together.ui.Symbol
import together.ui.TogetherSymbol
import together.screenEdgeFade
import together.ui.ModalShape
import together.ui.dismissKeyboardOnBackgroundTap

private const val GalleryPageSize = 72

private enum class AttachmentTab(val title: String, val symbol: TogetherSymbol) {
    Gallery("Галерея", TogetherSymbol.Gallery),
    Camera("Камера", TogetherSymbol.Camera),
    Files("Файл", TogetherSymbol.Document),
}

private data class AttachmentChoice(val id: String, val gallery: ChatGalleryItem? = null, val draft: ChatDraft? = null) {
    suspend fun load(media: ChatMedia): ChatDraft = draft ?: media.pickGalleryItem(requireNotNull(gallery))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatAttachmentSheet(
    media: ChatMedia,
    initialCaption: String,
    existingBytes: Int,
    close: () -> Unit,
    sendAttachments: (List<ChatDraft>, String) -> Unit,
    openRequest: ((ChatRequestKind) -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    val caption = remember { TextFieldState(initialText = initialCaption) }
    var tab by remember { mutableStateOf(AttachmentTab.Gallery) }
    var pendingTab by remember { mutableStateOf<AttachmentTab?>(null) }
    var allowed by remember { mutableStateOf<Boolean?>(null) }
    var items by remember { mutableStateOf(emptyList<ChatGalleryItem>()) }
    var nextOffset by remember { mutableIntStateOf(0) }
    var more by remember { mutableStateOf(true) }
    var galleryError by remember { mutableStateOf(false) }
    var choices by remember { mutableStateOf(emptyList<AttachmentChoice>()) }
    var sourceCount by remember { mutableIntStateOf(0) }
    var reviewing by remember { mutableStateOf(false) }
    var cameraOpen by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var viewer by remember { mutableStateOf<ChatDraft?>(null) }

    suspend fun loadNextPage() {
        try {
            val page = media.galleryPage(nextOffset, GalleryPageSize)
            items = (items + page).distinctBy(ChatGalleryItem::id)
            nextOffset += page.size
            more = page.size == GalleryPageSize
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            galleryError = true
        }
    }

    LaunchedEffect(media) {
        try {
            allowed = media.openGallery()
            if (allowed == true) loadNextPage()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            allowed = false
        }
    }

    fun runPicker(action: suspend () -> Unit) {
        if (picking) return
        picking = true
        error = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = (failure as? ChatMediaFailure)?.message ?: "Не удалось открыть вложение"
            } finally {
                picking = false
            }
        }
    }

    fun addChoice(draft: ChatDraft) {
        val knownBytes = existingBytes + choices.sumOf { it.draft?.attachment?.size ?: 0 }
        if (knownBytes + draft.attachment.size > ChatDraftBytesLimit) {
            throw ChatMediaFailure("Общий размер вложений в черновике превышает 60 МБ")
        }
        choices = choices + AttachmentChoice("picked-${sourceCount++}", draft = draft)
        reviewing = true
    }

    fun pickSource(source: ChatMediaSource) = runPicker {
        media.pick(source)?.let(::addChoice)
    }

    fun openTab(option: AttachmentTab) {
        pendingTab = null
        if (option == AttachmentTab.Camera) {
            cameraOpen = true
        } else {
            tab = option
            if (option == AttachmentTab.Files) pickSource(ChatMediaSource.Documents)
        }
    }

    fun toggle(item: ChatGalleryItem) {
        val existing = choices.firstOrNull { it.gallery?.id == item.id }
        choices = if (existing == null) choices + AttachmentChoice("gallery-${item.id}", gallery = item)
            else choices - existing
        error = null
    }

    fun preview(choice: AttachmentChoice) = runPicker {
        val draft = choice.load(media)
        if (draft.attachment.isVisualMedia) viewer = draft else media.preview(draft)
    }

    fun sendSelection() = runPicker {
        val text = caption.text.toString()
        val drafts = mutableListOf<ChatDraft>()
        var bytes = existingBytes
        for (choice in choices) {
            val draft = choice.load(media)
            bytes += draft.attachment.size
            if (bytes > ChatDraftBytesLimit) throw ChatMediaFailure("Общий размер вложений в черновике превышает 60 МБ")
            drafts.add(draft)
        }
        if (drafts.isNotEmpty()) sendAttachments(drafts, text)
    }

    if (cameraOpen || pendingTab == AttachmentTab.Camera) {
        ChatAttachmentCameraScreen(
            media = media,
            visible = cameraOpen,
            close = { cameraOpen = false },
            captured = { draft ->
                cameraOpen = false
                try {
                    addChoice(draft)
                } catch (failure: ChatMediaFailure) {
                    error = failure.message
                }
            },
        )
    }
    if (cameraOpen) return

    val colors = MaterialTheme.colorScheme
    val headerHeight = 60.dp
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = ModalShape,
        containerColor = colors.background,
        scrimColor = colors.scrim.copy(alpha = .46f),
        dragHandle = null,
    ) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(.5f).dismissKeyboardOnBackgroundTap()) {
            val showReview = reviewing && choices.isNotEmpty()
            var footerHeight by remember { mutableIntStateOf(0) }
            val footerInset = with(LocalDensity.current) { footerHeight.toDp() }
            if (showReview) {
                Column(Modifier.matchParentSize().padding(bottom = footerInset)) {
                    Spacer(Modifier.height(headerHeight))
                    val pageState = rememberPagerState(pageCount = { choices.size })
                    HorizontalPager(
                        state = pageState,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                        pageSpacing = 8.dp,
                    ) { index ->
                        val choice = choices.getOrNull(index) ?: return@HorizontalPager
                        val draft = choice.draft
                        if (draft != null) {
                            DraftAttachmentThumbnail(media, draft, Modifier.fillMaxSize(), !picking) { preview(choice) }
                        } else choice.gallery?.let { item ->
                            GalleryTile(media, item, Modifier.fillMaxSize(), enabled = !picking) { preview(choice) }
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 12.dp)) {
                        if (choices.size > 1) {
                            Text("${pageState.currentPage + 1} / ${choices.size}", Modifier.align(Alignment.Center),
                                style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(
                            onClick = {
                                choices.getOrNull(pageState.currentPage)?.let { choices = choices - it }
                                if (choices.isEmpty()) reviewing = false
                                error = null
                            },
                            enabled = !picking,
                            modifier = Modifier.align(Alignment.CenterEnd),
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) { Text("Убрать") }
                    }
                }
            } else {
                Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
                    when (tab) {
                        AttachmentTab.Gallery -> when {
                            allowed == null || (allowed == true && items.isEmpty() && more && !galleryError) -> {
                                CircularProgressIndicator(Modifier.padding(top = headerHeight, bottom = footerInset).size(24.dp), strokeWidth = 2.dp)
                            }
                            items.isEmpty() -> {
                                Column(
                                    Modifier.padding(top = headerHeight, bottom = footerInset).padding(horizontal = 24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        if (allowed == true && !galleryError) "Нет доступных фото и видео"
                                        else "Выберите фото или видео из галереи",
                                        textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    FilledTonalButton(
                                        onClick = { pickSource(ChatMediaSource.Library) }, enabled = !picking,
                                        shape = ControlShape, modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text("Открыть галерею") }
                                }
                            }
                            else -> LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = 10.dp, top = headerHeight + 4.dp, end = 10.dp, bottom = footerInset + 6.dp,
                                ),
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                items(items, key = { it.id }) { item ->
                                    val order = choices.indexOfFirst { it.gallery?.id == item.id } + 1
                                    GalleryTile(media, item, Modifier.fillMaxWidth().aspectRatio(1f), !picking, order) {
                                        toggle(item)
                                    }
                                }
                                if (more && !galleryError) item(span = { GridItemSpan(maxLineSpan) }) {
                                    LaunchedEffect(nextOffset) { loadNextPage() }
                                    Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                                    }
                                }
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    TextButton(onClick = { pickSource(ChatMediaSource.Library) }, enabled = !picking) {
                                        Text("Открыть системную галерею")
                                    }
                                }
                            }
                        }
                        AttachmentTab.Camera -> Unit
                        AttachmentTab.Files -> FilledTonalButton(
                            { pickSource(ChatMediaSource.Documents) }, enabled = !picking,
                            modifier = Modifier.padding(top = headerHeight, bottom = footerInset),
                            shape = ControlShape,
                        ) { Text("Выбрать файл") }
                    }
                }
            }
            Box(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().height(headerHeight)
                    .background(screenEdgeFade(colors.background)).padding(horizontal = 8.dp),
            ) {
                ChatBackButton(
                    back = {
                        if (showReview) {
                            reviewing = false
                            error = null
                        } else close()
                    },
                    modifier = Modifier.align(Alignment.CenterStart),
                    enabled = !picking,
                )
                if (showReview) {
                    Text("Предпросмотр", Modifier.align(Alignment.Center).semantics { heading() },
                        style = MaterialTheme.typography.titleMedium)
                } else if (openRequest != null && choices.isEmpty()) {
                    Row(
                        Modifier.align(Alignment.CenterEnd).padding(start = 50.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (kind in ChatRequestKind.entries) {
                            FilledTonalButton(
                                onClick = { openRequest(kind) }, enabled = !picking, shape = ControlShape,
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                modifier = Modifier.heightIn(min = 48.dp).weight(1f),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = colors.surface, contentColor = colors.onSurface,
                                ),
                            ) {
                                Symbol(kind.symbol, Modifier.size(24.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(kind.title, maxLines = 2, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                } else {
                    Box(
                        Modifier.align(Alignment.TopCenter).padding(top = 9.dp).size(30.dp, 4.dp)
                            .background(colors.onSurfaceVariant.copy(alpha = .34f), CircleShape),
                    )
                }
                if (choices.isNotEmpty()) {
                    Text(
                        choices.size.toString(),
                        Modifier.align(Alignment.CenterEnd).background(colors.secondaryContainer, ControlShape)
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .semantics { contentDescription = "Выбрано: ${choices.size}" },
                        color = colors.onSecondaryContainer,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(screenEdgeFade(colors.background, fromBottom = true))
                    .onSizeChanged { footerHeight = it.height }.padding(bottom = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (picking) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let {
                    Surface(shape = ControlShape, color = MaterialTheme.colorScheme.surface) {
                        Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = MaterialTheme.colorScheme.error)
                    }
                }
                if (choices.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        ComposerInput(caption, "Подпись", Modifier.weight(1f), enabled = !picking)
                        ComposerButton(ChatGlyph.Send, "Отправить вложения", !picking, primary = true, onClick = ::sendSelection)
                    }
                }
                TogetherTabs(
                    AttachmentTab.entries, pendingTab ?: tab, AttachmentTab::title, AttachmentTab::symbol,
                    onSelect = { option ->
                        reviewing = false
                        error = null
                        if (pendingTab == null && option == tab) openTab(option)
                        else pendingTab = option
                    },
                    modifier = Modifier.widthIn(max = 304.dp),
                    enabled = !picking,
                    selectDuringDrag = false,
                    onSelectionSettled = { option ->
                        if (option == pendingTab) openTab(option)
                    },
                )
            }
        }
    }
    viewer?.let { draft ->
        ChatVisualViewer(draft, null, media, close = { viewer = null }, openFile = {
            viewer = null
            runPicker { media.preview(draft) }
        })
    }
}

@Composable
internal fun ChatBackButton(
    back: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = composerAccent(),
) {
    IconButton(onClick = back, enabled = enabled, modifier = modifier.semantics { contentDescription = "Назад" }) {
        Canvas(Modifier.size(20.dp)) {
            val stroke = 2.dp.toPx()
            val center = Offset(size.width * .26f, size.height * .5f)
            drawLine(tint, center, Offset(size.width * .82f, center.y), stroke, StrokeCap.Round)
            drawLine(tint, center, Offset(size.width * .53f, size.height * .23f), stroke, StrokeCap.Round)
            drawLine(tint, center, Offset(size.width * .53f, size.height * .77f), stroke, StrokeCap.Round)
        }
    }
}

@Composable
private fun GalleryTile(
    media: ChatMedia,
    item: ChatGalleryItem,
    modifier: Modifier,
    enabled: Boolean,
    selectedOrder: Int? = null,
    pick: () -> Unit,
) {
    val thumbnail by produceState<ImageBitmap?>(null, media, item.id) {
        value = loadThumbnail { media.galleryThumbnail(item) }
    }
    val description = if (selectedOrder == null) "Открыть предпросмотр"
        else if (item.video) "Выбрать видео" else "Выбрать фото"
    AttachmentThumbnail(modifier, thumbnail, item.video, description, enabled, selectedOrder, pick)
}

@Composable
internal fun DraftAttachmentThumbnail(media: ChatMedia, draft: ChatDraft, modifier: Modifier, enabled: Boolean, open: () -> Unit) {
    val thumbnail by produceState<ImageBitmap?>(null, media, draft) {
        if (draft.attachment.isVisualMedia) value = loadThumbnail { media.inspectAttachment(draft).frame }
    }
    AttachmentThumbnail(modifier, thumbnail, draft.attachment.kind == ChatMediaKind.Video,
        draft.attachment.name, enabled, onClick = open)
}

@Composable
private fun AttachmentThumbnail(
    modifier: Modifier,
    frame: ImageBitmap?,
    video: Boolean,
    description: String,
    enabled: Boolean,
    selectedOrder: Int? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = composerAccent()
    Box(
        modifier.clip(ControlShape).background(colors.secondaryContainer)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                if (selectedOrder != null) stateDescription = if (selectedOrder > 0) "Выбрано, номер $selectedOrder" else "Не выбрано"
            },
        contentAlignment = Alignment.Center,
    ) {
        if (frame == null) {
            Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                ChatIcon(if (video) ChatGlyph.Video else if (selectedOrder == null) ChatGlyph.File else ChatGlyph.Gallery, null, accent)
                if (selectedOrder == null && description != "Открыть предпросмотр") {
                    Text(description, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                }
            }
        } else {
            Image(frame, null, Modifier.matchParentSize(),
                contentScale = if (selectedOrder == null) ContentScale.Fit else ContentScale.Crop)
            if (video) ChatIcon(ChatGlyph.Play, null, Color.White)
        }
        if (selectedOrder != null && selectedOrder > 0) {
            Surface(Modifier.align(Alignment.TopEnd).padding(5.dp).size(28.dp),
                shape = CircleShape, color = colors.primary, contentColor = colors.onPrimary) {
                Box(contentAlignment = Alignment.Center) {
                    Text(selectedOrder.toString(), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

private suspend fun loadThumbnail(load: suspend () -> ImageBitmap?): ImageBitmap? = try {
    load()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
