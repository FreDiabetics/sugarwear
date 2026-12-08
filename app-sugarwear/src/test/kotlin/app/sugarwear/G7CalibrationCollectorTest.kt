package app.sugarwear

import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class G7CalibrationCollectorTest {
    @Test
    fun `a request can only be claimed once by its own sensor session and collector generation`() {
        val queue = G7CalibrationCollector()
        val target = G7CalibrationCollector.Target("sensor", "session", 1)
        val other = target.copy(sessionId = "other")
        val request = checkNotNull(queue.submit(target, checkNotNull(G7CalibrationMeasurement.from(FingerstickDraft("100"), 1_000L))))
        assertNull(queue.claim(other))
        assertNull(queue.claim(target.copy(collectorGeneration = 2)))
        assertSame(request, queue.claim(target))
        assertNull(queue.claim(target))
        assertNull(queue.submit(target, request.measurement))
        queue.finish(request, G7CalibrationCollector.Result.UNKNOWN)
        assertNull(queue.claim(target))
    }
}
