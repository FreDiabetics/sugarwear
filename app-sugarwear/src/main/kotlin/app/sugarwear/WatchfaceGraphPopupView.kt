package app.sugarwear

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.net.Uri
import android.view.View
import androidx.compose.ui.geometry.Rect
import androidx.core.content.ContextCompat
import app.sugarlicious.complications.COMPLICATION_CGM_THRESHOLD_PREFERENCES
import app.sugarlicious.complications.DirectToWatchPreferences
import app.sugarlicious.complications.WatchfaceGraphProfile
import app.sugarlicious.complications.complicationCgmThresholds
import app.sugarlicious.model.CgmGraphSensorIdentity
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.GlucoseSample
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.model.GraphTimeWindow
import app.sugarlicious.uishared.SystemTypography
import app.sugarlicious.uishared.WatchfaceCgmGraphRenderer
import app.sugarlicious.uishared.WatchfaceGraphRangeInk

internal data class GraphPopupTarget(
    val profile: WatchfaceGraphProfile,
    val argb: Int,
    val inRangeArgb: Int? = null,
    val outlineArgb: Int? = null,
    val rangeInk: WatchfaceGraphRangeInk? = null,
    val inset: Boolean = false,
    val backgroundArgb: Int = Color.BLACK,
    val texture: String? = null,
    val dialName: String? = null,
) {
    companion object {
        private val legacyApexRangeInk = WatchfaceGraphRangeInk(Color.WHITE, Color.WHITE, Color.WHITE)
        private val opaqueArgb = Regex("FF[0-9A-Fa-f]{6}")

        private fun parseDial(uri: Uri): GraphPopupTarget? {
            if (uri.queryParameterNames != setOf("color", "background")) return null
            val color =
                uri
                    .getQueryParameters("color")
                    .singleOrNull()
                    ?.takeIf(opaqueArgb::matches)
                    ?.toLong(16)
                    ?.toInt() ?: return null
            val background =
                uri
                    .getQueryParameters("background")
                    .singleOrNull()
                    ?.takeIf(opaqueArgb::matches)
                    ?.toLong(16)
                    ?.toInt() ?: return null
            val board = uri.path == "/atlas"
            return GraphPopupTarget(
                profile = if (board) WatchfaceGraphProfile.ATLAS else WatchfaceGraphProfile.ORBIT,
                argb = color,
                outlineArgb = color,
                rangeInk =
                    if (board) {
                        WatchfaceGraphRangeInk(color, color, color, color)
                    } else {
                        WatchfaceGraphRangeInk(0xFFFF4137.toInt(), color, 0xFFFEBA18.toInt())
                    },
                backgroundArgb = background,
                dialName = if (board) "Atlas" else "Pulse",
            )
        }

        fun parse(uri: Uri?): GraphPopupTarget? {
            if (uri == null || !uri.isHierarchical || uri.scheme != "app" || uri.host != "sugarwear.watchface-graph" || uri.port != -1 || uri.userInfo != null || uri.fragment != null) return null
            if (uri.path == "/atlas" || uri.path == "/pulse") return parseDial(uri)
            val profile =
                when (uri.path) {
                    "/orbit" -> WatchfaceGraphProfile.ORBIT
                    "/apex" -> WatchfaceGraphProfile.APEX
                    else -> return null
                }
            if (profile == WatchfaceGraphProfile.ORBIT && uri.getQueryParameters("style") == listOf("normal")) {
                val ink = WatchfaceGraphRangeInk.ORBIT_NORMAL
                val normalInk =
                    when (uri.queryParameterNames) {
                        setOf("style") -> ink
                        setOf("style", "accent") -> {
                            val accent = uri.getQueryParameters("accent").singleOrNull() ?: return null
                            if (!opaqueArgb.matches(accent)) return null
                            ink.copy(guideColor = accent.toLong(16).toInt())
                        }
                        else -> return null
                    }
                return GraphPopupTarget(profile, Color.WHITE, outlineArgb = Color.WHITE, rangeInk = normalInk)
            }
            val baseKeys = setOf("color", "inRange", "outline")
            val keys = if (profile == WatchfaceGraphProfile.APEX) baseKeys + setOf("low", "high", "background") else baseKeys
            val parameters = mutableMapOf<String, Int>()
            var inset = false
            var texture: String? = null
            for (name in uri.queryParameterNames) {
                val value = uri.getQueryParameters(name).singleOrNull() ?: return null
                if (profile == WatchfaceGraphProfile.APEX && name == "inset" && value == "1") {
                    inset = true
                    continue
                }
                if (profile == WatchfaceGraphProfile.APEX && name == "texture" && Regex("0[1-9]|1[0-5]").matches(value)) {
                    texture = value
                    continue
                }
                if (name !in keys || !opaqueArgb.matches(value)) return null
                parameters[name] = value.toLong(16).toInt()
            }
            val color = parameters["color"] ?: return null
            if (profile == WatchfaceGraphProfile.ORBIT) return GraphPopupTarget(profile, color, parameters["inRange"], parameters["outline"])

            val low = parameters["low"]
            val high = parameters["high"]
            if ((low == null) != (high == null)) return null
            val ink = if (low != null && high != null) WatchfaceGraphRangeInk(low, Color.WHITE, high) else legacyApexRangeInk
            return GraphPopupTarget(
                profile,
                Color.WHITE,
                outlineArgb = parameters["outline"] ?: Color.LTGRAY,
                rangeInk = ink,
                inset = inset,
                backgroundArgb = parameters["background"] ?: Color.BLACK,
                texture = texture,
            )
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

private const val WATCHFACE_SIDE = 512f
private const val GRAPH_START = 91f
private const val GRAPH_WIDTH = 330f
private const val APEX_GRAPH_LEFT = 87f
private const val APEX_GRAPH_TOP = 79f
private const val APEX_GRAPH_WIDTH = 338f
private const val APEX_GRAPH_HEIGHT = 104f
private const val ORBIT_GRAPH_HEIGHT = 153f
private const val APEX_INSET_SCALE = 0.91f

/** Projects the WFF graph panel into the translucent popup window's coordinates. */
internal fun graphPopupComplicationBounds(target: GraphPopupTarget, width: Float, height: Float): Rect {
    val dialBounds =
        when (target.dialName) {
            "Atlas" -> Rect(65.25f, 132f, 294.75f, 216f)
            "Pulse" -> Rect(57f, 133.5f, 303f, 256.5f)
            else -> null
        }
    if (dialBounds != null) {
        return Rect(
            dialBounds.left * width / 360f,
            dialBounds.top * height / 360f,
            dialBounds.right * width / 360f,
            dialBounds.bottom * height / 360f,
        )
    }
    val scale = if (target.inset) APEX_INSET_SCALE else 1f
    val inset = WATCHFACE_SIDE * (1f - scale) / 2f
    val apex = target.profile == WatchfaceGraphProfile.APEX
    val graphHeight = if (apex) APEX_GRAPH_HEIGHT else ORBIT_GRAPH_HEIGHT
    val left = if (apex) APEX_GRAPH_LEFT else GRAPH_START
    val top = if (apex) APEX_GRAPH_TOP else GRAPH_START
    val graphWidth = if (apex) APEX_GRAPH_WIDTH else GRAPH_WIDTH
    return Rect(
        left = (left * scale + inset) * (width / WATCHFACE_SIDE),
        top = (top * scale + inset) * (height / WATCHFACE_SIDE),
        right = ((left + graphWidth) * scale + inset) * (width / WATCHFACE_SIDE),
        bottom = ((top + graphHeight) * scale + inset) * (height / WATCHFACE_SIDE),
    )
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
        val thresholds = if (target.profile == WatchfaceGraphProfile.APEX) COMPLICATION_CGM_THRESHOLD_PREFERENCES else CgmGraphColorStore.PREFERENCES
        listOf(DirectToWatchPreferences.NAME, thresholds)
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
        val name = target.dialName ?: if (target.profile == WatchfaceGraphProfile.ORBIT) "Orbit" else "ApeX"
        contentDescription = "Glukoseverlauf · $name"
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
        display(
            current.copy(
                timeWindow = GraphTimeWindow.live(current.timeWindow.liveEdgeEpochMs, historyDuration()),
                settings = readGraphSettings(),
            ),
        )
    }

    private fun readGraphSettings(): GraphSettings {
        val apex = target.profile == WatchfaceGraphProfile.APEX
        val thresholds = if (apex) context.complicationCgmThresholds() else pointColorStore.readThresholds()
        return GraphSettings(
            thresholds = if (apex) thresholds else DirectToWatchPreferences.thresholds(context),
            pointColorThresholds = thresholds,
            maximumMgDl = DirectToWatchPreferences.graphMaximumMgDl(context),
            displayUnit = DirectToWatchPreferences.glucoseUnit(context),
        )
    }

    private fun historyDuration(): Long =
        if (target.profile == WatchfaceGraphProfile.ATLAS) DirectToWatchPreferences.graphHours(context) * 3_600_000L else HISTORY_MS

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
                timeWindow = GraphTimeWindow.live(value.now, historyDuration()),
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

    private val graphTexture: Drawable? by lazy {
        // Older ApeX links may still request the duplicate texture 15.
        val texture = target.texture?.let { if (it == "15") "13" else it } ?: return@lazy null
        try {
            val watchface = context.createPackageContext("app.sugarwear.watchfacepush.apex", 0)

            // ApeX is installed separately, so only its resource name is stable across APKs.
            @SuppressLint("DiscouragedApi")
            val resource = watchface.resources.getIdentifier("ultra_analog_metal_comp_${texture}_small", "drawable", watchface.packageName)
            if (resource == 0) null else ContextCompat.getDrawable(watchface, resource)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(if (target.texture != null) Color.DKGRAY else target.backgroundArgb)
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
            rangeInk = target.rangeInk,
            targetBandColor = if (target.dialName == "Atlas") (target.argb and 0xffffff) or 0x30000000 else null,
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
