package app.sugarwear

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CgmGattDisconnectSignalTest {
    @Test fun `disconnect releases all pending GATT waits without operation timeout`() =
        runTest {
            val signal = CgmGattDisconnectSignal()
            val channels = List(4) { Channel<Int>(1) }
            val waiters =
                channels.map { channel ->
                    async(start = CoroutineStart.UNDISPATCHED) {
                        runCatching { signal.receive(channel) }.exceptionOrNull()
                    }
                }
            assertTrue(waiters.none { it.isCompleted })
            signal.disconnect(19, 0)
            waiters.forEach { waiter ->
                val error = withTimeout(1_000L) { waiter.await() } as CgmBleException
                assertEquals(CGM_GATT_DISCONNECTED_ERROR_CODE, error.errorCode)
                assertTrue(error.message.contains("status=19"))
                assertTrue(error.recoverable)
            }
            channels.forEach { it.close() }
        }

    @Test fun `terminal disconnect outranks buffered callbacks and retains first cause`() =
        runTest {
            val signal = CgmGattDisconnectSignal()
            val events = Channel<Int>(1)
            events.trySend(7)
            signal.disconnect(19, 0)
            signal.disconnect(133, 0)
            val error = runCatching { signal.receive(events) }.exceptionOrNull() as CgmBleException
            assertTrue(error.message.contains("status=19"))
            events.close()
        }

    @Test fun `new generation receives normally and does not inherit previous disconnect`() =
        runTest {
            val previous = CgmGattDisconnectSignal()
            previous.disconnect(19, 0)
            val current = CgmGattDisconnectSignal()
            val events = Channel<Int>(1)
            events.trySend(42)
            assertFalse(current.isDisconnected)
            assertEquals(42, current.receive(events))
            events.close()
        }
}
