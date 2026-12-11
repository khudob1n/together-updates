package together.chat

import kotlinx.serialization.json.*
import together.account.text

internal enum class ChatRequestKind(val title: String) {
    Pickup("забери меня"), Money("запрос денег"),
}

internal data class PickupPoint(val latitude: Double, val longitude: Double) {
    val destination get() = "$latitude,$longitude"

    companion object {
        fun create(latitude: Double?, longitude: Double?): PickupPoint? =
            if (latitude != null && latitude in -90.0..90.0 && longitude != null && longitude in -180.0..180.0) {
                PickupPoint(latitude, longitude)
            } else null
    }
}

internal enum class RequestCurrency(val symbol: String) {
    RUB("₽"), USD("$"), EUR("€"),
}

private const val MaxAmountMinor = 99_999_999_999L
private val amountPattern = Regex("[0-9]{1,9}([,.][0-9]{1,2})?")

internal fun requestAmountMinor(input: String): Long? {
    val text = input.trim().replace(',', '.')
    if (!amountPattern.matches(text)) return null
    val whole = text.substringBefore('.').toLong()
    val fraction = text.substringAfter('.', "").padEnd(2, '0').toLong()
    return (whole * 100 + fraction).takeIf { it in 1..MaxAmountMinor }
}

internal sealed interface ChatRequest {
    val note: String
    val kind: ChatRequestKind

    data class Pickup(val address: String, val point: PickupPoint?, override val note: String) : ChatRequest {
        override val kind get() = ChatRequestKind.Pickup
        val destination get() = point?.destination ?: address
    }

    data class Money(val amountMinor: Long, val currency: RequestCurrency, override val note: String) : ChatRequest {
        override val kind get() = ChatRequestKind.Money
        val amountLabel: String get() {
            val whole = (amountMinor / 100).toString().reversed().chunked(3).joinToString(" ").reversed()
            val fraction = (amountMinor % 100).takeIf { it != 0L }?.toString()?.padStart(2, '0')
            val amount = fraction?.let { "$whole,$it" } ?: whole
            return "$amount ${currency.symbol}"
        }
    }

    fun summary(): String = when (this) {
        is Pickup -> "${kind.title} · ${address.ifBlank { destination }}"
        is Money -> "${kind.title} · $amountLabel"
    }
}

internal fun ChatRequest.toJson(): JsonObject = buildJsonObject {
    put("note", note)
    when (val card = this@toJson) {
        is ChatRequest.Pickup -> {
            put("kind", "pickup")
            put("address", card.address)
            put("latitude", card.point?.latitude)
            put("longitude", card.point?.longitude)
        }
        is ChatRequest.Money -> {
            put("kind", "money")
            put("amount_minor", card.amountMinor)
            put("currency", card.currency.name)
        }
    }
}

internal fun JsonObject.toChatRequest(): ChatRequest? {
    val note = text("note").orEmpty()
    return when (text("kind")) {
        "pickup" -> {
            val address = text("address").orEmpty()
            val point = PickupPoint.create(
                (get("latitude") as? JsonPrimitive)?.doubleOrNull,
                (get("longitude") as? JsonPrimitive)?.doubleOrNull,
            )
            if (point == null && address.isBlank()) null else ChatRequest.Pickup(address, point, note)
        }
        "money" -> {
            val amount = (get("amount_minor") as? JsonPrimitive)?.longOrNull?.takeIf { it in 1..MaxAmountMinor }
            val currency = RequestCurrency.entries.find { it.name == text("currency") }
            if (amount == null || currency == null) null else ChatRequest.Money(amount, currency, note)
        }
        else -> null
    }
}
