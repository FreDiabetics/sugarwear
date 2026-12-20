package app.sugarwear

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import app.sugarlicious.uishared.SystemTypography
import app.sugarlicious.uishared.WearSettingsUi
import kotlin.math.abs

internal const val CGM_DRAWER_CLOSE_MS = 220L

internal fun View.slideCgmDrawerOut(distance: Float, onClosed: () -> Unit) {
    animate().cancel()
    animate()
        .translationY(maxOf(distance, translationY))
        .setInterpolator(AccelerateInterpolator())
        .setDuration(CGM_DRAWER_CLOSE_MS)
        .withEndAction(onClosed)
        .start()
}

internal class CgmSlidingDrawerDialog(
    private val activity: Activity,
) : Dialog(activity) {
    private var panel: View? = null
    var isClosing = false
        private set

    fun setDrawerContent(view: View) {
        panel = view
        setContentView(view)
    }

    override fun dismiss() {
        if (isClosing) return
        val view = panel
        if (!isShowing || activity.isFinishing || activity.isDestroyed || view == null || !view.isAttachedToWindow || view.height == 0) {
            dismissImmediately()
            return
        }
        isClosing = true
        view.slideCgmDrawerOut(view.height.toFloat(), ::dismissImmediately)
    }

    fun dismissImmediately() {
        panel?.animate()?.cancel()
        super.dismiss()
        isClosing = false
    }
}

/** Scrolls the title, content and actions together on small round screens and above the IME. */
internal fun Activity.showCgmSettingsDialog(
    title: String,
    content: View? = null,
    message: String? = null,
    cancel: String? = getString(android.R.string.cancel),
    confirm: String? = null,
    secure: Boolean = false,
    drawerCloseLabel: String? = null,
    centeredConfirmation: Boolean = false,
    onConfirm: ((Dialog) -> Unit)? = null,
): Dialog {
    val palette = CgmAppearanceStore(this).load()
    val background = palette.settingsArgb(CgmAppearanceRole.MENU_BACKGROUND)
    val foreground = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
    val surface = palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE)
    val drawer = drawerCloseLabel?.let { CgmSlidingDrawerDialog(this) }
    val dialog = drawer ?: Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val header = WearSettingsUi.pageHeader(this, title, foreground)
    val page =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(background)
            WearSettingsUi.pagePadding(this)
            if (centeredConfirmation) gravity = Gravity.CENTER
            addView(header)
            content?.let {
                it.background = WearSettingsUi.background(context, surface)
                addView(it)
            }
            message?.let {
                addView(
                    TextView(context).apply {
                        text = it
                        textSize = 15f
                        if (centeredConfirmation) {
                            gravity = Gravity.CENTER
                            updatePadding(bottom = WearSettingsUi.dp(context, 12))
                        }
                        setTextColor(palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY))
                        SystemTypography.apply(this, false)
                    },
                )
            }
        }

    fun action(label: String, color: Int, click: () -> Unit) {
        page.addView(
            Button(this).apply {
                text = label
                WearSettingsUi.actionButton(this, surface, color)
                if (centeredConfirmation) isAllCaps = false
                setOnClickListener { click() }
            },
        )
    }
    if (confirm != null && onConfirm != null) {
        action(confirm, palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY)) { onConfirm(dialog) }
    }
    cancel?.let { action(it, foreground) { dialog.dismiss() } }
    val scroll =
        CgmEdgeFadeScrollView(this)
            .apply {
                setBackgroundColor(background)
                isFillViewport = true
                addView(page)
            }.applyCgmEdgeFade()
    if (drawer != null) header.enableCgmDrawerDismiss(scroll, drawerCloseLabel, drawer)
    ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
        val safeArea = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
        view.updatePadding(safeArea.left, safeArea.top, safeArea.right, safeArea.bottom)
        WindowInsetsCompat.CONSUMED
    }
    if (drawer != null) drawer.setDrawerContent(scroll) else dialog.setContentView(scroll)
    dialog.window?.apply {
        setBackgroundDrawable((if (drawerCloseLabel == null) background else Color.TRANSPARENT).toDrawable())
        WindowCompat.setDecorFitsSystemWindows(this, false)
        if (secure) addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
    dialog.show()
    return dialog
}

@SuppressLint("ClickableViewAccessibility") // Touch dismisses only on a drag; accessibility has its own dismiss action.
private fun View.enableCgmDrawerDismiss(scroll: ScrollView, label: String, drawer: CgmSlidingDrawerDialog) {
    val context = scroll.context
    val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    val dismissDistance = WearSettingsUi.dp(context, 48)
    var downX = 0f
    var downY: Float? = null
    var dragging = false
    ViewCompat.replaceAccessibilityAction(
        this,
        androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_DISMISS,
        label,
    ) { _, _ ->
        drawer.dismiss()
        true
    }
    setOnTouchListener { _, event ->
        if (drawer.isClosing) return@setOnTouchListener true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (scroll.scrollY != 0) return@setOnTouchListener false
                scroll.animate().cancel()
                scroll.translationY = 0f
                downX = event.rawX
                downY = event.rawY
                parent.requestDisallowInterceptTouchEvent(true)
                true
            }
            MotionEvent.ACTION_MOVE -> {
                val startY = downY ?: return@setOnTouchListener false
                val deltaY = event.rawY - startY
                if (deltaY > touchSlop && deltaY > abs(event.rawX - downX)) dragging = true
                if (dragging) scroll.translationY = deltaY.coerceAtLeast(0f)
                true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                if (downY == null) return@setOnTouchListener false
                val wasDragging = dragging
                dragging = false
                downY = null
                parent.requestDisallowInterceptTouchEvent(false)
                if (wasDragging) {
                    val close = event.actionMasked == MotionEvent.ACTION_UP && scroll.translationY >= dismissDistance
                    if (close) {
                        drawer.dismiss()
                    } else {
                        scroll.animate().translationY(0f).start()
                    }
                }
                true
            }
            else -> false
        }
    }
}
