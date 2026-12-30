package app.sugarwear

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.doOnLayout
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.uishared.WearSettingsUi
import app.sugarlicious.uishared.graphTextContrast
import com.google.wear.Sdk
import com.google.wear.input.GestureEvent
import com.google.wear.input.GestureInputManager
import java.util.function.Consumer
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val DRAWER_HEIGHT_FRACTION = 0.85f
private const val DRAWER_OPEN_DURATION_MS = 240L
private const val DRAWER_CONTENT_INSET_DP = 14
private const val DRAWER_ITEM_GAP_DP = 4
private const val DRAWER_GLUCOSE_INSET_DP = 2
private const val DRAWER_TITLE_ICON_DP = 16
private const val DRAWER_TITLE_GAP_DP = 3
private const val DRAWER_CARD_CORNER_DP = 16f
private const val DRAWER_SCREEN_EDGE_GAP_DP = 2
private const val DRAWER_BANNER_HEIGHT_DP = 34
private const val DRAWER_BUTTON_HEIGHT_DP = 40
private const val DRAWER_BUTTON_WIDTH_FRACTION = 0.92f
private const val DRAWER_BOTTOM_CLEARANCE = 0.09f
private const val DRAWER_TITLE_MIN_SP = 12
private const val DRAWER_TITLE_MAX_SP = 16
private const val DRAWER_CARD_COLOR = 0xFF2C2C2C.toInt()

/** Bottom overlay showing one alarm episode. */
@SuppressLint("ViewConstructor") // Created in code with the required alarm content.
internal class CgmAlarmDrawer(
    context: Context,
    private val alarm: ViewGroup,
    animateOpening: Boolean,
) : FrameLayout(context) {
    private val scrim = View(context)
    var isClosing = false
        private set
    private val bannerHeight = WearSettingsUi.dp(context, DRAWER_BANNER_HEIGHT_DP)
    private val buttonHeight = WearSettingsUi.dp(context, DRAWER_BUTTON_HEIGHT_DP)
    private var banner = alarm.findViewWithTag<View>("glucose-alarm-title")
    private var card = alarm.findViewWithTag<View>("alarm-content-card")
    private val acknowledge = alarm.findViewWithTag<View>("alarm-acknowledge")
    private val panel =
        FrameLayout(context).apply {
            tag = "overview-alarm-panel"
            background = WearSettingsUi.background(context, Color.BLACK)
            clipToOutline = true
            isClickable = true
            addView(alarm, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

    private var gestureBinding: AlarmGestureBinding? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (android.os.Build.VERSION.SDK_INT < 37) return
        try {
            gestureBinding = AlarmGestureBinding.register(this)
        } catch (error: NoClassDefFoundError) {
            android.util.Log.i("SugarWearGesture", "Wear SDK is unavailable", error)
        } catch (error: RuntimeException) {
            android.util.Log.w("SugarWearGesture", "Primary action registration failed", error)
        }
    }

    override fun onDetachedFromWindow() {
        gestureBinding?.unregister()
        gestureBinding = null
        super.onDetachedFromWindow()
    }

    internal fun confirmByGesture(): Boolean {
        if (isClosing || !isAttachedToWindow || !hasWindowFocus() || !acknowledge.isShown || !acknowledge.isEnabled) return false
        if (panel.translationY != 0f) return false
        return acknowledge.performClick()
    }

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

    init {
        tag = "overview-alarm-drawer"
        addView(
            scrim.apply {
                setBackgroundColor(0x99000000.toInt())
                isClickable = true
            },
            LayoutParams(MATCH_PARENT, MATCH_PARENT),
        )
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
        val round = resources.configuration.isScreenRound && screenWidth > 0 && screenHeight > 0
        val bottomInset = if (round) (screenHeight * DRAWER_BOTTOM_CLEARANCE).roundToInt() else WearSettingsUi.dp(context, 10)
        if (panel.paddingBottom != bottomInset) panel.setPadding(0, 0, 0, bottomInset)
        val contentWidth = (screenWidth - alarm.paddingLeft - alarm.paddingRight).coerceAtLeast(0)
        val radius = minOf(screenWidth, screenHeight) / 2.0
        val edgeGap = WearSettingsUi.dp(context, DRAWER_SCREEN_EDGE_GAP_DP)

        // The banner and the lower pill meet the round screen at different heights.
        fun widthAt(inset: Int, corner: Double): Int {
            if (!round) return contentWidth
            val distance = screenHeight / 2.0 - inset - corner
            val available = radius - corner
            val halfWidth = corner + sqrt((available * available - distance * distance).coerceAtLeast(0.0))
            return ((halfWidth * 2).toInt() - 2 * edgeGap).coerceIn(0, contentWidth)
        }

        val topInset = screenHeight - height + alarm.paddingTop
        val cardWidth = widthAt(topInset, WearSettingsUi.dp(context, DRAWER_CARD_CORNER_DP.toInt()).toDouble())
        val buttonWidth = minOf(widthAt(bottomInset, buttonHeight / 2.0), (cardWidth * DRAWER_BUTTON_WIDTH_FRACTION).roundToInt())
        banner.layoutParams.height = bannerHeight
        acknowledge.layoutParams.height = buttonHeight
        banner.layoutParams.width = cardWidth
        card.layoutParams.width = cardWidth
        acknowledge.layoutParams.width = buttonWidth
        panel.layoutParams.height = height
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** Subscribe only while this alarm is attached to the foreground window. */
private class AlarmGestureBinding(
    private val manager: GestureInputManager,
    private val drawer: CgmAlarmDrawer,
) {
    private val listener =
        Consumer<GestureEvent> { event ->
            if (event.action == GestureEvent.ACTION_PRIMARY && drawer.confirmByGesture()) {
                manager.notifyGestureConsumed("sugarwear_alarm_confirm", event.action)
            }
        }

    fun unregister() {
        try {
            manager.removeGestureEventListener(listener)
        } catch (error: RuntimeException) {
            android.util.Log.w("SugarWearGesture", "Primary action removal failed", error)
        }
    }

    companion object {
        fun register(drawer: CgmAlarmDrawer): AlarmGestureBinding? {
            if (!Sdk.hasApiFeature(Sdk.FEATURE_WEAR_GESTURE_DETECTION)) {
                android.util.Log.i("SugarWearGesture", "Gesture detection unavailable for apps")
                return null
            }
            val manager = Sdk.getWearManager(drawer.context, GestureInputManager::class.java) ?: return null
            val action = GestureEvent.ACTION_PRIMARY
            val supported = manager.isActionSupported(action)
            android.util.Log.i("SugarWearGesture", "Primary action supported=$supported enabled=${manager.isActionEnabled(action)}")
            if (!supported) return null
            val binding = AlarmGestureBinding(manager, drawer)
            manager.addGestureEventListener(intArrayOf(action), drawer, drawer.context.mainExecutor, binding.listener)
            return binding
        }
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
    circleStyle: GlucoseCircleStyle = GlucoseCircleStyle(),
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
                    ).withCircleStyle(circleStyle)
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
        setPadding(inset, 0, inset, 0)
        val fitGlucoseTitle = alarm.type.usesGlucoseReading && alarm.state != SugarWearAlarmState.RESOLVED
        val banner = alarmDrawerBanner(context, title, details.icon, details.bannerColor, bannerInk, fitGlucoseTitle)
        addView(banner, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(card, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = gap })
        addView(
            Button(context).apply {
                applyCgmTileActionStyle()
                setText(android.R.string.ok)
                textSize = 16f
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
    fitGlucoseTitle: Boolean,
): LinearLayout =
    LinearLayout(context).apply {
        gravity = Gravity.CENTER
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false
        tag = "glucose-alarm-title"
        background = WearSettingsUi.background(context, fill, DRAWER_CARD_CORNER_DP)
        val padding = WearSettingsUi.dp(context, DRAWER_ITEM_GAP_DP)
        setPadding(padding, padding, padding, padding)
        if (icon != null) {
            val iconSize = WearSettingsUi.dp(context, DRAWER_TITLE_ICON_DP)
            val iconGap = WearSettingsUi.dp(context, DRAWER_TITLE_GAP_DP)
            addView(cgmNoticeIcon(context, icon, ink), LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = iconGap })
        }
        addView(
            TextView(context).apply {
                text = title
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.MARQUEE
                marqueeRepeatLimit = -1
                isSelected = true
                if (fitGlucoseTitle) {
                    setAutoSizeTextTypeUniformWithConfiguration(DRAWER_TITLE_MIN_SP, DRAWER_TITLE_MAX_SP, 1, TypedValue.COMPLEX_UNIT_SP)
                } else {
                    textSize = DRAWER_TITLE_MAX_SP.toFloat()
                }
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
            val availableWidth = measuredWidth - paddingLeft - paddingRight
            val availableHeight = measuredHeight - paddingTop - paddingBottom
            val side = minOf(availableWidth, availableHeight).coerceAtLeast(0)
            val spec = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
            circle.measure(spec, spec)
        }
    }.apply {
        val inset = WearSettingsUi.dp(context, DRAWER_GLUCOSE_INSET_DP)
        setPadding(inset, inset, inset, inset)
        tag = "alarm-content-card"
        background = WearSettingsUi.background(context, DRAWER_CARD_COLOR, DRAWER_CARD_CORNER_DP)
        addView(circle, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
    }
}

private fun alarmDescriptionCard(context: Context, description: String): View =
    TextView(context).apply {
        tag = "alarm-content-card"
        text = description
        setAutoSizeTextTypeUniformWithConfiguration(11, 14, 1, TypedValue.COMPLEX_UNIT_SP)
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
        SugarWearAlarmType.URGENT_LOW_SOON -> CgmAlarmDrawerDetails("Bald tief · dringend", R.drawable.ic_artwork_low_soon, glucoseColor)
        SugarWearAlarmType.URGENT_LOW -> CgmAlarmDrawerDetails("Tief · dringend", R.drawable.ic_artwork_low, glucoseColor)
        SugarWearAlarmType.RAPID_FALL -> CgmAlarmDrawerDetails(title, R.drawable.ic_artwork_low, glucoseColor)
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
