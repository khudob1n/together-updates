package together.account

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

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
        val response = http.request("https://together-api.khudobin-vs1.workers.dev/v1/$path") {
            this.method = method
            header(HttpHeaders.UserAgent, "Together-Mobile")
            session?.let { bearerAuth(it) }
            body?.let {
                contentType(ContentType.Application.Json)
                setBody(it.toString())
            }
        }
        val payload = runCatching { Json.parseToJsonElement(response.bodyAsText()) as JsonObject }
            .getOrElse { failure ->
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                if (response.status.value !in 200..299) throw ApiFailure(response.status.value, "unavailable")
                throw failure
            }
        if (response.status.value !in 200..299) {
            throw ApiFailure(response.status.value, payload.text("error") ?: "unavailable")
        }
        return payload
    }

    fun close() = http.close()
}
