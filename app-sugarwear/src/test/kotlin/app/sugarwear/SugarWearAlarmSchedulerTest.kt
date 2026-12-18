package app.sugarwear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SugarWearAlarmSchedulerTest {
    @Test
    fun `scheduling repeat alarms schedules future pending intent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CgmAlarmRepeatScheduler.scheduleAt(context, SugarWearAlarmType.SIGNAL_LOSS, System.currentTimeMillis() + 15 * 60_000L)
        CgmAlarmRepeatScheduler.cancel(context, SugarWearAlarmType.SIGNAL_LOSS)
    }
}
