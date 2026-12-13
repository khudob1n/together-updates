package together.chat

import androidx.compose.runtime.Composable
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.serialization.json.*
import together.account.RouteCoordinate
import together.account.text

@Composable
internal expect fun pickupMapToken(): String?

internal data class MeetingPoint(val position: RouteCoordinate, val label: String)

internal class PickupRouting(private val http: HttpClient, private val token: String) {
    suspend fun findAddress(address: String): MeetingPoint {
        val response = http.get("https://api.mapbox.com/search/geocode/v6/forward") {
            parameter("q", address)
            parameter("language", "ru")
            parameter("autocomplete", "false")
            parameter("limit", 1)
            parameter("access_token", token)
        }.asJson()
        val feature = response.array("features").firstOrNull() as? JsonObject
            ?: throw ChatMediaFailure("Адрес не найден, попроси прислать точку встречи")
        val coordinate = feature.objectValue("geometry")?.get("coordinates").routeCoordinate()
            ?: throw ChatMediaFailure("Адрес не найден, попроси прислать точку встречи")
        val properties = feature.objectValue("properties")
        val label = properties?.text("full_address") ?: properties?.text("name") ?: address
        return MeetingPoint(coordinate, label)
    }

    // Search labels are for this map only. The caller saves just the point under the pin.
    suspend fun search(address: String, near: RouteCoordinate): List<MeetingPoint> {
        val response = http.get("https://api.mapbox.com/search/geocode/v6/forward") {
            parameter("q", address)
            parameter("proximity", "${near.longitude},${near.latitude}")
            parameter("language", "ru")
            parameter("autocomplete", "false")
            parameter("limit", 5)
            parameter("access_token", token)
        }.asJson()
        return response.array("features").mapNotNull { item ->
            val feature = item as? JsonObject ?: return@mapNotNull null
            val point = feature.objectValue("geometry")?.get("coordinates").routeCoordinate() ?: return@mapNotNull null
            val props = feature.objectValue("properties") ?: return@mapNotNull null
            MeetingPoint(point, props.text("full_address") ?: props.text("name") ?: return@mapNotNull null)
        }
    }

    suspend fun addressAt(point: RouteCoordinate): String? {
        val response = http.get("https://api.mapbox.com/search/geocode/v6/reverse") {
            parameter("latitude", point.latitude)
            parameter("longitude", point.longitude)
            parameter("types", "address,street")
            parameter("language", "ru")
            parameter("access_token", token)
        }.asJson()
        val feature = response.array("features").firstOrNull() as? JsonObject ?: return null
        val props = feature.objectValue("properties") ?: return null
        return props.text("name")?.takeIf { it.isNotBlank() }
    }

    private suspend fun io.ktor.client.statement.HttpResponse.asJson(): JsonObject {
        if (!status.isSuccess()) throw ChatMediaFailure("Карта временно недоступна, попробуй ещё раз")
        return Json.parseToJsonElement(bodyAsText()).jsonObject
    }
}

private fun JsonObject.objectValue(key: String) = get(key) as? JsonObject
private fun JsonObject.array(key: String) = (get(key) as? JsonArray).orEmpty()
private fun JsonElement?.number() = (this as? JsonPrimitive)?.doubleOrNull

private fun JsonElement?.routeCoordinate(): RouteCoordinate? {
    val pair = this as? JsonArray ?: return null
    val longitude = pair.getOrNull(0).number() ?: return null
    val latitude = pair.getOrNull(1).number() ?: return null
    return PickupPoint.create(latitude, longitude)?.routeCoordinate()
}

internal fun PickupPoint.routeCoordinate() = RouteCoordinate(latitude, longitude)
