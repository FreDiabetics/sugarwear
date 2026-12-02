package app.sugarwear

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.view.View
import app.sugarlicious.complications.DirectToWatchPreferences
import app.sugarlicious.complications.WatchfaceGraphProfile
import app.sugarlicious.model.CgmGraphSensorIdentity
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.GlucoseSample
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.model.GraphTimeWindow
import app.sugarlicious.uishared.SystemTypography
import app.sugarlicious.uishared.WatchfaceCgmGraphRenderer

internal data class GraphPopupTarget(
    val profile: WatchfaceGraphProfile,
    val argb: Int,
    val inRangeArgb: Int? = null,
    val outlineArgb: Int? = null,
) {
    companion object {
        fun parse(uri: Uri?): GraphPopupTarget? {
            if (uri == null || !uri.isHierarchical || uri.scheme != "app" || uri.host != "sugarwear.watchface-graph" || uri.port != -1 || uri.userInfo != null || uri.fragment != null) return null
            if ("color" !in uri.queryParameterNames || uri.queryParameterNames.any { it !in setOf("color", "inRange", "outline") } || uri.getQueryParameters("color").size != 1) return null
            val profile =
                when (uri.path) {
                    "/orbit" -> WatchfaceGraphProfile.ORBIT
                    "/apex" -> WatchfaceGraphProfile.APEX
                    else -> return null
                }
            val color = uri.getQueryParameter("color") ?: return null
            if (!Regex("FF[0-9A-Fa-f]{6}").matches(color)) return null
            val inRange = uri.getQueryParameter("inRange")
            if (inRange != null && (!Regex("FF[0-9A-Fa-f]{6}").matches(inRange) || uri.getQueryParameters("inRange").size != 1)) return null
            val outline = uri.getQueryParameter("outline")
            if (outline != null && (!Regex("FF[0-9A-Fa-f]{6}").matches(outline) || uri.getQueryParameters("outline").size != 1)) return null
            return GraphPopupTarget(profile, color.toLong(16).toInt(), inRange?.toLong(16)?.toInt(), outline?.toLong(16)?.toInt())
        }
    }
}

internal data class GraphPopupGeometry(
    val widthDp: Float,
    val heightDp: Float,
    val cornerRadiusDp: Float,
)

/** Same physical geometry as SugarWear's cgmGraphTileContentSpec, including its 21-dp header. */
internal fun graphPopupGeometry(screenWidthDp: Int, screenHeightDp: Int): GraphPopupGeometry {
    val shortest = minOf(screenWidthDp.takeIf { it > 0 } ?: 192, screenHeightDp.takeIf { it > 0 } ?: 192)
    val side = shortest * 0.76f
    return GraphPopupGeometry(side, (side - 21f).coerceAtLeast(1f), side * 0.13f)
}

/** Rendering only; the existing overview ViewModel owns source selection and lifecycle. */
@SuppressLint("ViewConstructor") // Created by the activity with a validated, required watchface target.
internal class WatchfaceGraphPopupView(
    context: Context,
    private val target: GraphPopupTarget,
) : View(context) {
    private data class Presentation(
        val samples: List<GlucoseSample>,
        val timeWindow: GraphTimeWindow,
        val settings: GraphSettings,
        val activeIdentity: CgmGraphSensorIdentity?,
        val message: String?,
    )

    private data class GraphSettings(
        val thresholds: CgmThresholds,
        val pointColorThresholds: CgmThresholds,
        val maximumMgDl: Int,
        val displayUnit: GlucoseUnit,
    )

    private val pointColorStore = CgmGraphColorStore(context)
    private val graphPreferences by lazy {
        listOf(DirectToWatchPreferences.NAME, CgmGraphColorStore.PREFERENCES)
            .map { context.getSharedPreferences(it, Context.MODE_PRIVATE) }
    }
    private val graphPreferencesListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshGraphSettings() }
    private var presentation: Presentation? = null
    private val border =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = target.outlineArgb ?: target.argb
            style = Paint.Style.STROKE
        }
    private val messagePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = target.argb
            textAlign = Paint.Align.CENTER
            SystemTypography.apply(this, false)
        }

    init {
        contentDescription = "Glukoseverlauf · ${if (target.profile == WatchfaceGraphProfile.ORBIT) "Orbit" else "ApeX"}"
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        graphPreferences.forEach { it.registerOnSharedPreferenceChangeListener(graphPreferencesListener) }
        refreshGraphSettings()
    }

    override fun onDetachedFromWindow() {
        graphPreferences.forEach { it.unregisterOnSharedPreferenceChangeListener(graphPreferencesListener) }
        super.onDetachedFromWindow()
    }

    private fun refreshGraphSettings() {
        val current = presentation ?: return
        display(current.copy(settings = readGraphSettings()))
    }

    private fun readGraphSettings() =
        GraphSettings(
            thresholds = DirectToWatchPreferences.thresholds(context),
            pointColorThresholds = pointColorStore.readThresholds(),
            maximumMgDl = DirectToWatchPreferences.graphMaximumMgDl(context),
            displayUnit = DirectToWatchPreferences.glucoseUnit(context),
        )

    fun update(value: CgmOverviewState) {
        val samples = normalizeCgmGraphHistory(value.snapshot?.graphReadings.orEmpty()).map { it.toCgmGraphSample() }
        val message =
            when {
                value.failed -> "Graph konnte nicht geladen werden"
                value.now <= 0 -> "Graph wird geladen"
                samples.none { it.measuredAtEpochMs in (value.now - HISTORY_MS)..value.now } -> "Keine Messwerte"
                else -> null
            }
        val next =
            Presentation(
                samples = if (message == null) samples else emptyList(),
                timeWindow = GraphTimeWindow.live(value.now, HISTORY_MS),
                settings = readGraphSettings(),
                activeIdentity = value.snapshot?.activeHistoryIdentity?.let { (sensor, session) -> CgmGraphSensorIdentity(DataSourceId.DEXCOM_G7_WATCH, sensor, session) },
                message = message,
            )
        display(next)
    }

    private fun display(next: Presentation) {
        if (next != presentation) {
            presentation = next
            invalidate()
        }
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        val stroke = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_PT, OUTLINE_WIDTH_PT, resources.displayMetrics)
        border.strokeWidth = stroke
        val inset = stroke / 2f
        val radius = (width * .13f - inset).coerceAtLeast(0f)
        canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, border)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.BLACK)
        val graph = presentation ?: return
        WatchfaceCgmGraphRenderer.render(
            canvas,
            width,
            height,
            graph.samples,
            graph.timeWindow,
            graph.settings.thresholds,
            color = target.argb,
            inRangeColor = target.inRangeArgb,
            semicircle = false,
            showThresholdLabels = true,
            maximumMgDl = graph.settings.maximumMgDl,
            displayUnit = graph.settings.displayUnit,
            showMaximum = true,
            compactLowRange = true,
            showTimeAxis = true,
            pointColorThresholds = graph.settings.pointColorThresholds,
            activeIdentity = graph.activeIdentity,
        )
        graph.message?.let { message ->
            messagePaint.textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
            canvas.drawText(message, width / 2f, height / 2f - (messagePaint.ascent() + messagePaint.descent()) / 2f, messagePaint)
        }
    }

    private companion object {
        const val HISTORY_MS = 90 * 60_000L
        const val OUTLINE_WIDTH_PT = 0.25f
    }
}
