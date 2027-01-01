# Pelletofen

Native Android-App (Kotlin, Jetpack Compose, Material 3) zur Steuerung eines Pelletofens mit
Micronova-Steuerung (z. B. X100 EVO / „AGUA IoT“) über dieselbe Cloud-API wie die Hersteller-App,
ergänzt um eigene Zeitpläne, Verlauf, Widget und Benachrichtigungen.

> **Inoffiziell und ohne Gewähr.** Diese App steht in keiner Verbindung zum Hersteller des Ofens oder
> der Steuerung und wird von diesen weder unterstützt noch geprüft. Die Nutzung erfolgt auf eigene
> Gefahr, für Schäden an Ofen, Heizungsanlage oder Gebäude wird keine Haftung übernommen. Die App
> ersetzt und umgeht keine Sicherheitsfunktion des Ofens. Lass den Ofen nie in einem Zustand
> unbeaufsichtigt, den du nicht vor Ort beurteilen kannst, und beachte die Bedienungsanleitung.

| Übersicht | Tablet / Querformat | Alarm |
|---|---|---|
| ![Dashboard](docs/screenshots/dashboard_phone.png) | ![Tablet](docs/screenshots/dashboard_tablet.png) | ![Alarm](docs/screenshots/dashboard_alarm.png) |

| Zeitpläne (Heute) | Zeitpläne (Woche) | Ofen-Einstellungen | Verlauf | Registerbrowser |
|---|---|---|---|---|
| ![Heute](docs/screenshots/schedules_today.png) | ![Woche](docs/screenshots/schedules_week.png) | ![Einstellungen](docs/screenshots/stove_settings.png) | ![Verlauf](docs/screenshots/history.png) | ![Register](docs/screenshots/register_browser.png) |

Die Screenshots stammen aus den Screenshot-Tests mit dem simulierten Demo-Ofen.

---

## Funktionsumfang

**Übersicht (Dashboard)**
- Status als Klartext aus der Registerkarte (`enc_val`, Sprache wählbar, Rückfall ENG), farbcodiert:
  aus, startet, heizt, Bereitschaft, schaltet ab, Alarm.
- Ein/Aus mit Bestätigungsdialog und Fortschritt „Befehl wird gesendet … bestätigt“. Die Schaltfläche
  erscheint nur, wenn die Registerkarte Ein bzw. Aus im aktuellen Zustand erlaubt
  (`status_managed_on_enable` / `status_managed_off_enable`). Bei Alarm ist Einschalten gesperrt.
  Vor jedem manuellen Ein/Aus liest die App den Ofen neu; schlägt das Lesen fehl, wird nichts gesendet.
- Raum-Soll von 40,5 °C wird wie am Ofendisplay als „H2O“ angezeigt (Dashboard, Zeitplan, Verlauf),
  mit Hinweis in der Raum-Karte. Setzen lässt sich H2O nur am Ofen: Die Registerkarte erlaubt
  höchstens `set_max` (beim NEW YORK 40 °C), und die App schreibt nie außerhalb der Grenzen.
  Werte-Texte der Registerkarte (z. B. „t-E“) werden statt der Zahl angezeigt.
- Wasser-Ist und Wasser-Soll (−/+ und Slider, Schrittweite aus `step`, Grenzen aus `set_min`/`set_max`).
  Der Sollwert wird erst mit „Übernehmen“ gesendet, damit nicht jede Slider-Bewegung einen Schreibbefehl auslöst.
- Leistungsstufe als Segmentauswahl mit Namen aus `enc_val`, Abgastemperatur, reale Leistung,
  Pelletreserve, Raum-Ist/-Soll (falls vorhanden), Betriebsstunden, Abgasgebläse, Unterdruck.
- Pull-to-refresh, automatische Aktualisierung (Standard 5 Min., einstellbar), nach Befehlen
  schnelles Nachlesen bis zur Bestätigung. Hinweise bei „Ofen offline“, Cloud-Fehlern und veralteten Werten.
- Eine Zeile zeigt die nächste Zeitplan-Aktion des gewählten Ofens („Nächste: heute 22:30, Aus“) oder
  „Zeitpläne pausiert“. Ohne anstehende Aktion erscheint nichts. Nur Anzeige.

**Ofen-Einstellungen (zur Laufzeit aus der Registerkarte gebaut)**
- Jedes beschreibbare Register (`…_set`) als Schalter, Auswahl (`enc_val`) oder Zahl, mit Einheit
  (`format_string`), Grenzen und Schrittweite, gruppiert nach Präfix. Nicht freigegebene Register
  (`…_enable`) sind ausgeblendet.
- Schutzstufen: Änderbar sind nur Temperatur-Sollwerte, Leistungsstufe und Uhr. Alles andere ist nur
  lesbar. In der bewusst zu aktivierenden Expertenansicht (Warnhinweis) braucht jede Änderung einen
  Dialog mit Registername, altem und neuem Wert.
- Ofenuhr anzeigen und mit dem Handy abgleichen.
- Registerbrowser mit Rohwert, Formel, Schutzstufe und Freigabe, dazu Export als Text oder als
  vollständige JSON-Registerkarte.

**Zeitpläne (laufen auf dem Handy)**
- Tabs Heute · Woche · Profile · Protokoll. **Heute** zeigt den Tagesplan als Balken (Aus / Heizen mit
  Stufe), eine Jetzt-Linie, „Jetzt geplant: … bis …“ und die Einträge des Tages mit Ergebnis aus dem
  Protokoll („erfolgreich“, „geplant“, „nicht im Protokoll“). Block oder Eintrag antippen öffnet den
  Eintrag. Der Balken ist der Plan, nicht der tatsächliche Ofenzustand.
- Hinweise zu Benachrichtigungen, Akku und „läuft auf dem Handy“ stehen nur noch im Tab Profile,
  Warnungen (Alarm, exakte Alarme, Konflikte, EEPROM) auf allen Tabs.
- Profile (z. B. Werktag, Wochenende, Urlaub) mit Aktivieren/Deaktivieren, Umbenennen, Kopieren.
- Nach dem Abmelden laufen keine Zeitpläne. Profile bleiben gespeichert und gelten nach der nächsten
  Anmeldung wieder. Was während der Abmeldung fällig war oder noch auf einen neuen Versuch wartete,
  wird nicht nachgeholt.
- Uhrzeiten, die beim Anlegen, Ändern oder Aktivieren schon vorbei sind, werden nicht ausgeführt, sondern als
  „übersprungen“ protokolliert. Was während einer Pause fällig war, wird nach dem Einschalten nicht nachgeholt.
  Schon vorher geplante Aktionen, die noch warten (z. B. auf Netz), werden weiter nachgeholt.
- Preset „Effizient“ (aus dem Verlauf eines Wasserofens ohne Pufferspeicher abgeleitet): 5:30 Ein mit
  Leistungsstufe 3, 9:00 Stufe 2, 22:30 Aus. Ziel: weniger Neuzündungen nach Stand-by in der Nacht und
  kein stundenlanges Schwachbrennen bei kaltem Haus. Wird inaktiv angelegt, Stufen bleiben in
  `set_min..set_max`, der Wasser-Sollwert wird nicht verändert. Der Verlauf zeigt Brennstarts und Alarme.
- Einträge mit Wochentagen, Uhrzeit und Aktionen: Ein/Aus, Wasser-Soll, Raum-Soll, Leistungsstufe
  und Betriebsmodus. Ein Eintrag darf mehrere Aktionen kombinieren (z. B. 6:00 „Ein, Wasser 70 °C,
  Eco-Stop aus“).
- **Betriebsmodus planen** (z. B. Eco-Stop, Stand-by, Sleep, Auto-Leistung): nur in der
  Expertenansicht und nur für Register aus einer festen Liste (`eco_stop_set`, `standby_set`,
  `sleep_mode_set`, `fun_auto_set`, `power_auto_set`, `natural_mode_manual_set`,
  `multifire_modality_set`, `therm_ext_set`), die die Registerkarte als beschreibbar und freigegeben
  ausweist und die Klartextwerte (`enc_val`) haben. Beim Speichern zeigt ein Dialog Register, alten
  und neuen Wert. Ist die Expertenansicht bei der Ausführung aus, wird der Modus übersprungen und
  protokolliert, die übrigen Aktionen laufen trotzdem.
- Wochenansicht (Timeline) mit den Ausnahmen darunter: einzelne Tage (überspringen oder „wie Sonntag im Profil
  Wochenende“), „Heute überspringen“, alles pausieren.
- Prüfung beim Anlegen gegen `set_min`/`set_max`/`step`, Warnung bei Konflikten (gleiche Zeit) und
  bei vielen EEPROM-Schreibvorgängen.
- Ausführung über `AlarmManager.setExactAndAllowWhileIdle` und WorkManager mit Wiederholung bei
  Fehlern. Nach Neustart, App-Update und Zeit- oder Zeitzonenwechsel werden die Alarme neu geplant,
  eine periodische Überwachung dient als Sicherheitsnetz.
- Ist die Einstellungsdatei beschädigt, wird sie durch die Standardwerte ersetzt (Expertenansicht
  aus, übrige Einstellungen wie Demo-Modus oder Ofenauswahl zurückgesetzt). **Die Zeitpläne sind dann
  pausiert**, bis sie im Tab „Zeitpläne“ wieder eingeschaltet werden. Profile und Verlauf bleiben erhalten.
- Verpasste Aktionen werden beim nächsten Start einmalig nachgeholt, wenn sie höchstens X Minuten
  alt sind (einstellbar). Sonst stehen sie als „verpasst“ im Protokoll. Von mehreren verpassten
  Aktionen gleicher Art wird nur die letzte ausgeführt.
  Auch ein Wiederholversuch lässt jede Aktion weg, für die inzwischen ein späterer Termin dran war
  (Protokoll: „ersetzt durch spätere Aktion“).
  Wird der Eintrag vor dem Wiederholversuch gelöscht, deaktiviert oder auf eine andere Uhrzeit gelegt,
  sein Profil deaktiviert oder der Tag übersprungen, wird nichts mehr gesendet (Protokoll:
  „übersprungen“, ohne Benachrichtigung). Wurden seine Aktionen geändert, wiederholt der Versuch nur
  die unveränderten.
  Wird ein Lauf unterbrochen, holt der nächste die noch nicht begonnenen Aktionen nach oder
  protokolliert sie als „verpasst“.
- Nach jeder Ausführung wird der Wert zurückgelesen. Bei Fehlschlag kommt eine Benachrichtigung.
  Das Protokoll zeigt, wann, was und mit welchem Ergebnis ausgeführt wurde.
- Export als Home-Assistant-Automationen oder als Text (z. B. für Hubitat Rule Machine mit den
  Befehlen des Hubitat-Treibers). Eine Meldung zeigt, ob die Datei gespeichert wurde.
- Ofeneigene Zeitschaltuhr (`chrono_*`): kein eigener Tab mehr (0.4.0). Die App warnt nur, wenn sie
  gleichzeitig mit App-Zeitplänen aktiv ist.

**Benachrichtigungen** mit eigenem Kanal je Typ, einzeln abschaltbar: Alarm (Klartext aus
`enc_val`), Zündung fehlgeschlagen, Pellets knapp/leer, Ofen offline, Zeitplan fehlgeschlagen oder
wegen Alarm pausiert. „Ofen offline“ meldet auch, wenn der Ofen nicht überwacht wird, weil die Anmeldung
abgelehnt wird oder die Cloud Fehler liefert (nach zwei fehlgeschlagenen Lesungen in Folge). Jeder Zustand wird nur einmal gemeldet. Konnte Alarm, Pellets knapp oder
Ofen offline nicht gemeldet werden (Typ aus oder Berechtigung fehlt), wird das beim nächsten Lesen
nachgeholt, solange der Zustand anhält. „Pellets knapp“ und „Ofen offline“ verschwinden wieder,
sobald die Reserve nicht mehr erreicht ist bzw. der Ofen wieder antwortet; Alarm-Meldungen bleiben. Verpasste Zeitplan-Einträge (Handy aus
oder offline, Nachholfenster vorbei) meldet der Kanal „Zeitplan fehlgeschlagen“ gesammelt: eine
Benachrichtigung je Ofen und Durchlauf mit Anzahl sowie Profil und Zeit des letzten Eintrags.
Wird ein geplantes Ein oder Aus nicht ausgeführt, weil der Ofen es im aktuellen Betriebszustand nicht
erlaubt oder die Registerkarte keinen Wert dafür nennt, meldet derselbe Kanal den Grund (Protokoll:
„übersprungen“, kein neuer Versuch). War der Ofen schon im gewünschten Zustand, kommt keine Meldung.

**Weiteres**
- Home-Screen-Widget (Glance) mit Status, Wassertemperatur, Aktualisieren und Ein/Aus. Ein/Aus öffnet
  den Bestätigungsdialog der App.
- Schnelleinstellungs-Kachel mit Status. Antippen öffnet den Bestätigungsdialog.
- Verlauf: Messwerte lokal in Room (höchstens einer pro Minute, 90 Tage), für 24 h und 7 Tage:
  Betriebszustand als farbige Zeitleiste mit Dauer je Zustand, Wassertemperatur Ist/Soll,
  Raumtemperatur Ist/Soll, Leistung (real und Stufe), Abgas sowie alle weiteren Temperaturfühler der
  Registerkarte (z. B. Puffer). Tabellenansicht, CSV-Export mit Zustand, Statustext und allen
  Temperaturen. Bestehende Verlaufsdaten bleiben beim Update erhalten (Datenbank-Migration).
- Mehrere Öfen pro Konto: Auswahl oben auf jeder Seite, mit Modell und Seriennummer.
- Einstellungen: Konto, Abfrageintervall, Hintergrundüberwachung, Sprache der Statustexte, °C/°F,
  System/Hell/Dunkel, Dynamic Color, Benachrichtigungen, Nachholfenster, EEPROM-Limit,
  Basis-URL/Customer-Code/Brand-ID (Experten), Debug-Log mit Export.
- Demo-Modus mit zwei simulierten Wasseröfen (ohne Login), samt Alarm-, Pellet- und Offline-Simulation.
- Fehlerdiagnose: Stürzt die App ab, bietet sie beim nächsten Start einen Absturzbericht zum Teilen an
  (lokal gespeichert, ohne Zugangsdaten). Bei Anmeldeproblemen zeigt die Meldung HTTP-Status und
  Servertext; im Anmeldebildschirm (Bereich „Experten“) lässt sich das Debug-Log einschalten und teilen.
- Deutsch (Standard) und Englisch, TalkBack-Beschriftungen, Kontrast der Statusfarben geprüft,
  adaptives Layout für Handy, Tablet und Querformat.

## Sicherheitskonzept

- **Eine einzige Stelle für Schreibbefehle** (`core/command/CommandPlanner`): nur Register der
  Registerkarte, nur beschreibbare, nur Werte innerhalb `set_min..set_max` (bei Uhr-Registern als
  Rohwert, wie in den Referenzimplementierungen) und passend zur Schrittweite. Register ohne Grenzen
  sind nicht beschreibbar. Der Wert muss außerdem in die Maske passen.
- **Ein/Aus** ausschließlich über das Ein/Aus-Register (kontrollierte Abschaltsequenz). Erlaubt nur,
  wenn die Freigaberegister der Registerkarte es im aktuellen Zustand zulassen, Einschalten nie bei Alarm.
  Die zu schreibenden Werte kommen nur aus den `enc_val`-Texten „ON“/„OFF“ der Registerkarte. Fehlt ein
  Text, bietet die App die jeweilige Aktion nicht an (Zeitpläne protokollieren sie als übersprungen).
- **Keine geratenen Register** im Normalbetrieb. Die Schutzstufe „änderbar“ ist eine Allowlist,
  unbekannte Register sind nie frei schreibbar.
- **Keine automatische Wiederholung von Schreibbefehlen:** Eine Schreibanfrage wird genau einmal
  gesendet, danach wird nur ihr Status abgefragt. OkHttp-Wiederholungen sind abgeschaltet. Ein
  Zeitplan-Wiederholversuch liest zuerst den Ofen und sendet nur, was noch fehlt.
- **Zeitpläne bei Alarm pausiert**, Hinweis in App und Benachrichtigung. Werte, die schon stimmen,
  werden nicht erneut geschrieben.
- **EEPROM-Schutz:** Register ab Offset 0x8000 liegen im EEPROM der Steuerung. Automatische
  Schreibvorgänge sind pro Ofen und Tag begrenzt (Standard 20, wie in der Home-Assistant-Integration).
  Blockiert das Limit eine Zeitplan-Aktion, gilt sie als fehlgeschlagen und es kommt eine Benachrichtigung.
  Mehrere Sollwerte eines Zeitplaneintrags gehen in einer Anfrage hinaus.
- **Polling serialisiert:** Es läuft immer nur eine Cloud-Anfrage gleichzeitig, gleichzeitige
  Aktualisierungen teilen sich eine Leseanfrage.
- **Zugangsdaten und Token** verschlüsselt (Tink AES-256-GCM, Schlüssel im Android Keystore), im
  No-Backup-Verzeichnis, nie im Log. `allowBackup=false` und Ausschlussregeln für Cloud-Backup und
  Gerätetransfer. Nur HTTPS mit System-Zertifikaten, die TLS-Prüfung ist nie abgeschaltet.
- Keine Tracking- oder Werbe-Bibliotheken.

## Einrichtung

### Voraussetzungen
- JDK 17 oder neuer (getestet mit 21)
- Android SDK mit Platform **37.2** (`platforms;android-37.2`) und Build-Tools 37
- Aktuelles Android Studio oder nur die Kommandozeile. Der Gradle-Wrapper lädt Gradle 9.9.3.
  Seine Prüfsumme steht als `distributionSha256Sum` in `gradle/wrapper/gradle-wrapper.properties` und muss bei
  jedem Wechsel der Gradle-Version mitgeändert werden (Wert von <https://gradle.org/release-checksums/>).

Toolchain: AGP 9.5.3, Kotlin 2.4.21 (Built-in Kotlin), KSP 2.3.14, Hilt 2.60.1, Compose BOM
2026.11.01, compileSdk 37.2, targetSdk 37, minSdk 26.

### Bauen und installieren
```bash
echo "sdk.dir=/pfad/zum/android-sdk" > local.properties
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Release (R8)
```bash
# optional: keystore.properties im Projektordner (nicht in git)
#   storeFile=pelletofen.jks
#   storePassword=…
#   keyAlias=pelletofen
#   keyPassword=…
./gradlew :app:assembleRelease
```
Ohne `keystore.properties` entsteht `app-release-unsigned.apk`. Die App verwendet
`USE_EXACT_ALARM` (ab Android 13 bei der Installation gewährt). Für eine Veröffentlichung im Play
Store müsste man diese Berechtigung entfernen und nur `SCHEDULE_EXACT_ALARM` mit Abfrage nutzen,
denn Google erlaubt `USE_EXACT_ALARM` nur für Wecker- und Kalender-Apps.

### Tests und Prüfungen
```bash
./gradlew :core:test :cloud:test :app:testDebugUnitTest   # Unit-, Integrations- und Compose-UI-Tests
./gradlew ktlintCheck detekt :app:lintDebug                  # Stil und statische Analyse
./gradlew :app:testDebugUnitTest --tests '*ScreenshotTest*' -PrecordScreenshots   # PNGs in app/screenshots
```
Die Tests laufen ohne Gerät auf der JVM, Android-Teile mit Robolectric. Stand: 250 Tests im Kern,
76 Cloud-Tests (MockWebServer), 283 App-Tests.

| Bereich | Was geprüft wird |
|---|---|
| Formelauswerter | alle geforderten Fälle (`-2**2`, `7//2`, `-7//2`, `-7%3`, `IF(… and …)`, `(300-65536)/10`, `41/2`, `# Mod 16`) und ~40 weitere, Schutz gegen Missbrauch |
| Wertumrechnung | Maske, BCD bei `is_hex`, Rundung, Vorzeichen, 0x8000 = unbekannt, Grenzen, Rohwert-Grenzen |
| Zeitpläne | Wochentage, Zeitzonen, Sommerzeit (Lücke und doppelte Stunde), Ausnahmen, Nachholen, Gültigkeit, Konflikte, Export |
| Cloud (MockWebServer) | Signup, Login, Pflicht-Header, falsches Passwort, 401 und Refresh, Ablauf, Fallback-Login, asynchrones Lesen mit „waiting“, Ofen antwortet nicht, Schreiben genau einmal, fehlendes „Cmd“, Netzwerkfehler (nach angenommenem Schreiben: „nicht bestätigt“), leere oder Nicht-JSON-Antworten (z. B. HTML-Fehlerseite), Fehlertext des Servers |
| App-Integration | Login bis Lesen, serialisiertes Polling, Bestätigung, Grenzen, EEPROM-Limit, Offline, Logout, Zeitplan-Engine (pünktlich, keine Doppelausführung, Alarm, verpasst, Nachholen, Wiederholung, Pause), Benachrichtigungen, mehrere Öfen, Verlauf, neue Registerkarte bei geänderter Karten-ID |
| Compose-UI | Dashboard (Bestätigung, Sollwert erst bei „Übernehmen“, Grenzen, Alarm, Offline, °F), Zeitpläne „Heute“ (Tagesblöcke, Ergebnis, Antippen), Zeitplan-Editor (Grenzen, Wochentage, Konflikte, Alarm gestellt, Modus nur mit Expertenansicht und Bestätigung), Ofen-Einstellungen (Schutzstufen, Experten-Dialog, Uhr) |
| App-Start | echte App mit Hilt auf API 36 und 37: Demo starten, Ein/Aus, Ofen wechseln, Zeitpläne anlegen, alle Seiten, Expertenansicht, Neuaufbau der Activity, Abmelden und erneut Demo; Hintergrund-Ausnahmen lassen den Test scheitern |
| Datenbank | Migration Version 1 → 2 behält Verlauf und Zeitpläne |

## Erste Inbetriebnahme am echten Ofen

Erst wenn alle Tests grün sind, und in dieser Reihenfolge:

1. **Nur lesen:** anmelden, Werte im Dashboard mit dem Display des Ofens oder der Hersteller-App
   vergleichen (Status, Wasser-Ist/-Soll, Leistungsstufe, Uhrzeit). Keine Zeitpläne anlegen.
2. **Registerliste exportieren:** *Ofen → Registerbrowser →* Symbol „Text“ oder „JSON“. Die Datei
   enthält keine Zugangsdaten. Prüfe, ob Wasser-Soll/-Ist und Leistungsstufe auf die richtigen Register
   zeigen (Dashboard und Registerbrowser).
3. **Genau einen unkritischen Sollwert ändern:** z. B. Wasser-Soll um 1 °C. Warten, bis „bestätigt“
   erscheint, am Ofen kontrollieren und wieder zurückstellen.
4. Erst danach Ein/Aus vor Ort testen und anschließend Zeitpläne nutzen.

## Bekannte Grenzen

- **Ofeneigene Zeitschaltuhr (`chrono_*`)** wird nicht angezeigt und nicht bearbeitet (Struktur je Ofen
  verschieden, für diesen Ofen nicht bestätigt). Die Register bleiben in der Expertenansicht sichtbar.
- **Modus-Register** (`eco_stop_set`, `standby_set` usw.) stammen aus den Registerkarten der
  Referenzimplementierungen. Ob dieser Ofen sie hat und was sie genau bewirken, ist nicht bestätigt;
  die Auswahl erscheint nur für Register, die die echte Registerkarte enthält.
- **Tests laufen auf der JVM, nicht auf Android:** Robolectric nutzt die Regex-Engine der JVM, Android
  dagegen ICU. Ein unmaskiertes `}` in einem regulären Ausdruck brachte deshalb die App auf dem Gerät
  zum Absturz, obwohl alle Tests grün waren (behoben in 0.2.1). `RegexPortabilityTest` prüft seitdem
  alle regulären Ausdrücke im Quelltext. Andere Unterschiede dieser Art sind nicht ausgeschlossen; der
  Absturzbericht beim nächsten Start hilft bei der Suche.
- **Registerschlüssel** für Wasser, Leistung und Uhr sind aus den Referenzimplementierungen und der
  Registerkarte abgeleitet, nicht aus der echten Registerliste dieses Ofens.
- **BCD-Dekodierung beim Lesen von `is_hex`-Registern** (z. B. Rohwert 0x11 = Monat 11) ist aus den
  Daten der Home-Assistant-Fixtures abgeleitet. Die Referenzimplementierungen dekodieren das beim
  Lesen nicht.
- **Zustandserkennung** (Farben, Zeitplan-Prüfungen, Bestätigung von Ein/Aus) nutzt zuerst den
  italienischen Klartext von `status_get`, dann den englischen. Grund: Englische Übersetzungen sind
  teils falsch (NEW YORK: „START“ für aus, „OFF“ für Stand-by), dadurch hätte ein Zeitplan „Ein“ im
  Zustand aus und „Aus“ im Stand-by übersprungen. Unbekannte Texte erscheinen als „Unbekannt“ (grau).
- **Zeitpläne laufen auf dem Handy.** Ist es aus, ohne Netz oder beendet der Hersteller-Energiesparer
  die App, werden Aktionen nachgeholt oder als „verpasst“ protokolliert. Für Betrieb ohne Handy gibt
  es den Export als Regelvorlage und die Zeitschaltuhr des Ofens.
- **Bisher nicht auf einem echten Gerät ausprobiert:** Release-Build mit R8, Widget, Kachel,
  Doze-Verhalten, Neustart. Die Tests laufen auf der JVM mit Robolectric.
- Nur Cloud: Bluetooth und lokale Steuerung gehören nicht zum Umfang.
- Die Toolchain ist sehr aktuell (AGP 9.5, Kotlin 2.4). Ältere Android-Studio-Versionen können das
  Projekt eventuell nicht öffnen.

## Weiterentwicklung mit Claude
Regeln für Claude stehen in `CLAUDE.md`, wiederkehrende Abläufe als Skills in `.claude/skills/`
(`verify`, `ship`, `safety-review`), Plan und Backlog in `docs/PLAN.md`.

## Architektur

```
core/   reines Kotlin/JVM: Formelauswerter, Registerkarte, Wertumrechnung, Statusklassifizierung,
        CommandPlanner (Schreibprüfung), Schutzstufen, EEPROM-Budget, Zeitplan-Berechnung,
        Nachholplanung, Validierung, Konflikte, Export, Verlauf/CSV, simulierter Demo-Ofen
cloud/  reines Kotlin/JVM: Retrofit-API, Header-Interceptor, Session/Token-Refresh, asynchrones
        Lesen/Schreiben mit deviceJobStatus (Testfixture: FakeCloud für MockWebServer)
app/    Android: Hilt, Room, DataStore, Tink, StoveRepository (serialisierter Zugriff),
        ScheduleRunner, AlarmManager/WorkManager, Benachrichtigungen, Compose-UI, Glance-Widget, Kachel
```

Datenfluss: `StoveBackend` (Cloud oder Demo) → `StoveRepository` (ein Mutex für alle Anfragen,
gemeinsame Leseanfrage, Registerkarten-Cache in Room) → `StoveView` (Interpretation) → UI.
Nach jedem Lesen laufen die Listener für Verlauf, Benachrichtigungen und Widget.

### Cloud-API (Kurzfassung)
Basis-URL `https://stufepelletitalia.agua-iot.com` (einstellbar), Header `Accept`, `Origin: file://`,
`id_brand: 1`, `customer_code: 015142`. Ablauf: `/appSignup` (201) → `/userLogin` (`local: true`,
`Authorization: <App-UUID>`) → `/deviceList` → `/deviceGetInfo` → `/deviceGetRegistersMap` →
`/deviceGetBufferReading` + `GET /deviceJobStatus/<id>` (Lesen) bzw. `/deviceRequestWriting` +
Statusabfrage (Schreiben, Erfolg nur mit `Cmd`). Token-Ablauf aus dem JWT-Claim `exp`,
Erneuerung über `/refreshToken`.

## Datenschutz
Alle Daten bleiben auf dem Gerät: Zeitpläne, Verlauf, Protokoll und Registerkarten-Cache liegen in
Room, Einstellungen in DataStore, Zugangsdaten verschlüsselt. Es gibt keine Analyse-, Tracking- oder
Werbedienste. Netzwerkverbindungen gehen nur zur eingestellten Cloud-Adresse.

## Danksagung und Lizenzen
Das Protokollwissen stammt aus
[home_assistant_micronova_agua_iot](https://github.com/vincentwolsink/home_assistant_micronova_agua_iot)
(Apache-2.0) und dem Hubitat-Treiber
[stufeapelletitalia-hubitat](https://github.com/2eno/stufeapelletitalia-hubitat). Code wurde nicht
übernommen. Die Demo-Registerkarte ist frei erfunden. Bibliotheken: AndroidX/Jetpack (Apache-2.0),
OkHttp/Retrofit (Apache-2.0), kotlinx (Apache-2.0), Dagger/Hilt (Apache-2.0), Tink (Apache-2.0).

Die Lizenz für dieses Projekt ist noch nicht festgelegt.
