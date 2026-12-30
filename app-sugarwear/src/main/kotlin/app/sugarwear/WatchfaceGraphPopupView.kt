package app.sugarwear

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.ui.geometry.Rect
import androidx.core.graphics.withTranslation
import app.sugarlicious.complications.AtlasGraphStyle
import app.sugarlicious.complications.COMPLICATION_CGM_THRESHOLD_PREFERENCES
import app.sugarlicious.complications.DirectToWatchPreferences
import app.sugarlicious.complications.WatchfaceGraphProfile
import app.sugarlicious.complications.complicationCgmThresholds
import app.sugarlicious.complications.drawAtlasGlucoseLabel
import app.sugarlicious.complications.drawAtlasGraph
import app.sugarlicious.model.CgmGraphSensorIdentity
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.GlucoseSample
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.model.GraphTimeWindow
import app.sugarlicious.uishared.SystemTypography
import app.sugarlicious.uishared.WatchfaceCgmGraphRenderer
import app.sugarlicious.uishared.WatchfaceGraphRangeInk
import kotlin.math.abs

private val WatchfaceGraphProfile.usesComplicationThresholds: Boolean
    get() = this == WatchfaceGraphProfile.APEX || this == WatchfaceGraphProfile.SIMPLEULTRA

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
    val atlasStyle: AtlasGraphStyle = AtlasGraphStyle.BARS,
    val atlasTitleArgb: Int = argb,
    val atlasValueArgb: Int = Color.WHITE,
) {
    companion object {
        private val legacyApexRangeInk = WatchfaceGraphRangeInk(Color.WHITE, Color.WHITE, Color.WHITE)
        private val opaqueArgb = Regex("FF[0-9A-Fa-f]{6}")

        private fun parseDial(uri: Uri): GraphPopupTarget? {
            val parameters = setOf("color", "background")
            val allowed =
                when (uri.path) {
                    "/atlas" -> parameters + setOf("style", "title", "value")
                    "/pulse" -> parameters + "low"
                    else -> parameters
                }
            if (!allowed.containsAll(uri.queryParameterNames)) return null
            val hasStyle = "style" in uri.queryParameterNames
            val style =
                if (hasStyle) {
                    val name = uri.getQueryParameters("style").singleOrNull() ?: return null
                    AtlasGraphStyle.entries.firstOrNull { it.name.lowercase() == name } ?: return null
                } else {
                    AtlasGraphStyle.BARS
                }

            fun readColor(name: String): Int? =
                uri
                    .getQueryParameters(name)
                    .singleOrNull()
                    ?.takeIf(opaqueArgb::matches)
                    ?.toLong(16)
                    ?.toInt()

            val color = readColor("color") ?: return null
            val background = readColor("background") ?: return null
            val low = if ("low" in uri.queryParameterNames) readColor("low") ?: return null else color
            val title = if ("title" in uri.queryParameterNames) readColor("title") ?: return null else color
            val value = if ("value" in uri.queryParameterNames) readColor("value") ?: return null else Color.WHITE
            val profile =
                when (uri.path) {
                    "/axis" -> WatchfaceGraphProfile.AXIS
                    "/pulse" -> WatchfaceGraphProfile.PULSE
                    "/atlas" -> WatchfaceGraphProfile.ATLAS
                    else -> return null
                }
            return GraphPopupTarget(
                profile = profile,
                argb = color,
                outlineArgb = color,
                rangeInk =
                    when (profile) {
                        WatchfaceGraphProfile.ATLAS -> WatchfaceGraphRangeInk(color, color, color, color)
                        WatchfaceGraphProfile.PULSE -> WatchfaceGraphRangeInk(low, Color.WHITE, color, includeAlarmLimits = true)
                        else -> WatchfaceGraphRangeInk.compact(0xFFFF5C69.toInt(), 0xFFFFD040.toInt())
                    },
                atlasStyle = style,
                atlasTitleArgb = title,
                atlasValueArgb = value,
                backgroundArgb = background,
                dialName = profile.name.lowercase().replaceFirstChar { it.uppercase() },
            )
        }

        fun parse(uri: Uri?): GraphPopupTarget? {
            if (uri == null || !uri.isHierarchical || uri.scheme != "app" || uri.host != "sugarwear.watchface-graph" || uri.port != -1 || uri.userInfo != null || uri.fragment != null) return null
            if (uri.path == "/atlas" || uri.path == "/pulse" || uri.path == "/axis") return parseDial(uri)
            val profile =
                when (uri.path) {
                    "/orbit" -> WatchfaceGraphProfile.ORBIT
                    "/apex" -> WatchfaceGraphProfile.APEX
                    "/simpleultra" -> WatchfaceGraphProfile.SIMPLEULTRA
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
            val keys =
                when (profile) {
                    WatchfaceGraphProfile.SIMPLEULTRA -> setOf("color", "outline", "low", "high", "background")
                    WatchfaceGraphProfile.APEX -> baseKeys + setOf("low", "high", "background")
                    else -> baseKeys
                }
            val parameters = mutableMapOf<String, Int>()
            var inset = false
            var texture: String? = null
            for (name in uri.queryParameterNames) {
                val value = uri.getQueryParameters(name).singleOrNull() ?: return null
                if (profile == WatchfaceGraphProfile.APEX && name == "inset" && value == "1") {
                    inset = true
                    continue
                }
                if (profile == WatchfaceGraphProfile.APEX && name == "texture" && Regex("0[1-9]|1[0-5]|sage").matches(value)) {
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
            val simpleUltra = profile == WatchfaceGraphProfile.SIMPLEULTRA
            val targetColor = if (simpleUltra) color else Color.WHITE
            val ink =
                if (low != null && high != null) {
                    WatchfaceGraphRangeInk(low, targetColor, high)
                } else if (simpleUltra) {
                    WatchfaceGraphRangeInk(color, color, color)
                } else {
                    legacyApexRangeInk
                }
            return GraphPopupTarget(
                profile,
                targetColor,
                outlineArgb = parameters["outline"] ?: Color.LTGRAY,
                rangeInk = ink,
                inset = inset,
                backgroundArgb = parameters["background"] ?: Color.BLACK,
                texture = texture,
                dialName = if (simpleUltra) "Einfach Ultra" else null,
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
private const val APEX_METAL_FIELD_SIZE = 392f
private const val APEX_GRAPH_HEIGHT = 104f
private const val ORBIT_GRAPH_HEIGHT = 153f
private const val APEX_INSET_SCALE = 0.91f

/** Projects the WFF graph panel into the translucent popup window's coordinates. */
internal fun graphPopupComplicationBounds(target: GraphPopupTarget, width: Float, height: Float): Rect {
    val dialBounds =
        when (target.profile) {
            WatchfaceGraphProfile.ATLAS -> Rect(65.25f, 132f, 294.75f, 216f)
            WatchfaceGraphProfile.PULSE -> Rect(115.5f, 210f, 244.5f, 252f)
            WatchfaceGraphProfile.AXIS -> Rect(100.5f, 96.75f, 259.5f, 152.25f)
            WatchfaceGraphProfile.SIMPLEULTRA -> Rect(72f, 65f, 288f, 125f)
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

// The WFF panel is a centered crop of the metallic field. Match its horizontal field of view.
internal fun apexMetallicPaint(bitmap: Bitmap, width: Int, height: Int): Paint {
    val side = maxOf(width, height) * APEX_METAL_FIELD_SIZE / APEX_GRAPH_WIDTH
    val matrix =
        Matrix().apply {
            setScale(side / bitmap.width, side / bitmap.height)
            postTranslate((width - side) / 2f, (height - side) / 2f)
        }
    val texture = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    texture.setLocalMatrix(matrix)
    return Paint(Paint.FILTER_BITMAP_FLAG).apply { shader = texture }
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
        val glucoseMgDl: Double?,
        val trend: app.sugarlicious.model.Trend?,
        val unavailable: Boolean,
    )

    private data class GraphSettings(
        val guideThresholds: CgmThresholds,
        val pointColorThresholds: CgmThresholds,
        val maximumMgDl: Int,
        val displayUnit: GlucoseUnit,
        val rangeInk: WatchfaceGraphRangeInk?,
    )

    private val pointColorStore = CgmGraphColorStore(context)
    private val graphPreferences by lazy {
        val thresholds = if (target.profile.usesComplicationThresholds) COMPLICATION_CGM_THRESHOLD_PREFERENCES else CgmGraphColorStore.PREFERENCES
        listOf(DirectToWatchPreferences.NAME, thresholds, SugarWearAlarmMigration.NEW_PREFERENCES, CgmAppearanceStore.PREFERENCES)
            .map { context.getSharedPreferences(it, Context.MODE_PRIVATE) }
    }
    private val graphPreferencesListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshGraphSettings() }
    private var presentation: Presentation? = null
    private val periods =
        listOf(WatchfaceCgmGraphRenderer.HISTORY_MS) +
            CgmDirectToWatchSettingsStore.HOUR_OPTIONS.map { it * 3_600_000L }
    private var periodIndex = 0
    private var startY = 0f
    private val swipeDistance = ViewConfiguration.get(context).scaledTouchSlop * 2f

    private fun changePeriod(step: Int) {
        val current = presentation ?: return
        periodIndex = (periodIndex + step).mod(periods.size)
        val window = GraphTimeWindow.live(current.timeWindow.liveEdgeEpochMs, periods[periodIndex])
        display(current.copy(timeWindow = window))
        val label = if (periodIndex == 0) "1,5 Stunden" else "${periods[periodIndex] / 3_600_000L} Stunden"
        contentDescription = "Glukoseverlauf · $label"
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> startY = event.y
            MotionEvent.ACTION_UP -> {
                val distance = startY - event.y
                if (abs(distance) >= swipeDistance) {
                    changePeriod(if (distance > 0) 1 else -1)
                } else {
                    performClick()
                }
            }
        }
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL) {
            val rotation = event.getAxisValue(MotionEvent.AXIS_SCROLL)
            if (rotation != 0f) {
                changePeriod(if (rotation < 0f) 1 else -1)
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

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
                timeWindow = GraphTimeWindow.live(current.timeWindow.liveEdgeEpochMs, periods[periodIndex]),
                settings = readGraphSettings(System.currentTimeMillis()),
            ),
        )
    }

    private fun readGraphSettings(now: Long): GraphSettings {
        val guides = cgmGraphAlarmGuides(CgmAlarmSettingsStore.readActive(context, now))
        val thresholds =
            when {
                target.profile.isDialGraph -> guides
                target.profile.usesComplicationThresholds -> context.complicationCgmThresholds()
                else -> pointColorStore.readThresholds()
            }
        return GraphSettings(
            guideThresholds = guides,
            pointColorThresholds = thresholds,
            maximumMgDl = DirectToWatchPreferences.graphMaximumMgDl(context),
            displayUnit = DirectToWatchPreferences.glucoseUnit(context),
            rangeInk =
                if (target.profile == WatchfaceGraphProfile.AXIS) {
                    (context.applicationContext as? SugarWearApplication)?.compactGraphInk() ?: target.rangeInk
                } else {
                    target.rangeInk
                },
        )
    }

    fun update(value: CgmOverviewState) {
        val samples = normalizeCgmGraphHistory(value.snapshot?.graphReadings.orEmpty()).map { it.toCgmGraphSample() }
        val message =
            when {
                value.failed -> "Graph konnte nicht geladen werden"
                value.now <= 0 -> "Graph wird geladen"
                else -> null
            }
        val next =
            Presentation(
                samples = samples,
                timeWindow = GraphTimeWindow.live(value.now, periods[periodIndex]),
                settings = readGraphSettings(value.now),
                activeIdentity = value.snapshot?.activeHistoryIdentity?.let { (sensor, session) -> CgmGraphSensorIdentity(DataSourceId.DEXCOM_G7_WATCH, sensor, session) },
                message = message,
                glucoseMgDl =
                    value.snapshot
                        ?.lastValidReading
                        ?.takeIf { value.now - it.timestampEpochMs in 0 until 15 * 60_000L }
                        ?.glucoseMgDl,
                trend = value.snapshot?.lastValidReading?.trend,
                unavailable = value.snapshot?.lastValidReading?.let { value.now - it.timestampEpochMs !in 0 until CGM_SIGNAL_LOSS_AFTER_MS } ?: true,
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

    private val graphTexture: Paint? by lazy {
        // Older ApeX links may still request the duplicate texture 15.
        val texture = target.texture?.let { if (it == "15") "13" else it } ?: return@lazy null
        try {
            val watchface = context.createPackageContext("app.sugarwear.watchfacepush.apex", 0)

            // ApeX is installed separately, so only its resource name is stable across APKs.
            @SuppressLint("DiscouragedApi")
            val resource = watchface.resources.getIdentifier("apex_graph_metal_$texture", "drawable", watchface.packageName)
            if (resource == 0) return@lazy null
            val bitmap = BitmapFactory.decodeResource(watchface.resources, resource) ?: return@lazy null
            apexMetallicPaint(bitmap, width, height)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(target.backgroundArgb)
        graphTexture?.let(canvas::drawPaint)
        val graph = presentation ?: return
        if (target.profile == WatchfaceGraphProfile.ATLAS) {
            drawAtlasPopup(canvas, graph)
        } else {
            drawDotGraph(canvas, graph)
        }
        graph.message?.let { message ->
            messagePaint.textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
            canvas.drawText(message, width / 2f, height / 2f - (messagePaint.ascent() + messagePaint.descent()) / 2f, messagePaint)
        }
    }

    private fun drawAtlasPopup(canvas: Canvas, graph: Presentation) {
        val margin = width * .06f
        val plotWidth = width - 2f * margin
        val scale = width.toFloat() / WatchfaceGraphProfile.ATLAS.width
        val header =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                SystemTypography.apply(this, emphasized = true)
                textSize = 23f * plotWidth / WatchfaceGraphProfile.ATLAS.width
                color = target.atlasTitleArgb
            }
        canvas.withTranslation(margin, height * .21f) {
            drawText("Glukose", 0f, 0f, header)
            header.textAlign = Paint.Align.RIGHT
            header.color = target.atlasValueArgb
            val value = graph.glucoseMgDl?.let { cgmGlucoseNumber(it, graph.settings.displayUnit) } ?: "—"
            drawAtlasGlucoseLabel(context, this, value, graph.trend.takeIf { graph.glucoseMgDl != null }, plotWidth, 0f, header)
            translate(-margin, height * .06f)
            scale(scale, scale)
            drawAtlasGraph(
                this,
                graph.samples,
                graph.timeWindow,
                graph.settings.guideThresholds,
                graph.activeIdentity,
                selectedStyle = target.atlasStyle,
                ink = target.argb,
                chartHeight = height * .61f / scale,
                popupUnit = graph.settings.displayUnit,
            )
        }
    }

    private fun drawDotGraph(canvas: Canvas, graph: Presentation) {
        val compact = target.profile.isCompactGraph
        WatchfaceCgmGraphRenderer.render(
            canvas,
            width,
            height,
            graph.samples,
            graph.timeWindow,
            graph.settings.guideThresholds,
            color = target.argb,
            inRangeColor = target.inRangeArgb,
            semicircle = false,
            showThresholdLabels = true,
            alwaysShowThresholdGuides = true,
            maximumMgDl = graph.settings.maximumMgDl,
            displayUnit = graph.settings.displayUnit,
            showMaximum = !compact,
            compactLowRange = !compact,
            dynamicScale = compact,
            showTimeAxis = !compact || periodIndex != 0,
            usePopupWindow = true,
            pointColorThresholds = graph.settings.pointColorThresholds,
            activeIdentity = graph.activeIdentity,
            rangeInk =
                when {
                    target.profile == WatchfaceGraphProfile.AXIS -> graph.settings.rangeInk?.copy(guideColor = target.argb)
                    target.profile == WatchfaceGraphProfile.PULSE && graph.unavailable -> graph.settings.rangeInk?.copy(guideColor = 0xFF9E9E9E.toInt())
                    else -> graph.settings.rangeInk
                },
        )
    }

    private companion object {
        const val OUTLINE_WIDTH_PT = 0.25f
    }
}
