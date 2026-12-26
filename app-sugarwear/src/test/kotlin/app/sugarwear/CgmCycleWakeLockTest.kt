package app.sugarwear

import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CgmCycleWakeLockTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun `long scans retain CPU through 120 seconds and cancellation releases the current lock`() =
        runTest {
            val guard = CgmCycleWakeLock(context)
            val cycle =
                launch {
                    guard.acquire(this, 180_000L)
                    try {
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        guard.release()
                    }
                }
            runCurrent()
            val first = ShadowPowerManager.getLatestWakeLock()
            assertTrue(first.isHeld)
            advanceTimeBy(55_000L)
            runCurrent()
            val second = ShadowPowerManager.getLatestWakeLock()
            assertNotSame(first, second)
            assertFalse(first.isHeld)
            assertTrue(second.isHeld)
            advanceTimeBy(65_000L)
            runCurrent()
            val third = ShadowPowerManager.getLatestWakeLock()
            assertFalse(second.isHeld)
            assertTrue(third.isHeld)
            cycle.cancelAndJoin()
            assertFalse(third.isHeld)
            advanceTimeBy(60_000L)
            assertSame(third, ShadowPowerManager.getLatestWakeLock())
        }

    @Test fun `short cycles release immediately and never renew`() =
        runTest {
            val guard = CgmCycleWakeLock(context)
            guard.acquire(this, 180_000L)
            val first: PowerManager.WakeLock = ShadowPowerManager.getLatestWakeLock()
            guard.release()
            advanceTimeBy(60_000L)
            assertFalse(first.isHeld)
            assertSame(first, ShadowPowerManager.getLatestWakeLock())
        }
}
