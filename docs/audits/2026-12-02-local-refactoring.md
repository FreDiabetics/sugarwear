# SugarWear · Ist-Bericht und Refactoring-Fahrplan

Stand 02.12.2026, lokaler Branch `dev`, Ausgangscommit `cc2183d27c5d8e16f5b7a2cc320964512095b5ac`. Der Ausgangsstand enthält lokale Collector-, Alarm-, Graph- und Watchface-Änderungen.

## Laufzeit und Module

- `app-sugarwear` besitzt Wear-Activities, Tiles, Collector, Alarme und den lokalen Messwert-Provider. `cgm-protocol` trennt das Sensorprotokoll, `core-model` gemeinsame Modelle und Präsentation, `wear-protocol` und `wear-storage` Datenübertragung und Speicherung. `ui-shared` und `complications` liefern die gemeinsamen Oberflächenadapter. Hilt, ViewModels, StateFlow und Compose sind bereits eingebunden.
- Der lokale Build bindet seine Module aus diesem Checkout ein. Gradle konfiguriert Vigil, ApeX und Orbit als eigene WFF-Pakete und `tools:maintenance` als Kotlin-Werkzeug. Der Checkout enthält keine verfolgten Java- oder Python-Quelldateien. Kotlin ist die Laufzeitsprache. Gradle Groovy, PowerShell und Shell dienen Build, Installation, Releases, Assets und Validierung. Die alten Sugarlicious- und Test-WFF-Verzeichnisse sind hier keine Gradle-Module.
- Das erreichbare Gerät ist SugarWear auf Galaxy Watch Ultra SM-L705F, Android 16/API 36. Das installierte Paket meldet 0.7.2. Die APK-Identität des installierten Stands gegenüber dem lokalen Diff ist offen.

## Belegte Befunde und Risiken

- `CgmSettingsComposeActivity` hängt native View-Bäume direkt aus der Compose-Komposition aus und ein. `collectAsState()` bindet die Sammlung an die Komposition. Die Render-Aufrufe aus `onResume` und aus mehreren Bindings ersetzen denselben Scroll-Container auch bei unveränderter Darstellung. Nachträgliche Scroll-Wiederherstellung kann laufende Eingaben unterbrechen. Verbindungen und Einstellungen sind die vom Nutzer beobachteten Menüs.
- Verbindungen beobachtet den kompletten Systemstatus. Jede Collector- oder Alarm-Preference-Änderung kann die Diagnosehistorie, entschlüsselte Sensoridentität, Bluetooth-Bonding und Berechtigungen erneut lesen. Verbindungen rendert davon Sensoranzeige, lokale Alarmsymbole und Palette. Reine Mess-, Diagnose- und Ladezustandsänderungen haben dadurch unnötige UI- und IO-Kosten.
- Der Profileinstieg beobachtet den kompletten Berechtigungs- und Alarmzustand, obwohl er für die Darstellung nur Farben und seinen Navigationszustand verwendet. Die geteilte Fußnavigation liest die Palette beim Mounten ohne explizit übergebenen Snapshot.
- Der Collector nutzt gefilterte Bluetooth-Wakeups, geplante Messfenster, zeitlich begrenzte Scans und WakeLocks. Änderungen am Timing oder Rückfallverhalten können Daten- und Alarmausfälle verursachen. Statischer Codebefund und gemessene Energie sind getrennte Nachweise.
- Das dokumentierte lokale Gate referenziert `verifyArchitecture` und das im Standalone-Build nicht eingebundene `test-wff`. CI prüft die Produktverträge über `tools:maintenance:test` und baut die drei tatsächlich aktiven Watchfaces. Der erste Lauf meldet bereits Formatabweichungen in `core-model` und `ui-shared`.

## Ziel und Reihenfolge

1. **Qualitätsgates.** Lokale Aufrufe mit dem vorhandenen CI-Vertrag abgleichen. Reale Fehler und Warnungen jeweils am Ursprung beheben. Build, Unit-Tests, Android Lint, Detekt, ktlint sowie WFF und codefreie APKs für die drei aktiven Pakete prüfen.
2. **Menüs.** Verbindungen und Einstellungen zuerst stabilisieren. Einen lesbaren, unveränderlichen Renderzustand je Bildschirm verwenden und nur sichtbare Änderungen anwenden. Collection an `STARTED` binden. Scroll-Container, Fokus, Rotationsbedienung und Navigation über Zustandsaktualisierungen erhalten. Bestehende Layouttests und reproduzierbare Regressionen für Rückkehr, reine Hintergrundupdates und echte Sensorstatusänderungen ausführen.
3. **Views und Compose.** Native Menüs schrittweise zu Compose migrieren, sobald für die jeweilige Oberfläche runde Geometrie, Systemschrift, Touch, Krone und Scrollposition gleichwertig nachgewiesen sind. Öffentliche Activity-Einstiege, Tiles, Complications und WFF folgen ihren Plattformverträgen. [UI-Zustand und Lifecycle](https://developer.android.com/topic/architecture/recommendations) · [Wear-Listen](https://developer.android.com/training/wearables/compose/migrate-to-material3)
4. **Datenfluss.** Datenquellen-, IO- und Synchronisationsgrenzen separat prüfen. Bestehende Mess- und Sessionidentität, Datenbankmigration und kanonische Resolver absichern. Diagnosearbeit vom sichtbaren Zustand entkoppeln. Messwert- und Alarmregeln als fachliche Verträge erhalten.
5. **Collector und Energie.** In separaten Schritten BLE- und Alarmplanung, Abbruch, Reconnect, Prozessneustart, AOD und Weitergabe bewerten. Kontrollierte Vergleichsläufe je Gerät und Szenario für Framezeiten, Scanzeit, WakeLock-Zeit, Reconnect und Messwertabdeckung durchführen. Eine kürzere Funkaktivität zählt bei erhaltener Messwert- und Alarmabdeckung als Verbesserung. [Android-Performance-Messung](https://developer.android.com/topic/performance/measuring-performance) · [Wear-OS-Energieempfehlungen](https://developer.android.com/training/wearables/apps/power)

## Umsetzung und überprüfte Entscheidungen

- Verbindungen und Profil binden ihre eigenen Darstellungszustände an den nativen, sichtbarkeitsgebundenen Settings-Host. In Verbindungen wird bei einer sichtbaren Sensoränderung nur dessen Karte aktualisiert. Der einmalige Wiederanlaufabgleich bleibt erhalten. Mehrere ausstehende Nur-Lese-Aktualisierungen werden zusammengefasst. Andere Collections behalten denselben Lifecycle. Einstellungen schreiben vor dem Schließen zu Ende.
- Das graue Zielband und die Höhenaufteilung des In-App-Graphen verwenden nach Nutzerentscheidung die Fixpunkte 70 und 180 mg/dL. Die Linien verwenden die konfigurierten Alarmschwellen. Graph- und Popup-Eingaben werden vor dem Zeichnen aufgebaut.
- Die Rundvorschauen für die Tiles behalten das vorhandene Motiv. Rechteckige Geräte erhalten eine Vorschau mit ausgefüllten Ecken. Fünf zu lange Vektorpfade wurden geometrisch vereinfacht. Der mittlere absolute Unterschied der Alphaabdeckung über der ursprünglichen gefüllten Fläche liegt bei 96 und 400 px je nach Icon zwischen 0,22 und 0,58 Prozent. Die SVG-Pfade der drei Statussymbole Pausiert, Sensorfehler und Signalverlust bleiben nach Nutzerentscheidung exakt und haben je eine gezielte Lint-Ausnahme.
- Bestätigte, synchrone Speichertransaktionen behalten ihren Boolean-Rückgabewert zur Fehlerbehandlung. Eine eng begrenzte Lint-Ausnahme am gemeinsamen Schreibadapter dokumentiert, dass die KTX-Funktion diesen Rückgabewert verwirft.
- Die Gradle-Distribution ist auf 9.9.3 mit der offiziellen SHA-256-Prüfsumme festgelegt. Die verbleibende Gradle-Abkündigung für Configuration.setVisible stammt nach dem Stacktrace aus den Plugins AGP, Kover und Detekt. Der vorhandene Detekt-, Coverage- und Android-Buildpfad bleibt aktiv.
- Die App kompiliert mit SDK 37.1 für Compose BOM 2026.12.00, Lifecycle 2.11.1 und Wear Ongoing 1.1.1. Die Produkt- und Testkonfiguration installiert SDK 37.0 für die übrigen Module sowie 37.1 für die App.
- Alte Sugarlicious-Release- und Test-WFF-Skripte gehören zu einem anderen Produktstand im Checkout. Das lokale SugarWear-Gate verwendet dieselben aktiven Projektgrenzen wie CI.
- Der obere rechte Schritte-Slot von ApeX und Orbit unterstützt nach Nutzerentscheidung RANGED_VALUE und GOAL_PROGRESS. Die Goal-Ausdrücke rechnen bei einem fehlenden oder ungültigen Ziel mit null Fortschritt. Der übernommene, unerreichbare Alter-Zweig wurde aus dieser Variante entfernt. Der Wartungstest prüft Typen, Durchmesser, Strichstärke und geometrische Zentrierung beider Marker. Produktkonfiguration und Quelldateien der Watchfaces sind deklarierte Eingaben der Wartungstests.

## Gerätestichprobe und Energie

- Installierte Galaxy-Watch-Version 0.7.2, sechs Auf-/Abwärtsgesten in Verbindungen, 310 Frames, davon 2 als Jank gezählt, p95 13 ms. Die Stichprobe erfasst weder die APK-Identität des neuen Builds noch die historische Situation des Nutzers.
- Runde Wear-OS-6.1-Emulation mit dem neuen Debug-APK. Öffnen und wiederholtes Scrollen in Verbindungen und Profil sowie Rückkehr zur Übersicht erfolgreich. Die Tastatur wurde im Dexcom-Share-Kontodialog geöffnet. Die Speicheraktion ist durch Scrollen erreichbar. Emulator-Framezeiten unter parallelen Build-Lasten eignen sich als Funktionsprotokoll. Ein reproduzierbarer Leistungsgewinn erfordert vergleichbare Messbedingungen.
- Die Graph-Popups von ApeX und Orbit wurden im Emulator über ihren jeweiligen Watchface-Link geöffnet und per Zurück-Navigation geschlossen.
- Die Akkustatistik der angeschlossenen Watch enthielt für den betrachteten Zeitraum nur 256 ms Batteriebetrieb. Das reicht nicht zum Vergleich von BLE-, WakeLock- und Alarmverbrauch.

## Lokale Verifikation

- 1.370 Tests aus App, Protokoll-, Daten- und UI-Modulen, Complications und Wartungswerkzeugen, darunter 778 App-Tests. Null Fehler, Fehlschläge oder übersprungene Tests in diesen Testläufen.
- Debug-App, Release-Watchfaces, Detekt und ktlint erfolgreich. Android Lint meldet null Befunde für die sieben Android-Module. Gradle meldet die Plugin-Abkündigung für Configuration.setVisible. Die Datei-Ausnahmen für exakte SVG-Pfade sind in der App-Lint-Konfiguration dokumentiert.
- Vigil, ApeX und Orbit bestehen die WFF-Schema- und APK-Prüfung. Alle drei Release-APKs sind frei von ausführbarem DEX-Code.
- Der Menütest wurde für die finale Debug-APK mit SHA-256 920D9333CCF31C688A3A9EEB74E4FB123980B4E9C48BD62D846265E4B15512E9 wiederholt. Verbindungen 146 Frames, p95 26 ms. Profil 158 Frames, p95 19 ms. Der Lauf bestätigt die Bedienpfade unter Emulation.
