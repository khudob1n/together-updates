package together.account

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.Parameters
import io.ktor.http.contentType
import io.ktor.http.formUrlEncode
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import together.chat.ChatDraft

private const val ApiBaseUrl = "https://together-api.khudobin-vs1.workers.dev/v1"

internal class ApiFailure(val status: Int, val code: String) : Exception(code)

internal fun JsonObject.text(name: String): String? =
    (get(name) as? JsonPrimitive)?.contentOrNull

internal class TogetherApi {
    private val http = HttpClient {
        followRedirects = false
        install(HttpTimeout) {
            requestTimeoutMillis = 18_000
            connectTimeoutMillis = 8_000
        }
    }

    suspend fun request(
        path: String,
        method: HttpMethod = HttpMethod.Get,
        session: String? = null,
        body: JsonObject? = null,
        chatVersion: String? = null,
    ): JsonObject {
        val response = http.request("$ApiBaseUrl/$path") {
            this.method = method
            header(HttpHeaders.UserAgent, "Together-Mobile")
            chatVersion?.let { header("X-Together-Chat-Version", it) }
            session?.let { bearerAuth(it) }
            body?.let {
                contentType(ContentType.Application.Json)
                setBody(it.toString())
            }
        }
        return response.jsonPayload()
    }

    suspend fun telegramLink(url: String): String? {
        if (!url.startsWith("https://oauth.telegram.org/crossapp?")) return null
        return try {
            val response = http.request(url) {
                timeout { requestTimeoutMillis = 8_000 }
            }.jsonPayload()
            val link = response.text("url") ?: (response["result"] as? JsonObject)?.text("url")
            link?.takeIf { Regex("""tg://resolve[?]domain=oauth&startapp=[A-Za-z0-9_-]{1,512}""").matches(it) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The browser flow creates a separate challenge if Telegram is unavailable.
            null
        }
    }

    suspend fun uploadAttachments(token: String, pairId: String, requestId: String, caption: String, drafts: List<ChatDraft>,
        replyTo: Long?): JsonObject {
        val attachment = drafts.singleOrNull()?.attachment
        val manifest = if (attachment == null) buildJsonArray {
            drafts.forEach { draft ->
                add(buildJsonObject {
                    put("name", draft.attachment.name)
                    put("mime", draft.attachment.mime)
                    put("size", draft.attachment.size)
                })
            }
        }.toString().encodeToByteArray() else null
        return http.request("$ApiBaseUrl/pair/chat/attachment") {
            method = HttpMethod.Put
            bearerAuth(token)
            header(HttpHeaders.UserAgent, "Together-Mobile")
            timeout { requestTimeoutMillis = 120_000 }
            header("X-Together-Attachment", Parameters.build {
                append("pair_id", pairId)
                append("request_id", requestId)
                append("caption", caption)
                replyTo?.let { append("reply_to", it.toString()) }
                if (attachment != null) {
                    append("kind", attachment.kind.name.lowercase())
                    append("name", attachment.name)
                    append("mime", attachment.mime)
                    append("size", attachment.size.toString())
                } else {
                    append("album_manifest_size", requireNotNull(manifest).size.toString())
                }
            }.formUrlEncode())
            contentType(ContentType.Application.OctetStream)
            if (manifest == null) {
                setBody(drafts.single().bytes)
            } else {
                setBody(object : OutgoingContent.WriteChannelContent() {
                    override val contentType = ContentType.Application.OctetStream
                    override val contentLength = manifest.size.toLong() + drafts.sumOf { it.bytes.size.toLong() }
                    override suspend fun writeTo(channel: ByteWriteChannel) {
                        channel.writeFully(manifest)
                        drafts.forEach { channel.writeFully(it.bytes) }
                    }
                })
            }
        }.jsonPayload()
    }

    suspend fun downloadAttachment(token: String, pairId: String, id: Long, position: Int): ByteArray {
        val response = http.request("$ApiBaseUrl/pair/chat/attachment") {
            bearerAuth(token)
            header(HttpHeaders.UserAgent, "Together-Mobile")
            timeout { requestTimeoutMillis = 120_000 }
            parameter("pair_id", pairId)
            parameter("id", id)
            if (position != 0) parameter("position", position)
        }
        if (response.status.value !in 200..299) response.jsonPayload()
        return response.body()
    }

    private suspend fun HttpResponse.jsonPayload(): JsonObject {
        val payload = runCatching { Json.parseToJsonElement(bodyAsText()) as JsonObject }
            .getOrElse { failure ->
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                if (status.value !in 200..299) throw ApiFailure(status.value, "unavailable")
                throw failure
            }
        if (status.value !in 200..299) {
            throw ApiFailure(status.value, payload.text("error") ?: "unavailable")
        }
        return payload
    }

    fun close() = http.close()
}
