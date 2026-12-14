@file:OptIn(kotlin.time.ExperimentalTime::class)

package together.account

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import together.Appearance
import together.ControlShape
import together.HeaderActionButton
import together.HeaderGlyph
import together.filledInputColors
import together.ui.ModalButton
import together.ui.ModalDescription
import together.ui.TogetherAlert
import together.ui.TogetherSheet
import together.ui.SquircleShape
import kotlin.time.Clock
import together.ui.keyboardDismissIcon

@Composable
private fun Feedback(text: String?, error: Boolean = false) {
    if (text == null) return
    val colors = MaterialTheme.colorScheme
    Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium, color = if (error) colors.error else colors.onSurfaceVariant)
}

@Composable
internal fun NameEditor(
    name: String, dark: Boolean, account: Account, demoMode: Boolean,
    onDemoName: (String) -> Unit, onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var draft by remember { mutableStateOf(TextFieldValue(name, selection = TextRange(name.length))) }
    var error by remember { mutableStateOf<String?>(null) }
    val trimmed = draft.text.trim()
    val invalid = trimmed.isEmpty() || trimmed.length > 100
    val saving = !demoMode && account.busy
    val canSave = !saving && !invalid && trimmed != name
    val save: () -> Unit = {
        if (canSave) {
            if (demoMode) {
                onDemoName(trimmed)
                onDismiss()
            } else scope.launch {
                error = null
                account.saveName(trimmed)
                error = account.message
                if (error == null) onDismiss()
            }
        }
    }
    TogetherSheet(
        "Изменить имя", onDismiss, dismissEnabled = !saving,
        headerAction = {
            HeaderActionButton(Modifier, HeaderGlyph.Confirm, "Сохранить имя", dark,
                enabled = canSave, prominent = true, onClick = save)
        },
    ) {
        val nameInput = remember { MutableInteractionSource() }
        TextField(
            interactionSource = nameInput, trailingIcon = keyboardDismissIcon(nameInput),
            value = draft, onValueChange = { draft = it; error = null },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            singleLine = true, enabled = !saving, label = { Text("Ваше имя") },
            isError = invalid || error != null,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
            colors = filledInputColors(), shape = ControlShape,
        )
        when {
            saving -> Feedback("Сохраняем имя…")
            invalid -> Feedback(if (trimmed.isEmpty()) "Введите имя" else "Максимум 100 символов", error = true)
            error != null -> Feedback(error, error = true)
            demoMode -> Feedback("Имя сохранится до выхода из демо.")
            else -> Feedback("Это имя увидит ваш партнёр.")
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

@Composable
internal fun ExitConfirmation(account: Account, leavePair: Boolean, onDismiss: () -> Unit, onSuccess: () -> Unit) {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    val enabled = !account.busy
    TogetherAlert(
        if (leavePair) "Выйти из пары?" else "Выйти из аккаунта?",
        onDismiss, dismissEnabled = enabled,
        actions = {
            ModalButton("Отмена", onDismiss, Modifier.weight(1f), enabled = enabled, secondary = true)
            ModalButton(if (enabled) "Выйти" else "Выходим…", {
                scope.launch {
                    error = null
                    if (leavePair) account.leavePair() else account.signOut()
                    error = account.message
                    if (error == null) onSuccess()
                }
            }, Modifier.weight(1f), enabled = enabled, destructive = true)
        },
    ) {
        ModalDescription(
            if (leavePair) "Вы оба потеряете доступ к общему чату, задачам и идеям."
            else if (account.signedInEmail?.endsWith("@phone.together.invalid") == true)
                "Данные сохранятся. Для повторного входа понадобится доступ к тому же номеру телефона."
            else "Данные сохранятся. Для повторного входа на этом устройстве понадобится Telegram."
        )
        Feedback(error, error = true)
    }
}

@Composable
internal fun PairSettings(
    account: Account, appearance: Appearance, demoMode: Boolean,
    name: String, photo: ImageBitmap?, status: String?, incoming: String?,
    openChat: () -> Unit, onDismiss: () -> Unit,
) {
    val paired = demoMode || account.pair != null
    var leaving by remember { mutableStateOf(false) }
    val originalPair = remember { account.pair?.text("id") }
    if (account.pair?.text("id") != originalPair) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    when {
        paired && incoming != null -> {
            val cancel = {
                pendingInvitation.compareAndSet(incoming, null)
                onDismiss()
            }
            TogetherAlert("Приглашение", cancel, actions = {
                ModalButton("Понятно", cancel, Modifier.fillMaxWidth())
            }) {
                ModalDescription("Вы уже в паре. Принять новое приглашение сейчас нельзя.")
            }
        }
        !paired -> ConnectPartner(account, incoming, onDismiss)
        leaving -> ExitConfirmation(account, leavePair = true, onDismiss = { leaving = false }, onSuccess = onDismiss)
        else -> TogetherSheet("Моя пара", onDismiss) {
            ProfilePortrait(name, photo, !appearance.pink)
            Text(name, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
            if (status != null) ModalDescription(status)
            Spacer(Modifier.height(4.dp))
            ModalButton("Открыть чат", openChat, Modifier.fillMaxWidth())
            if (!demoMode) {
                TextButton(onClick = { leaving = true }, enabled = !account.busy, shape = ControlShape) {
                    Text("Выйти из пары", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun ConnectPartner(account: Account, incoming: String?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val enabled = !account.busy
    var input by remember { mutableStateOf("") }
    var showMine by remember { mutableStateOf(false) }
    var confirm by remember(incoming) { mutableStateOf(incoming) }
    var error by remember { mutableStateOf<String?>(null) }
    val invite = confirm
    if (invite != null) {
        val back = {
            error = null
            confirm = null
            if (incoming != null) {
                pendingInvitation.compareAndSet(incoming, null)
                onDismiss()
            }
        }
        TogetherAlert(
            "Принять приглашение?", back, dismissEnabled = enabled,
            actions = {
                ModalButton("Отмена", back, Modifier.weight(1f), enabled = enabled, secondary = true)
                ModalButton("Принять", {
                    scope.launch {
                        error = null
                        if (account.accept(invite)) {
                            if (incoming != null) pendingInvitation.compareAndSet(incoming, null)
                            onDismiss()
                        } else error = account.message
                    }
                }, Modifier.weight(1f), enabled = enabled)
            },
        ) {
            ModalDescription("У вас с отправителем появятся общий чат, задачи и идеи.")
            if (!enabled) Feedback("Подключаем…")
            Feedback(error, error = true)
        }
        return
    }

    val invitation = account.invitation
    var now by remember(invitation) { mutableStateOf(Clock.System.now()) }
    LaunchedEffect(invitation) {
        if (invitation == null) return@LaunchedEffect
        while (invitation.codeExpiresAt?.let { it > now } == true) {
            delay(1_000)
            now = Clock.System.now()
        }
        invitation.linkExpiresAt?.let {
            delay(it - now)
            now = Clock.System.now()
        }
    }
    val remaining = invitation?.codeExpiresAt?.minus(now)?.inWholeSeconds ?: 0
    val code = invitation?.code?.takeIf { remaining > 0 }
    val link = invitation?.url?.takeIf { invitation.linkExpiresAt?.let { it > now } != false }
    val valid = invitationValue(input) != null
    val back = {
        if (showMine) {
            showMine = false
            error = null
        } else onDismiss()
    }
    val create: () -> Unit = {
        scope.launch {
            error = null
            account.invite()
            error = account.message
            if (error == null) showMine = true
        }
    }
    TogetherSheet(
        if (showMine) "Мой код" else "Моя пара", onDismiss, dismissEnabled = enabled, onBack = back,
        headerInset = 88.dp,
        headerAction = {
            if (!showMine && (code != null || link != null)) {
                FilledTonalButton(
                    onClick = { showMine = true }, modifier = Modifier.heightIn(min = 48.dp),
                    shape = ControlShape, contentPadding = PaddingValues(horizontal = 10.dp),
                ) { Text("Мой код", fontWeight = FontWeight.Bold) }
            } else if (code == null) {
                Button(
                    onClick = create, enabled = enabled,
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Создать код пары" },
                    shape = ControlShape, contentPadding = PaddingValues(horizontal = 12.dp),
                ) {
                    val ink = LocalContentColor.current
                    Canvas(Modifier.size(16.dp)) {
                        drawLine(ink, Offset(0f, center.y), Offset(size.width, center.y), 2.dp.toPx(), StrokeCap.Round)
                        drawLine(ink, Offset(center.x, 0f), Offset(center.x, size.height), 2.dp.toPx(), StrokeCap.Round)
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Код", fontWeight = FontWeight.Bold)
                }
            }
        },
    ) {
        if (showMine) {
            InvitationDetails(code, link, remaining)
        } else {
            val invitationInput = remember { MutableInteractionSource() }
            TextField(
                interactionSource = invitationInput, trailingIcon = keyboardDismissIcon(invitationInput),
                value = input, onValueChange = { input = it.take(512); error = null },
                singleLine = true, label = { Text("Код или ссылка от партнёра") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (valid && enabled) confirm = input }),
                modifier = Modifier.fillMaxWidth(), enabled = enabled, shape = ControlShape, colors = filledInputColors(),
            )
            if (input.trim().length >= 6 && !valid) Feedback("Проверьте код или ссылку", error = true)
            ModalButton("Продолжить", { confirm = input }, Modifier.fillMaxWidth(), enabled = enabled && valid)
            if (input.isBlank() && invitation == null && enabled && error == null) {
                Feedback("Попросите у партнёра 6 цифр или отправьте свой код.")
            }
        }
        if (!enabled) Feedback("Создаём приглашение…")
        Feedback(error, error = true)
    }
}

@Composable
private fun InvitationDetails(code: String?, link: String?, remaining: Long) {
    val clipboard = LocalClipboardManager.current
    val colors = MaterialTheme.colorScheme
    var copied by remember(code, link) { mutableStateOf<String?>(null) }
    LaunchedEffect(copied) {
        if (copied != null) {
            delay(2_000)
            copied = null
        }
    }
    if (code != null) {
        Surface(shape = SquircleShape(22.dp), color = colors.primaryContainer, modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(code, fontWeight = FontWeight.ExtraBold, fontSize = 32.sp, lineHeight = 40.sp,
                    letterSpacing = 4.sp, color = colors.onPrimaryContainer)
                Text(
                    "Осталось ${remaining / 60} мин ${remaining % 60} с",
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                )
            }
        }
        ModalButton(if (copied == code) "Код скопирован" else "Скопировать код", {
            clipboard.setText(AnnotatedString(code))
            copied = code
        }, Modifier.fillMaxWidth())
    } else {
        ModalDescription(if (link == null) "Приглашение истекло. Создайте новый код."
            else "Код истёк. Ссылка действует до создания нового кода.")
    }
    if (link != null) {
        ModalButton(if (copied == link) "Ссылка скопирована" else "Скопировать ссылку", {
            clipboard.setText(AnnotatedString(link))
            copied = link
        }, Modifier.fillMaxWidth(), secondary = code != null)
    }
}
