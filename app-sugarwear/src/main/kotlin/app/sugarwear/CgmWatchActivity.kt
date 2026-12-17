package app.sugarwear

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.core.view.isEmpty
import androidx.core.view.isNotEmpty
import androidx.core.view.updatePadding
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.sugarlicious.model.Trend
import app.sugarlicious.model.WearGlucoseCardStyle
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmSensorState
import app.sugarlicious.uishared.WearSettingsUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val OVERVIEW_TOP_PADDING_DP = 16
private const val OVERVIEW_BOTTOM_PADDING_DP = 30
private const val GRAPH_HEADER_HEIGHT_DP = 40
private const val GRAPH_HEADER_START_PADDING_DP = 12
private const val GRAPH_HEADER_CONTROL_WIDTH_DP = 48
private const val GRAPH_HEADER_CONTENT_TOP_PADDING_DP = 16

internal fun cgmGraphAlarmMenuButton(context: Context, iconColor: Int, action: () -> Unit): ImageButton =
    ImageButton(context).apply {
        background = null
        stateListAnimator = null
        setImageResource(R.drawable.ic_graph_more)
        imageTintList = ColorStateList.valueOf(iconColor)
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = context.getString(R.string.cgm_graph_quick_settings_title)
        tag = "graph-maximum-settings"
        isFocusable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        setPadding(0, WearSettingsUi.dp(context, GRAPH_HEADER_CONTENT_TOP_PADDING_DP), 0, 0)
        setOnClickListener { action() }
    }

internal fun nextDirectGraphHours(current: Int): Int {
    val options = CgmDirectToWatchSettingsStore.HOUR_OPTIONS
    val index = options.indexOf(current)
    return options[if (index < 0) 0 else (index + 1) % options.size]
}

@dagger.hilt.android.AndroidEntryPoint
class CgmWatchActivity : ComponentActivity() {
    private val runtimePermissions =
        registerForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts
                .RequestMultiplePermissions(),
        ) {
            // A system dialog is not a companion-device association. Resume the
            // original pairing request only if Android actually granted both BLE rights.
            pendingPairingPermissionToken?.let { token ->
                pendingPairingPermissionToken = null
                if (CgmSystemAccess.missingBluetoothPermissions(this).isEmpty()) {
                    pairingModel.accessReady(token)
                } else {
                    pairingModel.accessFailed(token, CGM_BLUETOOTH_PERMISSION_HINT)
                }
            }
            overviewModel.retry()
            refreshScreen()
        }
    private val overviewModel by viewModels<CollectorViewModel>()
    private val graphAlarmSettings by viewModels<CgmSettingsAccessViewModel>()
    private var graphSettingsDialog: android.app.Dialog? = null
    private val sensorStatusModel by viewModels<CgmSystemStatusViewModel>()
    private val screenHost by lazy { FrameLayout(this).apply { setBackgroundColor(Color.BLACK) } }
    private var overviewState = CgmOverviewState()
    private val systemBackCallback = android.window.OnBackInvokedCallback { handleSystemBack() }
    private val appearanceStore by lazy { CgmAppearanceStore(this) }
    private val directSettings by lazy { CgmDirectToWatchSettingsStore(this) }
    private var activePalette: CgmAppearancePalette? = null
    private var screenBuilt = false

    @javax.inject.Inject internal lateinit var pairingCommands: AndroidCgmPairingCommands
    private val pairingModel by viewModels<SensorConnectionViewModel>()
    private val pairingStep get() = pairingModel.state.value.step
    private var pairingCodeDraft: String
        get() = pairingModel.state.value.draft
        set(value) = pairingModel.editCode(value)
    private val pairingStartInFlight get() = pairingModel.state.value.startInFlight
    private val pairingAccessPending get() = pairingModel.state.value.accessPending
    private val unlinkFailed get() = pairingModel.state.value.unlinkFailed
    private val unlinkFailureReason get() = pairingModel.state.value.unlinkFailureReason
    private val pairingBondAccessInFlight get() = pairingModel.state.value.bondInFlight
    private val pairingBondAccessFailure get() = pairingModel.state.value.bondFailure
    private val pairingStartedAtEpochMs get() = pairingModel.state.value.startedAt
    private val pairingFailureMessage get() = pairingModel.state.value.failureMessage
    private var claimedPairingEffect: Long? = null
    private var pendingPairingPermissionToken: Long? = null
    internal var connectSensor: (android.content.Context, String) -> Unit
        get() = { _, code -> pairingCommands.connectCommand(code) }
        set(value) {
            val app = applicationContext
            pairingCommands.connectCommand = { value(app, it) }
        }
    private val companionConsent: CgmCompanionConsentLauncher = CgmCompanionConsentLauncher(this) { request, result -> companionBondAccess.onActivityResult(request, result) }
    private val companionBondAccess: CgmCompanionBondAccess by lazy { CgmCompanionBondAccess(this, launchConsent = companionConsent::launch) }
    private var companionAccessClosed = false
    internal var prepareUnlinkAccess: (onReady: () -> Unit, onFailure: (String) -> Unit) -> Unit = { ready, failed ->
        companionBondAccess.ensureForUnlink(ready, failed)
    }
    internal var unlinkSensor: (android.content.Context) -> CgmUnlinkResult
        get() = { pairingCommands.unlinkCommand(true) }
        set(value) {
            val app = applicationContext
            pairingCommands.unlinkCommand = { value(app) }
        }
    internal var executeAssociationTask: (() -> Unit) -> Unit
        get() = pairingCommands.executionOverride ?: { task -> mainHandler.post(task) }
        set(value) {
            pairingCommands.executionOverride = value
        }
    private var pairingErrorCode: String? = null
    private var renderedPairingProgress: CgmPairingProgress? = null
    private var renderedPairingRadio: Pair<Boolean?, Boolean?>? = null
    private var renderedPairingStep: CgmPairingScreenStep? = null
    private var overviewResumed = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var scrollView: ScrollView
    private var stopRequested = false
    private var shownOverviewStatus: String? = null
    private var renderedGlucoseData: OverviewGlucoseCircleData? = null
    private lateinit var glucoseHost: LinearLayout
    private lateinit var graphHost: LinearLayout
    private var fingersticks = emptyList<FingerstickEntry>()
    private var fingerstickLoad: kotlinx.coroutines.Job? = null
    private lateinit var graphView: CgmCollectorGraphView
    private lateinit var graphPeriodPill: TextView
    private val seenAlarmEpisodes = mutableSetOf<String>()
    private var requestedAlarmEpisode: String? = null
    private var alarmDrawer: CgmAlarmDrawer? = null
    private val confirmedAlarmEpisodes = mutableMapOf<SugarWearAlarmType, String>()
    private var openAlarms = emptyList<SugarWearAlarmInstance>()
    private var openAlarmPalette: CgmAppearancePalette? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val state by overviewModel.state.collectAsStateWithLifecycle()
            val pairing by pairingModel.state.collectAsStateWithLifecycle()
            AndroidView(factory = { screenHost }, modifier = Modifier.fillMaxSize(), update = {
                overviewState = state
                if (overviewResumed) {
                    consumePairingEffect(pairing.effect)
                    refreshScreen()
                }
            })
        }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, systemBackCallback)
        val setup = getSharedPreferences("g7_setup", MODE_PRIVATE)
        // Imported pending cycles refer to the old UID's alarms; rearm them for this package.
        CgmRuntimeReconciler.reconcile(this, if (setup.getBoolean("productAccessReview", false)) CgmRuntimeEntryPoint.PACKAGE_REPLACED else CgmRuntimeEntryPoint.WATCH_APP)
        // Pairing credentials must not be copied into the Activity saved-state bundle.
        val restoredStep =
            savedInstanceState?.getString(KEY_PAIRING_STEP)?.let {
                runCatching { CgmPairingScreenStep.valueOf(it) }.getOrNull()
            }
        restoredStep?.let { pairingModel.open(it) }
        stopRequested = savedInstanceState?.getBoolean("offer_stop", false) == true
        consumePairingIntent()
        seenAlarmEpisodes.addAll(savedInstanceState?.getStringArrayList(KEY_SEEN_ALARM_EPISODES).orEmpty())
        requestedAlarmEpisode =
            if (savedInstanceState == null) intent.getStringExtra(EXTRA_OPEN_ALARM_EPISODE) else savedInstanceState.getString(KEY_OPEN_ALARM_EPISODE)
        if (setup.getBoolean("productAccessReview", false)) {
            setup.edit { remove("productAccessReview") }
            val access = CgmSystemAccess.snapshot(this)
            if (!access.bluetoothGranted || !access.notificationsGranted || !access.batteryUnrestricted || !access.exactAlarmsGranted) {
                startActivity(Intent(this, CgmSetupActivity::class.java))
            }
        } else if (!setup.getBoolean("complete", false)) {
            if (CgmSensorStateStore(this).read().sensor != null || CgmCredentialStore(this).read() != null) {
                // Existing installations keep their running sensor; onboarding is for fresh installs.
                setup.edit { putBoolean("complete", true) }
            } else {
                startActivity(Intent(this, CgmSetupActivity::class.java))
            }
        } else {
            requestMissingPermissions()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY_PAIRING_STEP, pairingStep?.name)
        outState.putBoolean("offer_stop", stopRequested)
        outState.putString(KEY_OPEN_ALARM_EPISODE, openAlarms.firstOrNull()?.let(::cgmAlarmEpisodeKey) ?: requestedAlarmEpisode)
        outState.putStringArrayList(KEY_SEEN_ALARM_EPISODES, ArrayList(seenAlarmEpisodes))
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumePairingIntent()
        requestedAlarmEpisode = intent.getStringExtra(EXTRA_OPEN_ALARM_EPISODE)
        if (overviewResumed) refreshScreen()
    }

    private fun consumePairingIntent() {
        if (intent?.getBooleanExtra(EXTRA_SENSOR_UNLINKED, false) == true) {
            intent.removeExtra(EXTRA_SENSOR_UNLINKED)
            stopRequested = false
            pairingModel.resetAfterExternalUnlink()
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_PAIRING, false) == true) {
            intent.removeExtra(EXTRA_OPEN_PAIRING)
            pairingModel.requestOpen()
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch(Dispatchers.IO) { CgmSignalLossMonitor.refreshFromAppStart(applicationContext) }
        overviewResumed = true
        pairingModel.setVisible(true)
        // Rehydrate the separately installed Vigil complication provider as well. This also
        // repairs settings after that package was reinstalled while SugarWear data stayed intact.
        directSettings.sync()
        overviewModel.retry()
        refreshScreen()
        fingerstickLoad?.cancel()
        fingerstickLoad =
            lifecycleScope.launch {
                val entries =
                    try {
                        withContext(Dispatchers.IO) {
                            val since = cgmCollectorGraphWindow(System.currentTimeMillis(), CgmDirectToWatchSettingsStore.HOUR_OPTIONS.max()).startEpochMs
                            FingerstickJournal(applicationContext).use { it.entries(since) }
                        }
                    } catch (error: android.database.SQLException) {
                        android.util.Log.w("SugarWear", "Unable to load fingerstick graph markers", error)
                        return@launch
                    }
                fingersticks = entries
                if (::graphView.isInitialized) graphView.setFingersticks(entries)
            }
    }

    override fun onPause() {
        overviewResumed = false
        pairingModel.setVisible(false)
        super.onPause()
    }

    private fun showScreen(view: View) {
        (view.parent as? ViewGroup)?.removeView(view)
        screenHost.removeAllViews()
        screenHost.addView(view, FrameLayout.LayoutParams(-1, -1))
    }

    private fun refreshScreen() {
        val state =
            overviewState.snapshot?.persisted ?: if (pairingStep != null) {
                CgmPersistedState()
            } else {
                window.clearFlags(FLAG_KEEP_SCREEN_ON)
                screenBuilt = false
                if (overviewState.failed) {
                    val palette = appearanceStore.load()
                    showScreen(
                        label("Anzeigedaten konnten nicht geladen werden. Zum Wiederholen tippen.", 13f, palette.argb(CgmAppearanceRole.MENU_TEXT_PRIMARY)).apply {
                            setOnClickListener { overviewModel.retry() }
                        },
                    )
                } else if (screenHost.isNotEmpty()) {
                    screenHost.removeAllViews()
                }
                return
            }
        val palette = appearanceStore.load()
        pairingModel.sensorChanged(state)
        if (!screenBuilt || palette != activePalette) buildScreen(palette) else refreshLiveContent()
        updatePairingScreenWake(state)
    }

    private fun updatePairingScreenWake(sensor: CgmPersistedState) {
        val pairing = pairingModel.state.value
        val keepScreenOn =
            when (pairing.step) {
                CgmPairingScreenStep.CONNECTING ->
                    pairing.bondFailure == null &&
                        sensor.sensor?.state != CgmSensorState.WARMUP &&
                        !isTerminalCgmPairingFailure(sensor, pairing.startedAt, overviewState.now)
                // CONNECTED is the success screen shown after receiving the first live reading.
                CgmPairingScreenStep.CONNECTED -> true
                CgmPairingScreenStep.ENTER_CODE, null -> false
            }
        window.setFlags(if (keepScreenOn) FLAG_KEEP_SCREEN_ON else 0, FLAG_KEEP_SCREEN_ON)
    }

    private fun renderPairingTile(
        palette: CgmAppearancePalette,
        state: CgmPersistedState,
    ) {
        activePalette = palette
        val background = palette.argb(CgmAppearanceRole.MENU_BACKGROUND)
        applyCgmSystemChrome(window, background)
        val content = CgmPairingTileLayout(this)
        val step = pairingStep ?: CgmPairingScreenStep.ENTER_CODE
        val pairingFailed = pairingBondAccessFailure != null || isTerminalCgmPairingFailure(state, pairingStartedAtEpochMs, System.currentTimeMillis())
        val progress = cgmPairingProgress(state, pairingStartedAtEpochMs, pairingStartInFlight, pairingAccessPending || pairingBondAccessInFlight, pairingBondAccessFailure, overviewPairing = true)
        val accessMessage =
            when {
                state.collectorEnabled && overviewState.snapshot?.bluetoothPermission == false -> "Bluetooth-Berechtigung fehlt. Bitte Geräte in der Nähe für SugarWear erlauben."
                state.collectorEnabled && overviewState.snapshot?.bluetoothEnabled == false -> "Bluetooth deaktiviert! Bitte Bluetooth in den Systemeinstellungen aktivieren."
                else -> null
            }
        renderedPairingProgress = progress
        renderedPairingRadio = overviewState.snapshot?.bluetoothPermission to overviewState.snapshot?.bluetoothEnabled
        if (step == CgmPairingScreenStep.CONNECTED) {
            content.addView(
                ImageView(this).apply {
                    setImageResource(R.drawable.ic_success_check)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(26.dp, 26.dp).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = 6.dp
                },
            )
        }
        content.addView(
            label(
                when (step) {
                    CgmPairingScreenStep.ENTER_CODE -> "Sensorcode eingeben"
                    CgmPairingScreenStep.CONNECTING -> if (pairingFailed) "Verbindung fehlgeschlagen" else accessMessage ?: progress.message
                    CgmPairingScreenStep.CONNECTED -> "Sensor verbunden"
                },
                15f,
                palette.argb(CgmAppearanceRole.MENU_TEXT_PRIMARY),
                true,
            ).apply {
                gravity = Gravity.CENTER
                if (step == CgmPairingScreenStep.CONNECTING) {
                    tag = "pairing-progress-status"
                    setPadding(0, 0, 0, PAIRING_PROGRESS_GAP_DP.dp)
                }
            },
        )
        if (step == CgmPairingScreenStep.CONNECTING) {
            content.addView(
                CgmSensorConnectionProgressView(
                    this,
                    palette.argb(CgmAppearanceRole.MENU_TEXT_PRIMARY),
                    palette.argb(if (pairingFailed) CgmAppearanceRole.GLUCOSE_ERROR else CgmAppearanceRole.MENU_PRIMARY),
                    !pairingFailed && progress.animate,
                    28,
                ),
            )
            if (pairingFailed) {
                content.addView(
                    ImageView(this).apply {
                        setImageResource(R.drawable.ic_pairing_error)
                        contentDescription = "Sensorverbindung fehlgeschlagen"
                    },
                    LinearLayout.LayoutParams(30.dp, 30.dp).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        bottomMargin = 4.dp
                    },
                )
                content.addView(
                    label(
                        pairingBondAccessFailure ?: state.lastError?.safeMessage ?: "Verbindung zum Sensor konnte nicht hergestellt werden",
                        12f,
                        palette.argb(CgmAppearanceRole.GLUCOSE_ERROR),
                        true,
                    ).apply {
                        gravity = Gravity.CENTER
                        setPadding(4.dp, 4.dp, 4.dp, 0)
                    },
                )
            } else if (accessMessage == null) {
                content.addView(
                    label(
                        "Der Sensor wird anhand des Kopplungscodes gesucht.",
                        12f,
                        palette.argb(CgmAppearanceRole.MENU_TEXT_SECONDARY),
                    ).apply {
                        setPadding(4.dp, PAIRING_PROGRESS_GAP_DP.dp, 4.dp, 0)
                    },
                )
            }
            (pairingCodeDraft.takeIf { it.length == 4 } ?: overviewState.snapshot?.pairingCode)?.let { code ->
                content.addView(connectionCodeLabel(code, Color.WHITE))
            }
            if (pairingFailed) {
                content.addView(
                    pairingPill("Erneut versuchen") {
                        pairingModel.retry()
                        refreshScreen()
                    }.apply { isEnabled = !pairingModel.state.value.unlinkInFlight && !pairingStartInFlight },
                )
            }
            content.addView(
                pairingPill("Zurück") {
                    if (pairingAccessPending) {
                        pairingModel.cancelPendingAccess()
                    } else {
                        pairingModel.correctCode()
                    }
                    companionBondAccess.cancel()
                    refreshScreen()
                }.apply { isEnabled = !pairingModel.state.value.unlinkInFlight },
            )
        } else if (step == CgmPairingScreenStep.ENTER_CODE) {
            content.addView(
                ImageView(this).apply {
                    setImageResource(R.drawable.ic_sensor_outline)
                    setColorFilter(palette.argb(CgmAppearanceRole.MENU_TEXT_PRIMARY), PorterDuff.Mode.SRC_IN)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(28.dp, 28.dp).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = PAIRING_CODE_OUTER_GAP_DP.dp
                    bottomMargin = PAIRING_CODE_ICON_GAP_DP.dp
                },
            )
            pairingFailureMessage?.let { message ->
                content.addView(label(message, 11f, palette.argb(CgmAppearanceRole.GLUCOSE_ERROR), true).apply { gravity = Gravity.CENTER })
                if (message == CGM_BLUETOOTH_PERMISSION_HINT) content.addView(bluetoothPermissionsButton())
            }
            val code =
                EditText(this).apply {
                    hint = "0000"
                    inputType = android.text.InputType.TYPE_CLASS_NUMBER
                    isSingleLine = true
                    maxLines = 1
                    includeFontPadding = false
                    minHeight = 0
                    minimumHeight = 0
                    filters = arrayOf(android.text.InputFilter.LengthFilter(4))
                    gravity = Gravity.CENTER
                    textSize = 24f
                    setTextColor(palette.argb(CgmAppearanceRole.MENU_TEXT_PRIMARY))
                    setHintTextColor(palette.argb(CgmAppearanceRole.MENU_TEXT_SECONDARY))
                    this.background = null
                    setPadding(0, 0, 0, 0)
                    letterSpacing = 0.18f
                    setText(pairingCodeDraft)
                    setSelection(text.length)
                    addTextChangedListener(
                        object : android.text.TextWatcher {
                            override fun beforeTextChanged(
                                s: CharSequence?,
                                start: Int,
                                count: Int,
                                after: Int,
                            ) = Unit

                            override fun onTextChanged(
                                s: CharSequence?,
                                start: Int,
                                before: Int,
                                count: Int,
                            ) {
                                pairingCodeDraft =
                                    s?.toString().orEmpty()
                            }

                            override fun afterTextChanged(s: android.text.Editable?) = Unit
                        },
                    )
                    contentDescription = "Vierstelliger G7 Verbindungscode"
                    showSoftInputOnFocus = false
                    setOnClickListener {
                        SugarWearNumberEditor.showText(
                            activity = this@CgmWatchActivity,
                            title = "Sensorcode",
                            current = text?.toString().orEmpty(),
                            inputType = android.text.InputType.TYPE_CLASS_NUMBER,
                            validate = { if (it.length == 4 && it.all(Char::isDigit)) null else "Vier Ziffern eingeben" },
                            onValue = { value ->
                                setText(value)
                                setSelection(value.length)
                            },
                            maxLength = 4,
                        )
                    }
                }
            content.addView(code, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 28.dp).apply { gravity = Gravity.CENTER_HORIZONTAL })
            content.addView(
                pairingPill("Verbinden") {
                    val entered = code.text?.toString().orEmpty()
                    if (!canStartCgmPairing(pairingStep, pairingStartInFlight, entered)) {
                        if (pairingStartInFlight) return@pairingPill
                        code.error = "Bitte genau vier Ziffern eingeben"
                        return@pairingPill
                    }
                    code.isEnabled = false
                    pairingModel.start(entered)
                    refreshScreen()
                }.apply {
                    (layoutParams as LinearLayout.LayoutParams).topMargin = PAIRING_CODE_OUTER_GAP_DP.dp
                },
            )
        }

        if (step == CgmPairingScreenStep.ENTER_CODE) {
            content.addView(
                pairingPill("Zurück") {
                    pairingModel.close()
                    refreshScreen()
                },
            )
        }
        renderedPairingStep = step
        glucoseHost.addView(
            content.viewport().apply {
                tag = "glucose-tile-pairing"
                this.background = rounded(palette.argb(CgmAppearanceRole.MENU_SURFACE), Color.TRANSPARENT, WearGlucoseCardStyle.CARD_RADIUS_DP)
            },
        )
    }

    private fun buildScreen(palette: CgmAppearancePalette) {
        val previousScrollY = if (screenBuilt) scrollView.scrollY else 0
        activePalette = palette
        val background = palette.argb(CgmAppearanceRole.MENU_BACKGROUND)
        applyCgmSystemChrome(window, background)

        val content =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(CGM_OVERVIEW_HORIZONTAL_INSET_DP.dp, OVERVIEW_TOP_PADDING_DP.dp, CGM_OVERVIEW_HORIZONTAL_INSET_DP.dp, OVERVIEW_BOTTOM_PADDING_DP.dp)
                setBackgroundColor(background)
            }

        renderedPairingStep = null
        renderedGlucoseData = null
        glucoseHost =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                tag = "glucose-host"
            }
        glucoseHost.addView(
            ImageView(this).apply {
                tag = "glucose-wordmark"
                setImageResource(R.drawable.sugarwear_wordmark)
                imageTintList = ColorStateList.valueOf(GLUCOSE_WORDMARK_TINT)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(GLUCOSE_WORDMARK_WIDTH_DP.dp, GLUCOSE_WORDMARK_HEIGHT_DP.dp).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = GLUCOSE_WORDMARK_GAP_DP.dp
            },
        )
        content.addView(glucoseHost, cardParams(top = 0))
        graphHost =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                tag = "overview-graph-host"
            }
        content.addView(graphHost, cardParams(top = 0))
        scrollView =
            object : CgmEdgeFadeScrollView(this@CgmWatchActivity) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    layoutOverviewHeader(this, View.MeasureSpec.getSize(widthMeasureSpec), View.MeasureSpec.getSize(heightMeasureSpec))
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                }
            }.apply {
                isFillViewport = true
                setBackgroundColor(background)
                addView(content)
                applyCgmEdgeFade()
            }
        showScreen(scrollView)
        screenBuilt = true
        refreshLiveContent(preserveScroll = false)
        if (previousScrollY > 0 && pairingStep == null) {
            scrollView.post { scrollView.scrollTo(0, previousScrollY) }
        }
    }

    private fun systemAlarmNoticeContent(
        alarm: SugarWearAlarmInstance,
        palette: CgmAppearancePalette,
        description: String,
        icon: Int?,
    ): ViewGroup =
        LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            tag = "glucose-tile-alarm"
            minimumHeight = WearGlucoseCardStyle.CARD_HEIGHT_DP.dp
            setPadding(16.dp, 14.dp, 16.dp, 12.dp)
            if (icon != null) {
                addView(
                    cgmNoticeIcon(this@CgmWatchActivity, icon, redAccent = palette.argb(CgmAppearanceRole.GLUCOSE_LOW)),
                    LinearLayout.LayoutParams(CGM_NOTICE_ICON_SIZE_DP.dp, CGM_NOTICE_ICON_SIZE_DP.dp),
                )
            }
            addView(
                label(alarm.type.titleGerman, 18f, palette.argb(CgmAppearanceRole.MENU_TEXT_PRIMARY), true).apply {
                    gravity = Gravity.CENTER
                },
            )
            addView(
                label(description, 12f, palette.argb(CgmAppearanceRole.MENU_TEXT_SECONDARY)).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, 4.dp, 0, 6.dp)
                },
            )
            addView(
                pill("OK") {
                    confirmOverviewAlarm(alarm)
                }.apply { tag = "alarm-acknowledge" },
            )
        }

    private fun glucoseAlarmContent(alarm: SugarWearAlarmInstance, palette: CgmAppearancePalette): ViewGroup {
        val high = alarm.type == SugarWearAlarmType.HIGH || alarm.type == SugarWearAlarmType.RAPID_RISE
        val fill = palette.argb(if (high) CgmAppearanceRole.GLUCOSE_HIGH else CgmAppearanceRole.GLUCOSE_LOW)
        val ink = if (high) Color.BLACK else Color.WHITE
        val name =
            when (alarm.type) {
                SugarWearAlarmType.LOW -> "Tiefer Glukosewert"
                SugarWearAlarmType.HIGH -> "Hoher Glukosewert"
                else -> cgmAlarmTitle(alarm.type)
            }
        val title = if (alarm.state == SugarWearAlarmState.RESOLVED) getString(R.string.cgm_overview_alarm_resolved, name) else name
        val titleView =
            label(title, 14f, ink, true).apply {
                includeFontPadding = false
                setPadding(0, 0, 0, 0)
            }
        val icon =
            when {
                high -> R.drawable.ic_artwork_high
                alarm.type == SugarWearAlarmType.URGENT_LOW_SOON -> R.drawable.ic_artwork_low_soon
                else -> R.drawable.ic_artwork_low
            }
        val data = alarmGlucoseCircleData(alarm, directSettings.glucoseUnit(), fill, ink)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            tag = "glucose-tile-alarm"
            setPadding(14.dp, 5.dp, 14.dp, 0)
            addView(
                LinearLayout(context).apply {
                    gravity = Gravity.CENTER
                    tag = "glucose-alarm-title"
                    setPadding(8.dp, 4.dp, 8.dp, 4.dp)
                    background = rounded(fill, Color.TRANSPARENT, 12f)
                    val iconSize = titleView.textSize.roundToInt()
                    addView(
                        cgmNoticeIcon(context, icon, ink).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
                        LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = 5.dp },
                    )
                    addView(titleView)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            addView(
                ComposeView(context).apply {
                    tag = "glucose-alarm-circle"
                    setContent { OverviewGlucoseCircle(data) }
                },
                LinearLayout.LayoutParams(100.dp, 0, 1f),
            )
            addView(
                pill("OK") {
                    confirmOverviewAlarm(alarm)
                }.apply { tag = "alarm-acknowledge" },
            )
        }
    }

    private fun buildAlarmContent(alarm: SugarWearAlarmInstance, palette: CgmAppearancePalette): ViewGroup {
        if (alarm.type.usesGlucoseReading) return glucoseAlarmContent(alarm, palette)
        if (alarm.type.isSensorLifetime) {
            return systemAlarmNoticeContent(alarm, palette, requireNotNull(alarm.type.lifetimeDescription), R.drawable.ic_sensorend.takeIf { alarm.type == SugarWearAlarmType.SENSOR_END_24H })
        }
        if (alarm.type == SugarWearAlarmType.TECHNICAL_WARNING && !alarm.isBluetoothOffAlarm && !alarm.isCalibrationRejectedAlarm) {
            return systemAlarmNoticeContent(alarm, palette, alarm.technicalProblemDetail ?: "Bitte den Systemstatus prüfen.", R.drawable.ic_artwork_low)
        }
        val trigger = alarm.triggerGlucoseMgDl?.takeIf(Double::isFinite)
        val thresholds = CgmGraphColorStore(this).readThresholds()
        val role = cgmAlarmColorRole(alarm.type, trigger?.let(thresholds::classify))
        return CgmAlarmFullBleedView(
            this,
            if (alarm.isBluetoothOffAlarm) CgmAlarmArtwork.BLUETOOTH else cgmAlarmArtwork(alarm.type) ?: CgmAlarmArtwork.SENSOR_ERROR,
            glucoseColor = palette.argb(role),
            trendStyle = appearanceStore.trendArrowStyle().renderSpec(),
            frozenGlucoseMgDl = trigger,
            frozenTrend = alarm.triggerTrend?.let { name -> Trend.entries.firstOrNull { it.name == name } },
            titleOverride =
                if (alarm.isBluetoothOffAlarm) {
                    "Bluetooth aus"
                } else if (alarm.type == SugarWearAlarmType.TECHNICAL_WARNING) {
                    cgmAlarmHeadline(alarm.type)
                } else {
                    null
                },
            calibrationFailure = alarm.isCalibrationRejectedAlarm,
            redAccent = palette.argb(CgmAppearanceRole.GLUCOSE_LOW),
            onAcknowledge = {
                confirmOverviewAlarm(alarm)
            },
        ).apply {
            tag = "glucose-tile-alarm"
            minimumHeight = WearGlucoseCardStyle.CARD_HEIGHT_DP.dp
            background = null
        }
    }

    private fun connectionCodeLabel(code: String, color: Int) =
        label(code, 24f, color, true).apply {
            gravity = Gravity.CENTER
            tag = "connection-sensor-code"
            setPadding(0, 6.dp, 0, 6.dp)
        }

    private fun addPausedValue(tile: LinearLayout, historical: CgmReading?, palette: CgmAppearancePalette) {
        tile.addView(
            label(historical?.let { "Letzter Messwert: ${cgmGlucoseWithUnit(it.glucoseMgDl, directSettings.glucoseUnit())}" } ?: "Kein letzter Messwert verfügbar", 12f, palette.argb(CgmAppearanceRole.MENU_TEXT_SECONDARY)).apply {
                gravity = Gravity.CENTER
                tag = "paused-historical-value"
            },
        )
    }

    private fun sensorStatusTile(
        snapshot: CgmOverviewSnapshot,
        display: CgmOverviewPresentation,
        now: Long,
        warningText: String?,
        palette: CgmAppearancePalette,
        signalLossFill: Int? = null,
    ): LinearLayout {
        val signalLossInk = signalLossFill?.let(::overviewGlucoseInkColor)
        val titleColor = signalLossInk ?: palette.argb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
        val detailColor = signalLossInk ?: palette.argb(CgmAppearanceRole.MENU_TEXT_SECONDARY)
        val tile =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = WearGlucoseCardStyle.CARD_HEIGHT_DP.dp
                setPadding(
                    WearGlucoseCardStyle.HORIZONTAL_PADDING_DP.dp,
                    WearGlucoseCardStyle.VERTICAL_PADDING_DP.dp,
                    WearGlucoseCardStyle.HORIZONTAL_PADDING_DP.dp,
                    WearGlucoseCardStyle.VERTICAL_PADDING_DP.dp,
                )
                background =
                    rounded(
                        signalLossFill ?: palette.argb(CgmAppearanceRole.MENU_SURFACE),
                        palette.argb(CgmAppearanceRole.MENU_BORDER),
                        WearGlucoseCardStyle.CARD_RADIUS_DP,
                    )
            }

        val transition = snapshot.transition
        val persisted = snapshot.persisted
        val isPaused = display.mode == CgmOverviewMode.PAUSED
        val noActiveSensor = display.mode == CgmOverviewMode.NO_SENSOR
        val isResumeInFlight = display.mode == CgmOverviewMode.CONNECTING
        val isBluetoothOff = display.mode == CgmOverviewMode.BLUETOOTH_OFF
        val isSensorError = display.mode == CgmOverviewMode.SENSOR_ERROR
        val isSignalLoss = display.mode == CgmOverviewMode.SIGNAL_LOSS
        val iconRes: Int
        val iconTint: Int?
        val titleText: String
        var subtitleText: String? = display.phase.takeUnless { isResumeInFlight }

        when {
            isBluetoothOff -> {
                iconRes = R.drawable.ic_status_bluetooth
                iconTint = palette.argb(CgmAppearanceRole.STATUS_ICON)
                titleText = "Bluetooth\ndeaktiviert!"
                subtitleText = "Bitte aktivieren Sie\nIhr Bluetooth in den\nEinstellungen"
            }
            display.mode == CgmOverviewMode.PERMISSION_REQUIRED -> {
                iconRes = R.drawable.ic_status_bluetooth
                iconTint = palette.argb(CgmAppearanceRole.STATUS_ICON)
                titleText = cgmAlarmTitle(SugarWearAlarmType.TECHNICAL_WARNING)
                subtitleText = CGM_BLUETOOTH_PERMISSION_HINT
            }
            isSensorError -> {
                iconRes = R.drawable.ic_status_sensor_error
                iconTint = null
                titleText = "Sensorfehler!"
                subtitleText = "Diese Phase kann bis zu 3h dauern."
            }
            isSignalLoss -> {
                iconRes = R.drawable.ic_status_signal_loss
                iconTint = signalLossInk
                titleText = "Signalverlust"
                subtitleText = "Bleiben Sie in Reichweite des Sensors"
            }
            isPaused -> {
                iconRes = R.drawable.ic_status_paused
                iconTint = null
                titleText = "Datenempfang pausiert"
            }
            noActiveSensor -> {
                iconRes = R.drawable.ic_status_no_active_sensor
                iconTint = null
                titleText = "Kein Sensor\nverbunden"
            }
            else -> {
                iconRes = app.sugarlicious.uishared.R.drawable.ic_alert
                iconTint = palette.argb(CgmAppearanceRole.GLUCOSE_LOW)
                titleText =
                    if (isResumeInFlight) {
                        "Sensor verbinden"
                    } else {
                        display.phase ?: warningText ?: "Keine aktuellen Daten"
                    }
            }
        }

        val iconSize = if (noActiveSensor) 48.dp else CGM_NOTICE_ICON_SIZE_DP.dp
        tile.addView(
            LinearLayout(this@CgmWatchActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, 4.dp, 0, 4.dp)
                addView(
                    cgmNoticeIcon(this@CgmWatchActivity, iconRes, iconTint, redAccent = palette.argb(CgmAppearanceRole.GLUCOSE_LOW)).apply {
                        visibility = if (isResumeInFlight) View.GONE else View.VISIBLE
                    },
                    LinearLayout.LayoutParams(iconSize, iconSize).apply {
                        bottomMargin = 8.dp
                        gravity = Gravity.CENTER_HORIZONTAL
                    },
                )
                addView(
                    label(titleText, 16f, titleColor, true).apply {
                        gravity = Gravity.CENTER
                    },
                )
                if (!subtitleText.isNullOrBlank() && subtitleText != titleText) {
                    addView(
                        label(subtitleText, 12f, detailColor).apply {
                            gravity = Gravity.CENTER
                            setPadding(0, 4.dp, 0, 0)
                        },
                    )
                }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        if (isResumeInFlight) {
            val phaseText = display.phase.orEmpty()
            val inlineProgress =
                LinearLayout(this@CgmWatchActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(0, 8.dp, 0, 0)

                    addView(
                        CgmSensorConnectionProgressView(this@CgmWatchActivity, palette.argb(CgmAppearanceRole.MENU_TEXT_PRIMARY), palette.argb(CgmAppearanceRole.MENU_PRIMARY), display.animate, 28),
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    )

                    addView(
                        label(phaseText, 16f, palette.argb(CgmAppearanceRole.MENU_TEXT_PRIMARY), true).apply {
                            gravity = Gravity.CENTER
                            setPadding(4.dp, 9.dp, 4.dp, 6.dp)
                        },
                    )
                }
            overviewState.snapshot?.pairingCode?.let { code ->
                inlineProgress.addView(connectionCodeLabel(code, palette.argb(CgmAppearanceRole.MENU_TEXT_SECONDARY)))
            }
            tile.addView(
                inlineProgress,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            if (transition?.action != CgmUiSensorAction.RESUME || !cgmResumeMatchesSession(persisted, transition)) {
                tile.addView(pill("Zurück") { sensorStatusModel.pause() })
            }
        } else if (display.mode == CgmOverviewMode.PERMISSION_REQUIRED) {
            tile.addView(bluetoothPermissionsButton())
        } else if (isPaused) {
            addPausedValue(
                tile,
                overviewState.snapshot?.lastValidReading?.takeIf {
                    cgmReadingBelongsToSession(persisted, it) && it.status == CgmReadingStatus.VALID && !it.displayOnly && it.glucoseMgDl.isFinite() && it.timestampEpochMs <= now
                } ?: display.reading,
                palette,
            )
            val resumeBtn =
                CgmTileActionButton(this@CgmWatchActivity).apply {
                    setText(R.string.cgm_action_resume)
                    setOnClickListener {
                        sensorStatusModel.resumeCollector()
                    }
                    tag = "overview-resume-collector"
                }
            tile.addView(
                resumeBtn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = 10.dp
                },
            )
        } else if (noActiveSensor) {
            val credentialsPresent = snapshot.credentialsPresent
            val hasEstablishedSession = hasCgmSessionValue(persisted, snapshot.lastValidReading ?: persisted.lastReading)
            val unlinkCompleted = pairingModel.state.value.unlinkCompleted
            val canRetrySetup =
                !unlinkCompleted &&
                    persisted.sensor != null &&
                    persisted.sensor?.state != CgmSensorState.ENDED &&
                    (credentialsPresent || hasEstablishedSession)
            val requiresExplicitUnlink = !unlinkCompleted && !canRetrySetup && (persisted.sensor != null || credentialsPresent)
            tile.addView(
                pill(if (requiresExplicitUnlink) "Sensor verwalten" else "Sensor verbinden") {
                    if (pairingModel.state.value.unlinkInFlight) return@pill
                    when {
                        pairingModel.state.value.unlinkCompleted -> pairingModel.open(CgmPairingScreenStep.ENTER_CODE)
                        requiresExplicitUnlink -> startActivity(Intent(this, CgmSystemStatusActivity::class.java))
                        canRetrySetup -> {
                            pairingModel.open(CgmPairingScreenStep.CONNECTING, System.currentTimeMillis())
                            sensorStatusModel.resumeCollector()
                        }
                        else -> pairingModel.open(CgmPairingScreenStep.ENTER_CODE)
                    }
                    refreshScreen()
                }.apply { isEnabled = !pairingModel.state.value.unlinkInFlight },
            )
        }

        if (display.mode in setOf(CgmOverviewMode.SENSOR_ERROR, CgmOverviewMode.SIGNAL_LOSS, CgmOverviewMode.BLUETOOTH_OFF, CgmOverviewMode.PERMISSION_REQUIRED)) {
            overviewState.snapshot?.lastValidReading?.takeIf { cgmReadingBelongsToSession(persisted, it) && it.status == CgmReadingStatus.VALID }?.let {
                tile.addView(
                    label("Letzter Messwert · ${((now - it.timestampEpochMs).coerceAtLeast(0L) / 60_000L)} Min.", 12f, detailColor).apply {
                        gravity = Gravity.CENTER
                        tag = "glucose-status-age"
                    },
                )
            }
        }
        return tile
    }

    private fun bluetoothPermissionsButton(): View =
        pill("Bluetooth-Berechtigung öffnen") {
            startActivity(CgmPermissionsActivity.bluetoothIntent(this))
        }.apply { tag = "overview-bluetooth-permissions" }

    private fun warmupTile(
        presentation: CgmWarmupPresentation,
        palette: CgmAppearancePalette,
    ): LinearLayout {
        fun warmupLabel(text: String, sizeSp: Float, role: CgmAppearanceRole, bold: Boolean): TextView =
            label(text, sizeSp, palette.argb(role), bold).apply {
                includeFontPadding = false
                setPadding(0, 0, 0, 0)
            }

        val tile =
            LinearLayout(this).apply {
                tag = CgmWarmupTokens.CARD_TAG
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = WearGlucoseCardStyle.CARD_HEIGHT_DP.dp
                setPadding(
                    WearGlucoseCardStyle.HORIZONTAL_PADDING_DP.dp,
                    WearGlucoseCardStyle.VERTICAL_PADDING_DP.dp,
                    WearGlucoseCardStyle.HORIZONTAL_PADDING_DP.dp,
                    WearGlucoseCardStyle.VERTICAL_PADDING_DP.dp,
                )
                background =
                    rounded(
                        palette.argb(CgmAppearanceRole.MENU_SURFACE),
                        palette.argb(CgmAppearanceRole.MENU_BORDER),
                        WearGlucoseCardStyle.CARD_RADIUS_DP,
                    )
            }

        if (presentation is CgmWarmupPresentation.CountingDown) {
            tile.addView(
                warmupLabel(
                    presentation.remainingMinutes.toString(),
                    CgmWarmupTokens.COUNTDOWN_TEXT_SP,
                    CgmAppearanceRole.MENU_PRIMARY,
                    true,
                ).apply { setTextColor(WearSettingsUi.accent(context)) },
            )
            tile.addView(
                warmupLabel(
                    getString(R.string.cgm_warmup_minutes),
                    CgmWarmupTokens.DESCRIPTION_TEXT_SP,
                    CgmAppearanceRole.MENU_TEXT_SECONDARY,
                    false,
                ),
            )
        }
        tile.addView(
            warmupLabel(
                getString(R.string.cgm_warmup_card_title),
                17f,
                CgmAppearanceRole.MENU_TEXT_PRIMARY,
                true,
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (presentation is CgmWarmupPresentation.CountingDown) topMargin = CgmWarmupTokens.TEXT_SPACING_DP.dp
            },
        )
        tile.addView(
            warmupLabel(
                getString(R.string.cgm_warmup_card_explanation),
                CgmWarmupTokens.DESCRIPTION_TEXT_SP,
                CgmAppearanceRole.MENU_TEXT_SECONDARY,
                false,
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = CgmWarmupTokens.TEXT_SPACING_DP.dp
            },
        )
        return tile
    }

    private fun refreshLiveContent(preserveScroll: Boolean = true) {
        if (!screenBuilt) {
            refreshScreen()
            return
        }
        val palette = appearanceStore.load()
        if (palette != activePalette) {
            buildScreen(palette)
            return
        }
        val snapshot = overviewState.snapshot ?: fallbackOverviewSnapshot()
        val revealPairing =
            pairingStep != null &&
                renderedPairingStep == null &&
                !(pairingStep == CgmPairingScreenStep.CONNECTING && snapshot.persisted.sensor?.state == CgmSensorState.WARMUP)
        val tileAlarm = snapshot.pendingAlarms.firstOrNull { it.type.usesGlucoseReading }
        var revealOverviewStatus = false
        preserveScrollPosition(preserveScroll && !revealPairing) {
            val state = snapshot.persisted
            val pillState = deriveCgmStatusPillState(state, snapshot.credentialsPresent, overviewState.now, snapshot.lastValidReading)

            val warning =
                if (overviewState.failed) {
                    "Anzeigedaten konnten nicht geladen werden"
                } else if (state.sensor != null && state.lastReading?.status == CgmReadingStatus.VALID && pillState != CgmStatusPillState.PAUSED && pillState != CgmStatusPillState.SENSOR_ERROR) {
                    null
                } else {
                    cgmSensorWarning(pillState, state.lastReading?.status == CgmReadingStatus.VALID)
                }
            val now = overviewState.now.takeIf { it > 0L } ?: System.currentTimeMillis()
            val warmup = CgmWarmupPolicy.evaluate(state, snapshot.lastValidReading, now)
            val display =
                cgmOverviewPresentation(
                    state,
                    snapshot.credentialsPresent,
                    snapshot.transition,
                    now,
                    snapshot.bluetoothEnabled,
                    snapshot.bluetoothPermission,
                    snapshot.lastValidReading,
                )
            val signalLossFill = if (display.mode == CgmOverviewMode.SIGNAL_LOSS) signalLossFill(snapshot, now, palette) else null
            val replacement =
                when {
                    unlinkFailed ->
                        LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER
                            minimumHeight = WearGlucoseCardStyle.CARD_HEIGHT_DP.dp
                            setPadding(10.dp, 8.dp, 10.dp, 8.dp)
                            background = rounded(palette.argb(CgmAppearanceRole.MENU_SURFACE), Color.TRANSPARENT, WearGlucoseCardStyle.CARD_RADIUS_DP)
                            addView(label("Entkopplung durch Android nicht bestätigt. Sensor bleibt pausiert und kann nicht als vollständig getrennt gelten. Auf Samsung-Uhren sind BLE-Geräte im Bluetooth-Menü oft nicht sichtbar; bitte die Entkopplung hier erneut versuchen. Die Glukosehistorie bleibt erhalten.", 11f, palette.argb(CgmAppearanceRole.GLUCOSE_ERROR)))
                            unlinkFailureReason?.let { addView(label(it, 11f, palette.argb(CgmAppearanceRole.GLUCOSE_ERROR))) }
                            addView(pill("Entkopplung erneut versuchen") { performSensorUnlink() })
                        }
                    stopRequested || pairingModel.state.value.offerStop ->
                        LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER
                            tag = "glucose-tile-unlinked"
                            minimumHeight = WearGlucoseCardStyle.CARD_HEIGHT_DP.dp
                            setPadding(10.dp, 8.dp, 10.dp, 8.dp)
                            background = rounded(palette.argb(CgmAppearanceRole.MENU_SURFACE), Color.TRANSPARENT, WearGlucoseCardStyle.CARD_RADIUS_DP)
                            addView(label("Sensor getrennt", 18f, palette.argb(CgmAppearanceRole.MENU_TEXT_PRIMARY), true))
                            addView(pill("App Stoppen") { finishAffinity() })
                            addView(
                                pill("Zurück") {
                                    stopRequested = false
                                    pairingModel.dismissStop()
                                    refreshLiveContent()
                                },
                            )
                        }
                    warmup != CgmWarmupPresentation.NotWarmingUp &&
                        display.mode in setOf(CgmOverviewMode.LIVE, CgmOverviewMode.CONNECTING, CgmOverviewMode.SIGNAL_LOSS) -> warmupTile(warmup, palette)
                    display.mode != CgmOverviewMode.LIVE || overviewState.failed -> sensorStatusTile(snapshot, display, now, warning, palette, signalLossFill)
                    else -> null
                }
            val statusKey = replacement?.let { "${display.mode}:${display.phase}:$unlinkFailed:$stopRequested" }
            revealOverviewStatus = statusKey != null && statusKey != shownOverviewStatus && pairingStep == null
            shownOverviewStatus = statusKey
            renderOverviewGlucose(snapshot, display, now, palette, tileAlarm, replacement)

            CgmBottomNavigation.appendAtEnd(this, scrollView, palette, detailOpen = pairingStep != null)
            screenHost.findViewWithTag<View>("glucose-quiet-mode")?.let(screenHost::removeView)
            snapshot.alarmSettings?.quietModeAt(overviewState.now)?.let(::showQuietModeBadge)

            if (graphHost.isEmpty()) {
                graphHost.addView(graphHeader(palette))
                graphHost.addView(graphTile(snapshot.graphReadings, palette), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, CGM_OVERVIEW_GRAPH_HEIGHT_DP.dp))
            }
            updateGraphOnly(preserveScroll = false)
            renderOverviewAlarms(snapshot.pendingAlarms, palette)
            if (pairingStep == null && intent.getBooleanExtra(EXTRA_OPEN_GRAPH_SETTINGS, false)) {
                intent.removeExtra(EXTRA_OPEN_GRAPH_SETTINGS)
                showGraphSettings()
            }
        }
        if (revealPairing || revealOverviewStatus) scrollView.post { scrollView.scrollTo(0, 0) }
    }

    private fun signalLossFill(snapshot: CgmOverviewSnapshot, now: Long, palette: CgmAppearancePalette): Int? {
        val settings = snapshot.alarmSettings?.let { it.forProfile(it.activeProfile(now).profile) }
        return overviewGlucoseRangeFill(latestOverviewGlucoseReading(snapshot, now), settings, palette)
    }

    private fun confirmOverviewAlarm(alarm: SugarWearAlarmInstance) {
        confirmedAlarmEpisodes[alarm.type] = cgmAlarmEpisodeKey(alarm)
        CgmAlarmCoordinator.acknowledgeEpisode(this, alarm)
        renderOverviewAlarms(CgmAlarmCoordinator.overviewNotices(this), appearanceStore.load())
        overviewModel.retry()
    }

    private fun renderOverviewAlarms(pending: List<SugarWearAlarmInstance>, palette: CgmAppearancePalette) {
        if (!overviewResumed) return

        val current = pending.filterNot { confirmedAlarmEpisodes[it.type] == cgmAlarmEpisodeKey(it) }
        // A refresh without notices must not dismiss an alarm that is already on screen.
        val retained =
            openAlarms.filterNot { previous ->
                confirmedAlarmEpisodes[previous.type] == cgmAlarmEpisodeKey(previous) ||
                    current.any { it.type == previous.type || (it.type.usesGlucoseReading && previous.type.usesGlucoseReading) }
            }
        val notices = (current + retained).associateBy(::cgmAlarmEpisodeKey)
        seenAlarmEpisodes.retainAll(notices.keys)
        val requested = requestedAlarmEpisode?.let(notices::get)
        if (requested != null) requestedAlarmEpisode = null
        val previousEpisode = openAlarms.firstOrNull()?.let(::cgmAlarmEpisodeKey)
        val alarm =
            requested
                ?: previousEpisode?.let(notices::get)
                ?: notices.entries.firstOrNull { it.key !in seenAlarmEpisodes }?.value
                ?: notices.values.firstOrNull().takeIf { alarmDrawer?.let { !it.isClosing } == true }
        if (alarm == null) {
            closeAlarmDrawer()
            return
        }

        val episode = cgmAlarmEpisodeKey(alarm)
        val ordered = listOf(alarm) + notices.filterKeys { it != episode }.values
        if (alarmDrawer?.parent === screenHost && openAlarms == ordered && openAlarmPalette == palette) {
            alarmDrawer?.bringToFront()
            return
        }
        graphSettingsDialog?.dismiss()
        val sameEpisodes = openAlarms.map(::cgmAlarmEpisodeKey) == ordered.map(::cgmAlarmEpisodeKey)
        val scrollPosition = alarmDrawer?.scrollPosition?.takeIf { sameEpisodes && requested == null } ?: 0
        alarmDrawer?.let(screenHost::removeView)
        seenAlarmEpisodes.addAll(notices.keys)
        openAlarms = ordered
        openAlarmPalette = palette
        val contents = ordered.map { buildAlarmContent(it, palette) }
        val drawer =
            CgmAlarmDrawer(
                this,
                contents,
                palette.argb(CgmAppearanceRole.MENU_SURFACE),
                palette.argb(CgmAppearanceRole.MENU_BORDER),
                animateOpening = previousEpisode == null || requested != null,
            )
        alarmDrawer = drawer
        drawer.restoreScroll(scrollPosition)
        scrollView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        screenHost.addView(drawer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun closeAlarmDrawer() {
        val drawer = alarmDrawer ?: return
        openAlarms = emptyList()
        drawer.close {
            screenHost.removeView(drawer)
            if (alarmDrawer === drawer) {
                alarmDrawer = null
                if (::scrollView.isInitialized) scrollView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            }
        }
    }

    private fun renderOverviewGlucose(
        snapshot: CgmOverviewSnapshot,
        display: CgmOverviewPresentation,
        now: Long,
        palette: CgmAppearancePalette,
        alarm: SugarWearAlarmInstance?,
        replacement: View?,
    ) {
        val step = pairingStep
        if (step != null && !(step == CgmPairingScreenStep.CONNECTING && replacement?.tag == CgmWarmupTokens.CARD_TAG)) {
            val progress =
                cgmPairingProgress(
                    snapshot.persisted,
                    pairingStartedAtEpochMs,
                    pairingStartInFlight,
                    pairingAccessPending || pairingBondAccessInFlight,
                    pairingBondAccessFailure,
                    overviewPairing = true,
                )
            val radio = snapshot.bluetoothPermission to snapshot.bluetoothEnabled
            val progressUnchanged = renderedPairingProgress == progress && renderedPairingRadio == radio
            val unchanged = renderedPairingStep == step && pairingErrorCode == pairingFailureMessage && (step == CgmPairingScreenStep.ENTER_CODE || progressUnchanged)
            if (!unchanged) {
                if (glucoseHost.childCount > 1) glucoseHost.removeViewAt(1)
                renderPairingTile(palette, snapshot.persisted)
                pairingErrorCode = pairingFailureMessage
            }
            renderedGlucoseData = null
            return
        }

        if (replacement != null) {
            if (glucoseHost.childCount > 1) glucoseHost.removeViewAt(1)
            renderedPairingStep = null
            renderedGlucoseData = null
            val content =
                if (display.mode == CgmOverviewMode.CONNECTING && replacement.tag != CgmWarmupTokens.CARD_TAG) {
                    replacement
                } else {
                    overviewStatusWithHeader(replacement, palette)
                }
            glucoseHost.addView(content)
            return
        }

        val data =
            overviewGlucoseForStatus(
                display,
                snapshot,
                CgmGraphColorStore(this).readThresholds(),
                now,
                lowColor = palette.argb(CgmAppearanceRole.GLUCOSE_LOW),
                highColor = palette.argb(CgmAppearanceRole.GLUCOSE_HIGH),
                alarm = alarm,
                displayUnit = directSettings.glucoseUnit(),
                targetColor = palette.argb(CgmAppearanceRole.MENU_SURFACE),
            )?.copy(valueScalePercent = appearanceStore.tileGlucoseScalePercent())
        if (renderedPairingStep == null && renderedGlucoseData == data && (data != null || glucoseHost.childCount == 1)) return
        if (glucoseHost.childCount > 1) glucoseHost.removeViewAt(1)
        renderedPairingStep = null
        renderedGlucoseData = data
        if (data != null) {
            glucoseHost.addView(
                ComposeView(this).apply {
                    tag = "overview-glucose-circle"
                    setContent { OverviewGlucoseCircle(data) }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }
    }

    private fun overviewStatusWithHeader(content: View, palette: CgmAppearancePalette): View =
        LinearLayout(this).apply {
            tag = "overview-status"
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val header =
                LinearLayout(context).apply {
                    tag = "overview-no-alarms"
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    addView(
                        cgmNoticeIcon(context, R.drawable.ic_artwork_low, palette.argb(CgmAppearanceRole.GLUCOSE_LOW)).apply {
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        },
                        LinearLayout.LayoutParams(16.dp, 16.dp),
                    )
                    addView(
                        label(getString(R.string.cgm_overview_no_alarms), 11f, palette.argb(CgmAppearanceRole.MENU_TEXT_PRIMARY), true).apply {
                            includeFontPadding = false
                            setPadding(0, 2.dp, 0, 0)
                        },
                    )
                }
            addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 4.dp })
            addView(
                content.apply {
                    if (tag == null) tag = "overview-status-card"
                    minimumHeight = CGM_OVERVIEW_GRAPH_HEIGHT_DP.dp
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }

    private fun layoutOverviewHeader(viewport: ScrollView, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val page = viewport.getChildAt(0)
        val wordmark = glucoseHost.getChildAt(0)
        val graphParams = graphHost.layoutParams as LinearLayout.LayoutParams
        val header = glucoseHost.getChildAt(1)
        if (header == null || header.tag == "glucose-tile-pairing") {
            if (wordmark.visibility != View.VISIBLE) wordmark.visibility = View.VISIBLE
            if (page.paddingTop != OVERVIEW_TOP_PADDING_DP.dp) page.updatePadding(top = OVERVIEW_TOP_PADDING_DP.dp)
            if (graphParams.topMargin != 0) {
                graphParams.topMargin = 0
                graphHost.layoutParams = graphParams
            }
            return
        }

        val wordmarkParams = wordmark.layoutParams as LinearLayout.LayoutParams
        val wordmarkSpace = wordmarkParams.height + wordmarkParams.bottomMargin
        val headerParams = header.layoutParams as LinearLayout.LayoutParams
        val headerHeight =
            if (header.tag == "overview-glucose-circle") {
                val density = resources.displayMetrics.density
                val side = (centeredGlucoseCircleSideDp(minOf(width, height) / density) * density).roundToInt().coerceAtLeast(1)
                if (headerParams.width != side || headerParams.height != side || headerParams.bottomMargin != wordmarkParams.bottomMargin) {
                    headerParams.width = side
                    headerParams.height = side
                    headerParams.bottomMargin = wordmarkParams.bottomMargin
                    header.layoutParams = headerParams
                }
                side
            } else {
                val contentWidth = (width - page.paddingLeft - page.paddingRight).coerceAtLeast(0)
                header.measure(
                    View.MeasureSpec.makeMeasureSpec(contentWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                header.measuredHeight
            }
        val statusCard = (header as? LinearLayout)?.takeIf { it.tag == "overview-status" }?.getChildAt(1)
        val centeredHeight = if (statusCard == null) headerHeight else headerHeight - statusCard.measuredHeight + CGM_OVERVIEW_GRAPH_HEIGHT_DP.dp
        val headerTop = ((height - centeredHeight) / 2).coerceAtLeast(0)
        val visibleWordmarkSpace = if (header.tag != "overview-status" && headerTop >= wordmarkSpace) wordmarkSpace else 0
        val wordmarkVisibility = if (visibleWordmarkSpace > 0) View.VISIBLE else View.GONE
        if (wordmark.visibility != wordmarkVisibility) wordmark.visibility = wordmarkVisibility
        val topInset = headerTop - visibleWordmarkSpace
        if (page.paddingTop != topInset) page.updatePadding(top = topInset)
        val graphInset = (height - headerTop - headerHeight - headerParams.bottomMargin).coerceAtLeast(0)
        if (graphParams.topMargin != graphInset) {
            graphParams.topMargin = graphInset
            graphHost.layoutParams = graphParams
        }
    }

    private fun showQuietModeBadge(mode: SugarWearQuietMode) {
        val muted = mode == SugarWearQuietMode.MUTE
        val description = getString(if (muted) R.string.cgm_quiet_mute_status else R.string.cgm_quiet_vibration_status)
        val badgeTint = if (muted) CgmAppearanceRole.GLUCOSE_LOW.defaultArgb else CgmAppearanceRole.GLUCOSE_HIGH.defaultArgb
        screenHost.addView(
            ImageButton(this).apply {
                tag = "glucose-quiet-mode"
                contentDescription = description
                setImageResource(R.drawable.ic_alarm_quiet_status)
                imageTintList = ColorStateList.valueOf(badgeTint)
                background = null
                scaleType = ImageView.ScaleType.CENTER
                setPadding(0, 0, 0, 0)
                setOnClickListener {
                    showCgmSettingsDialog(getString(R.string.cgm_graph_quick_settings_title), message = description, cancel = getString(android.R.string.ok))
                }
            },
            FrameLayout.LayoutParams(40.dp, 40.dp, Gravity.TOP or Gravity.END).apply {
                topMargin = 4.dp
                marginEnd = 8.dp
            },
        )
    }

    private fun fallbackOverviewSnapshot(): CgmOverviewSnapshot {
        val persisted = CgmSensorStateStore(this).read()
        val credentials = CgmCredentialStore(this).read()
        val bluetoothPermission = CgmSystemAccess.missingBluetoothPermissions(this).isEmpty()
        val bluetoothEnabled =
            if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled == true
            } else {
                false
            }
        return CgmOverviewSnapshot(
            persisted = persisted,
            credentialsPresent = credentials != null,
            pairingCode = credentials?.pairingCode,
            graphReadings = emptyList(),
            lastValidReading = persisted.lastReading?.takeIf { it.status == CgmReadingStatus.VALID && cgmReadingBelongsToSession(persisted, it) },
            transition = CgmCollectorUiTransitionStore.read(this),
            activeHistoryIdentity = null,
            pendingAlarms = CgmAlarmCoordinator.overviewNotices(this),
            bluetoothPermission = bluetoothPermission,
            bluetoothEnabled = bluetoothEnabled,
        )
    }

    internal fun performSensorUnlink(closePairing: Boolean = false) {
        pairingModel.unlink(closePairing)
        buildScreen(activePalette ?: appearanceStore.load())
    }

    private fun consumePairingEffect(effect: CgmPairingEffect?) {
        if (effect == null || effect.token == claimedPairingEffect || companionAccessClosed) return
        claimedPairingEffect = effect.token
        when (effect) {
            is CgmPairingEffect.Access ->
                when (effect.operation) {
                    CgmPairingOperation.START -> {
                        // Pairing a new G7 sensor needs BLE SCAN/CONNECT, not a
                        // CompanionDeviceManager association for a stale old bond.
                        val missing = CgmSystemAccess.missingBluetoothPermissions(this)
                        if (missing.isEmpty()) {
                            pairingModel.accessReady(effect.token)
                        } else {
                            pendingPairingPermissionToken = effect.token
                            runtimePermissions.launch(missing)
                        }
                    }
                    CgmPairingOperation.UNLINK ->
                        prepareUnlinkAccess(
                            { pairingModel.accessReady(effect.token) },
                            { reason -> pairingModel.accessFailed(effect.token, reason) },
                        )
                }
            is CgmPairingEffect.VerifyBond ->
                companionBondAccess.ensureForAuthenticatedSensor(
                    effect.address,
                    { pairingModel.bondReady(effect.token) },
                    { reason -> pairingModel.bondFailed(effect.token, reason) },
                )
        }
    }

    internal fun handleSystemBack() {
        if (alarmDrawer?.parent === screenHost) return
        if (stopRequested || pairingModel.state.value.offerStop) {
            stopRequested = false
            pairingModel.dismissStop()
            refreshLiveContent()
        } else if (pairingStep == CgmPairingScreenStep.ENTER_CODE) {
            pairingModel.close()
            refreshScreen()
        } else if (pairingStep == CgmPairingScreenStep.CONNECTING) {
            // Navigating away from a pending scan must not forcibly unpair the sensor.
            pairingModel.close()
            refreshScreen()
        } else {
            finish()
        }
    }

    private fun updateGraphOnly(preserveScroll: Boolean = true) {
        if (!screenBuilt) return
        val palette = activePalette ?: return
        preserveScrollPosition(preserveScroll) {
            val hours = directSettings.graphHours()
            val now = overviewState.now.takeIf { it > 0L } ?: System.currentTimeMillis()
            val latest = overviewState.snapshot?.let { latestOverviewGlucoseReading(it, now) }
            val unit = directSettings.glucoseUnit()
            val suffix = cgmGraphReadingSuffix(latest, now, unit)
            graphPeriodPill.text = cgmGraphHeader(this, hours, latest, now, unit)
            graphPeriodPill.contentDescription = resources.getQuantityString(R.plurals.cgm_graph_period_action, hours, hours) + suffix
            val readings = overviewState.snapshot?.graphReadings.orEmpty()
            graphView.bind(
                readings = readings,
                palette = palette,
                graphHours = hours,
                nowEpochMs = now,
                activeHistoryIdentity = overviewState.snapshot?.activeHistoryIdentity,
            )
        }
    }

    private inline fun preserveScrollPosition(
        enabled: Boolean,
        update: () -> Unit,
    ) {
        val previousScrollY = if (enabled && screenBuilt) scrollView.scrollY else 0
        update()
        if (enabled && screenBuilt) scrollView.post { scrollView.scrollTo(0, previousScrollY) }
    }

    private fun graphHeader(palette: CgmAppearancePalette): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val color = palette.argb(CgmAppearanceRole.MENU_TEXT_SECONDARY)
            graphPeriodPill =
                label("", 11f, color, true).apply {
                    tag = "graph-scale-control"
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    includeFontPadding = false
                    setPadding(GRAPH_HEADER_START_PADDING_DP.dp, GRAPH_HEADER_CONTENT_TOP_PADDING_DP.dp, 0, 0)
                    maxLines = 1
                    setAutoSizeTextTypeUniformWithConfiguration(8, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                    minimumHeight = GRAPH_HEADER_HEIGHT_DP.dp
                    setOnClickListener {
                        advanceGraphScale(directSettings.graphHours())
                        updateGraphOnly()
                    }
                }
            addView(graphPeriodPill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(
                cgmGraphAlarmMenuButton(context, color, ::showGraphSettings),
                LinearLayout.LayoutParams(GRAPH_HEADER_CONTROL_WIDTH_DP.dp, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }

    private fun graphTile(
        readings: List<CgmReading>,
        palette: CgmAppearancePalette,
    ): CgmCollectorGraphView =
        CgmCollectorGraphView(this).apply {
            graphView = this
            setFingersticks(fingersticks)
            bind(
                readings = readings,
                palette = palette,
                graphHours = directSettings.graphHours(),
                activeHistoryIdentity = overviewState.snapshot?.activeHistoryIdentity,
            )
        }

    private fun showGraphSettings() {
        if (graphSettingsDialog != null || alarmDrawer?.parent === screenHost) return
        graphSettingsDialog =
            showCgmGraphQuickSettings(
                graphAlarmSettings,
                appearanceStore.load(),
                directSettings.glucoseUnit(),
                onDismiss = {
                    graphSettingsDialog = null
                    updateGraphOnly()
                },
            )
    }

    private fun advanceGraphScale(current: Int) {
        val next = nextDirectGraphHours(current)
        directSettings.saveGraphHours(next)
    }

    private fun pill(textValue: String, action: () -> Unit) =
        CgmTileActionButton(this).apply {
            text = textValue
            layoutParams =
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = 6.dp
                }
            setOnClickListener { action() }
        }

    private fun pairingPill(textValue: String, action: () -> Unit) =
        CgmTileActionButton(this).apply {
            text = textValue
            usePairingStyle()
            layoutParams = CgmPairingTileLayout.actionLayoutParams(this@CgmWatchActivity)
            setOnClickListener { action() }
        }

    private fun label(
        textValue: String,
        size: Float,
        color: Int,
        bold: Boolean = false,
    ) = TextView(this).apply {
        text = textValue
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        setPadding(3.dp, 3.dp, 3.dp, 3.dp)
        app.sugarlicious.uishared.SystemTypography
            .apply(this, bold)
    }

    private fun rounded(
        fill: Int,
        stroke: Int,
        radiusDp: Float,
    ) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        setStroke(1.dp, stroke)
        cornerRadius = radiusDp * resources.displayMetrics.density
    }

    private fun cardParams(top: Int = 8) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, top.dp, 0, 0)
        }

    private fun requestMissingPermissions() {
        val missing =
            buildList {
                if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    add(Manifest.permission.BLUETOOTH_SCAN)
                }
                if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    add(Manifest.permission.BLUETOOTH_CONNECT)
                }
                if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        if (missing.isNotEmpty()) runtimePermissions.launch(missing.toTypedArray())
    }

    override fun onDestroy() {
        (graphSettingsDialog as? CgmSlidingDrawerDialog)?.dismissImmediately()
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(systemBackCallback)
        pairingModel.platformDetached()
        companionAccessClosed = true
        companionBondAccess.cancel()
        super.onDestroy()
    }

    private fun withAlpha(
        color: Int,
        alpha: Int,
    ): Int =
        Color.argb(
            alpha.coerceIn(0, 255),
            Color.red(color),
            Color.green(color),
            Color.blue(color),
        )

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()

    companion object {
        private const val PAIRING_PROGRESS_GAP_DP = 10
        private const val PAIRING_CODE_OUTER_GAP_DP = 12
        private const val PAIRING_CODE_ICON_GAP_DP = 8
        internal const val EXTRA_SENSOR_UNLINKED = "g7.sensor_unlinked"
        internal const val EXTRA_OPEN_PAIRING = "g7.open_pairing"
        internal const val EXTRA_OPEN_ALARM_EPISODE = "g7.open_alarm_episode"
        internal const val EXTRA_OPEN_GRAPH_SETTINGS = "g7.open_graph_settings"
        const val PERMISSION_REQUEST = 7
        const val KEY_PAIRING_STEP = "pairing_step"
        private const val KEY_OPEN_ALARM_EPISODE = "overview_open_alarm_episode"
        private const val KEY_SEEN_ALARM_EPISODES = "overview_seen_alarm_episodes"
        const val PAIRING_SUCCESS_DURATION_MS = CGM_PAIRING_SUCCESS_DURATION_MS
    }
}
