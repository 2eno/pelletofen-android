# Pelletofen – Regeln für Claude

Inoffizielle Android-App (Kotlin, Compose, Material 3) für einen Pellet-Wasserofen über die
Hersteller-Cloud. Module: `core` (reines JVM: Formeln, Register, Zustand, Befehle, Zeitpläne,
Verlauf, Demo-Ofen), `cloud` (Retrofit-Client), `app` (Hilt, Room, UI, Worker, Widget).
Plan und Backlog: `docs/PLAN.md`.

## Sicherheit (verbindlich, Verbrennungsgerät)
- Jeder Schreibbefehl läuft durch `core/command/CommandPlanner`. Keine anderen Schreibwege.
- Nur Register der Registerkarte, nur beschreibbare, nur Werte in `set_min..set_max` und passend zu `step`.
- Keine geratenen Register, Werte oder Rohbefehle. Fehlt ein Register in der Karte: nachfragen, nicht raten.
- Ein/Aus nur über das Ein/Aus-Register und nur, wenn die Freigaberegister (`status_managed_*_enable`) es erlauben.
- Kein automatisches Wiederholen eines Schreibbefehls ohne vorher zu lesen. OkHttp-Retries bleiben aus.
- Zeitpläne: nie „Ein“ bei Alarm, bei Alarm pausieren und Hinweis zeigen. Alarm quittieren bleibt am Gerät.
- Zugangsdaten nur verschlüsselt (Tink), nie im Log, nie im Backup. TLS-Prüfung nie abschalten.
- Keine Tracking-/Werbe-SDKs, keine Herstellernamen oder -logos.

## Gelernte Fallen
- Tests laufen auf der JVM (Robolectric), nicht auf Android. Android nutzt ICU für Regex: `{`/`}` immer
  escapen (`RegexPortabilityTest`). Bei anderen JVM/Android-Unterschieden (Locale, API-Level, Hintergrund-
  Threads) genauso vorsichtig sein.
- Englische `enc_val`-Texte der Registerkarten sind teils falsch (NEW YORK: „START“ = aus, „OFF“ = Stand-by).
  Zustand kommt zuerst aus dem italienischen Text (`StatusClassifier`).
- `format_string` ist oft nur `{0}`: Temperaturen über `is_temperature` erkennen.
- Raum-Soll 40,5 °C = „H2O“ (nur Anzeige; `set_max` ist 40, die App schreibt 40,5 nie).
- Erst Gerätedaten auswerten (Registerkarte-JSON, Verlauf-CSV, Logcat), dann bauen. Für einen Fehler zuerst
  einen Test schreiben, der ihn zeigt.
- Testdaten aus Nutzerdateien nur als Auszug ohne Geräte-ID/Seriennummer übernehmen.

## Befehle
```bash
export ANDROID_HOME=/opt/android-sdk
./gradlew ktlintFormat
./gradlew ktlintCheck detekt :core:test :cloud:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
./gradlew :app:testDebugUnitTest --tests '*ScreenshotTest*' -PrecordScreenshots   # PNGs in app/screenshots
```
Volle Prüfung dauert 15–25 Minuten: im Hintergrund starten. Skills: `verify`, `ship`, `safety-review`.

## Konventionen
- UI-Texte Deutsch (`values/`) und Englisch (`values-en/`), immer beide. Keine Strings im Code.
- Neue UI mit `testTag`, Compose-Test in `app/src/test/.../ui/`, bei sichtbaren Änderungen Screenshot-Test.
- Version (`versionCode`/`versionName` in `app/build.gradle.kts`) bei jeder APK für den Nutzer erhöhen.
- README (Funktionsumfang, Tests-Zahlen, Bekannte Grenzen) bei Funktionsänderungen mitpflegen.
- Commits auf Deutsch. Nur pushen, wenn der Nutzer es möchte (Remote `github`, Branch `main`).
- Antworten an den Nutzer auf Deutsch, knapp: was geändert, was getestet, was nicht.
