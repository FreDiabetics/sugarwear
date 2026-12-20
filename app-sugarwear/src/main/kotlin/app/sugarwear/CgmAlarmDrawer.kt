package app.sugarwear

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.doOnLayout
import app.sugarlicious.uishared.WearSettingsUi
import kotlin.math.roundToInt

private const val DRAWER_HEIGHT_FRACTION = 0.75f
private const val DRAWER_OPEN_DURATION_MS = 240L

/** Bottom overlay showing one alarm episode. */
@SuppressLint("ViewConstructor") // Created in code with the required alarm content and surface.
internal class CgmAlarmDrawer(
    context: Context,
    private val alarm: View,
    surface: Int,
    animateOpening: Boolean,
) : FrameLayout(context) {
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scrim = View(context)
    var isClosing = false
        private set
    private val bottomInset = WearSettingsUi.dp(context, 14)
    private val panel =
        ScrollView(context).apply {
            tag = "overview-alarm-panel"
            background = WearSettingsUi.background(context, surface)
            clipToOutline = true
            isClickable = true
            isVerticalScrollBarEnabled = false
            addView(content)
        }

    val scrollPosition: Int get() = panel.scrollY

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
        val alarmHeight = if (alarm.layoutParams?.height == WRAP_CONTENT) WRAP_CONTENT else 0
        content.addView(alarm, LinearLayout.LayoutParams(MATCH_PARENT, alarmHeight))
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
        val height = (MeasureSpec.getSize(heightMeasureSpec) * DRAWER_HEIGHT_FRACTION).roundToInt()
        panel.layoutParams.height = height
        val contentHeight = (height - bottomInset).coerceAtLeast(0)
        if (alarm.layoutParams.height == WRAP_CONTENT) {
            if (alarm.minimumHeight != contentHeight) alarm.minimumHeight = contentHeight
        } else {
            alarm.layoutParams.height = contentHeight
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
