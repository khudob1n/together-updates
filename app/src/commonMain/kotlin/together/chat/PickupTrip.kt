package together.chat

import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import together.account.PairChat
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import together.account.ApiFailure
import together.account.text
import kotlin.math.abs
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal enum class PickupState(val key: String) {
    Driving("driving"), Arrived("arrived"), Cancelled("cancelled"),
}

internal data class PickupTrip(
    val id: String,
    val state: PickupState,
    val etaMillis: Long?,
    val updatedAt: Long,
) {
    fun current(now: Long) = state == PickupState.Driving && now - updatedAt in -30_000L until 120_000L

    fun near(now: Long) = current(now) && etaMillis != null && etaMillis - now in 0L..120_000L

    companion object {
        fun parse(json: JsonObject): PickupTrip? {
            return PickupTrip(
                id = json.text("trip_id") ?: return null,
                state = PickupState.entries.find { it.key == json.text("state") } ?: return null,
                etaMillis = (json["eta_ms"] as? JsonPrimitive)?.longOrNull,
                updatedAt = (json["updated_at_ms"] as? JsonPrimitive)?.longOrNull ?: return null,
            )
        }
    }
}

/** Use only the requester's own card and the latest fresh estimate from the driver. */
@Composable
internal fun PickupReminder(chat: PairChat?, host: SnackbarHostState, enabled: Boolean, openMap: () -> Unit) {
    val latest = remember(chat) {
        chat?.messages?.asSequence()?.filter { it.mine && it.request is ChatRequest.Pickup }
            ?.mapNotNull { chat.pickupTrips[it.id] }
            ?.filter { it.state == PickupState.Driving }
            ?.maxByOrNull { it.updatedAt }
    }
    var announced by rememberSaveable(chat?.pairId) { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, latest, host, enabled) {
        if (!enabled) return@LaunchedEffect
        val trip = latest ?: return@LaunchedEffect
        val eta = trip.etaMillis ?: return@LaunchedEffect
        if (trip.id == announced) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay((eta - chatNowMillis() - 120_000L).coerceAtLeast(0L))
            if (trip.id != announced && trip.near(chatNowMillis())) {
                announced = trip.id
                if (host.showSnackbar("Пора выходить · партнёр уже рядом", "Карта") == SnackbarResult.ActionPerformed) {
                    openMap()
                }
            }
        }
    }
}

@OptIn(ExperimentalUuidApi::class)
internal class PickupTripReporter(
    private val scope: CoroutineScope,
    private val pairId: String,
    private val messageId: Long,
    private val previousId: String?,
    private val publish: suspend (JsonObject) -> Unit,
) {
    private val tripId = Uuid.random().toString()
    private var sequence = 0
    private var lastUpdate: TimeMark? = null
    private var lastEta: Long? = null
    private var finished = false
    private var sending: Job? = null
    var delayed by mutableStateOf(false)
        private set

    fun progress(eta: Long?) {
        if (finished) return
        val elapsed = lastUpdate?.elapsedNow()?.inWholeSeconds
        val before = lastEta
        val signalChanged = (before == null) != (eta == null)
        val now = chatNowMillis()
        val crossedReminder = before != null && eta != null && (before - now <= 120_000L) != (eta - now <= 120_000L)
        val estimateChanged = before != null && eta != null && abs(eta - before) >= 30_000
        if (elapsed != null && !signalChanged && !crossedReminder && elapsed < 45 && (!estimateChanged || elapsed < 8)) return
        lastEta = eta
        lastUpdate = TimeSource.Monotonic.markNow()
        send(PickupState.Driving, eta)
    }

    fun finish(arrived: Boolean) {
        if (finished || lastUpdate == null && !arrived) return
        finished = true
        send(if (arrived) PickupState.Arrived else PickupState.Cancelled, null)
    }

    private fun send(state: PickupState, eta: Long?) {
        val revision = ++sequence
        sending?.cancel()
        sending = scope.launch {
            for (backoff in listOf(0L, 2_000L, 4_000L, 8_000L, 16_000L)) {
                delay(backoff)
                try {
                    publish(buildJsonObject {
                        put("pair_id", pairId)
                        put("id", messageId)
                        put("trip_id", tripId)
                        put("previous_trip_id", previousId)
                        put("sequence", revision)
                        put("state", state.key)
                        eta?.let { put("remaining_seconds", ((it - chatNowMillis()) / 1000).coerceAtLeast(0)) }
                    })
                    delayed = false
                    return@launch
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    delayed = true
                    if (error is ApiFailure && error.status in 400..499 && error.status != 429) {
                        finished = true
                        return@launch
                    }
                }
            }
        }
    }
}
