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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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
    ): JsonObject {
        val response = http.request("$ApiBaseUrl/$path") {
            this.method = method
            header(HttpHeaders.UserAgent, "Together-Mobile")
            session?.let { bearerAuth(it) }
            body?.let {
                contentType(ContentType.Application.Json)
                setBody(it.toString())
            }
        }
        return response.jsonPayload()
    }

    suspend fun uploadAttachment(token: String, pairId: String, requestId: String, caption: String, draft: ChatDraft): JsonObject {
        val attachment = draft.attachment
        return http.request("$ApiBaseUrl/pair/chat/attachment") {
            method = HttpMethod.Put
            bearerAuth(token)
            header(HttpHeaders.UserAgent, "Together-Mobile")
            timeout { requestTimeoutMillis = 120_000 }
            header("X-Together-Attachment", Parameters.build {
                append("pair_id", pairId)
                append("request_id", requestId)
                append("caption", caption)
                append("kind", attachment.kind.name.lowercase())
                append("name", attachment.name)
                append("mime", attachment.mime)
                append("size", attachment.size.toString())
            }.formUrlEncode())
            contentType(ContentType.Application.OctetStream)
            setBody(draft.bytes)
        }.jsonPayload()
    }

    suspend fun downloadAttachment(token: String, pairId: String, id: Long): ByteArray {
        val response = http.request("$ApiBaseUrl/pair/chat/attachment") {
            bearerAuth(token)
            header(HttpHeaders.UserAgent, "Together-Mobile")
            timeout { requestTimeoutMillis = 120_000 }
            parameter("pair_id", pairId)
            parameter("id", id)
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
