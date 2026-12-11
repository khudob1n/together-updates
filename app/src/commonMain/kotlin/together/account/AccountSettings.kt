@file:OptIn(kotlin.time.ExperimentalTime::class)

package together.account

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import together.ProfileSection
import kotlin.time.Clock

@Composable
internal fun AccountSettings(account: Account) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val incomingInvite by pendingInvitation.collectAsState()
    var inviteToConfirm by remember { mutableStateOf<String?>(null) }
    var inviteInput by remember { mutableStateOf("") }
    var confirmLeave by remember { mutableStateOf(false) }
    val enabled = !account.busy
    val invitation = account.invitation
    val codeExpiresAt = invitation?.codeExpiresAt
    val codeRequester = remember { BringIntoViewRequester() }
    var visibleCode by remember(invitation) {
        mutableStateOf(invitation?.code?.takeIf { codeExpiresAt != null && codeExpiresAt > Clock.System.now() })
    }

    LaunchedEffect(account) { account.refresh() }
    LaunchedEffect(invitation) {
        if (visibleCode != null) codeRequester.bringIntoView()
        if (codeExpiresAt != null) {
            delay(codeExpiresAt - Clock.System.now())
            visibleCode = null
        }
    }
    LaunchedEffect(incomingInvite, account.signedInEmail) {
        if (account.signedInEmail != null) inviteToConfirm = incomingInvite
    }

    ProfileSection("пара") {
        if (account.pair != null) {
            val partner = account.pair?.get("partner") as? JsonObject
            Text(partner?.text("name")?.let { "в паре с $it" } ?: "пара подключена")
            OutlinedButton(enabled = enabled, onClick = { confirmLeave = true }) { Text("выйти из пары") }
        } else {
            visibleCode?.let { code ->
                Text(
                    code,
                    modifier = Modifier.bringIntoViewRequester(codeRequester),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text("одноразовый код действует 10 минут")
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(code)) }) {
                    Text("скопировать код")
                }
            }
            if (invitation != null) {
                if (invitation.code != null && visibleCode == null) {
                    Text("срок действия кода истёк")
                }
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(invitation.url)) }) {
                    Text("скопировать ссылку для пульта")
                }
            }
            OutlinedTextField(
                value = inviteInput,
                onValueChange = { inviteInput = it.take(512) },
                label = { Text("6 цифр или ссылка") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
            )
            Button(
                enabled = enabled && invitationValue(inviteInput) != null,
                onClick = { inviteToConfirm = inviteInput },
            ) { Text("принять приглашение") }
        }
        (account.message ?: if (account.busy) "подключаемся…" else null)?.let {
            Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }

    ProfileSection("аккаунт") {
        account.signedInEmail?.let {
            Text(if (it.endsWith("@telegram.together.invalid")) "вход через Telegram" else it)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = enabled, onClick = { scope.launch { account.refresh() } }) { Text("обновить данные") }
            TextButton(enabled = enabled, onClick = { scope.launch { account.signOut() } }) { Text("выйти") }
        }
    }

    inviteToConfirm?.let { invite ->
        val dismiss = {
            inviteToConfirm = null
            if (incomingInvite == invite) pendingInvitation.value = null
        }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("принять приглашение?") },
            text = { Text("вы и отправитель свяжете свои аккаунты в пару.") },
            confirmButton = {
                TextButton(enabled = enabled, onClick = {
                    dismiss()
                    scope.launch {
                        if (account.accept(invite)) inviteInput = ""
                    }
                }) { Text("создать пару") }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text("отмена") } },
        )
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("выйти из пары?") },
            text = { Text("пара будет завершена для обоих участников.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    scope.launch { account.leavePair() }
                }) { Text("выйти") }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("отмена") } },
        )
    }
}

@Composable
internal fun AccountSignIn(
    account: Account,
    openTelegram: (suspend (String) -> String?)?,
    onDemo: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val browser = LocalUriHandler.current
    val incomingInvite by pendingInvitation.collectAsState()
    var signIn by remember { mutableStateOf<Job?>(null) }
    val demoHold = remember { mutableStateOf(false) }
    val enterDemo by rememberUpdatedState(onDemo)

    LaunchedEffect(account) {
        if (account.hasStoredSession) account.refresh()
    }

    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("together", style = MaterialTheme.typography.displaySmall)
            if (account.hasStoredSession) {
                val status = account.message ?: "Проверяем вход…"
                Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (!account.busy && account.message != null) {
                    OutlinedButton(onClick = { scope.launch { account.refresh() } }) {
                        Text("повторить")
                    }
                }
            } else {
                Text(
                    if (incomingInvite != null) "Войдите, чтобы принять приглашение."
                    else "Войдите, чтобы открыть Together."
                )
                Button(
                    modifier = Modifier.pointerInput(account.busy) {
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
                    onClick = {
                        if (!demoHold.value) {
                            signIn = scope.launch { account.signInWithTelegram(browser::openUri, openTelegram) }
                        }
                    },
                ) { Text("войти через Telegram") }
                if (openTelegram != null && !account.busy) {
                    TextButton(onClick = {
                        signIn = scope.launch { account.signInWithTelegram(browser::openUri, null) }
                    }) { Text("войти в браузере") }
                }
                if (signIn?.isActive == true && account.busy) {
                    TextButton(onClick = { signIn?.cancel() }) { Text("отмена") }
                }
                (account.message ?: if (account.busy) "подключаемся…" else null)?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
        }
    }
}
