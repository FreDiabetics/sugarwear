package app.sugarwear

import androidx.lifecycle.SavedStateHandle
import java.util.UUID
import kotlin.math.roundToInt

internal class G7CalibrationMeasurement private constructor(
    val mgDl: Int,
    val measuredAt: Long,
) {
    fun isRecent(now: Long): Boolean = measuredAt in (now - MAX_MEASUREMENT_AGE_MS)..now

    companion object {
        private const val MAX_MEASUREMENT_AGE_MS = 5 * 60_000L
        private const val MG_DL_PER_MMOL_L = 18.0
        private val rangeMgDl = 40.0..400.0
        private val rangeMmolL = 2.2..22.2

        fun from(draft: FingerstickDraft, now: Long): G7CalibrationMeasurement? {
            val value = parseFingerstickValue(draft.value) ?: return null
            val mgDl =
                when (draft.unit) {
                    "mg/dl" -> value.takeIf { it in rangeMgDl }
                    "mmol/l" -> value.takeIf { it in rangeMmolL }?.times(MG_DL_PER_MMOL_L)
                    else -> return null
                } ?: return null
            return G7CalibrationMeasurement(mgDl.roundToInt(), draft.measuredAt ?: now).takeIf { it.isRecent(now) }
        }
    }
}

internal class G7CalibrationSimulation(
    private val savedState: SavedStateHandle,
) {
    data class Attempt(
        val id: String,
        val sessionId: String,
        val measurement: G7CalibrationMeasurement,
    )

    enum class Result { PENDING, ACCEPTED, REJECTED, UNKNOWN }

    var pending: Attempt? = null
        private set
    private var sessionId = newId()

    var result: Result?
        get() = savedState.get<String>(RESULT_KEY)?.let(Result::valueOf)
        private set(value) {
            savedState[RESULT_KEY] = value?.name
        }

    init {
        if (result == Result.PENDING) result = Result.UNKNOWN
    }

    fun start(measurement: G7CalibrationMeasurement, now: Long): Attempt? {
        if (pending != null || !measurement.isRecent(now)) return null
        return Attempt(newId(), sessionId, measurement).also {
            pending = it
            result = Result.PENDING
        }
    }

    fun reply(attempt: Attempt, accepted: Boolean): Boolean {
        if (pending != attempt) return false
        pending = null
        result = if (accepted) Result.ACCEPTED else Result.REJECTED
        return true
    }

    fun interrupt() {
        if (pending == null) return
        pending = null
        result = Result.UNKNOWN
    }

    fun changeSession() {
        interrupt()
        sessionId = newId()
    }

    private companion object {
        const val RESULT_KEY = "g7CalibrationSimulationResult"

        fun newId(): String = UUID.randomUUID().toString()
    }
}
