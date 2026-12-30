# Native G7-Kalibrierung

Stand SugarWear 8190e619. AndroidSensorBle.kt:1065 schreibt über Android GATT. SensorProtocol.kt:65 speichert einen Zustand aus dem Glukosepaket. Beide Ereignisse allein erlauben keine Aussage, ob der Sensor einen konkreten Fingerstick verwendet hat.

## xDrip+ als technische Referenz

[Quellstand cb3a3a8](https://github.com/NightscoutFoundation/xDrip/tree/cb3a3a8be3a2ad8af9d8723227893bbc7f2a2b55), App-Modul, Package com.eveningoutpost.dexdrip. Das Repository enthält die GPL Version 3. Kein Quellcode wurde übernommen.

- calibrations.NativeCalibrationPipe.addCalibration prüft Messwert und Messalter und verteilt an mehrere Collector-Pfade.
- g5model.Ob1G5StateMachine.addCalibration (Zeile 1461) prüft acceptCommands(), rechnet den Messzeitpunkt mit DexTimeKeeper um und reiht CalibrateTxMessage ein. queued schreibt an Control (Zeile 1510). Teile der Authentifizierung erfolgen über ein Plugin.
- CalibrateTxMessage (Zeile 16) kodiert Glukose und Sensorzeit. CalibrateRxMessage (Zeile 18) prüft Länge, Opcode und CRC. accepted() fasst OK, zweite Kalibrierung erforderlich und Duplikat zusammen. Ob1G5StateMachine (Zeile 904) verarbeitet das Ergebnis. Ein Duplikat belegt keine neue Kalibrierung.
- pendingCalibration und deleteFirstQueueCalibration verwalten die Warteschlange. Daraus ergibt sich kein Nachweis einer an die SugarWear-Session gebundenen Antwort nach Reconnect.

## Eingabe und Freigabe

Das [G7-Handbuch](https://s3.us-west-2.amazonaws.com/dexcompdf/G7/AW-00046-06_REV005_UG_G7_OUS_en-SA_MGDL.pdf) unterscheidet Protokollieren und Kalibrieren. Für die Kalibrierung nennt es 40–400 mg/dl innerhalb von fünf Minuten nach dem Fingerstick. NativeCalibrationPipe erlaubt bis zu einer Stunde. Für die Bedienung gilt das G7-Zeitfenster.

Die [G7-Verbindungsanleitung](https://navid200.github.io/xDrip/docs/Dexcom/G7.html) erklärt Pairing und Empfang. Die [Beschreibung des nativen Algorithmus](https://navid200.github.io/xDrip/docs/Native-Algorithm) erklärt die Berechnung im Sensor. Offen ist der durchgängige Nachweis von Schreibfähigkeit, Zeitbasis und zuordenbarer Antwort auf der jeweiligen G7-Firmware in SugarWear.

Hardwareprüfung ausstehend: Annahme, Ablehnung, Unterbrechung nach dem Schreiben, Neustart, verspätete Antwort und Sensorwechsel. Ein möglicherweise zugestellter Wert darf nach Wiederverbindung nicht erneut automatisch gesendet werden. Unklare Ergebnisse müssen als solche erhalten bleiben.

## Integration in zwei Schritten

1. Der Fingerstick-Dialog bietet für neue Einträge in Debug-Builds eine separate Simulation mit Bestätigung und synthetischen Ergebnissen an. Der ViewModel-Pfad prüft Wert, Einheit und Alter erneut vor dem Start. Auftrag und simulierte Sensorsitzung werden zusammen geprüft. Verbindungsabbruch und Sitzungswechsel beenden einen offenen Auftrag mit unklarem Ausgang. Stellt Android den Dialogzustand nach Prozessverlust wieder her, wird ein zuvor offener Auftrag ebenfalls als unklar angezeigt. Die Simulation schreibt weder ins Journal noch an den Collector.
2. Der Hardwarepfad folgt nach dem Nachweis von Schreibfähigkeit, Sensorzeit und Antwortzuordnung. Eine Freischaltung benötigt zudem einen dauerhaft gespeicherten Auftragszustand und Tests für Prozessverlust, Wiederverbindung und Sensorwechsel.

## Hardwaretest auf einem getrennten Aufbau

Für den ersten Lauf sind ein separater G7 und eine separate Wear-OS-Testuhr vorgesehen. Die bestehende Versorgung mit CGM-Daten bleibt auf den Alltagsgeräten. Vor dem Test werden Testgerät, G7-Variante, Firmware (sofern auslesbar), Wear-OS-Version und Build-Commit protokolliert. Der Pairing-Code wird lokal eingegeben. Der Testaufbau bleibt von produktiven CGM-Bridges und Dosiersystemen getrennt.

Der aktuelle Debug-Build enthält die Dialogsimulation. Für die Hardwaremessung wird ein gesonderter Diagnosebuild benötigt. Zuerst wird nur der bestehende Empfang beobachtet. Ein späterer Schreibtest braucht einen verifizierten Befehl für die getestete Firmware, eine explizite Beschränkung auf den separat eingerichteten Testsensor und eine manuelle Bestätigung für genau einen Auftrag.

### Sensorzeit prüfen

Quellabgleich mit xDrip+ `cb3a3a8`. `EGlucoseRxMessage2` liest aus dem G7-Live-Paket den laufenden Sensorzähler und das Glukosealter als getrennte Felder. `DexTimeKeeper.updateAge` bildet den Zeitanker aus Empfangszeit minus Sensorzähler. `addCalibration` übergibt die ganzen Sekunden zwischen diesem Anker und dem Messzeitpunkt. Das Glukosealter wird dabei vom Sensorzähler nicht abgezogen. SugarWear liest dieselben Felder im `SensorProtocol`. Sechs bereits empfangene Live-Pakete derselben Sitzung auf der Watch ergaben eine Spannweite von 1.120 ms für den geschätzten Anker. Das ist ein Befund zur Stabilität der Schätzung. Ein vom Sensor bestätigter Kalibrierungsauftrag steht aus.

- Für mindestens drei aufeinanderfolgende frische Live-Pakete und erneut nach einem Reconnect Sensorsekunden, Sequenz, Empfangszeit (UTC und monoton), Sitzungskennung und GATT-Generation gemeinsam erfassen. Historische und verspätete Pakete separat markieren.
- Die Sensorsekunden gegen einen für die Firmware belegten Zeitanker prüfen. Die aus Empfangszeit minus Sensorsekunden abgeleitete Schätzung im bestehenden Parser dient als Vergleich. Der Testbericht hält die Abweichung und Messunsicherheit fest. Ohne belegte Zeitbasis oder bei nicht erklärbaren Sprüngen bleibt der Schreibtest gesperrt.
- Für mehrere synthetische Messzeitpunkte die Umrechnung im Diagnosebuild ohne Senden prüfen. Erwartet werden dieselbe Sensorzeit für denselben Messzeitpunkt sowie Abbruch bei fehlendem Anker, Uhrzeitsprung, ungültigem Messalter oder Sessionwechsel. Erst wenn Zeitbasis und Feldauflösung belegt sind, wird die zulässige Abweichung für den Schreibtest festgelegt.

### Antwort einem Auftrag zuordnen

Die in xDrip+ ausgewertete Antwort enthält Statusdaten und eine Prüfsumme, aber weder Messzeit noch Auftragskennung. Im aktuellen SugarWear-Collector werden im Glukosepfad andere Antworttypen übersprungen und die GATT-Verbindung kehrt nach dem Live-Paket und optionalem Backfill zurück. Ein Schreibpfad braucht deshalb einen eigenen Empfangsschritt auf der authentifizierten Verbindung. Für einen ersten Versuch ist genau ein Kalibrierungsauftrag pro Verbindungsgeneration vorgesehen. Der Auftrag muss vor dem Schreiben gebunden sein, damit eine frühe Antwort nicht verloren geht. Eine nach Abbruch eintreffende Antwort bleibt ohne Zuordnung.

Der Debug-Pfad übernimmt genau einen bestätigten Auftrag nach einem Live-Paket der ausgewählten Sitzung und vor dem Backfill. Das Antwortfenster gehört zur laufenden GATT-Verbindung. Nur ein Paket der Control-Characteristic mit passendem Antwortformat und gültiger Prüfsumme kann das Ergebnis bestimmen. Ein unklarer Schreibfehler führt zu „Ergebnis unklar“. Offene Aufträge werden nach Prozessverlust nicht erneut gesendet. Beim ersten Gerätelauf wurde der Schreibvorgang bestätigt. Die Verwendung des Messwerts blieb offen.

Nach bestätigtem GATT-Schreiben meldet der Dialog ohne auswertbaren Ergebniscode „An den G7 gesendet. Verwendung unbestätigt.“ Die in xDrip+-G7-Logs beobachteten vier Byte langen Pakete mit Präfix `0x34` werden im Antwortfenster als Diagnose aufgezeichnet. Ihre Felder erhalten bis zum Gerätenachweis keine Aussage über Annahme oder Ablehnung. [xDrip+-G7-Logs](https://github.com/NightscoutFoundation/xDrip/discussions/4160)

| Fall | Nachweis |
| --- | --- |
| Einzelner Schreibversuch auf freigegebenem Testaufbau | Protokoll trennt Auftragsstart, GATT-Schreibstatus und validierte Sensorantwort. Ein GATT-Erfolg oder ein allgemeiner Status im Glukosepaket reicht als Annahmebeleg nicht aus. |
| Eindeutige Sensorantwort | Antwort wird nur bei zur Firmware passendem Antworttyp und eindeutiger Zuordnung zum offenen Auftrag, Sensor, zur Sitzung und Verbindungsgeneration gewertet. Falls das Protokoll keine Auftragskennung liefert, muss die Zuordnung mit genau einem offenen Auftrag nachweisbar sein. Bei Mehrdeutigkeit bleibt das Ergebnis unklar. |
| Unterbrechung nach dem Schreiben, Zeitüberschreitung oder Prozessneustart | Unklarer Ausgang wird protokolliert. Wiederverbindung und Neustart lösen keinen erneuten Schreibversuch aus. |
| Verspätete oder doppelte Antwort, Antwort aus alter Sitzung oder Generation | Mit gespeicherten, bereinigten Ereignissen reproduzieren. Ein alter oder bereits verarbeiteter Callback ändert keinen späteren Auftrag. |
| Ablehnung oder weitere Kalibrierung erforderlich | Erfassten Antwortcode separat auswerten. Seltene Antworten können zunächst im Replay geprüft werden. Der Bericht weist aus, welche Fälle tatsächlich vom Sensor beobachtet wurden. |

Für jeden Lauf festhalten: Testfall, Build und Firmware, pseudonymisierte Sensor- und Sitzungskennung, GATT-Generation, lokale Auftragskennung, Sensorsekunden und Zeitanker, relative Ereigniszeiten, Schreibstatus, Antworttyp und Auswertung. Pairing-Codes, Geräteadressen, Schlüssel, Messwerte und vollständige BLE-Mitschnitte gehören nicht ins teilbare Protokoll. Bei unklarer Gerätezuordnung, unerwartetem Schreibzugriff oder Störung der laufenden Versorgung wird abgebrochen.

### Vorbereitung ohne verfügbaren Testsensor

Der Hardwarelauf bleibt offen, solange kein separater Testsensor verfügbar ist. Die laufende Kopplung bleibt bestehen. Für die Offline-Vorbereitung eignen sich bereits vorhandene, bereinigte Aufzeichnungen, sofern sie Sensorsekunden, Empfangszeiten und Sitzungswechsel enthalten. Fehlende Fälle lassen sich mit synthetischen Ereignissen ergänzen.

- Referenzfälle für die Zeitumrechnung mit bekanntem Anker, verspäteten Paketen, Uhrzeitsprung und Sitzungswechsel vorbereiten. Ergebnisse anhand der jeweils vorgegebenen Zeitbasis prüfen.
- Die Ereignisfolge aus Schreibstatus, verspäteter oder doppelter Antwort, Verbindungswechsel und Prozessneustart lokal wiedergeben. Synthetische Antworttypen belegen nur das Verhalten der Zuordnung.
- Im Bericht getrennt festhalten, welche Fälle offline geprüft wurden und welche Hardwarebelege fehlen. Zeitbasis, Schreibfähigkeit und Bedeutung der Antwortcodes der realen G7-Firmware bleiben Voraussetzung für die Freigabe.
