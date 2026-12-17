package app.sugarwear

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.doOnLayout
import app.sugarlicious.uishared.WearSettingsUi
import kotlin.math.roundToInt

private const val DRAWER_HEIGHT_FRACTION = 0.75f
private const val DRAWER_OPEN_DURATION_MS = 240L

/** Bottom overlay with a scrollable surface for all pending alarm episodes. */
internal class CgmAlarmDrawer(
    context: Context,
    private val alarms: List<View>,
    surface: Int,
    dividerColor: Int,
    animateOpening: Boolean,
    onDismiss: () -> Unit,
) : FrameLayout(context) {
    private val entries = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val bottomInset = WearSettingsUi.dp(context, 14)
    private val panel =
        ScrollView(context).apply {
            tag = "overview-alarm-panel"
            background = WearSettingsUi.background(context, surface)
            clipToOutline = true
            isClickable = true
            isVerticalScrollBarEnabled = false
            addView(entries)
        }

    val scrollPosition: Int get() = panel.scrollY

    fun restoreScroll(position: Int) {
        if (position > 0) panel.doOnLayout { panel.scrollTo(0, position) }
    }

    init {
        tag = "overview-alarm-drawer"
        addView(
            View(context).apply {
                setBackgroundColor(0x99000000.toInt())
                contentDescription = context.getString(R.string.cgm_alarm_drawer_close)
                setOnClickListener { onDismiss() }
            },
            LayoutParams(MATCH_PARENT, MATCH_PARENT),
        )
        entries.setPadding(0, 0, 0, bottomInset)
        alarms.forEachIndexed { index, alarm ->
            if (index > 0) {
                entries.addView(
                    View(context).apply { setBackgroundColor(dividerColor) },
                    LinearLayout.LayoutParams(MATCH_PARENT, WearSettingsUi.dp(context, 1)).apply {
                        marginStart = WearSettingsUi.dp(context, 22)
                        marginEnd = marginStart
                    },
                )
            }
            entries.addView(alarm, LinearLayout.LayoutParams(MATCH_PARENT, 0))
        }
        addView(
            panel,
            LayoutParams(MATCH_PARENT, 0, Gravity.BOTTOM),
        )
        if (animateOpening) {
            panel.visibility = INVISIBLE
            panel.doOnLayout {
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
        alarms.forEach { it.layoutParams.height = (height - bottomInset).coerceAtLeast(0) }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
