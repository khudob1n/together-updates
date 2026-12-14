@file:OptIn(kotlin.time.ExperimentalTime::class)

package together.account

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ktor.http.HttpMethod
import together.chat.ChatDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal data class PairInvitation(
    val url: String,
    val linkExpiresAt: Instant?,
    val code: String?,
    val codeExpiresAt: Instant?,
)

internal enum class SignInMethod(val path: String, val tokenField: String) {
    Telegram("telegram", "poll_token"),
    Phone("phone", "registration_token"),
}

internal class NativeTelegram(
    val route: String,
    val open: suspend (String) -> String?,
    val requestOnDevice: Boolean = false,
)

internal class Registration(val suggestedName: String, val token: String, val method: SignInMethod)

internal class PhoneChallenge(val phone: String, val token: String, val resendAfter: Int, val expiresIn: Int) {
    val started = TimeSource.Monotonic.markNow()
}

internal class Account(
    private val api: TogetherApi,
    private val saveSession: (String?) -> Unit,
    initialSession: String?,
    val background: BackgroundSharing,
) {
    var signedInEmail by mutableStateOf<String?>(null)
        private set
    var name by mutableStateOf<String?>(null)
        private set
    var avatarUrl by mutableStateOf<String?>(null)
        private set
    var pair by mutableStateOf<JsonObject?>(null)
        private set
    var invitation by mutableStateOf<PairInvitation?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var waitingForTelegram by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var phoneChallenge by mutableStateOf<PhoneChallenge?>(null)
        private set
    var registration by mutableStateOf<Registration?>(null)
        private set
    private var session by mutableStateOf<String?>(null)
    val hasStoredSession get() = session != null
    val cacheIdentity get() = deviceId

    private var deviceId: String? = null
    private var verifiedAt: Instant? = null
    private var lastRefreshAttempt: TimeMark? = null
    private var revision = 0L

    init {
        val saved = initialSession?.takeIf { it.startsWith('{') }?.let {
            runCatching { Json.parseToJsonElement(it) as JsonObject }.getOrNull()
        }
        session = saved?.text("token") ?: initialSession?.takeUnless { it.startsWith('{') }
        if (saved != null && session != null) {
            signedInEmail = saved.text("email")
            name = saved.text("name")
            avatarUrl = saved.text("avatar")
            deviceId = saved.text("device_id")
            pair = saved["pair"] as? JsonObject
            verifiedAt = saved.text("verified_at")?.let { runCatching { Instant.parse(it) }.getOrNull() }
        }
    }

    suspend fun refreshIfNeeded() {
        val token = session ?: return
        if (busy) return
        if (signedInEmail == null) {
            // Older versions only saved the token. Fetch the profile once to populate the cache.
            refresh()
            return
        }
        val age = verifiedAt?.let { Clock.System.now() - it }
        if (age != null && !age.isNegative() && age < 24.hours) return
        if (lastRefreshAttempt?.elapsedNow()?.let { it < 15.minutes } == true) return
        lastRefreshAttempt = TimeSource.Monotonic.markNow()
        try {
            load(token)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep the cached profile when the network is unavailable.
        }
    }

    suspend fun refresh() = perform {
        val token = session ?: return@perform
        load(token)
    }

    suspend fun signInWithTelegram(
        openBrowser: (String) -> Unit,
        nativeTelegram: NativeTelegram?,
    ) = perform {
        if (nativeTelegram != null) {
            val action = if (nativeTelegram.requestOnDevice) "prepare" else "start"
            val nativeLogin = try {
                api.request("auth/telegram/${nativeTelegram.route}/$action", HttpMethod.Post)
            } catch (_: ApiFailure) {
                null
            }
            if (nativeLogin != null) {
                val url = requireNotNull(nativeLogin.text("authorization_url"))
                val link = if (nativeTelegram.requestOnDevice) api.telegramLink(url) else url
                val code = link?.let {
                    require(it.startsWith("tg://resolve?"))
                    message = "Подтверди вход в Telegram. Если открылись только чаты, выбери вход в браузере."
                    waitingForTelegram = true
                    try {
                        nativeTelegram.open(it)
                    } finally {
                        waitingForTelegram = false
                        message = null
                    }
                }
                if (code != null) {
                    val pollToken = requireNotNull(nativeLogin.text("poll_token"))
                    val reply = api.request("auth/telegram/${nativeTelegram.route}/complete", HttpMethod.Post, body = buildJsonObject {
                        put("poll_token", pollToken)
                        put("code", code)
                    })
                    check(handleTelegramReply(reply, pollToken))
                    return@perform
                }
            }
        }
        val login = api.request("auth/telegram/start", HttpMethod.Post)
        val authorization = requireNotNull(login.text("authorization_url"))
        require(authorization.startsWith("https://oauth.telegram.org/auth?"))
        val pollToken = requireNotNull(login.text("poll_token"))
        openBrowser(authorization)
        message = "Подтвердите вход в Telegram и вернитесь в Together."
        repeat(150) {
            delay(2_000)
            val reply = api.request("auth/telegram/exchange", HttpMethod.Post, body = buildJsonObject {
                put("poll_token", pollToken)
            })
            if (handleTelegramReply(reply, pollToken)) return@perform
        }
        message = "Время входа истекло. Попробуйте ещё раз."
    }

    private suspend fun handleTelegramReply(reply: JsonObject, pollToken: String): Boolean {
        when (reply.text("state")) {
            "complete" -> finishSignIn(reply)
            "registration_required" -> {
                registration = Registration(reply.text("name").orEmpty(), pollToken, SignInMethod.Telegram)
                message = null
            }
            "failed" -> throw ApiFailure(403, reply.text("error") ?: "telegram_login_failed")
            "pending" -> return false
            else -> error("Unexpected authentication state")
        }
        return true
    }

    suspend fun requestCall(phone: String) = perform {
        val reply = api.request("auth/phone/start", HttpMethod.Post, body = buildJsonObject {
            put("phone", phone)
        })
        phoneChallenge = PhoneChallenge(
            phone, requireNotNull(reply.text("challenge")),
            requireNotNull(reply.text("resend_after")?.toIntOrNull()),
            requireNotNull(reply.text("expires_in")?.toIntOrNull()),
        )
    }

    suspend fun verifyCall(code: String) = perform {
        val challenge = phoneChallenge ?: return@perform
        val reply = api.request("auth/phone/verify", HttpMethod.Post, body = buildJsonObject {
            put("challenge", challenge.token)
            put("code", code)
        })
        when (reply.text("state")) {
            "complete" -> finishSignIn(reply)
            "registration_required" -> {
                registration = Registration("", requireNotNull(reply.text("registration_token")), SignInMethod.Phone)
                phoneChallenge = null
            }
            else -> error("Unexpected authentication state")
        }
    }

    fun clearPhoneError() {
        if (!busy) message = null
    }

    fun resetPhoneLogin() {
        if (busy) return
        phoneChallenge = null
        message = null
    }

    suspend fun register(name: String, gender: String, birthDate: String) = perform {
        val pending = registration ?: return@perform
        val reply = api.request("auth/${pending.method.path}/register", HttpMethod.Post, body = buildJsonObject {
            put(pending.method.tokenField, pending.token)
            put("name", name.trim())
            put("gender", gender)
            put("birth_date", birthDate)
        })
        finishSignIn(reply)
    }

    fun cancelRegistration() {
        if (busy) return
        registration = null
        message = null
    }

    private suspend fun finishSignIn(reply: JsonObject) {
        val token = requireNotNull(reply.text("access_token"))
        registration = null
        phoneChallenge = null
        saveSession(token)
        session = token
        applyProfile(reply)
        verifiedAt = Clock.System.now()
        persistProfile()
        loadPair(token)
        message = null
    }

    suspend fun signOut() = perform {
        val token = session ?: return@perform
        val id = deviceId ?: return@perform
        api.request("me/sessions", HttpMethod.Delete, token, buildJsonObject { put("device_id", id) })
        clearSession()
    }

    suspend fun saveName(value: String) = perform {
        val token = session ?: return@perform
        val reply = api.request("me", HttpMethod.Patch, token, buildJsonObject { put("name", value) })
        if (session == token) {
            name = (reply["user"] as? JsonObject)?.text("name")
            persistProfile()
        }
    }

    suspend fun invite() = perform {
        val token = session ?: return@perform
        val reply = api.request("pair/invites", HttpMethod.Post, token)
        invitation = PairInvitation(
            url = requireNotNull(reply.text("url")),
            linkExpiresAt = reply.text("expires_at")?.let { Instant.parse(it) },
            code = reply.text("code")?.takeIf(pairCodeFormat::matches),
            codeExpiresAt = reply.text("code_expires_at")?.let { Instant.parse(it) },
        )
    }

    suspend fun accept(input: String): Boolean {
        var accepted = false
        perform {
            val token = session ?: return@perform
            val invite = invitationValue(input)
            if (invite == null) {
                message = "Введите 6 цифр или вставьте ссылку-приглашение."
                return@perform
            }
            val field = if (pairCodeFormat.matches(invite)) "code" else "token"
            api.request("pair/invites/accept", HttpMethod.Post, token, buildJsonObject { put(field, invite) })
            accepted = true
            loadPair(token)
        }
        return accepted
    }

    suspend fun leavePair() = perform {
        val token = session ?: return@perform
        api.request("pair/membership", HttpMethod.Delete, token)
        background.stop()
        pair = null
        invitation = null
        persistProfile()
    }

    private suspend fun load(token: String) {
        val startedAtRevision = revision
        val profile = contentRequest { api.request("me", session = it) }
        if (session != token || revision != startedAtRevision) return
        applyProfile(profile)
        verifiedAt = Clock.System.now()
        persistProfile()
        loadPair(token, startedAtRevision)
    }

    private fun applyProfile(reply: JsonObject) {
        val user = reply["user"] as? JsonObject ?: return
        signedInEmail = user.text("email")
        name = user.text("name")
        avatarUrl = user.text("avatar_url")
        deviceId = reply.text("device_id")
    }

    private suspend fun loadPair(token: String, startedAtRevision: Long = revision) {
        val snapshot = contentRequest { api.request("pair/state", session = it) }
        if (session == token && revision == startedAtRevision) applyPair(snapshot)
    }

    private fun applyPair(snapshot: JsonObject) {
        val current = snapshot["pair"] as? JsonObject
        if (current?.text("id") != pair?.text("id") || snapshot.text("location_sharing") == "false") background.stop()
        if (current == pair) return
        pair = current
        if (pair != null) invitation = null
        persistProfile()
    }

    private fun persistProfile() {
        val token = session ?: return
        saveSession(buildJsonObject {
            put("token", token)
            put("email", signedInEmail)
            put("name", name)
            put("avatar", avatarUrl)
            put("device_id", deviceId)
            put("verified_at", verifiedAt?.toString())
            pair?.let { put("pair", it) }
        }.toString())
    }

    suspend fun requestContent(command: JsonObject? = null, chatVersion: String? = null): JsonObject = contentRequest { token ->
        api.request("pair/content", if (command == null) HttpMethod.Get else HttpMethod.Post, token, command, chatVersion)
    }

    suspend fun publishPickup(update: JsonObject): JsonObject = contentRequest { token ->
        api.request("pair/pickup", HttpMethod.Put, token, update)
    }

    suspend fun reportPresence(): JsonObject {
        val startedAtRevision = revision
        val pairId = pair?.text("id")
        val response = contentRequest { api.request("pair/presence", HttpMethod.Post, it) }
        // A partner can accept an invitation or end the pair on another device.
        // Reuse the presence heartbeat instead of polling pair/state from the profile.
        if (!busy && startedAtRevision == revision && "partner" in response &&
            (response["partner"] is JsonObject) != (pairId != null)
        ) {
            session?.let { loadPair(it, startedAtRevision) }
            return response
        }
        val current = pair?.takeIf { pairId != null && it.text("id") == pairId }
        val partner = current?.get("partner") as? JsonObject
        val photo = (response["partner"] as? JsonObject)?.get("avatar_url")
        if (current != null && partner != null && photo != null && partner["avatar_url"] != photo) {
            pair = JsonObject(current + ("partner" to JsonObject(partner + ("avatar_url" to photo))))
            persistProfile()
        }
        return response
    }

    suspend fun uploadAttachments(pairId: String, requestId: String, caption: String, drafts: List<ChatDraft>, replyTo: Long?): JsonObject =
        contentRequest { api.uploadAttachments(it, pairId, requestId, caption, drafts, replyTo) }

    suspend fun downloadAttachment(pairId: String, id: Long, position: Int): ByteArray =
        contentRequest { api.downloadAttachment(it, pairId, id, position) }

    private suspend fun <T> contentRequest(request: suspend (String) -> T): T {
        val token = session ?: throw ApiFailure(401, "unauthorized")
        val response = try {
            request(token)
        } catch (error: ApiFailure) {
            if (error.status == 401 && session == token) clearSession()
            throw error
        }
        if (session != token) throw ApiFailure(401, "unauthorized")
        return response
    }

    suspend fun readMapPartner(): MapPartner {
        val token = session ?: return MapPartner()
        val startedAtRevision = revision
        val snapshot = contentRequest { api.request("pair/state", session = it) }
        if (session != token) return MapPartner()
        if (!busy && startedAtRevision == revision) applyPair(snapshot)
        return snapshot.mapPartner()
    }

    fun syncBackground(state: MapPartner, enable: Boolean = false) {
        if (state.pairId != pair?.text("id")) return
        background.sync(deviceId, session, state, enable)
    }

    suspend fun saveMapSettings(pairId: String, home: RouteCoordinate? = null, battery: Boolean? = null) {
        contentRequest { token -> api.request("me/map-settings", HttpMethod.Patch, token, buildJsonObject {
            put("pair_id", pairId)
            if (battery != null) put("share_battery", battery)
            else put("home", home?.let { buildJsonObject {
                put("lat", it.latitude)
                put("lon", it.longitude)
            } } ?: kotlinx.serialization.json.JsonNull)
        }) }
    }

    suspend fun setMapSharing(pairId: String, enabled: Boolean, battery: Boolean): Long? {
        return contentRequest { token -> api.request("me/location-sharing", HttpMethod.Patch, token, buildJsonObject {
            put("pair_id", pairId)
            put("enabled", enabled)
            if (enabled) put("share_battery", battery)
        }) }.text("sharing_since")?.toLongOrNull()
    }

    suspend fun publishMapLocation(pairId: String, sample: MapLocationSample) {
        if (background.foreground(pairId, sample)) return
        contentRequest { token -> api.sendFix(token, pairId, sample) }
    }

    private fun clearSession() {
        background.stop()
        saveSession(null)
        session = null
        verifiedAt = null
        lastRefreshAttempt = null
        deviceId = null
        signedInEmail = null
        name = null
        avatarUrl = null
        pair = null
        invitation = null
    }

    private suspend fun perform(action: suspend () -> Unit) {
        if (busy) return
        revision += 1
        busy = true
        message = null
        try {
            action()
        } catch (error: CancellationException) {
            message = null
            throw error
        } catch (error: ApiFailure) {
            if (error.status == 401 && session != null) clearSession()
            if (error.code == "invalid_login") registration = null
            if (error.code == "invalid_login" || error.code == "call_attempts_exhausted") phoneChallenge = null
            message = when (error.code) {
                "invalid_phone" -> "Проверь номер и код страны."
                "invalid_call_code" -> "Код не подошёл. Проверь последние 4 цифры входящего номера."
                "call_attempts_exhausted" -> "Попытки закончились. Запроси новый звонок через минуту."
                "phone_unconfigured" -> "Вход по телефону пока недоступен. Попробуй войти через Telegram."
                "call_unavailable" -> "Не удалось заказать звонок. Проверь номер и попробуй через минуту."
                "telegram_unconfigured" -> "Вход через Telegram пока не настроен."
                "telegram_cancelled" -> "Вход через Telegram отменён."
                "telegram_login_failed" -> "Не удалось подтвердить вход через Telegram."
                "invalid_login" -> "Время входа истекло. Попробуйте ещё раз."
                "invalid_name" -> "Введите имя длиной до 100 символов."
                "invalid_gender" -> "Выберите пол."
                "invalid_birth_date" -> "Укажите корректную дату рождения."
                "resend_too_soon", "rate_limited" -> "Подождите немного и попробуйте снова."
                "service_unconfigured" -> "Вход сейчас недоступен."
                "invalid_invite" -> "Введите 6 цифр или вставьте ссылку-приглашение."
                "invite_unavailable" -> "Приглашение не найдено, истекло или уже использовано."
                "own_invite" -> "Своё приглашение принять нельзя."
                "already_paired" -> "Один из вас уже состоит в паре."
                "unauthorized" -> "Войдите снова."
                else -> "Не удалось выполнить запрос."
            }
        } catch (_: Exception) {
            message = "Не удалось подключиться к серверу. Попробуйте снова."
        } finally {
            revision += 1
            busy = false
        }
    }
}
