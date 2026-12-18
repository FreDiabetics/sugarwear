# Watchface-Check auf der Galaxy Watch Ultra

Geprüft auf der Galaxy Watch Ultra SM-L705F mit One UI 8 Watch und Firmware `L705FXXS3BZF4`. Die Samsung-Referenzen sind Ultra Analog und Ultra-Leistung, auf Englisch Ultra Performance.

## Samsung Ultra Analog

Langes Drücken öffnet die Ziffernblattauswahl. Über **Anpassen** startet der Samsung-Editor. Er bietet Indizes, Stil, Farbe, Zeiger und Schwachlichtmodus. Drei Komplikationsseiten markieren den oberen Bogen, die drei Innenkreise und die Außenbögen jeweils separat.

Die aktiven Konturen pulsieren blau. Bei der Auswahl von Zeigern oder Komplikationen dunkelt der Editor die übrigen Elemente ab. Ein Tipp auf den Außenbogen öffnete die Auswahlliste des Systems. Im Live-Bild bleibt die schwarze Fläche des linken Innenkreises sichtbar, wenn der Datenanbieter einen Platzhalter zeigt.

## Samsung Ultra Performance

Der eigene Editor bietet Stil, Farbe und Schwachlichtmodus. Die drei Komplikationsseiten markieren den oberen Halbkreis zusammen mit dem großen Innenkreis, danach die beiden inneren Bögen und zuletzt die drei Außenbögen. Die ausgewählten Flächen bleiben lesbar, während die übrige Vorschau abgedunkelt wird. Die blaue Slot-Kontur pulsiert wie bei Ultra Analog. Bei einem Außenbogen erschien der Berechtigungsdialog des Systems.

## ApeX

Die Metalloptionen, Texturen und Vorschaubilder sind aus dem Paket entfernt. Mit der vorherigen Metalloption war die schwarze Unterlage der drei Innenkomplikationen ausgeblendet. Die Unterlagen liegen jetzt dauerhaft hinter den Slots. Die Überarbeitung entfernt auch die helle Einfassung, die durch den Metallhintergrund hinter den festen Außenindizes sichtbar wurde.

Das vorhandene Außenindizes-Bild hat zwischen seinen 228 Strichen zwölf Lücken auf den Stundenachsen. Die festen Außenindizes ergänzen dort je einen Strich in der Länge und Stärke der vorhandenen langen Striche. Der Vergleich zweier Live-Aufnahmen bestätigt alle zwölf neuen Striche. Zwischen den Strichen bleibt der Außenrand schwarz. Die Stundenzahlen verwenden weiterhin ihre vorhandenen Bildpfade.

## Orbit

Der Editor führt die zehn bestehenden Texturen unter **Orbit-Metall**. Sie gehören zum Orbit-Paket. Die IDs für die gespeicherten Varianten behalten ihren Wert. Die Vorschau von Metall 01 zeigte die violette Textur auf der Uhr. Orbit verwendet seine vorhandenen Komplikationsflächen und Außenmarkierungen.

## Systemeditor und Zeiger

Die Samsung-System-GUI für deklarative Ziffernblätter zeigt ApeX und Orbit jeweils mit einer gemeinsamen Komplikationsseite. Die Formen und Namen der einzelnen Slots kommen aus den Ziffernblättern. Navigation, Puls und Auswahl der Datenanbieter rendert der Systemeditor. Die separaten Samsung-Seiten der beiden Referenzen stammen aus deren eigenen Editor-Activities.

Beide SugarWear-Ziffernblätter legen in allen vier Zeigerstilen je eine leicht versetzte schwarze Kopie hinter Stunden- und Minutenzeiger. Der Versatz beträgt im 512er Layout einen Pixel nach rechts und zwei nach unten. Die Kopie ist im Ambient-Modus ausgeblendet. Der Sekundenzeiger verwendet seine bestehende Darstellung. [WFF-Zeitdarstellung](https://developer.android.com/training/wearables/wff/time)

## Prüfergebnisse

Auf der Uhr öffnete die Graphfläche beider Ziffernblätter das SugarWear-Graphfenster. Bei Orbit öffneten ein Innenkreis und ein Außenbogen die Auswahl der Datenanbieter. Bei ApeX öffnete sie sich ebenfalls bei einem Innenkreis. Im vorherigen Lauf öffnete sie sich auch bei einem Außenbogen. Der erneute Start nach dem ApeX-Paketwechsel zeigte die vollständigen Striche auf schwarzem Außenrand. In dessen Editor folgt auf Hintergrund direkt Außenindizes.

Die beiden Release-APKs enthalten keine DEX-Dateien. Ihr gepacktes XML ist bytegleich mit den Quellen. Beide bestehen den offiziellen WFF-4-Validator und Googles Speicherprüfung für 100 MB im aktiven Modus und 10 MB in Ambient. Für ApeX ermittelt das Tool 18.786.464 Byte aktiv und 9.758.880 Byte in Ambient. Für Orbit ermittelt es 24.480.740 und 7.968.756 Byte. Die Gradle-Läufe melden 1.380 erfolgreiche Unit-Tests, bestandene Kotlin-Prüfungen und Android Lint für beide Watchface-Module.
