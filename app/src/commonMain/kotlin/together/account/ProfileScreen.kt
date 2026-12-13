package together.account

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import together.Appearance
import together.CardShape
import together.ControlShape
import together.ui.SquircleShape

private enum class Panel { Name, Pair, Exit }

@Composable
internal fun ProfileScreen(
    account: Account,
    name: String,
    photo: ImageBitmap?,
    partner: ChatPartner?,
    partnerName: String,
    partnerPhoto: ImageBitmap?,
    openChat: () -> Unit,
    demoMode: Boolean,
    onDemoName: (String) -> Unit,
    onExitDemo: () -> Unit,
    topSpace: Dp,
    bottomSpace: Dp,
    appearance: Appearance,
    onSelect: (Appearance) -> Unit,
    profileExtras: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var panel by remember { mutableStateOf<Panel?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshed by remember { mutableStateOf(false) }
    var refreshError by remember { mutableStateOf<String?>(null) }
    val incoming by pendingInvitation.collectAsState()
    val paired = demoMode || account.pair != null
    val enabled = demoMode || !account.busy
    val status = when {
        demoMode -> "Демо-партнёр"
        partner?.lastSeenSecondsAgo != null -> partner.statusLabel()
        else -> null
    }
    // Let an active edit finish before opening an external invitation.
    LaunchedEffect(incoming, panel, enabled) {
        if (!demoMode && incoming != null && panel == null && enabled) panel = Panel.Pair
    }
    LaunchedEffect(refreshed) {
        if (refreshed) {
            delay(3_000)
            refreshed = false
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(
            start = 16.dp, end = 16.dp, top = topSpace, bottom = bottomSpace + 16.dp,
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ProfileCard {
            Box(Modifier.fillMaxWidth()) {
                ProfileBanner(appearance)
                Column(
                    Modifier.fillMaxWidth().clickable(enabled, "Изменить имя", Role.Button) { panel = Panel.Name }
                        .padding(start = 16.dp, top = ProfilePortraitTop, end = 16.dp, bottom = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ProfilePortrait(name, photo, appearance.pink, self = true)
                    Text(
                        name, Modifier.padding(top = 8.dp), textAlign = TextAlign.Center,
                        fontWeight = FontWeight.ExtraBold, style = MaterialTheme.typography.headlineMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    ProfileSignInMethod(account.signedInEmail, demoMode, appearance.dark)
                }
            }
            ProfileDivider()
            Row(
                Modifier.fillMaxWidth().clickable(enabled, if (paired) "Открыть настройки пары" else null, Role.Button) {
                    panel = Panel.Pair
                }.padding(horizontal = 18.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (paired) {
                    ProfilePortrait(partnerName, partnerPhoto, !appearance.pink)
                } else {
                    Box(Modifier.size(46.dp).background(accentGradient(true), SquircleShape(21.dp)), Alignment.Center) {
                        ProfileIcon(ProfileGlyph.Heart, Color.White, Modifier.size(26.dp))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(if (paired) partnerName else "Подключить партнёра",
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val description = when {
                        !paired -> "По коду или ссылке"
                        status == null -> "Моя пара"
                        demoMode -> status
                        else -> "Моя пара · $status"
                    }
                    Text(description, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                ProfileIcon(ProfileGlyph.Chevron, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(20.dp))
            }
        }
        AppearanceCard(appearance, onSelect)
        ProfileCard {
            if (!demoMode) {
                profileExtras()
                ActionRow(
                    title = "Обновить данные", glyph = ProfileGlyph.Refresh, enabled = enabled,
                    busy = refreshing, error = refreshError != null,
                    detail = refreshError ?: if (refreshed) "Данные обновлены" else null,
                ) {
                    scope.launch {
                        refreshing = true
                        refreshed = false
                        refreshError = null
                        try {
                            account.refresh()
                            refreshError = account.message
                            refreshed = refreshError == null
                        } finally {
                            refreshing = false
                        }
                    }
                }
                ProfileDivider(inset = 66.dp)
            }
            ActionRow(
                title = if (demoMode) "Выйти из демо" else "Выйти из аккаунта",
                glyph = ProfileGlyph.Exit, enabled = enabled,
            ) { if (demoMode) onExitDemo() else panel = Panel.Exit }
        }
    }

    val dismiss = { panel = null }
    when (panel) {
        Panel.Name -> NameEditor(name, appearance.dark, account, demoMode, onDemoName, dismiss)
        Panel.Exit -> ExitConfirmation(account, leavePair = false, onDismiss = dismiss, onSuccess = dismiss)
        Panel.Pair -> PairSettings(
            account, appearance, demoMode, partnerName, partnerPhoto, status,
            incoming.takeUnless { demoMode }, openChat = { dismiss(); openChat() }, onDismiss = dismiss,
        )
        null -> Unit
    }
}

@Composable
private fun ProfileSignInMethod(email: String?, demoMode: Boolean, dark: Boolean) {
    val colors = MaterialTheme.colorScheme
    if (!demoMode && email?.endsWith("@telegram.together.invalid") == true) {
        val blue = Color(0xFF229ED9)
        Row(
            Modifier.padding(top = 8.dp)
                .background(lerp(colors.surface, blue, if (dark) .18f else .10f), SquircleShape(15.dp))
                .padding(start = 5.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(22.dp).background(
                    Brush.verticalGradient(listOf(Color(0xFF39BCF6), Color(0xFF0789CF))), CircleShape,
                ),
                contentAlignment = Alignment.Center,
            ) {
                TelegramIcon(Modifier.size(16.dp), Color.White)
            }
            Text(
                "Вход через Telegram", color = if (dark) Color(0xFFADE2FF) else Color(0xFF096599),
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
        }
    } else {
        val detail = when {
            demoMode -> "Демо-режим"
            email?.endsWith("@phone.together.invalid") == true -> "Вход по телефону"
            else -> email.orEmpty()
        }
        if (detail.isNotBlank()) Text(
            detail, Modifier.padding(top = 3.dp), color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ProfileCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.widthIn(max = 520.dp).fillMaxWidth(), shape = CardShape) {
        Column(content = content)
    }
}

@Composable
private fun ProfileDivider(inset: Dp = 18.dp) {
    HorizontalDivider(Modifier.padding(start = inset, end = 18.dp), thickness = Dp.Hairline)
}

@Composable
internal fun ProfileUpdateRow(
    version: String?, checking: Boolean, enabled: Boolean, status: String?, onCheck: () -> Unit,
) {
    ActionRow(
        title = "Проверить обновления", glyph = ProfileGlyph.Download, enabled = enabled && !checking,
        busy = checking, detail = when {
            checking -> "Проверяем обновления…"
            status != null -> status
            else -> version?.let { "Версия $it" }
        }, onClick = onCheck,
    )
    ProfileDivider(inset = 66.dp)
}

@Composable
private fun ActionRow(
    title: String, glyph: ProfileGlyph, enabled: Boolean, busy: Boolean = false,
    detail: String? = null, error: Boolean = false, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val exit = glyph == ProfileGlyph.Exit
    val ink = if (exit) colors.error else colors.onPrimaryContainer
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (exit) lerp(colors.surface, ink, .1f) else colors.primaryContainer
        Box(Modifier.size(34.dp).background(tint, SquircleShape(11.dp)), Alignment.Center) {
            if (busy) CircularProgressIndicator(Modifier.size(19.dp), color = ink, strokeWidth = 2.dp)
            else ProfileIcon(glyph, ink, Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                color = if (exit) ink else colors.onSurface)
            if (detail != null) {
                Text(detail, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (error) colors.error else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

private fun appearanceFor(pink: Boolean, dark: Boolean) = when {
    pink && dark -> Appearance.PinkDark
    pink -> Appearance.PinkLight
    dark -> Appearance.BlueDark
    else -> Appearance.BlueLight
}

@Composable
private fun AppearanceCard(current: Appearance, onSelect: (Appearance) -> Unit) {
    val colors = MaterialTheme.colorScheme
    ProfileCard {
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Оформление", Modifier.weight(1f).semantics { heading() }, fontSize = 18.sp,
                fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Row(Modifier.selectableGroup()) {
                for (pink in listOf(false, true)) {
                    val selected = current.pink == pink
                    val option = appearanceFor(pink, current.dark)
                    Box(
                        Modifier.size(48.dp).clip(ControlShape)
                            .selectable(selected, role = Role.RadioButton) { onSelect(option) }
                            .semantics { contentDescription = if (pink) "Розовый" else "Синий" },
                        Alignment.Center,
                    ) {
                        if (selected) {
                            Spacer(Modifier.size(38.dp).border(2.dp, colors.onPrimaryContainer, SquircleShape(17.dp)))
                        }
                        Box(Modifier.size(30.dp).background(accentGradient(pink), SquircleShape(13.dp)), Alignment.Center) {
                            if (selected) ProfileIcon(ProfileGlyph.Check, Color.White, Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 14.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for (dark in listOf(false, true)) {
                val selected = current.dark == dark
                val ink = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant
                Column(
                    Modifier.weight(1f).clip(ControlShape).selectable(selected, role = Role.RadioButton) {
                        onSelect(appearanceFor(current.pink, dark))
                    },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val outline = if (selected) Modifier.border(2.dp, ink, ControlShape) else Modifier
                    Box(outline.fillMaxWidth().padding(4.dp)) {
                        ThemeLandscape(current.pink, dark, Modifier.fillMaxWidth().height(56.dp).clip(SquircleShape(14.dp)))
                        if (selected) {
                            Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(20.dp)
                                .background(Color.White, SquircleShape(9.dp)), Alignment.Center) {
                                ProfileIcon(ProfileGlyph.Check, colors.primary, Modifier.size(16.dp))
                            }
                        }
                    }
                    Text(if (dark) "Тёмная" else "Светлая", Modifier.padding(top = 3.dp), color = ink,
                        style = MaterialTheme.typography.labelLarge, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}
