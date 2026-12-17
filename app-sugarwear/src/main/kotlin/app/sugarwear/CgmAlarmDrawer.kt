package app.sugarwear

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.core.view.doOnLayout
import app.sugarlicious.uishared.WearSettingsUi
import kotlin.math.roundToInt

private const val DRAWER_HEIGHT_FRACTION = 0.88f
private const val DRAWER_OPEN_DURATION_MS = 240L

/** A scroll-independent, bottom-aligned panel for one alarm episode. */
internal class CgmAlarmDrawer(
    context: Context,
    private val card: View,
    animateOpening: Boolean,
    onDismiss: () -> Unit,
) : FrameLayout(context) {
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
        val inset = WearSettingsUi.dp(context, 8)
        addView(
            card,
            LayoutParams(MATCH_PARENT, 0, Gravity.BOTTOM).apply {
                marginStart = inset
                marginEnd = inset
                bottomMargin = inset
            },
        )
        card.isClickable = true
        if (animateOpening) {
            card.visibility = INVISIBLE
            card.doOnLayout {
                card.translationY = (height - card.top).toFloat().coerceAtLeast(0f)
                card.visibility = VISIBLE
                card
                    .animate()
                    .translationY(0f)
                    .setDuration(DRAWER_OPEN_DURATION_MS)
                    .start()
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        card.layoutParams.height = (MeasureSpec.getSize(heightMeasureSpec) * DRAWER_HEIGHT_FRACTION).roundToInt()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
