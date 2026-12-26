package app.sugarwear

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.doOnLayout
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.uishared.WearSettingsUi
import app.sugarlicious.uishared.graphTextContrast
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val DRAWER_HEIGHT_FRACTION = 0.85f
private const val DRAWER_OPEN_DURATION_MS = 240L
private const val DRAWER_CONTENT_INSET_DP = 14
private const val DRAWER_ITEM_GAP_DP = 4
private const val DRAWER_CARD_CORNER_DP = 16f
private const val DRAWER_SCREEN_EDGE_GAP_DP = 2
private const val DRAWER_ACTION_MIN_HEIGHT_DP = 44
private const val DRAWER_CARD_COLOR = 0xFF2C2C2C.toInt()

/** Bottom overlay showing one alarm episode. */
@SuppressLint("ViewConstructor") // Created in code with the required alarm content.
internal class CgmAlarmDrawer(
    context: Context,
    private val alarm: ViewGroup,
    animateOpening: Boolean,
) : FrameLayout(context) {
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scrim = View(context)
    var isClosing = false
        private set
    private val bottomInset = WearSettingsUi.dp(context, 10)
    private var banner = alarm.findViewWithTag<View>("glucose-alarm-title")
    private var card = alarm.findViewWithTag<View>("alarm-content-card")
    private val acknowledge = alarm.findViewWithTag<View>("alarm-acknowledge")
    private val panel =
        ScrollView(context).apply {
            tag = "overview-alarm-panel"
            background = WearSettingsUi.background(context, Color.BLACK)
            clipToOutline = true
            isClickable = true
            isVerticalScrollBarEnabled = false
            addView(content)
        }

    val scrollPosition: Int get() = panel.scrollY

    /** A reading can change between DOWN and UP. Keep the same touch target for this episode. */
    fun updateDetails(details: ViewGroup) {
        alarm.removeView(banner)
        alarm.removeView(card)
        banner = details.findViewWithTag("glucose-alarm-title")
        card = details.findViewWithTag("alarm-content-card")
        details.removeView(banner)
        details.removeView(card)
        alarm.addView(banner, 0)
        alarm.addView(card, 1)
    }

    fun close(onClosed: () -> Unit) {
        if (isClosing) return
        isClosing = true
        if (!isAttachedToWindow || panel.height == 0) {
            onClosed()
            return
        }
        scrim
            .animate()
            .alpha(0f)
            .setDuration(CGM_DRAWER_CLOSE_MS)
            .start()
        panel.slideCgmDrawerOut((height - panel.top).toFloat(), onClosed)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = isClosing || super.onInterceptTouchEvent(event)

    @SuppressLint("ClickableViewAccessibility") // Closing blocks input; clicks are handled by the native child views.
    override fun onTouchEvent(event: MotionEvent): Boolean = isClosing || super.onTouchEvent(event)

    fun restoreScroll(position: Int) {
        if (position > 0) panel.doOnLayout { panel.scrollTo(0, position) }
    }

    init {
        tag = "overview-alarm-drawer"
        addView(
            scrim.apply {
                setBackgroundColor(0x99000000.toInt())
                isClickable = true
            },
            LayoutParams(MATCH_PARENT, MATCH_PARENT),
        )
        content.setPadding(0, 0, 0, bottomInset)
        content.addView(alarm, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(
            panel,
            LayoutParams(MATCH_PARENT, 0, Gravity.BOTTOM),
        )
        if (animateOpening) {
            panel.visibility = INVISIBLE
            panel.doOnLayout {
                if (isClosing) return@doOnLayout
                panel.translationY = (height - panel.top).toFloat().coerceAtLeast(0f)
                panel.visibility = VISIBLE
                panel
                    .animate()
                    .translationY(0f)
                    .setDuration(DRAWER_OPEN_DURATION_MS)
                    .start()
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val screenWidth = MeasureSpec.getSize(widthMeasureSpec)
        val screenHeight = MeasureSpec.getSize(heightMeasureSpec)
        val height = (screenHeight * DRAWER_HEIGHT_FRACTION).roundToInt()
        val itemWidth =
            if (resources.configuration.isScreenRound && screenWidth > 0 && screenHeight > 0) {
                val radius = minOf(screenWidth, screenHeight) / 2.0
                val centerY = screenHeight / 2.0
                val edgeGap = WearSettingsUi.dp(context, DRAWER_SCREEN_EDGE_GAP_DP)

                fun halfWidthAt(y: Double, radius: Double): Double {
                    val dy = y - centerY
                    return sqrt((radius * radius - dy * dy).coerceAtLeast(0.0))
                }

                val bannerHalfWidth = halfWidthAt((screenHeight - height + alarm.paddingTop).toDouble(), radius)
                // The button is a pill. Fit the centers of its caps inside the display radius minus the cap radius.
                val capRadius = WearSettingsUi.dp(context, DRAWER_ACTION_MIN_HEIGHT_DP) / 2.0
                val capCenterY = screenHeight - bottomInset - capRadius
                val buttonHalfWidth = capRadius + halfWidthAt(capCenterY, (radius - capRadius).coerceAtLeast(0.0))
                val contentWidth = (screenWidth - alarm.paddingLeft - alarm.paddingRight).coerceAtLeast(0)
                ((minOf(bannerHalfWidth, buttonHalfWidth) * 2).toInt() - 2 * edgeGap).coerceIn(0, contentWidth)
            } else {
                MATCH_PARENT
            }
        banner.layoutParams.width = itemWidth
        card.layoutParams.width = itemWidth
        acknowledge.layoutParams.width = itemWidth
        panel.layoutParams.height = height
        val contentHeight = (height - bottomInset).coerceAtLeast(0)
        if (alarm.minimumHeight != contentHeight) alarm.minimumHeight = contentHeight
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

private data class CgmAlarmDrawerDetails(
    val title: String,
    val icon: Int?,
    val bannerColor: Int,
    val description: String? = null,
)

internal fun buildCgmAlarmDrawerContent(
    context: Context,
    alarm: SugarWearAlarmInstance,
    palette: CgmAppearancePalette,
    unit: GlucoseUnit,
    glucoseScalePercent: Int,
    onAcknowledge: () -> Unit,
): ViewGroup {
    val details = alarm.drawerDetails(context, palette)
    val title = if (alarm.state == SugarWearAlarmState.RESOLVED) context.getString(R.string.cgm_overview_alarm_resolved, details.title) else details.title
    val bannerInk = if (alarm.type == SugarWearAlarmType.LOW) Color.WHITE else graphTextContrast(details.bannerColor)
    val card =
        if (alarm.type.usesGlucoseReading) {
            val valueInk = if (cgmAlarmColorRole(alarm.type, liveRange = null) == CgmAppearanceRole.GLUCOSE_HIGH) Color.BLACK else Color.WHITE
            val data =
                alarmGlucoseCircleData(alarm, unit, details.bannerColor, valueInk)
                    .withAppChrome(palette)
                    .copy(
                        valueScalePercent = glucoseScalePercent,
                        backgroundColor = DRAWER_CARD_COLOR,
                        trendColor = Color.WHITE,
                    )
            glucoseAlarmCard(context, data)
        } else {
            alarmDescriptionCard(context, requireNotNull(details.description))
        }
    val inset = WearSettingsUi.dp(context, DRAWER_CONTENT_INSET_DP)
    val gap = WearSettingsUi.dp(context, DRAWER_ITEM_GAP_DP)

    return LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        tag = "glucose-tile-alarm"
        setPadding(inset, gap, inset, 0)
        addView(alarmDrawerBanner(context, title, details.icon, details.bannerColor, bannerInk), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(card, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = gap })
        addView(
            Button(context).apply {
                applyCgmTileActionStyle()
                setText(android.R.string.ok)
                textSize = 16f
                minimumHeight = WearSettingsUi.dp(context, DRAWER_ACTION_MIN_HEIGHT_DP)
                setPadding(gap, gap, gap, gap)
                tag = "alarm-acknowledge"
                setOnClickListener { onAcknowledge() }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap },
        )
    }
}

private fun alarmDrawerBanner(
    context: Context,
    title: String,
    icon: Int?,
    fill: Int,
    ink: Int,
): View =
    LinearLayout(context).apply {
        gravity = Gravity.CENTER
        tag = "glucose-alarm-title"
        background = WearSettingsUi.background(context, fill, DRAWER_CARD_CORNER_DP)
        minimumHeight = WearSettingsUi.dp(context, 32)
        val padding = WearSettingsUi.dp(context, DRAWER_ITEM_GAP_DP)
        setPadding(padding * 2, padding, padding * 2, padding)
        if (icon != null) {
            val iconSize = WearSettingsUi.dp(context, 19)
            addView(cgmNoticeIcon(context, icon, ink), LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = padding })
        }
        addView(
            TextView(context).apply {
                text = title
                setSingleLine()
                ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
                marqueeRepeatLimit = -1
                isSelected = true
                textSize = 16f
                setTextColor(ink)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                includeFontPadding = false
                isAccessibilityHeading = true
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT),
        )
    }

private fun glucoseAlarmCard(context: Context, data: OverviewGlucoseCircleData): View {
    val circle =
        ComposeView(context).apply {
            tag = "glucose-alarm-circle"
            setContent { OverviewGlucoseCircle(data) }
        }
    return object : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val side = minOf(measuredWidth, measuredHeight)
            val sideSpec = View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY)
            circle.measure(sideSpec, sideSpec)
        }
    }.apply {
        tag = "alarm-content-card"
        background = WearSettingsUi.background(context, DRAWER_CARD_COLOR, DRAWER_CARD_CORNER_DP)
        addView(circle, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
    }
}

private fun alarmDescriptionCard(context: Context, description: String): View =
    TextView(context).apply {
        tag = "alarm-content-card"
        text = description
        textSize = 14f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        includeFontPadding = false
        val inset = WearSettingsUi.dp(context, 10)
        setPadding(inset, inset, inset, inset)
        background = WearSettingsUi.background(context, DRAWER_CARD_COLOR, DRAWER_CARD_CORNER_DP)
    }

private fun SugarWearAlarmInstance.drawerDetails(context: Context, palette: CgmAppearancePalette): CgmAlarmDrawerDetails {
    val high = palette.argb(CgmAppearanceRole.GLUCOSE_HIGH)
    val low = palette.argb(CgmAppearanceRole.GLUCOSE_LOW)
    val technical = palette.argb(CgmAppearanceRole.STATUS_TEXT)
    val bluetooth = palette.argb(CgmAppearanceRole.STATUS_ICON)
    val title = cgmAlarmTitle(type)
    val glucoseColor = palette.argb(cgmAlarmColorRole(type, liveRange = null))
    return when (type) {
        SugarWearAlarmType.HIGH -> CgmAlarmDrawerDetails("Hoher Glukosewert", R.drawable.ic_artwork_high, glucoseColor)
        SugarWearAlarmType.LOW -> CgmAlarmDrawerDetails("Tiefer Glukosewert", R.drawable.ic_artwork_low, glucoseColor)
        SugarWearAlarmType.RAPID_RISE -> CgmAlarmDrawerDetails(title, R.drawable.ic_artwork_high, glucoseColor)
        SugarWearAlarmType.URGENT_LOW_SOON -> CgmAlarmDrawerDetails(title, R.drawable.ic_artwork_low_soon, glucoseColor)
        SugarWearAlarmType.URGENT_LOW, SugarWearAlarmType.RAPID_FALL -> CgmAlarmDrawerDetails(title, R.drawable.ic_artwork_low, glucoseColor)
        SugarWearAlarmType.SIGNAL_LOSS -> CgmAlarmDrawerDetails(title, R.drawable.ic_status_signal_loss, technical, "Bleiben Sie in Reichweite des Sensors")
        SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM -> CgmAlarmDrawerDetails("Sensorfehler", R.drawable.ic_artwork_sensor_error, low, "Diese Phase kann bis zu 3h dauern.")
        SugarWearAlarmType.SENSOR_END_24H -> CgmAlarmDrawerDetails(title, R.drawable.ic_sensorend, high, type.lifetimeDescription)
        SugarWearAlarmType.SENSOR_GRACE_START -> CgmAlarmDrawerDetails(title, null, technical, type.lifetimeDescription)
        SugarWearAlarmType.TECHNICAL_WARNING -> technicalDrawerDetails(context, low, technical, bluetooth)
    }
}

private fun SugarWearAlarmInstance.technicalDrawerDetails(
    context: Context,
    low: Int,
    technical: Int,
    bluetooth: Int,
): CgmAlarmDrawerDetails =
    when {
        isBluetoothOffAlarm -> CgmAlarmDrawerDetails("Bluetooth deaktiviert!", R.drawable.ic_artwork_bluetooth, bluetooth, "Bitte aktivieren Sie Ihr Bluetooth in den Einstellungen")
        isBluetoothPermissionAlarm -> CgmAlarmDrawerDetails("Bluetooth-Berechtigung fehlt", R.drawable.ic_artwork_bluetooth, bluetooth, CGM_BLUETOOTH_PERMISSION_HINT)
        isCalibrationRejectedAlarm ->
            CgmAlarmDrawerDetails(
                context.getString(R.string.fingerstick_calibration_failure),
                R.drawable.ic_calibrationdenied,
                low,
                context.getString(R.string.fingerstick_calibration_retry_later),
            )
        else -> CgmAlarmDrawerDetails(cgmAlarmTitle(type), R.drawable.ic_artwork_low, technical, technicalProblemDetail ?: "Bitte den Systemstatus prüfen.")
    }
