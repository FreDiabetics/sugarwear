package app.sugarwear

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.selects.select

internal const val CGM_GATT_DISCONNECTED_ERROR_CODE = "G7-GATT-DISCONNECTED"

/** One terminal signal per GATT generation. It never survives a new connection. */
internal class CgmGattDisconnectSignal {
    private val terminal = CompletableDeferred<CgmBleException>()

    val isDisconnected: Boolean get() = terminal.isCompleted

    fun disconnect(status: Int, newState: Int) {
        terminal.complete(
            CgmBleException(
                CGM_GATT_DISCONNECTED_ERROR_CODE,
                "GATT-Verbindung unerwartet getrennt (status=$status, state=$newState)",
                true,
                gattStatus = status,
            ),
        )
    }

    suspend fun throwIfDisconnected() {
        if (terminal.isCompleted) throw terminal.await()
    }

    suspend fun <T> receive(events: ReceiveChannel<T>): T {
        throwIfDisconnected()
        val event =
            select<T> {
                terminal.onAwait { throw it }
                events.onReceive { it }
            }
        // A disconnect racing a previously buffered callback must remain terminal.
        throwIfDisconnected()
        return event
    }
}
