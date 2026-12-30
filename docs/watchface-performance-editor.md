# SugarWear-Watchfaces und nativer Editor

Stand 3. Dezember 2026. Der lokale Branch `watchface-performance-editor` basiert auf `bce0a79` von `dev` und auf `edac176`, der isolierten Übernahme der laufenden ApeX- und Orbit-Designarbeit. Die aktive Gradle-Konfiguration baut Vigil, ApeX und Orbit. Die drei Sugarlicious-Ressourcenmodule und das bisherige `test-wff` gehören zu anderen Produkten beziehungsweise Tests.

Der spätere [Check auf der Galaxy Watch Ultra](watchface-samsung-ultra-audit.md) dokumentiert den Systemeditor, die Samsung-Referenzen und die anschließenden Änderungen an ApeX und Orbit.

## Rendering und Datenpfad

- ApeX und Orbit verwenden den nativen WFF-Gerätetakt für gleitende Sekundenzeiger. Vigil verwendet ihn im WFF-4-Build. Bei Orbit behalten die Tick-Optionen ihre bisherigen IDs, Animation und Farben. `SYNC_TO_DEVICE` überlässt den Takt dem Renderer. Die Zeiger in der Standardausgabe von Vigil bleiben WFF-1-kompatibel und gleiten mit 15 Hz.
- Die nativen WFF-Bedingungen wählen Zeigerstil, Sekundenfarbe und bei Orbit die Bewegungsvariante und Metalltextur. Die Ambient-Varianten und die dynamischen Deckkraftwerte der Hände bleiben erhalten. Die bestehenden Fortschrittsvarianten kombinieren Bedingungen für Datenzustand, Wertebereich und Konfiguration. Ihre Deckkraftlogik und Gradienten wurden in dieser Überarbeitung beibehalten.
- Beide nativen Graph-Bitmaps verwenden dieselbe vorbereitete Historie, dasselbe Zeitfenster und dieselbe Skala in einem Durchlauf. Die App liefert weiter ein Basisbild mit allen Punkten und ein separat einfärbbares Bild für den Zielbereich. Robolectric vergleicht beide Bilder pixelgenau mit getrennten Renderdurchläufen bei gültigen Werten unterhalb, innerhalb und oberhalb der Zielspanne. Es wird kein Bitmap-Cache über mehrere Updates geführt.
- Die Popup-Klickfläche verwendet pro Face bereits eine WFF-Bedingung mit 78 äußeren und 75 inneren Farbpfaden. Das Schema wählt einen zutreffenden Zweig. `Launch` verwendet feste Ziele. Die bestehende Struktur und Farbübergabe sind erhalten und jede vollständige URI wird geprüft. Die Complication-Timelines, aktiven Provider-Anfragen und die Wiederveröffentlichung des Graphen nach dem Schließen des Popups laufen über die vorhandenen Pfade.
- Der Platzhalter des Therapie-Providers ist ein echter Gedankenstrich. Der Ausgangsstand zeigte an dieser Stelle auf dem Emulator beschädigte Zeichen in einer leeren Orbit-Complication.

## Bearbeitungsmarkierungen

Der Generator erzeugt weiße, transparente PNG-Masken in der gesamten Ziffernblattfläche und kleine Kategorie-Icons. Er verbindet die Masken mit der Konfiguration und verwendet die sichtbaren Bezeichnungen für TalkBack. Bestehende Options-Icons bleiben erhalten. WFF 4 unterstützt `screenReaderText` an Einstellungen und Optionen. Die Slot-Bezeichnungen liegen in `displayName`. Die Übersicht bezeichnet die Regionen, deren Konturen der Editor je nach Plattform einfärben kann.

| Face | Einstellung | Markierte Region |
| --- | --- | --- |
| Vigil | Zeiger anzeigen | Zeigerlauf und obere sowie untere Anzeigen |
| Vigil | Digitale Uhrzeit | Uhrzeitfeld unten |
| Vigil | Zeigerstil, Sekundenzeiger und Sekundenfarbe | Bewegungsradius der betroffenen Zeiger |
| Vigil | Minutenmarker und Markerfarbe | Ring der Minutenmarker |
| Vigil | Stundenmarker und Markerfarbe | Ring der Stundenmarker |
| Vigil | Markerposition | Beide Markerpositionen |
| ApeX | Zeigerstil und Sekundenzeiger | Bewegungsradius der betroffenen Zeiger |
| ApeX | Akzentfarbe | Äußere Fortschrittsbögen, Akzente, Graph, Sekundenzeiger und Skalenbereich |
| ApeX | Detailfarbe | Graph und die drei inneren Bereiche |
| ApeX | Indexfarbe und Indexart | Äußerer Indexbereich |
| ApeX | Balkenstil in den vier Positionen | Kontur des gewählten Außenbogens |
| ApeX | Farbverlauf | Äußere Bögen und innere Fortschrittsflächen |
| ApeX | Hintergrundmuster | Ziffernblattfläche |
| ApeX | Äußerer Indexring | Skalenring und die von der Einrückung betroffenen Bereiche |
| Orbit | Zeigerstil und Sekundenzeiger | Bewegungsradius der betroffenen Zeiger |
| Orbit | Ziffernblattfarbe | Ziffernblattfläche, Minutenmarken, Graph und innere Bereiche |
| Orbit | Balkenfarbe | Äußere Bögen, Graph, untere linke Komplikation und Akkubogen |
| Orbit | Index- und Zeigerfarbe | Indizes, Sekundenzeiger, Datumsfeld und untere linke Komplikation |
| Orbit | Balkenstil in den drei Positionen | Kontur des gewählten Außenbogens |
| Orbit | Farbverlauf | Äußere und innere Fortschrittsflächen samt Akku |
| Orbit | Indexfarbe | Indexbereich |
| Orbit | Modus und Hintergrund | Ziffernblattfläche |

ApeX hat vier bogenförmige und drei ovale editierbare Slots. Orbit hat fünf bogenförmige und einen ovalen editierbaren Slot. Die vorhandenen Grenzen definieren weiterhin die Touch-Flächen und den Zuschnitt. `outlinePadding="3"` gibt dem Editor-Umriss zusätzlichen Abstand. Bei Vigil bleiben alle acht Providerslots fest belegt. Vigil verwendet in beiden Builds dieselbe Paket-ID, Konfigurations- und Options-IDs sowie Slot-Zuordnungen.

## Messungen

| Google Memory Footprint Evaluator 1.5.1 | Aktiv vorher → nachher | Ambient vorher → nachher |
| --- | ---: | ---: |
| Vigil, Vergleich WFF 1 → WFF 4 | 10.583.120 → 10.583.120 Byte | 3.958.424 → 3.958.424 Byte |
| ApeX | 32.610.464 → 32.610.464 Byte | 9.758.880 → 9.758.880 Byte |
| Orbit | 24.480.740 → 24.480.740 Byte | 7.968.756 → 7.968.756 Byte |

Die Zahlen beschreiben die vom Google-Tool für die Test-APKs geschätzte Bildspeicherbelegung. Die vier signierten Release-APKs erfüllten die Prüfung mit 100 MB für aktiv und 10 MB für Ambient. Der Aufwand für XML-Parsing, Editor-Vorschau und Render-Takt ist darin nicht abgebildet.

Die Orbit-Aufnahmen auf dem Wear-OS-Emulator zeigen im ersten Durchlauf 44 kodierte Bilder in 7,61 s im Ausgangsstand und 36 in 7,98 s nach der Änderung. Die systemweiten Perfetto-Traces umfassen 64 beziehungsweise 54 FrameTimeline-Einträge ohne Layer-Zuordnung. Host-Last und der Aufnahmeweg erlauben hier keine belastbare Aussage über die Zeigerrate. Die Messung belegt keinen Zugewinn bei der Flüssigkeit.

Im vereinfachten Sweep-Probe erfasste `screenrecord` 87 Bilder in 5,90 s bei 15 Hz und 91 Bilder in 5,95 s mit Gerätetakt. Die medianen Abstände betrugen 66,8 ms und 66,6 ms. Der Probe lief ohne Komplikationen. Die Stichprobe spricht dafür, dass der Aufnahmeweg und der Emulatortakt die beiden Modi ähnlich abbildeten.

### Graph-Popup auf dem Emulator

Die App-Starts wurden mit `adb shell am start -W` und derselben Orbit-URI gemessen. In diesem Vergleich blieb dasselbe Orbit-Ziffernblatt aktiv. Vor jeder Serie wurde nur der SugarWear-Prozess auf dem Emulator beendet. Nach jedem Start schloss Zurück die Activity. Die Zahlen sind Androids `TotalTime` bis zur Anzeige der Activity. Das Popup hatte bei der Prüfung keine CGM-Messwerte.

| Serie | Kalt | Warm, drei Startzeiten |
| --- | ---: | --- |
| Ausgangsstand | 3.881 ms | 1.208, 1.067, 1.145 ms |
| Überarbeiteter Stand | 2.976 ms | 289, 269, 183 ms |
| Überarbeiteter Stand, Wiederholung | 3.216 ms | 1.299, 1.194, 1.123 ms |

Ein früherer Lauf desselben überarbeiteten Builds ergab warme Starts von 236, 1.221 und 1.223 ms. In einzelnen Läufen meldete der Emulator `SurfaceSyncGroup`-Zeitüberschreitungen. Die Streuung begrenzt die Aussage über die Kalt- und Warmstartzeiten. Die Emulatorshell verweigerte das Abschalten des System-Blurs. Für einen isolierten Blur-Vergleich fehlt damit der Lauf mit deaktiviertem Blur. Der Watchface-Tipp selbst wurde getrennt geprüft und öffnete die Activity mit Farbkontur, Blur und Rückkehr zum Ziffernblatt.

Die Galaxy Watch Ultra meldete sich als `SM-L705F`, Firmware `BP2A.250325.020.L705FXXS3BZF4`, One UI 8 Watch und Android 16/API 36. Wear OS 6 unterstützt ab API 36 WFF 4. Die aktive Watchface-Wallpaperkomponente gehörte zu `com.samsung.wear.watchface.runtime`. ADB brach bei 4 % Akku und gemeldeten 41,3 °C Batterietemperatur ab. Referenzaufnahmen von Samsungs Editor und vergleichbare Zeiten auf der Uhr fehlen. Emulatoraufnahmen stammen vom Google-Systemeditor. Färbung, Blinken, Pulsieren und die Sichtbarkeit der Masken liegen beim jeweiligen Editor. [WFF-Versionen](https://developer.android.com/training/wearables/wff) [Editor-Highlight](https://developer.android.com/reference/wear-os/wff/user-configuration/list-configuration) [Samsung-Hilfe](https://www.samsung.com/de/support/mobile-devices/galaxy-watch-ziffernblatt-anpassen/)

## Lokale Prüfungen

Die Modulläufe melden insgesamt 1.376 erfolgreiche Unit-Tests einschließlich der Editor- und Graph-Regressionen. Detekt, ktlint, Android Lint und die Android-Builds der betroffenen Module bestanden. Der offizielle Validator akzeptierte Vigil als WFF 1 sowie Vigil, ApeX, Orbit und den Sweep-Probe als WFF 4. Die vier signierten Watchface-APKs enthalten keine DEX-Dateien. Ihr gepacktes Watchface-XML entspricht jeweils bytegenau der geprüften Quelldatei.

## Bauen und installieren

Im Worktree unter PowerShell 7 ausführen. Für die Watch Ultra kann der WFF-4-Build von Vigil zusammen mit ApeX und Orbit installiert werden. `adb devices -l` zeigt die Zielkennung. Der WFF-4-Build und der Standardbuild von Vigil verwenden denselben Ausgabepfad. Baue SugarWear mit seinem eingebetteten, API-33-kompatiblen Vigil im Standardlauf. Baue die signierten, codefreien Release-APKs der Ziffernblätter und das separate WFF-4-APK anschließend.

```powershell
.\gradlew.bat detekt ktlintCheck test assembleDebug lint
.\gradlew.bat :tools:maintenance:run --args=generate-sugarwear-editor
.\gradlew.bat :app-sugarwear:assembleDebug :watchfaces:apex:assembleRelease :watchfaces:orbit:assembleRelease
.\gradlew.bat :watchfaces:vigil:assembleRelease -PvigilWff4=true

$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb devices -l
$serial = Read-Host 'ADB-Zielkennung der Watch Ultra'
& $adb -s $serial install -r 'app-sugarwear/build/outputs/apk/debug/app-sugarwear-debug.apk'
foreach ($face in 'vigil', 'apex', 'orbit') {
    & $adb -s $serial install -r "watchfaces/$face/build/outputs/apk/release/$face-release.apk"
    if ($LASTEXITCODE -ne 0) { throw "Installation fehlgeschlagen: $face" }
}
```

Für Vigil auf Wear OS 4 oder 5 den üblichen `:watchfaces:vigil:assembleRelease`-Aufruf ohne `-PvigilWff4=true` verwenden. Der Sweep-Probe ist eine zusätzliche WFF-4-Testdatei mit dem gleichen Sekundenzeiger, ohne Graph und ohne Complications. `15 Hz` und `Gerätetakt` sind im Editor desselben Ziffernblatts auswählbar.

```powershell
.\tools\wff-validator\build-sweep-probe.ps1
& $adb -s $serial install -r 'build/sweep-probe/sweep-probe.apk'
.\tools\wff-validator\build-sweep-probe.ps1 -DeviceSweep -Output build/sweep-probe-device
& $adb -s $serial install -r 'build/sweep-probe-device/sweep-probe.apk'
```

Auf der Ultra stehen der Samsung-Vergleich, die Zeiten für Aufwecken, AOD-Wechsel, Wischgesten, Editor und Popup, Tests mit Live-Daten sowie Akku- und Temperaturmessungen aus. Für feste und synchronisierte Sweeps zuerst den Sweep-Probe im aktiv beleuchteten Zustand vergleichen und dann mit gleicher Helligkeit, Belegung und Firmware die drei vollständigen Watchfaces aufnehmen. Die Zeiten für Editor und Popup jeweils beim ersten Öffnen und bei Wiederholung erfassen. Systemweite Traces sollten den WFF-Renderer, SurfaceFlinger und den SugarWear-Provider abdecken. [Perfetto-Systemtracing](https://perfetto.dev/docs/getting-started/system-tracing)

Orbit verwendet in der Standardausgabe WFF 4. Für Wear OS 7 baut `./gradlew :watchfaces:orbit:assembleRelease -PorbitWff5=true` zusätzlich eine WFF-5-Ausgabe unter `watchfaces/orbit/build/wff5`. Der Modus **Benutzerdefiniert** blendet dort die drei Farbregler ein.
