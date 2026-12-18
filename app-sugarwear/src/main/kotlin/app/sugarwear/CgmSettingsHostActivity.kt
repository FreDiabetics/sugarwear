package app.sugarwear

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Hosts native settings controls and observes their state while the screen is visible. */
@dagger.hilt.android.AndroidEntryPoint
abstract class CgmSettingsHostActivity : ComponentActivity() {
    private val host by lazy { FrameLayout(this).also(::setContentView) }
    private var pointerDown = false
    private var pendingFinish: Job? = null
    private val settingsSources = mutableListOf<StateFlow<*>>()
    private val deferredRenders = linkedSetOf<() -> Unit>()

    override fun finish() {
        if (pendingFinish?.isActive == true) return
        if (settingsSources.any { isLoading(it.value) }) {
            pendingFinish =
                lifecycleScope.launch {
                    combine(settingsSources.toList()) { values -> values.none(::isLoading) }.first { it }
                    finishWindow()
                }
            return
        }
        finishWindow()
    }

    private fun finishWindow() = super.finish()

    private fun isLoading(value: Any?): Boolean = (value as? CgmSettingsIoState<*>)?.loading == true

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) pointerDown = true
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            pointerDown = false
            renderDeferredChanges()
        }
        return handled
    }

    override fun onStart() {
        super.onStart()
        renderDeferredChanges()
    }

    override fun onStop() {
        pointerDown = false
        super.onStop()
    }

    private fun renderDeferredChanges() {
        val pending = deferredRenders.toList()
        deferredRenders.clear()
        pending.forEach { it() }
    }

    private val loadingSurface by lazy { View(this).apply { setBackgroundColor(android.graphics.Color.BLACK) } }

    internal fun <T> settingsReady(state: CgmSettingsIoState<T>, retry: () -> Unit): Boolean {
        if (state.snapshot != null && state.error == null) return true
        if (state.error == null) {
            showSettingsView(loadingSurface)
            return false
        }
        val root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                val spacing = (24 * resources.displayMetrics.density).toInt()
                setPadding(spacing, spacing, spacing, spacing)
                setBackgroundColor(android.graphics.Color.BLACK)
                addView(
                    TextView(this@CgmSettingsHostActivity).apply {
                        setText(R.string.settings_load_failed)
                        textSize =
                            app.sugarlicious.uishared.WearSettingsUi
                                .textSize(12f)
                        app.sugarlicious.uishared.SystemTypography
                            .apply(this, false)
                        setTextColor(android.graphics.Color.WHITE)
                        gravity = android.view.Gravity.CENTER
                    },
                )
                addView(
                    TextView(this@CgmSettingsHostActivity).apply {
                        setText(R.string.settings_retry)
                        textSize =
                            app.sugarlicious.uishared.WearSettingsUi
                                .textSize(14f)
                        gravity = android.view.Gravity.CENTER
                        minimumHeight = (48 * resources.displayMetrics.density).toInt()
                        app.sugarlicious.uishared.SystemTypography
                            .apply(this, true)
                        setTextColor(android.graphics.Color.WHITE)
                        background =
                            android.graphics.drawable.GradientDrawable().apply {
                                setColor(0xFF363636.toInt())
                                cornerRadius = 26 * resources.displayMetrics.density
                            }
                        setOnClickListener { retry() }
                    },
                )
            }
        showSettingsView(root)
        return false
    }

    /** Bind feature state before mounting the native renderer. Slider values update in place;
     * only structure-changing values should request a rebuild while a gesture is in flight. */
    protected fun <T> bindSettingsState(
        source: StateFlow<T>,
        renderWhen: (T, T) -> Boolean = { old, new -> old != new },
        waitForIdleBeforeClosing: Boolean = true,
        render: () -> Unit,
    ) {
        if (waitForIdleBeforeClosing) settingsSources += source
        lifecycleScope.launch {
            var previous = source.value
            var first = true
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                source.collect { value ->
                    val changed = first || renderWhen(previous, value)
                    first = false
                    previous = value
                    val pending = value as? CgmSettingsIoState<*>
                    if (changed && (pending?.loading != true || pending.snapshot != null || pending.error != null)) {
                        if (pointerDown) deferredRenders += render else render()
                    }
                }
            }
        }
    }

    protected fun showSettingsView(view: View, palette: CgmAppearancePalette? = null) {
        if (palette != null) CgmBottomNavigation.appendAtEnd(this, view, palette)
        if (view.parent === host) return
        (view.parent as? ViewGroup)?.removeView(view)
        host.removeAllViews()
        host.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
}
