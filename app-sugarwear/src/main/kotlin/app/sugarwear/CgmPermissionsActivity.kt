package app.sugarwear

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.lifecycle.withCreationCallback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** User-initiated access setup, shared by Pixel Watch and Galaxy Watch. */
@dagger.hilt.android.AndroidEntryPoint
class CgmPermissionsActivity : CgmSettingsHostActivity() {
    private val access by viewModels<CgmSettingsAccessViewModel>()
    private val requests by viewModels<CgmPermissionRequestViewModel>(extrasProducer = {
        defaultViewModelCreationExtras.withCreationCallback<CgmPermissionRequestViewModel.Factory> { it.create(access::recordRequests) }
    })
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            requests.systemReturned()
            access.refresh()
            render()
        }
    private lateinit var root: LinearLayout
    private lateinit var scroll: CgmEdgeFadeScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bindSettingsState(access.state, render = ::render)

        root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
        scroll =
            CgmEdgeFadeScrollView(this).apply {
                isFillViewport = true
                addView(root)
            }
        scroll.applyCgmEdgeFade()
        showSettingsView(scroll)
    }

    override fun onResume() {
        super.onResume()
        access.refresh(prepare = true)
        // Repost still-active notices after returning from Android notification settings,
        // without re-triggering audio or the foreground alarm screen.
        lifecycleScope.launch(Dispatchers.IO) {
            CgmAlarmCoordinator.restore(applicationContext)
        }
        render()
    }

    private fun render() {
        if (!settingsReady(access.state.value, { access.refresh() })) return
        showSettingsView(scroll)
        val y = scroll.scrollY
        val palette = checkNotNull(access.state.value.snapshot).palette
        val background = palette.settingsArgb(CgmAppearanceRole.MENU_BACKGROUND)
        applyCgmSystemChrome(window, background)
        root.removeAllViews()
        app.sugarlicious.uishared.WearSettingsUi
            .pagePadding(root)
        root.setBackgroundColor(background)
        root.addView(cgmSettingsHeader("Berechtigungen", palette))
        val state = checkNotNull(access.state.value.snapshot).access

        fun card(title: String, status: String, detail: String, action: String?, click: () -> Unit) {
            val content =
                LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(13.dp, 12.dp, 13.dp, 12.dp)
                    this.background =
                        GradientDrawable().apply {
                            setColor(palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE))
                            cornerRadius = 26.dp.toFloat()
                        }
                }

            fun label(value: String, bold: Boolean) =
                TextView(this).apply {
                    text = value
                    textSize = if (bold) 14f else 12f
                    setTextColor(palette.settingsArgb(if (bold) CgmAppearanceRole.MENU_TEXT_PRIMARY else CgmAppearanceRole.MENU_TEXT_SECONDARY))
                    app.sugarlicious.uishared.SystemTypography
                        .apply(this, bold)
                }
            content.addView(label(title, true))
            content.addView(label(status, true))
            content.addView(label(detail, false))
            if (action != null) {
                content.addView(
                    Button(this).apply {
                        text = action
                        isAllCaps = false
                        textSize = 13f
                        minimumHeight = 48.dp
                        setTextColor(palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY))
                        app.sugarlicious.uishared.WearSettingsUi
                            .actionButton(this, palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE), palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY))
                        setOnClickListener { click() }
                    },
                )
            }
            root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 7.dp })
        }

        fun status(granted: Boolean) = if (granted) "Erlaubt" else "Nicht erlaubt"

        fun open(intents: List<android.content.Intent>) {
            if (!CgmSystemAccess.open(this, intents)) unavailable()
        }

        fun requestOrOpen(permissions: Set<String>, fallback: List<android.content.Intent>) {
            val missing = CgmSystemAccess.missingRuntimePermissions(this).filter { it in permissions }.toTypedArray()
            val rationale = missing.filter { shouldShowRequestPermissionRationale(it) }.toSet()
            if (requests.shouldRequest(missing.toList(), access.requestedPermissions(), rationale)) {
                permissionLauncher.launch(missing)
            } else {
                open(fallback)
            }
        }

        fun bluetoothCard() {
            card("Bluetooth", status(state.bluetoothGranted), "Geräte in der Nähe: Sensorempfang und Verbindung. Kein Standortzugriff erforderlich.", "Berechtigungen öffnen") {
                requestOrOpen(CgmSystemAccess.bluetoothPermissions.toSet(), CgmSystemAccess.appSettingsIntents(packageName))
            }
        }
        if (intent.getBooleanExtra(EXTRA_BLUETOOTH_ONLY, false)) {
            bluetoothCard()
            return
        }
        card("Einrichtung", "Schritt für Schritt", "Alle benötigten Freigaben erneut prüfen. Bestehende Sensordaten bleiben erhalten.", "Einrichtung öffnen") {
            startActivity(android.content.Intent(this, CgmSetupActivity::class.java))
        }
        card("Benachrichtigungen", status(state.notificationsGranted), "Collectorstatus und Glukosealarme. Nach dauerhafter Ablehnung in den App-Einstellungen erlauben.", "Benachrichtigungen öffnen") {
            requestOrOpen(setOf(android.Manifest.permission.POST_NOTIFICATIONS), CgmSystemAccess.notificationSettingsIntents(packageName))
        }
        card("Genaue Alarme", status(state.exactAlarmsGranted), "Für zeitgenaue Wiederverbindung, Sensorfenster und Alarmwiederholung.", "Alarmzugriff öffnen") {
            open(CgmSystemAccess.exactAlarmSettingsIntents(packageName))
        }
        bluetoothCard()

        val backgroundStatusText =
            buildString {
                append("App-Inaktivität: ")
                append(
                    when (state.autoRevokeStatus) {
                        CgmBackgroundRestrictionStatus.ALLOWED -> "Beschränkung deaktiviert"
                        CgmBackgroundRestrictionStatus.RESTRICTED -> "Beschränkung aktiv"
                        CgmBackgroundRestrictionStatus.UNKNOWN -> "Nicht prüfbar"
                    },
                )
                append("\nAkkuoptimierung: ")
                append(if (state.batteryUnrestricted) "Ausgenommen" else "Aktiv")
            }
        card("Hintergrundbetrieb/Akkuoptimierungen", backgroundStatusText, "App-Inaktivitätsbeschränkungen und Akkuoptimierungen werden getrennt geprüft.", "Akkueinstellungen öffnen") {
            if (!CgmBackgroundAccess.openBatterySettings(this)) unavailable()
        }
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun unavailable() = Toast.makeText(this, "Diese Systemeinstellung ist auf dieser Watch nicht verfügbar.", Toast.LENGTH_LONG).show()

    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()

    companion object {
        private const val EXTRA_BLUETOOTH_ONLY = "bluetooth_only"

        internal fun bluetoothIntent(context: Context): Intent =
            Intent(context, CgmPermissionsActivity::class.java).putExtra(EXTRA_BLUETOOTH_ONLY, true)
    }
}
