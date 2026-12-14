package together.account

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import together.CardShape
import together.ControlShape
import together.HeaderActionButton
import together.HeaderGlyph
import together.ScreenBackHandler
import together.filledInputColors
import together.ui.keyboardDismissIcon

private val phoneInput = Regex("""\+?[0-9()\-\s]*""")

private fun internationalNumber(input: String): String? {
    val digits = input.filter { it in '0'..'9' }
    return when {
        digits.length == 11 && digits.startsWith('8') && !input.trimStart().startsWith('+') -> "+7" + digits.drop(1)
        digits.startsWith('7') && digits.length != 11 -> null
        digits.length in 8..15 && !digits.startsWith('0') -> "+$digits"
        else -> null
    }
}

@Composable
internal fun PhoneSignIn(account: Account, dark: Boolean, onClose: () -> Unit) {
    val challenge = account.phoneChallenge
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    var phone by remember { mutableStateOf(challenge?.phone.orEmpty()) }
    var code by remember(challenge) { mutableStateOf("") }
    var elapsed by remember(challenge) { mutableIntStateOf(0) }
    LaunchedEffect(challenge) {
        if (challenge == null) return@LaunchedEffect
        while (elapsed < challenge.expiresIn) {
            elapsed = challenge.started.elapsedNow().inWholeSeconds.toInt()
            delay(1_000)
        }
    }
    val number = internationalNumber(phone)
    val expired = challenge != null && elapsed >= challenge.expiresIn
    val enabled = !account.busy && !expired && if (challenge == null) number != null else code.length == 4
    fun back() {
        if (account.busy) return
        focus.clearFocus()
        account.resetPhoneLogin()
        if (challenge == null) onClose()
    }
    fun submit() {
        focus.clearFocus()
        if (!enabled) return
        scope.launch {
            if (challenge == null) account.requestCall(requireNotNull(number))
            else account.verifyCall(code)
        }
    }
    ScreenBackHandler(enabled = true, onBack = ::back)

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            HeaderActionButton(Modifier.align(Alignment.CenterStart), HeaderGlyph.Back,
                if (challenge == null) "Назад к входу" else "Изменить номер", dark,
                enabled = !account.busy, onClick = ::back)
            Text(
                if (challenge == null) "Телефон" else "Код звонка",
                Modifier.align(Alignment.Center).padding(horizontal = 52.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center,
            )
            HeaderActionButton(Modifier.align(Alignment.CenterEnd), HeaderGlyph.Confirm,
                if (challenge == null) "Получить звонок" else "Подтвердить код", dark,
                enabled = enabled, prominent = true, onClick = ::submit)
        }
        Column(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(shape = CardShape, color = colors.surface) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(
                        if (challenge == null) "Введи номер с кодом страны и нажми галочку. uCaller позвонит на этот номер. Отвечать не нужно."
                        else "Звоним на ${challenge.phone}. Введи последние 4 цифры номера, с которого поступил звонок.",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    if (challenge == null) {
                        val numberInput = remember { MutableInteractionSource() }
                        TextField(
                            interactionSource = numberInput, trailingIcon = keyboardDismissIcon(numberInput),
                            value = phone,
                            onValueChange = { value ->
                                if (value.length <= 32 && value.matches(phoneInput)) {
                                    phone = value
                                    account.clearPhoneError()
                                }
                            },
                            label = { Text("Номер телефона") },
                            placeholder = { Text("+7 900 123-45-67") },
                            enabled = !account.busy, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submit() }),
                            modifier = Modifier.fillMaxWidth(), shape = ControlShape, colors = filledInputColors(),
                        )
                        Text(
                            "Для доступа к профилю, созданному через Telegram, снова выбери Telegram.",
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                        )
                    } else {
                        val codeInput = remember { MutableInteractionSource() }
                        TextField(
                            interactionSource = codeInput, trailingIcon = keyboardDismissIcon(codeInput),
                            value = code,
                            onValueChange = { value ->
                                if (value.length <= 4 && value.all { it in '0'..'9' }) {
                                    code = value
                                    account.clearPhoneError()
                                }
                            },
                            label = { Text("Последние 4 цифры") },
                            enabled = !account.busy && !expired, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submit() }),
                            modifier = Modifier.fillMaxWidth(), shape = ControlShape, colors = filledInputColors(),
                        )
                        if (expired) AuthStatus("Время ввода кода истекло. Запроси новый звонок.")
                        val wait = challenge.resendAfter - elapsed
                        TextButton(
                            modifier = Modifier.fillMaxWidth(), enabled = !account.busy && wait <= 0,
                            onClick = {
                                focus.clearFocus()
                                scope.launch { account.requestCall(challenge.phone) }
                            },
                        ) {
                            Text(if (wait > 0) "Повторный звонок через $wait с" else "Позвонить ещё раз")
                        }
                    }
                }
            }
            if (account.busy) AuthStatus("Подожди немного…")
            else account.message?.let { AuthStatus(it) }
        }
    }
}
