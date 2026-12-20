package app.sugarwear

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.viewModels
import androidx.core.view.doOnLayout
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPasswordOption
import androidx.credentials.PasswordCredential
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.lifecycle.lifecycleScope
import app.sugarlicious.uishared.WearSettingsUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** One UI Watch layout: confirmed Share & Follow design, independent of the collector screens. */
@dagger.hilt.android.AndroidEntryPoint
class CgmShareSettingsActivity : CgmSettingsHostActivity() {
    private val settings by viewModels<DexcomShareSettingsViewModel>()
    private var settingsScroll: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bindSettingsState(settings.state, render = ::render)
        render()
    }

    override fun onResume() {
        super.onResume()
        settings.refresh()
        settings.loadFollowers()
        render()
    }

    private fun render() {
        val palette = CgmAppearanceStore(this).load()
        val background = palette.settingsArgb(CgmAppearanceRole.MENU_BACKGROUND)
        applyCgmSystemChrome(window, background)
        val white = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
        val gray = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)
        val ui = settings.state.value
        val status = ui.status
        val connecting = ui.connecting
        val root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                app.sugarlicious.uishared.WearSettingsUi
                    .pagePadding(this)
                setBackgroundColor(background)
            }
        root.addView(cgmSettingsHeader("Follower Funktion", palette))

        root.addView(
            card(palette).apply {
                addView(
                    app.sugarlicious.uishared.ScrollSafeSwitch(this@CgmShareSettingsActivity).apply {
                        app.sugarlicious.uishared.WearSettingsUi
                            .toggle(this, palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY), white)
                        setText(R.string.dexcom_share_enable)
                        setTextColor(white)
                        textSize = 15f
                        isChecked = status.enabled
                        isEnabled = !ui.updating && !connecting
                        setOnClickListener {
                            // Keep showing the saved state until consent and the settings update finish.
                            isChecked = settings.state.value.status.enabled
                            toggle()
                        }
                    },
                )
                addView(label("Nur bestätigte G7-Messwerte. Dexcom Follow ist keine garantierte Alarmübertragung.", gray, false, 12f))
            },
            spacing(0),
        )

        val uploadFresh =
            status.enabled &&
                status.lastUploadEpochMs > 0L &&
                System.currentTimeMillis() - status.lastUploadEpochMs in 0L..900_000L
        val connectionText =
            when {
                connecting -> "Share wird geprüft"
                ui.setupError -> "Einstellungen fehlgeschlagen"
                status.lastConnectionEpochMs > 0L && status.error == DexcomShareUploadError.RECEIVER_NOT_ASSIGNED -> "Konto bestätigt · Kennung fehlt"
                status.error != DexcomShareUploadError.NONE -> "Verbindungsfehler"
                !status.enabled && status.lastConnectionEpochMs > 0L -> "Konto bestätigt"
                !status.enabled -> "Übertragung aus"
                uploadFresh -> "Upload bestätigt"
                status.lastUploadEpochMs > 0L -> "Upload verzögert"
                status.lastConnectionEpochMs > 0L -> "Konto bestätigt"
                else -> "Nicht verbunden"
            }
        val connectionBody =
            when {
                connecting -> "Anmeldung bei Dexcom Share läuft."
                ui.setupError -> "Share-Einstellungen konnten nicht gespeichert oder entfernt werden."
                status.error != DexcomShareUploadError.NONE -> errorDescription(status.error) + status.httpStatus?.let { " (HTTP $it)" }.orEmpty()
                status.configured && !status.hasReceiver -> "Beim Aktivieren ordnet SugarWear die Uhr automatisch zu."
                !status.enabled -> "Die Übertragung an Dexcom Share ist derzeit deaktiviert."
                uploadFresh -> "Letzter Upload vom Share-Server bestätigt."
                status.lastUploadEpochMs > 0L -> "Kein neuer Upload bestätigt. Letzten Upload unten prüfen."
                status.lastConnectionEpochMs > 0L -> "Anmeldung erfolgreich. Ein Upload wurde noch nicht bestätigt."
                else -> "Die Übertragung an Dexcom Share ist noch nicht eingerichtet."
            }
        root.addView(
            card(palette).apply {
                addView(label(connectionText, white, true, 15f))
                addView(label(connectionBody, gray, false, 12f))
            },
            spacing(10),
        )

        root.addView(
            card(palette).apply {
                addView(detailRow("Region", if (status.region == DexcomShareRegion.INTERNATIONAL) "EU" else "USA", white, gray) { accountDialog() })
                addView(separator())
                addView(detailRow("Konto", if (status.configured) "Eingerichtet" else "Nicht eingerichtet", white, gray) { accountDialog() })
                addView(separator())
                addView(detailRow("Letzter Upload", formatTime(status.lastUploadEpochMs), white, gray))
            },
            spacing(10),
        )

        if (status.configured) {
            root.addView(followersCard(ui, palette, white, gray), spacing(10))
        }

        root.addView(action("Konto einrichten", palette) { accountDialog() }, spacing(10))
        root.addView(
            android.widget.Button(this).apply {
                text = if (connecting) "Wird geprüft …" else "Verbindung testen"
                isAllCaps = false
                app.sugarlicious.uishared.WearSettingsUi
                    .actionButton(this, palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE), white)
                setTextColor(white)
                isEnabled = !ui.updating && !connecting
                setOnClickListener { testConnection() }
            },
            spacing(4),
        )
        if (status.configured) {
            root.addView(action("Konto entfernen", palette) { confirmClear() }, spacing(4))
        }
        val scroll =
            CgmEdgeFadeScrollView(this)
                .apply {
                    isFillViewport = true
                    addView(root, ViewGroup.LayoutParams(-1, -2))
                }.applyCgmEdgeFade()
        val scrollY = settingsScroll?.scrollY ?: 0
        settingsScroll = scroll
        showSettingsView(scroll)
        scroll.doOnLayout { it.scrollTo(0, scrollY) }
    }

    private fun toggle() {
        val status = settings.state.value.status
        if (status.enabled) {
            settings.stopUpload()
            return
        }
        if (!status.configured) {
            accountDialog()
            return
        }
        showCgmSettingsDialog(
            "Dexcom Share aktivieren?",
            message = "Die Uhr prüft die Zuordnung bei Dexcom und überträgt Glukosewerte. Eine neue Zuordnung kann einen bisherigen Share-Uploader ablösen.",
            confirm = "Aktivieren",
        ) { dialog ->
            settings.setupWatch(status.revision)
            dialog.dismiss()
        }
    }

    private fun followersCard(ui: DexcomShareSettingsUiState, palette: CgmAppearancePalette, white: Int, gray: Int) =
        card(palette).apply {
            addView(label("Follower", white, true, 15f))
            val available = !ui.updating && !ui.connecting
            ui.followers.forEach { follower ->
                addView(
                    followerRow(follower, white, gray, palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY)),
                )
                addView(separator())
            }
            val message =
                when {
                    ui.followersLoading -> "Follower werden geladen …"
                    ui.followersMessage != null -> ui.followersMessage
                    ui.followers.isEmpty() -> "Keine Follower vorhanden"
                    else -> null
                }
            message?.let {
                addView(label(it, gray, false, 12f).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE })
            }
            addView(action("Follower aktualisieren", palette) { settings.loadFollowers() }.apply { isEnabled = available && !ui.followersLoading })
            addView(action("Follower einladen", palette) { invitationDialog() }.apply { isEnabled = available })
            ui.invitationMessage?.let {
                addView(label(it, white, false, 13f).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE })
            }
        }

    private fun followerRow(follower: DexcomShareFollower, white: Int, gray: Int, accent: Int) =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            val status = followerStatus(follower)
            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label(follower.name, white, true, 14f))
                    addView(label(status, gray, false, 12f))
                },
                LinearLayout.LayoutParams(0, -2, 1f),
            )
            addView(label("Details \u203A", accent, true, 12f).apply { setPadding(dp(8), 0, 0, 0) })
            isFocusable = true
            contentDescription = "${follower.name}, $status. Follower-Details öffnen."
            setOnClickListener { followerDialog(follower) }
        }

    private fun followerStatus(follower: DexcomShareFollower): String =
        when {
            follower.accepted == false -> "Einladung ausstehend"
            follower.accepted == null -> "Einladungsstatus unbekannt"
            follower.enabled == true -> "Aktiv"
            follower.enabled == false -> "Pausiert"
            else -> "Unbekannt"
        }

    private fun followerDialog(follower: DexcomShareFollower) {
        val fields =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(4), dp(16), dp(8))
            }

        fun heading(text: String) = fields.addView(label(text, menuText, true, 14f))

        fun info(text: String) = fields.addView(label(text, menuSecondary, false, 13f))
        follower.email?.let { info(it) }
        info(followerStatus(follower))
        when (follower.accepted) {
            false -> info("Dexcom meldet diese Einladung als noch nicht angenommen.")
            null -> info("Dexcom meldet nicht, ob die Einladung angenommen wurde.")
            true -> Unit
        }
        heading("Geteilte Daten (Anzeige)")
        info(follower.sharing?.label ?: "Freigabe von Dexcom unbekannt")
        heading("Benachrichtigungen (Anzeige)")
        DexcomShareFollowerAlert.entries.forEach { alert ->
            val value =
                when (follower.alerts[alert]) {
                    true -> "An"
                    false -> "Aus"
                    null -> "Unbekannt"
                }
            fields.addView(detailRow(alert.label, value, menuText, menuSecondary))
        }
        info("Grafikfreigabe und Pause änderst du in der Dexcom-App. Benachrichtigungen stellt der Follower in Dexcom Follow ein.")
        showCgmSettingsDialog(follower.name, fields, cancel = null, confirm = "Follower entfernen") { detail ->
            detail.dismiss()
            showCgmSettingsDialog(
                "Follower entfernen?",
                message = "${follower.name} verliert den Zugriff auf deine geteilten Glukosewerte.",
                confirm = "Entfernen",
            ) { dialog ->
                settings.removeFollower(follower)
                dialog.dismiss()
            }
        }
    }

    private fun invitationDialog() {
        val fields =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(4), dp(16), dp(8))
            }

        fun entry(title: String, input: Int): EditText =
            EditText(this).apply {
                hint = title
                isSingleLine = true
                inputType = android.text.InputType.TYPE_CLASS_TEXT or input
                fields.addView(this)
            }
        val name = entry("Name des Followers", android.text.InputType.TYPE_TEXT_VARIATION_PERSON_NAME)
        val email = entry("E-Mail des Followers", android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val displayName = entry("Dein Anzeigename (sonst SugarWear)", android.text.InputType.TYPE_TEXT_VARIATION_PERSON_NAME)
        val graph = invitationToggle("Trenddiagramm teilen", checked = true)
        fields.addView(graph)
        fields.addView(label("Benachrichtigungen für diesen Follower", menuText, true, 14f))
        val alerts =
            DexcomShareFollowerAlert.entries.associateWith { alert ->
                invitationToggle(alert.label, checked = false).also { fields.addView(it) }
            }
        showCgmSettingsDialog("Follower einladen", fields, confirm = "Einladung senden") { dialog ->
            val invite =
                DexcomShareInvitation(
                    name.text.toString().trim(),
                    email.text.toString().trim(),
                    displayName.text
                        .toString()
                        .trim()
                        .ifEmpty { "SugarWear" },
                    sharing = if (graph.isChecked) DexcomShareDataSharing.TREND_GRAPH else DexcomShareDataSharing.CURRENT_VALUE,
                    alerts = alerts.filterValues { it.isChecked }.keys,
                )
            when {
                invite.contactName.isEmpty() -> name.error = "Namen eingeben"
                !android.util.Patterns.EMAIL_ADDRESS
                    .matcher(invite.email)
                    .matches() -> email.error = "E-Mail-Adresse prüfen"
                else -> {
                    settings.inviteFollower(invite)
                    dialog.dismiss()
                }
            }
        }
    }

    private fun invitationToggle(title: String, checked: Boolean) =
        app.sugarlicious.uishared.ScrollSafeSwitch(this).apply {
            text = title
            WearSettingsUi.toggle(this, menuAccent, menuText)
            minimumHeight = dp(48)
            isChecked = checked
        }

    private fun accountDialog() {
        val region = settings.state.value.status.region
        val items = arrayOf("International (z. B. Deutschland)", "USA")
        val fields =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(4), dp(20), dp(4))
            }

        fun field(hintText: String): EditText =
            EditText(this).apply {
                hint = hintText
                isSingleLine = true
                textSize = 14f
                fields.addView(this, LinearLayout.LayoutParams(-1, dp(52)))
            }
        val account = field("Dexcom-Kontoname")
        val password =
            manualSharePasswordField(this)?.also { editor ->
                fields.addView(editor, LinearLayout.LayoutParams(-1, dp(52)))
            }
        account.isFocusableInTouchMode = password != null
        account.isFocusable = password != null
        var selectedPassword: String? = null
        val credentialPicker =
            label("Gespeichertes Dexcom-Passwort wählen", menuText, true, 13f).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                isClickable = true
                isFocusable = true
                contentDescription = "Passwort über den Android Passwortmanager auswählen"
            }
        credentialPicker.setOnClickListener {
            lifecycleScope.launch {
                try {
                    val response =
                        CredentialManager
                            .create(this@CgmShareSettingsActivity)
                            .getCredential(
                                context = this@CgmShareSettingsActivity,
                                request = GetCredentialRequest(listOf(GetPasswordOption())),
                            )
                    val passwordCredential = response.credential as? PasswordCredential
                    if (passwordCredential == null) {
                        Toast.makeText(this@CgmShareSettingsActivity, "Kein Passwort ausgewählt", Toast.LENGTH_SHORT).show()
                    } else {
                        if (password == null) selectedPassword = passwordCredential.password else password.setText(passwordCredential.password)
                        account.setText(passwordCredential.id)
                        credentialPicker.setText(R.string.dexcom_password_selected)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: NoCredentialException) {
                    Toast.makeText(this@CgmShareSettingsActivity, R.string.dexcom_password_not_found, Toast.LENGTH_LONG).show()
                } catch (error: GetCredentialException) {
                    android.util.Log.i("SugarWearShare", "Credential selection unavailable: ${error.javaClass.simpleName}")
                    Toast
                        .makeText(
                            this@CgmShareSettingsActivity,
                            R.string.dexcom_password_not_found,
                            Toast.LENGTH_LONG,
                        ).show()
                } catch (error: Exception) {
                    android.util.Log.w("SugarWearShare", "Credential provider failed: ${error.javaClass.simpleName}")
                    Toast
                        .makeText(
                            this@CgmShareSettingsActivity,
                            "Passwortmanager derzeit nicht verfügbar.",
                            Toast.LENGTH_LONG,
                        ).show()
                }
            }
        }
        fields.addView(credentialPicker)
        var selected = if (region == DexcomShareRegion.INTERNATIONAL) 0 else 1
        fields.addView(label("Land des Dexcom-Kontos", menuSecondary, true, 13f))
        val regionPicker =
            label(items[selected], menuText, true, 14f).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                isClickable = true
                isFocusable = true
                contentDescription = "Land des Dexcom-Kontos wählen"
            }
        regionPicker.setOnClickListener {
            val choices = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val chooser = showCgmSettingsDialog("Land des Dexcom-Kontos", choices)
            items.forEachIndexed { index, item ->
                choices.addView(
                    WearSettingsUi.choice(this, item, selected == index, menuAccent, menuSurface) {
                        selected = index
                        regionPicker.text = item
                        chooser.dismiss()
                    },
                )
            }
        }
        fields.addView(regionPicker)
        val dialog =
            showCgmSettingsDialog("Dexcom Share", fields, confirm = "Speichern und prüfen", secure = true) { dialog ->
                val user = account.text.toString().trim()
                val secret = password?.text?.toString() ?: selectedPassword
                if (user.isBlank() || secret.isNullOrBlank()) {
                    Toast.makeText(this, "Dexcom-Kontoname und Passwort angeben", Toast.LENGTH_LONG).show()
                    return@showCgmSettingsDialog
                }
                dialog.dismiss()
                settings.saveAccount(user, secret, if (selected == 0) DexcomShareRegion.INTERNATIONAL else DexcomShareRegion.US)
            }
        dialog.setOnDismissListener {
            password?.text?.clear()
            selectedPassword = null
        }
    }

    private fun testConnection() {
        if (settings.state.value.connecting || !settings.state.value.status.configured) {
            if (!settings.state.value.status.configured) accountDialog()
            return
        }
        settings.testConnection()
    }

    private fun confirmClear() {
        showCgmSettingsDialog(
            "Share-Konto entfernen?",
            message = "Die Zugangsdaten werden von der Watch entfernt und Uploads gestoppt. Sensordaten bleiben erhalten.",
            confirm = "Entfernen",
        ) { dialog ->
            settings.clearAccount()
            dialog.dismiss()
        }
    }

    private fun errorDescription(issue: DexcomShareUploadError): String =
        when (issue) {
            DexcomShareUploadError.NONE -> "Keine Fehler"
            DexcomShareUploadError.NETWORK -> "Dexcom Share derzeit nicht erreichbar."
            DexcomShareUploadError.SCHEDULING -> "Hintergrundübertragung konnte nicht gestartet werden."
            DexcomShareUploadError.AUTHENTICATION -> "Konto oder Passwort prüfen."
            DexcomShareUploadError.RECEIVER_NOT_ASSIGNED -> "Dexcom hat die Uhr noch nicht zugeordnet. Aktiviere Share, um die Einrichtung abzuschließen."
            DexcomShareUploadError.RECEIVER_MISMATCH -> "Dexcom hat die Zuordnung für den Upload abgelehnt."
            DexcomShareUploadError.MONITORING -> "Remote-Monitoring-Sitzung nicht aktiv."
            DexcomShareUploadError.RATE_LIMIT -> "Server begrenzt die Anfragehäufigkeit."
            DexcomShareUploadError.SERVER -> "Share-Fehler aus der letzten Prüfung. Tippe auf „Verbindung testen“ für Einzelheiten."
            DexcomShareUploadError.ACCOUNT_SERVER -> "Dexcom konnte die Anmeldung nicht abschließen."
            DexcomShareUploadError.ACCOUNT_RESPONSE -> "Die Antwort von Dexcom bei der Anmeldung war unerwartet."
            DexcomShareUploadError.LOGIN_LIMIT -> "Dexcom hat weitere Anmeldeversuche vorübergehend gesperrt. Bitte später erneut versuchen."
            DexcomShareUploadError.RECEIVER_SERVER -> "Konto bestätigt. Dexcom konnte die Zuordnung der Empfängerkennung nicht prüfen."
            DexcomShareUploadError.RECEIVER_RESPONSE -> "Konto bestätigt. Die Antwort von Dexcom zur Empfängerkennung war unerwartet."
            DexcomShareUploadError.INVITATION -> "Dexcom hat die Einladung nicht bestätigt."
            DexcomShareUploadError.UPLOAD_SERVER -> "Dexcom hat die Übertragung der Messwerte nicht bestätigt."
        }

    private fun card(palette: CgmAppearancePalette) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(13), dp(13), dp(13))
            background = WearSettingsUi.background(context, palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE))
        }

    private fun detailRow(name: String, value: String, white: Int, gray: Int, click: (() -> Unit)? = null) =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            addView(label(name, white, false, 13f), LinearLayout.LayoutParams(0, -2, 1f))
            addView(label(value, gray, false, 12f))
            if (click != null) {
                isClickable = true
                isFocusable = true
                contentDescription = "$name: $value. Antippen zum Bearbeiten."
                setOnClickListener { click() }
                minimumHeight = dp(48)
            }
        }

    private fun label(value: String, color: Int, bold: Boolean, size: Float) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            app.sugarlicious.uishared.SystemTypography
                .apply(this, bold)
            setPadding(0, dp(3), 0, dp(3))
        }

    private fun action(textValue: String, palette: CgmAppearancePalette, click: () -> Unit) =
        android.widget.Button(this).apply {
            text = textValue
            WearSettingsUi.actionButton(this, palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE), menuText)
            setOnClickListener { click() }
        }

    private fun separator() =
        View(this).apply { setBackgroundColor(0x225F6368) }.also { it.layoutParams = LinearLayout.LayoutParams(-1, dp(1)) }

    private fun spacing(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private fun formatTime(epochMs: Long): String =
        if (epochMs <= 0L) "—" else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(epochMs))

    private val menuPalette by lazy { CgmAppearanceStore(this).load() }
    private val menuAccent get() = menuPalette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY)
    private val menuSurface get() = menuPalette.settingsArgb(CgmAppearanceRole.MENU_SURFACE)
    private val menuText get() = menuPalette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
    private val menuSecondary get() = menuPalette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
