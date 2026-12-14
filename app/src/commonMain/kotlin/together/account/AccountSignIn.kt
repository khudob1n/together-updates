@file:OptIn(kotlin.time.ExperimentalTime::class)

package together.account

import androidx.compose.foundation.interaction.MutableInteractionSource
import together.ui.TogetherDateModal
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import together.CardShape
import together.ControlShape
import together.HeaderActionButton
import together.HeaderGlyph
import together.ScreenBackHandler
import together.filledInputColors
import kotlin.time.Clock
import kotlin.time.Instant
import together.ui.keyboardDismissIcon

@Composable
internal fun AccountSignIn(
    account: Account,
    nativeTelegram: NativeTelegram?,
    dark: Boolean,
    onDemo: () -> Unit,
) {
    val registration = account.registration
    if (registration != null) {
        RegistrationScreen(account, registration, dark)
        return
    }

    var byPhone by remember { mutableStateOf(false) }
    if (byPhone) {
        PhoneSignIn(account, dark) { byPhone = false }
        return
    }

    val scope = rememberCoroutineScope()
    val browser = LocalUriHandler.current
    val incomingInvite by pendingInvitation.collectAsState()
    var signIn by remember { mutableStateOf<Job?>(null) }
    val demoHold = remember { mutableStateOf(false) }
    val enterDemo by rememberUpdatedState(onDemo)
    val colors = MaterialTheme.colorScheme

    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Text("together", style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.ExtraBold)
            Surface(shape = CardShape, color = colors.surface) {
                Column(
                    Modifier.fillMaxWidth().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Вход в аккаунт", Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
                    )
                    if (account.hasStoredSession) {
                        AuthStatus(account.message ?: "Проверяем вход…")
                        if (!account.busy && account.message != null) {
                            FilledTonalButton(onClick = { scope.launch { account.refresh() } }, shape = ControlShape) {
                                Text("Повторить")
                            }
                        }
                    } else {
                        Text(
                            if (incomingInvite != null) "Войди, чтобы принять приглашение."
                            else "Если ты здесь впервые, после входа откроется регистрация.",
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                        )
                        Button(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).pointerInput(account.busy) {
                                if (account.busy) return@pointerInput
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    demoHold.value = false
                                    val released = withTimeoutOrNull(5_000L) {
                                        waitForUpOrCancellation(PointerEventPass.Initial)
                                        true
                                    }
                                    if (released == null) {
                                        demoHold.value = true
                                        enterDemo()
                                    }
                                }
                            },
                            enabled = !account.busy,
                            shape = ControlShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF0876B8), contentColor = Color.White,
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            onClick = {
                                if (!demoHold.value) {
                                    signIn = scope.launch { account.signInWithTelegram(browser::openUri, nativeTelegram) }
                                }
                            },
                        ) {
                            TelegramIcon(Modifier.size(22.dp))
                            Spacer(Modifier.size(9.dp))
                            Text(
                                "Войти через Telegram", style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                            )
                        }
                        FilledTonalButton(
                            onClick = {
                                account.resetPhoneLogin()
                                byPhone = true
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            shape = ControlShape,
                            enabled = !account.busy,
                        ) {
                            Text(
                                "Войти по телефону", style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                            )
                        }
                        if (nativeTelegram != null && (!account.busy || account.waitingForTelegram)) {
                            TextButton(onClick = {
                                val previous = signIn
                                signIn = scope.launch {
                                    previous?.cancelAndJoin()
                                    account.signInWithTelegram(browser::openUri, null)
                                }
                            }) { Text("Telegram в браузере") }
                        }
                        (account.message ?: if (account.busy) "Подключаемся…" else null)?.let { AuthStatus(it) }
                        if (signIn?.isActive == true && account.busy) {
                            TextButton(onClick = { signIn?.cancel() }) { Text("Отмена") }
                        }
                    }
                }
            }
        }
    }
}

private enum class RegistrationGender(val value: String, val label: String) {
    Female("female", "Женский"),
    Male("male", "Мужской"),
    Other("other", "Другой"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RegistrationScreen(account: Account, registration: Registration, dark: Boolean) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    var name by remember(registration) { mutableStateOf(registration.suggestedName) }
    var gender by remember(registration) { mutableStateOf<RegistrationGender?>(null) }
    var birthDate by remember(registration) { mutableStateOf<Long?>(null) }
    var showDatePicker by remember(registration) { mutableStateOf(false) }
    val canRegister = !account.busy && name.isNotBlank() && gender != null && birthDate != null
    ScreenBackHandler(enabled = !showDatePicker) { account.cancelRegistration() }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            HeaderActionButton(Modifier.align(Alignment.CenterStart), HeaderGlyph.Back, "Назад к входу", dark,
                enabled = !account.busy, onClick = account::cancelRegistration)
            Text(
                "Регистрация",
                Modifier.align(Alignment.Center).padding(horizontal = 52.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center,
            )
            HeaderActionButton(Modifier.align(Alignment.CenterEnd), HeaderGlyph.Confirm, "Создать аккаунт", dark,
                enabled = canRegister) {
                val selected = gender ?: return@HeaderActionButton
                val date = birthDate ?: return@HeaderActionButton
                focus.clearFocus()
                scope.launch { account.register(name, selected.value, date.isoDate()) }
            }
        }
        Column(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(shape = CardShape, color = colors.surface) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    val nameInput = remember { MutableInteractionSource() }
                    TextField(
                        interactionSource = nameInput, trailingIcon = keyboardDismissIcon(nameInput),
                        value = name,
                        onValueChange = { name = it.take(100) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Имя") },
                        enabled = !account.busy,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                        shape = ControlShape,
                        colors = filledInputColors(),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Пол", style = MaterialTheme.typography.labelLarge)
                        FlowRow(
                            Modifier.selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RegistrationGender.entries.forEach { option ->
                                FilterChip(
                                    selected = gender == option,
                                    enabled = !account.busy,
                                    onClick = { gender = option },
                                    label = { Text(option.label) },
                                    shape = ControlShape,
                                    border = null,
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = colors.background,
                                        labelColor = colors.onSurfaceVariant,
                                        selectedContainerColor = colors.secondaryContainer,
                                        selectedLabelColor = colors.onSecondaryContainer,
                                    ),
                                )
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Дата рождения", style = MaterialTheme.typography.labelLarge)
                        FilledTonalButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !account.busy,
                            shape = ControlShape,
                            onClick = {
                                focus.clearFocus()
                                showDatePicker = true
                            },
                        ) {
                            Text(birthDate?.isoDate()?.split('-')?.asReversed()?.joinToString(".") ?: "Выбрать дату")
                        }
                    }
                }
            }
            (account.message ?: if (account.busy) "Создаём аккаунт…" else null)?.let { AuthStatus(it) }
        }
    }
    if (showDatePicker) {
        BirthDateDialog(birthDate, onDismiss = { showDatePicker = false }) {
            birthDate = it
            showDatePicker = false
        }
    }
}

private fun Long.isoDate() = Instant.fromEpochMilliseconds(this).toString().substringBefore('T')

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BirthDateDialog(value: Long?, onDismiss: () -> Unit, onSelect: (Long) -> Unit) {
    val now = remember { Clock.System.now().toEpochMilliseconds() }
    val dates = remember(now) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= now
        }
    }
    val state = rememberDatePickerState(
        initialSelectedDateMillis = value,
        yearRange = 1900..now.isoDate().take(4).toInt(),
        selectableDates = dates,
    )
    TogetherDateModal("Дата рождения", state, onDismiss, onSelect)
}

@Composable
internal fun AuthStatus(message: String) {
    Text(
        message,
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )
}
