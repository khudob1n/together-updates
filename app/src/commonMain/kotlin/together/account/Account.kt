@file:OptIn(kotlin.time.ExperimentalTime::class)

package together.account

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ktor.http.HttpMethod
import together.chat.ChatDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Instant

internal data class PairInvitation(val url: String, val code: String?, val codeExpiresAt: Instant?)

internal class Account(
    private val api: TogetherApi,
    private val saveSession: (String?) -> Unit,
    initialSession: String?,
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
    var message by mutableStateOf<String?>(null)
        private set
    private var session by mutableStateOf(initialSession)
    val hasStoredSession get() = session != null

    private var deviceId: String? = null

    suspend fun refresh() = perform {
        val token = session ?: return@perform
        load(token)
    }

    suspend fun signInWithTelegram(
        openBrowser: (String) -> Unit,
        openTelegram: (suspend (String) -> String?)?,
    ) = perform {
        if (openTelegram != null) {
            val nativeLogin = try {
                api.request("auth/telegram/android/start", HttpMethod.Post)
            } catch (_: ApiFailure) {
                null
            }
            if (nativeLogin != null) {
                val url = requireNotNull(nativeLogin.text("authorization_url"))
                require(url.startsWith("tg://resolve?"))
                message = "Подтвердите вход в Telegram."
                val code = openTelegram(url)
                if (code != null) {
                    val reply = api.request("auth/telegram/android/complete", HttpMethod.Post, body = buildJsonObject {
                        put("poll_token", requireNotNull(nativeLogin.text("poll_token")))
                        put("code", code)
                    })
                    finishSignIn(reply)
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
            when (reply.text("state")) {
                "complete" -> {
                    finishSignIn(reply)
                    return@perform
                }
                "failed" -> throw ApiFailure(403, reply.text("error") ?: "telegram_login_failed")
                "pending" -> Unit
                else -> error("Unexpected authentication state")
            }
        }
        message = "Время входа истекло. Попробуйте ещё раз."
    }

    private suspend fun finishSignIn(reply: JsonObject) {
        val token = requireNotNull(reply.text("access_token"))
        saveSession(token)
        session = token
        loadPair(token)
        applyProfile(reply)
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
        name = (reply["user"] as? JsonObject)?.text("name")
    }

    suspend fun invite() = perform {
        val token = session ?: return@perform
        val reply = api.request("pair/invites", HttpMethod.Post, token)
        invitation = PairInvitation(
            url = requireNotNull(reply.text("url")),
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
        pair = null
        invitation = null
    }

    private suspend fun load(token: String) {
        val profile = api.request("me", session = token)
        loadPair(token)
        applyProfile(profile)
    }

    private fun applyProfile(reply: JsonObject) {
        val user = reply["user"] as? JsonObject ?: return
        signedInEmail = user.text("email")
        name = user.text("name")
        avatarUrl = user.text("avatar_url")
        deviceId = reply.text("device_id")
    }

    private suspend fun loadPair(token: String) {
        pair = api.request("pair/state", session = token)["pair"] as? JsonObject
        if (pair != null) invitation = null
    }

    suspend fun requestContent(command: JsonObject? = null): JsonObject = contentRequest { token ->
        api.request("pair/content", if (command == null) HttpMethod.Get else HttpMethod.Post, token, command)
    }

    suspend fun reportPresence(): JsonObject = contentRequest { token ->
        api.request("pair/presence", HttpMethod.Post, token)
    }

    suspend fun uploadAttachment(pairId: String, requestId: String, caption: String, draft: ChatDraft): JsonObject =
        contentRequest { api.uploadAttachment(it, pairId, requestId, caption, draft) }

    suspend fun downloadAttachment(pairId: String, id: Long): ByteArray =
        contentRequest { api.downloadAttachment(it, pairId, id) }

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
        val snapshot = api.request("pair/state", session = token)
        return if (session == token) snapshot.mapPartner() else MapPartner()
    }

    private fun clearSession() {
        saveSession(null)
        session = null
        deviceId = null
        signedInEmail = null
        name = null
        avatarUrl = null
        pair = null
        invitation = null
    }

    private suspend fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        try {
            action()
        } catch (error: CancellationException) {
            message = null
            throw error
        } catch (error: ApiFailure) {
            if (error.status == 401 && session != null) clearSession()
            message = when (error.code) {
                "telegram_unconfigured" -> "Вход через Telegram пока не настроен."
                "telegram_cancelled" -> "Вход через Telegram отменён."
                "telegram_login_failed" -> "Не удалось подтвердить вход через Telegram."
                "invalid_login" -> "Время входа истекло. Попробуйте ещё раз."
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
            busy = false
        }
    }
}
