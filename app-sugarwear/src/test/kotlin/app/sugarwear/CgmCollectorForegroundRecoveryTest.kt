package app.sugarwear

import android.app.ForegroundServiceStartNotAllowedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CgmCollectorForegroundRecoveryTest {
    @Test
    fun `denied promotion defers recovery exactly once`() {
        val failures = mutableListOf<String?>()
        assertFalse(
            promoteCgmForeground(
                promote = { throw ForegroundServiceStartNotAllowedException("background start denied") },
                onDenied = { failures += it.message },
            ),
        )
        assertEquals(listOf("background start denied"), failures)
    }

    @Test
    fun `successful promotion leaves recovery untouched`() {
        assertTrue(promoteCgmForeground(promote = {}, onDenied = { error("unexpected recovery") }))
    }

    @Test(expected = SecurityException::class)
    fun `unrelated platform errors are not classified as temporary denials`() {
        promoteCgmForeground(promote = { throw SecurityException("permission") }, onDenied = { error("unexpected recovery") })
    }
}
