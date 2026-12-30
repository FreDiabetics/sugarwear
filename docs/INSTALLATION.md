# SugarWear auf Wear OS installieren

SugarWear erfasst Dexcom-G7-Werte direkt auf der Uhr. Die App stellt die
Messwerte für Kacheln und Komplikationen bereit. Die Zifferblätter sind
eigenständige APKs. Für die direkte Sensorverbindung ist keine Telefon-App
erforderlich.

## Voraussetzungen

- Für den lokalen Build werden JDK 21, Android SDK 37.0 und 37.1 sowie die Build Tools 37.0.0 benötigt.
- Für die Installation per ADB muss die Uhr mit aktiviertem Debugging als verbundenes Gerät erscheinen.
- SugarWear und die Standardvariante von Vigil benötigen mindestens API 33.
- Die übrigen Zifferblätter und die WFF-4-Variante von Vigil benötigen mindestens API 36. Die optionalen WFF-5-Varianten von ApeX und Orbit benötigen API 37.

## App und ausgewählte Zifferblätter installieren

Die folgenden Befehle gelten für PowerShell im Projektverzeichnis. Das Beispiel
installiert SugarWear und Vigil auf der ausgewählten Uhr.

```powershell
adb devices
$watch = Read-Host 'ADB-Seriennummer der Uhr'
.\gradlew.bat :app-sugarwear:assembleDebug :watchfaces:vigil:assembleDebug
if ($LASTEXITCODE -ne 0) { throw 'Build fehlgeschlagen' }
adb -s $watch install -r -t app-sugarwear/build/outputs/apk/debug/app-sugarwear-debug.apk
if ($LASTEXITCODE -ne 0) { throw 'Installation von SugarWear fehlgeschlagen' }
adb -s $watch install -r -t watchfaces/vigil/build/outputs/apk/debug/vigil-debug.apk
```

Weitere Zifferblätter lassen sich über `:watchfaces:<modul>:assembleDebug`
bauen. Die APK liegt unter
`watchfaces/<modul>/build/outputs/apk/debug/<modul>-debug.apk`.

| Zifferblatt | Modul |
|---|---|
| Vigil | `vigil` |
| ApeX | `apex` |
| Orbit | `orbit` |
| Axis | `axis` |
| Pulse | `pulse` |
| Atlas | `atlas` |
| Aktiv | `aktiv` |
| Tinte | `tinte` |
| Einfach Ultra | `simpleultra` |
| AAPS V4 | `aapsv4` |

## SugarWear und die neun SugarWear-Zifferblätter gemeinsam installieren

Bei genau einer verbundenen Uhr ab API 36 baut und installiert der folgende
Gradle-Task die App und die neun SugarWear-Zifferblätter. AAPS V4 wird bei
Bedarf separat installiert.

```powershell
.\gradlew.bat installSugarWearDebug
```

Der Task prüft die verfügbaren APKs vor der Installation. Bei mehreren Uhren
die Einzelinstallation mit `adb -s` verwenden.

## Einrichtung auf der Uhr

1. SugarWear öffnen und die benötigten Bluetooth- und Benachrichtigungsberechtigungen prüfen.
2. Für eine neue Verbindung den Sensorcode in der App eingeben und den Verbindungsstatus prüfen.
3. Das gewünschte Zifferblatt in der Wear-OS-Auswahl aktivieren. Bei anpassbaren Feldern die gewünschten Komplikationen wählen.
4. In der Übersicht den Zeitstempel des letzten Messwerts und in den Einstellungen die Alarmkonfiguration prüfen.

Die beschriebenen Befehle erzeugen Debug-Builds. Für die Weitergabe einen
privaten Release-Schlüssel verwenden und diesen außerhalb des Repositorys
aufbewahren.
