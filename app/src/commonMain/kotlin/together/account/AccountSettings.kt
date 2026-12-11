@file:OptIn(kotlin.time.ExperimentalTime::class)

package together.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.TextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import together.ProfileSection
import together.CardShape
import together.ControlShape
import together.filledInputColors
import kotlin.time.Clock

@Composable
internal fun PairSettings(account: Account) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val colors = MaterialTheme.colorScheme
    val incomingInvite by pendingInvitation.collectAsState()
    var inviteToConfirm by remember { mutableStateOf<String?>(null) }
    var inviteInput by remember { mutableStateOf("") }
    var confirmLeave by remember { mutableStateOf(false) }
    val enabled = !account.busy
    val invitation = account.invitation
    val codeExpiresAt = invitation?.codeExpiresAt
    var visibleCode by remember(invitation) {
        mutableStateOf(invitation?.code?.takeIf { codeExpiresAt != null && codeExpiresAt > Clock.System.now() })
    }

    LaunchedEffect(invitation) {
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
            Text(
                partner?.text("name")?.takeIf(String::isNotBlank)?.let { "в паре с $it" } ?: "пара подключена",
                style = MaterialTheme.typography.titleSmall,
            )
            TextButton(
                enabled = enabled,
                shape = ControlShape,
                colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                onClick = { confirmLeave = true },
            ) { Text("выйти из пары") }
        } else {
            val code = visibleCode
            if (code == null) {
                if (invitation?.code != null) Text("срок действия кода истёк", color = colors.onSurfaceVariant)
                FilledTonalButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabled,
                    shape = ControlShape,
                    onClick = { scope.launch { account.invite() } },
                ) {
                    Text("создать код пары")
                }
            } else {
                Text(code, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("одноразовый код действует 10 минут", color = colors.onSurfaceVariant)
                FilledTonalButton(
                    modifier = Modifier.fillMaxWidth(),
                    shape = ControlShape,
                    onClick = { clipboard.setText(AnnotatedString(code)) },
                ) {
                    Text("скопировать код")
                }
            }
            if (invitation != null) {
                TextButton(shape = ControlShape, onClick = { clipboard.setText(AnnotatedString(invitation.url)) }) {
                    Text("скопировать ссылку для пульта")
                }
            }
            TextField(
                value = inviteInput,
                onValueChange = { inviteInput = it.take(512) },
                label = { Text("6 цифр или ссылка") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
                shape = ControlShape,
                colors = filledInputColors(),
            )
            Button(
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled && invitationValue(inviteInput) != null,
                shape = ControlShape,
                onClick = { inviteToConfirm = inviteInput },
            ) { Text("принять приглашение") }
        }
        (account.message ?: if (account.busy) "подключаемся…" else null)?.let {
            Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }

    inviteToConfirm?.let { invite ->
        val dismiss = {
            inviteToConfirm = null
            if (incomingInvite == invite) pendingInvitation.value = null
        }
        AlertDialog(
            onDismissRequest = dismiss,
            shape = CardShape,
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
            shape = CardShape,
            title = { Text("выйти из пары?") },
            text = { Text("пара будет завершена для обоих участников.") },
            confirmButton = {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                    onClick = {
                        confirmLeave = false
                        scope.launch { account.leavePair() }
                    },
                ) { Text("выйти") }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("отмена") } },
        )
    }
}

@Composable
internal fun AccountSettings(account: Account) {
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    ProfileSection("аккаунт") {
        account.signedInEmail?.let {
            Text(
                if (it.endsWith("@telegram.together.invalid")) "вход через Telegram" else it,
                color = colors.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(
                enabled = !account.busy,
                shape = ControlShape,
                onClick = { scope.launch { account.refresh() } },
            ) { Text("обновить данные") }
            TextButton(
                enabled = !account.busy,
                shape = ControlShape,
                colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                onClick = { scope.launch { account.signOut() } },
            ) { Text("выйти") }
        }
    }
}
