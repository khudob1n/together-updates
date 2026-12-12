package together.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import together.ControlShape
import together.ui.ModalShape

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatAttachmentCameraScreen(
    media: ChatMedia,
    visible: Boolean,
    close: () -> Unit,
    captured: (ChatDraft) -> Unit,
) {
    val camera = remember(media) { media.attachmentCamera() }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    var front by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(false) }
    var shutterHeld by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var seconds by remember { mutableIntStateOf(0) }

    suspend fun openPhotoCamera() {
        ready = false
        try {
            camera.open(video = false, front = front)
            ready = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = (failure as? ChatMediaFailure)?.message ?: "Не удалось открыть камеру"
        }
    }

    DisposableEffect(camera) { onDispose { camera.close() } }
    LaunchedEffect(camera, front) {
        error = null
        openPhotoCamera()
    }

    if (!visible) return

    LaunchedEffect(recording) {
        seconds = 0
        while (recording) {
            delay(1_000)
            seconds += 1
        }
    }

    fun takePhoto() {
        if (!ready || saving) return
        saving = true
        error = null
        scope.launch {
            try {
                captured(camera.takePhoto())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = (failure as? ChatMediaFailure)?.message ?: "Не удалось сохранить фото"
            } finally {
                saving = false
            }
        }
    }

    fun startVideo(held: Boolean) {
        if (!ready || saving) return
        saving = true
        shutterHeld = held
        error = null
        scope.launch {
            var started = false
            var delivered = false
            try {
                camera.open(video = true, front = front)
                if (held && !shutterHeld) return@launch
                val draft = camera.recordVideo {
                    if (held && !shutterHeld) {
                        camera.stopVideo()
                    } else {
                        started = true
                        recording = true
                    }
                }
                if (started) {
                    captured(draft)
                    delivered = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = (failure as? ChatMediaFailure)?.message ?: "Не удалось записать видео"
            } finally {
                shutterHeld = false
                recording = false
                if (!delivered && isActive) openPhotoCamera()
                saving = false
            }
        }
    }

    fun stopVideo() {
        camera.stopVideo()
        recording = false
    }

    val tapShutter by rememberUpdatedState(::takePhoto)
    val holdShutter by rememberUpdatedState { startVideo(held = true) }
    val releaseShutter by rememberUpdatedState {
        if (shutterHeld) {
            shutterHeld = false
            if (recording) stopVideo()
        }
    }

    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = sheet,
        sheetMaxWidth = Dp.Unspecified,
        containerColor = colors.background,
        shape = ModalShape,
        scrimColor = colors.scrim.copy(alpha = .46f),
        dragHandle = null,
    ) {
        Box(
            Modifier.fillMaxSize().visibleCameraSheetArea(sheet),
            contentAlignment = Alignment.Center,
        ) {
            camera.Preview(Modifier.matchParentSize())
            Box(Modifier.matchParentSize().background(CameraControlsShade))
            if ((!ready || saving) && !recording && error == null) {
                CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 2.dp)
            }
            Column(
                Modifier.matchParentSize().safeDrawingPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val expanded = sheet.currentValue == SheetValue.Expanded
                Box(
                    Modifier.width(72.dp).height(22.dp)
                        .clickable(role = Role.Button) {
                            scope.launch {
                                if (expanded && sheet.hasPartiallyExpandedState) sheet.partialExpand() else sheet.expand()
                            }
                        }
                        .semantics { contentDescription = if (expanded) "Свернуть камеру" else "Развернуть камеру" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(34.dp, 4.dp).background(Color.White.copy(alpha = .7f), CircleShape))
                }
                Box(Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 12.dp)) {
                    ChatBackButton(
                        close,
                        Modifier.align(Alignment.CenterStart).size(44.dp),
                        tint = Color.White,
                    )
                    if (media.videoNoteCameras.canSwitch) Box(Modifier.align(Alignment.CenterEnd)) {
                        VideoCameraButton(VideoCameraGlyph.Switch, "Переключить камеру", ready && !saving, flat = true) {
                            ready = false
                            front = !front
                        }
                    }
                }
                error?.let {
                    Surface(shape = ControlShape, color = colors.surface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Text(it, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), color = colors.error)
                    }
                }
                if (recording) {
                    Surface(shape = CircleShape, color = colors.error, contentColor = colors.onError,
                        modifier = Modifier.padding(top = 6.dp)) {
                        Text(noteTime(seconds * 1_000L), Modifier.padding(horizontal = 12.dp, vertical = 5.dp))
                    }
                }
                Spacer(Modifier.weight(1f))
                Surface(
                    modifier = Modifier.padding(top = 4.dp, bottom = 16.dp).size(70.dp)
                        .semantics {
                            role = Role.Button
                            contentDescription = "Затвор камеры"
                            if (recording && !shutterHeld) {
                                onClick("Остановить запись") {
                                    stopVideo()
                                    true
                                }
                            } else if (ready && !saving) {
                                onClick("Снять фото") {
                                    takePhoto()
                                    true
                                }
                                onLongClick("Начать запись без удержания") {
                                    startVideo(held = false)
                                    true
                                }
                            } else {
                                disabled()
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { tapShutter() },
                                onLongPress = { holdShutter() },
                                onPress = {
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        releaseShutter()
                                    }
                                },
                            )
                        },
                    shape = CircleShape,
                    color = if (recording) colors.error else if (ready && !saving) colors.primary else colors.secondaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (recording) {
                            Box(Modifier.size(26.dp).background(colors.onError, ControlShape))
                        } else if (ready && !saving) {
                            Box(Modifier.size(45.dp).background(colors.onPrimary, CircleShape))
                        }
                    }
                }
            }
        }
    }
}

// Measure the viewfinder at the visible height and reserve the full height for the sheet anchors.
@OptIn(ExperimentalMaterial3Api::class)
private fun Modifier.visibleCameraSheetArea(sheet: SheetState): Modifier = layout { measurable, constraints ->
    if (!constraints.hasBoundedHeight) {
        val content = measurable.measure(constraints)
        layout(content.width, content.height) { content.placeRelative(0, 0) }
    } else {
        val height = constraints.maxHeight
        val offset = try {
            sheet.requireOffset().takeIf { it.isFinite() }?.roundToInt() ?: height / 2
        } catch (_: IllegalStateException) {
            height / 2
        }
        val visibleHeight = (height - offset).coerceIn(0, height)
        val content = measurable.measure(constraints.copy(minHeight = visibleHeight, maxHeight = visibleHeight))
        layout(content.width, height) { content.placeRelative(0, 0) }
    }
}

private val CameraControlsShade = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = .65f),
    .2f to Color.Transparent,
    .72f to Color.Transparent,
    1f to Color.Black.copy(alpha = .78f),
)
