package app.sugarwear

import app.sugarlicious.sensor.protocol.CollectorOwner
import kotlinx.coroutines.CompletableDeferred

internal class G7CalibrationCollector {
    data class Target(
        val sensorId: String,
        val sessionId: String,
        val collectorGeneration: Long,
    )

    enum class Result { ACCEPTED, REJECTED, SECOND_MEASUREMENT, DUPLICATE, SENT_UNCONFIRMED, UNKNOWN, NOT_SENT, WAITING }

    class Request(
        val target: Target,
        val measurement: G7CalibrationMeasurement,
    ) {
        val result = CompletableDeferred<Result>()
    }

    private var active: Request? = null
    private var claimed = false

    @Synchronized
    fun hasPending(): Boolean = active != null && !claimed

    @Synchronized
    fun submit(target: Target, measurement: G7CalibrationMeasurement): Request? {
        if (active != null) return null
        return Request(target, measurement).also { active = it }
    }

    @Synchronized
    fun claim(target: Target): Request? {
        val request = active ?: return null
        if (claimed || request.target != target) return null
        claimed = true
        return request
    }

    @Synchronized
    fun finish(request: Request, result: Result) {
        if (active !== request) return
        active = null
        claimed = false
        request.result.complete(result)
    }

    @Synchronized
    fun cancelIfPending(request: Request) {
        if (!claimed) finish(request, Result.NOT_SENT)
    }

    companion object {
        val instance = G7CalibrationCollector()
    }
}

internal fun CgmSensorStateStore.calibrationTarget(): G7CalibrationCollector.Target? =
    synchronized(CgmSensorStateStore.lifecycleLock) {
        val state = read()
        val sensor = state.sensor ?: return@synchronized null
        if (!state.collectorEnabled || state.collectorOwner != CollectorOwner.WATCH || state.pairingAttemptId != null) {
            return@synchronized null
        }
        val sessionId = sensor.sessionId ?: return@synchronized null
        G7CalibrationCollector.Target(sensor.sensorId, sessionId, collectorGeneration())
    }
