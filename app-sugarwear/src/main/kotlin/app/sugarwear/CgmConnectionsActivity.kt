package app.sugarwear

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.viewModels

/** Home for sensor management and outgoing integrations, without a second collector. */
@dagger.hilt.android.AndroidEntryPoint
class CgmConnectionsActivity : CgmSettingsHostActivity() {
    private val model by viewModels<CgmConnectionsViewModel>()
    private var scrollView: ScrollView? = null
    private var sensorCard: View? = null
    private var renderedState: CgmConnectionsMenuState? = null
    private val sensorStatePreferences by lazy {
        listOf(CGM_COLLECTOR_PREFERENCES, CgmAlarmCoordinator.PREFERENCES)
            .map { getSharedPreferences(it, Context.MODE_PRIVATE) }
    }
    private val sensorStateListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> model.refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bindSettingsState(model.state, { old, new -> old.snapshot != new.snapshot || old.error != new.error }, waitForIdleBeforeClosing = false, render = ::render)
        render()
    }

    override fun onStart() {
        super.onStart()
        sensorStatePreferences.forEach { it.registerOnSharedPreferenceChangeListener(sensorStateListener) }
    }

    override fun onStop() {
        sensorStatePreferences.forEach { it.unregisterOnSharedPreferenceChangeListener(sensorStateListener) }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        model.refresh()
    }

    private fun render() {
        val loaded = model.state.value
        if (!settingsReady(loaded, model::refresh)) {
            renderedState = null
            return
        }
        val snapshot = checkNotNull(loaded.snapshot)
        val previous = renderedState
        if (previous == snapshot) return
        val palette = snapshot.palette
        renderedState = snapshot
        val sensorView = buildSensorCard(snapshot.sensor, palette)
        val oldCard = sensorCard
        val existingPage = oldCard?.parent as? LinearLayout
        sensorCard = sensorView
        if (previous?.palette == palette && existingPage != null) {
            val index = existingPage.indexOfChild(oldCard)
            existingPage.removeViewAt(index)
            existingPage.addView(sensorView, index, cardSpacing(10))
            return
        }
        val background = palette.settingsArgb(CgmAppearanceRole.MENU_BACKGROUND)
        applyCgmSystemChrome(window, background)
        val oldScrollY = scrollView?.scrollY ?: 0
        val root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                app.sugarlicious.uishared.WearSettingsUi
                    .pagePadding(this)
                setBackgroundColor(background)
                addView(cgmSettingsHeader("Verbindungen", palette), fullWidth())
            }
        root.addView(sensorView, cardSpacing(10))
        root.addView(
            card(palette).apply {
                tag = "connections-share"
                minimumHeight = 48.dp
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                addView(label("Follower Funktion", 14f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY), true))
                setOnClickListener {
                    startActivity(Intent(this@CgmConnectionsActivity, CgmShareSettingsActivity::class.java))
                }
            },
            cardSpacing(10),
        )
        root.addView(
            card(palette).apply {
                tag = "connections-health-placeholder"
                addView(label("Health Connect", 14f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY), true))
            },
            cardSpacing(10),
        )

        scrollView =
            CgmEdgeFadeScrollView(this)
                .apply {
                    isFillViewport = true
                    setBackgroundColor(background)
                    addView(root)
                    post { scrollTo(0, oldScrollY.coerceAtLeast(0)) }
                }.applyCgmEdgeFade()
        showSettingsView(checkNotNull(scrollView), palette)
    }

    private fun buildSensorCard(
        sensor: CgmConnectionsSensorPresentation,
        palette: CgmAppearancePalette,
    ): View =
        card(palette).apply {
            val hasSensor = sensor.status != null
            val details =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label("SENSOR", 9f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY), true))
                    addView(label(sensor.title, 14f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY), true))
                    sensor.status?.let {
                        addView(label(it, 10f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)))
                    }
                }
            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(
                        ImageView(context).apply {
                            setImageResource(sensor.icon)
                            if (sensor.icon == R.drawable.ic_sensor_outline) {
                                setColorFilter(palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY))
                            }
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        },
                        LinearLayout.LayoutParams(32.dp, 32.dp).apply { marginStart = 8.dp },
                    )
                },
                fullWidth(),
            )
            addView(
                segments(sensor.remainingSegments, sensor.lifetimeKnown, sensor.graceAvailable),
                cardSpacing(12),
            )
            sensor.remainingTime?.let {
                addView(
                    label(it, 11f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY), true),
                    cardSpacing(9),
                )
            }
            sensor.toleranceTime?.let {
                addView(label(it, 10f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)), cardSpacing(5))
            }
            tag = if (hasSensor) "connections-manage-sensor" else "connections-start-pairing"
            isFocusable = true
            setOnClickListener {
                if (!hasSensor) {
                    startActivity(
                        Intent(this@CgmConnectionsActivity, CgmWatchActivity::class.java)
                            .putExtra(CgmWatchActivity.EXTRA_OPEN_PAIRING, true),
                    )
                } else {
                    startActivity(Intent(this@CgmConnectionsActivity, CgmSystemStatusActivity::class.java))
                }
            }
        }

    private fun segments(
        remaining: Int,
        known: Boolean,
        graceAvailable: Boolean,
    ): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            tag = "sensor-life-segments"
            addView(
                View(this@CgmConnectionsActivity).apply {
                    tag = "sensor-life-grace-segment"
                    contentDescription = "12h Toleranzzeit"
                    background =
                        GradientDrawable().apply {
                            setColor(if (graceAvailable) 0xFF22EB60.toInt() else 0xFF4A4A50.toInt())
                            cornerRadius = 3.dp.toFloat()
                        }
                },
                LinearLayout.LayoutParams(0, 7.dp, 0.5f).apply {
                    marginStart = 2.dp
                    marginEnd = 2.dp
                },
            )
            repeat(10) { index ->
                addView(
                    View(this@CgmConnectionsActivity).apply {
                        background =
                            GradientDrawable().apply {
                                setColor(if (known && index < remaining) 0xFF22EB60.toInt() else 0xFF4A4A50.toInt())
                                cornerRadius = 3.dp.toFloat()
                            }
                    },
                    LinearLayout.LayoutParams(0, 7.dp, 1f).apply {
                        marginStart = 2.dp
                        marginEnd = 2.dp
                    },
                )
            }
        }

    private fun card(palette: CgmAppearancePalette): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(13.dp, 12.dp, 13.dp, 12.dp)
            background =
                GradientDrawable().apply {
                    setColor(palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE))
                    cornerRadius = 24.dp.toFloat()
                }
        }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            includeFontPadding = false
            textSize =
                app.sugarlicious.uishared.WearSettingsUi
                    .textSize(size)
            setTextColor(color)
            app.sugarlicious.uishared.SystemTypography
                .apply(this, bold)
        }

    private fun fullWidth() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun cardSpacing(top: Int) = fullWidth().apply { topMargin = top.dp }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()
}
