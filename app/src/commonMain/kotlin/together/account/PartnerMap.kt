package together.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.JsonObject

data class PartnerMapPoint(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val avatarUrl: String?,
)

internal data class MapPartner(val point: PartnerMapPoint? = null, val status: String? = null)

internal fun JsonObject.mapPartner(): MapPartner {
    val pair = this["pair"] as? JsonObject ?: return MapPartner()
    val partner = pair["partner"] as? JsonObject ?: return MapPartner()
    val location = this["partner_location"] as? JsonObject
    if (location?.text("status") == "not_sharing") {
        return MapPartner(status = "партнёр не делится геопозицией")
    }
    val point = location?.get("location") as? JsonObject
    val latitude = point?.text("lat")?.toDoubleOrNull()
    val longitude = point?.text("lon")?.toDoubleOrNull()
    if (location?.text("status") != "available" || latitude == null || latitude !in -90.0..90.0 ||
        longitude == null || longitude !in -180.0..180.0) {
        return MapPartner(status = "ждём свежую точку партнёра")
    }
    return MapPartner(PartnerMapPoint(partner.text("name") ?: "партнёр", latitude, longitude, partner.text("avatar_url")))
}

@Composable
internal fun rememberMapPartner(account: Account): MapPartner {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val partner by produceState(MapPartner(), account, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                while (isActive) {
                    value = try {
                        account.readMapPartner()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        MapPartner(status = "не удалось обновить геопозицию")
                    }
                    delay(3_000)
                }
            } finally {
                value = MapPartner()
            }
        }
    }
    return partner
}
