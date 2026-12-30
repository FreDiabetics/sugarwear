package app.sugarwear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmSensor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class CgmOverviewRepositoryTest {
    @Test fun `visible overview reacts to pending alarms and acknowledgement without polling`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            CgmSensorStateStore(context).save(
                CgmPersistedState(sensor = CgmSensor("test-sensor", "test-session"), collectorEnabled = true),
            )
            CgmAlertPolicyStore.setLocalEnabled(context, true)
            val repository = AndroidCgmOverviewRepository(context, kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler))
            val snapshots = mutableListOf<CgmOverviewSnapshot>()
            backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { repository.observe().collect { snapshots.add(it) } }
            testScheduler.runCurrent()
            assertTrue(snapshots.last().pendingAlarms.isEmpty())
            val now = System.currentTimeMillis()
            CgmAlarmCoordinator.onReading(
                context,
                app.sugarlicious.sensor.protocol
                    .CgmReading("alarm-test", app.sugarlicious.model.DataSourceId.DEXCOM_G7_WATCH, "test-sensor", "test-session", 65.0, now, now),
                now,
            )
            org.robolectric.Shadows
                .shadowOf(android.os.Looper.getMainLooper())
                .idle()
            testScheduler.runCurrent()
            assertTrue(snapshots.last().pendingAlarms.any { it.type == SugarWearAlarmType.LOW })
            CgmAlarmCoordinator.acknowledge(context, SugarWearAlarmType.LOW, now)
            org.robolectric.Shadows
                .shadowOf(android.os.Looper.getMainLooper())
                .idle()
            testScheduler.runCurrent()
            assertTrue(snapshots.last().pendingAlarms.isEmpty())
        }

    @Test fun `subscription reloads durable state rather than database instance flow`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store = CgmSensorStateStore(context)
            store.save(CgmPersistedState(collectorEnabled = false))
            val repository = AndroidCgmOverviewRepository(context, kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler))
            assertFalse(
                repository
                    .observe()
                    .first()
                    .persisted.collectorEnabled,
            )
            store.save(CgmPersistedState(collectorEnabled = true))
            assertTrue(
                repository
                    .observe()
                    .first()
                    .persisted.collectorEnabled,
            )
        }

    @Test fun `broken reading storage reports the failure and retry restores the overview`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dispatcher = kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)
            val model = CollectorViewModel(AndroidCgmOverviewRepository(context, dispatcher), backgroundScope)
            backgroundScope.launch(dispatcher) { model.state.collect {} }
            testScheduler.runCurrent()
            val previous = requireNotNull(model.state.value.snapshot)

            CgmReadingDatabase(context).use { database ->
                database.writableDatabase.execSQL("ALTER TABLE readings RENAME TO unavailable_readings")
                model.retry()
                testScheduler.runCurrent()

                assertEquals(CgmOverviewError.STORAGE_UNAVAILABLE, model.state.value.error)
                assertSame(previous, model.state.value.snapshot)
                database.writableDatabase.execSQL("ALTER TABLE unavailable_readings RENAME TO readings")
            }
            model.retry()
            testScheduler.runCurrent()
            assertNull(model.state.value.error)
            assertNotNull(model.state.value.snapshot)
        }

    @Test fun `lifecycle collection and cancellation cleans up observers and allows resubscription`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store = CgmSensorStateStore(context)
            store.save(CgmPersistedState(collectorEnabled = false))
            val repository = AndroidCgmOverviewRepository(context, kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler))

            val job1 =
                launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
                    repository.observe().collect {}
                }
            testScheduler.runCurrent()
            job1.cancel()
            testScheduler.runCurrent()

            store.save(CgmPersistedState(collectorEnabled = true))

            var secondState: CgmOverviewSnapshot? = null
            val job2 =
                launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
                    repository.observe().collect { secondState = it }
                }
            testScheduler.runCurrent()
            assertNotNull(secondState)
            assertTrue(secondState!!.persisted.collectorEnabled)
            job2.cancel()
            testScheduler.runCurrent()
        }
}
