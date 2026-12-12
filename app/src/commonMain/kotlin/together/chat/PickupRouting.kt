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
import kotlin.math.*

@Composable
internal expect fun pickupMapToken(): String?

internal data class MeetingPoint(val position: RouteCoordinate, val label: String)

internal data class DrivingRoute(
    val path: List<RouteCoordinate>,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val nextInstruction: String?,
)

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
            ?: throw ChatMediaFailure("адрес не найден, попроси прислать точку встречи")
        val coordinate = feature.objectValue("geometry")?.get("coordinates").routeCoordinate()
            ?: throw ChatMediaFailure("адрес не найден, попроси прислать точку встречи")
        val properties = feature.objectValue("properties")
        val label = properties?.text("full_address") ?: properties?.text("name") ?: address
        return MeetingPoint(coordinate, label)
    }

    suspend fun drive(from: RouteCoordinate, to: RouteCoordinate): DrivingRoute {
        val positions = "${from.longitude},${from.latitude};${to.longitude},${to.latitude}"
        val response = http.get("https://api.mapbox.com/directions/v5/mapbox/driving/$positions") {
            parameter("geometries", "geojson")
            parameter("overview", "full")
            parameter("steps", "true")
            parameter("language", "ru")
            parameter("access_token", token)
        }.asJson()
        val route = response.array("routes").firstOrNull() as? JsonObject
            ?: throw ChatMediaFailure("автомобильный маршрут не найден")
        val path = route.objectValue("geometry")?.array("coordinates").orEmpty().mapNotNull { it.routeCoordinate() }
        val distance = route.nonnegativeNumber("distance")
        val duration = route.nonnegativeNumber("duration")
        if (path.size < 2 || distance == null || duration == null) {
            throw ChatMediaFailure("карта вернула неполный маршрут")
        }
        val leg = route.array("legs").firstOrNull() as? JsonObject
        val maneuvers = leg?.array("steps").orEmpty().mapNotNull { (it as? JsonObject)?.objectValue("maneuver") }
        val next = maneuvers.firstOrNull { it.text("type") != "depart" }?.text("instruction")
        return DrivingRoute(path, distance, duration, next)
    }

    private suspend fun io.ktor.client.statement.HttpResponse.asJson(): JsonObject {
        if (!status.isSuccess()) throw ChatMediaFailure("карта временно недоступна, попробуй ещё раз")
        return Json.parseToJsonElement(bodyAsText()).jsonObject
    }
}

private fun JsonObject.objectValue(key: String) = get(key) as? JsonObject
private fun JsonObject.array(key: String) = (get(key) as? JsonArray).orEmpty()
private fun JsonObject.nonnegativeNumber(key: String) = get(key).number()?.takeIf { it.isFinite() && it >= 0 }
private fun JsonElement?.number() = (this as? JsonPrimitive)?.doubleOrNull

private fun JsonElement?.routeCoordinate(): RouteCoordinate? {
    val pair = this as? JsonArray ?: return null
    val longitude = pair.getOrNull(0).number() ?: return null
    val latitude = pair.getOrNull(1).number() ?: return null
    return PickupPoint.create(latitude, longitude)?.routeCoordinate()
}

internal fun PickupPoint.routeCoordinate() = RouteCoordinate(latitude, longitude)

internal fun RouteCoordinate.distanceTo(other: RouteCoordinate): Double {
    val radians = PI / 180
    val deltaLatitude = sin((other.latitude - latitude) * radians / 2)
    val deltaLongitude = sin((other.longitude - longitude) * radians / 2)
    val fraction = deltaLatitude * deltaLatitude +
        cos(latitude * radians) * cos(other.latitude * radians) * deltaLongitude * deltaLongitude
    return 12_742_000 * asin(sqrt(fraction.coerceIn(0.0, 1.0)))
}
