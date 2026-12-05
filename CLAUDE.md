# Pelletofen – Regeln für Claude

Inoffizielle Android-App (Kotlin, Compose, Material 3) für einen Pellet-Wasserofen über die
Hersteller-Cloud (Agua IoT): Steuerung, Zeitpläne, Verlauf, Widget. Plan und Backlog: `docs/PLAN.md`.

## Struktur
- `core/` reines JVM: Formeln, Register, Zustand, Befehle (`command/CommandPlanner`), Zeitpläne, Verlauf, Demo-Ofen
- `cloud/` Retrofit-Client zur Cloud-API
- `app/` Hilt, Room, UI (Compose), Worker, Widget
- `config/detekt/` Lint-Konfiguration; `docs/` Plan und Screenshots; `.claude/skills/` verify, ship, safety-review

## Befehle
```bash
export ANDROID_HOME=/opt/android-sdk
./gradlew ktlintFormat
./gradlew test                      # alle Unit-Tests (JVM/Robolectric)
./gradlew ktlintCheck detekt :core:test :cloud:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```
Volle Prüfung dauert 15–25 Minuten: im Hintergrund starten.

## Sicherheit (verbindlich, Verbrennungsgerät)
- Jeder Schreibbefehl läuft durch `core/command/CommandPlanner`. Keine anderen Schreibwege.
- Nur Register der Registerkarte, nur beschreibbare, nur Werte in `set_min..set_max` und passend zu `step`.
- Keine geratenen Register, Werte oder Rohbefehle. Fehlt ein Register: nachfragen, nicht raten.
- Ein/Aus nur über das Ein/Aus-Register und nur, wenn die Freigaberegister (`status_managed_*_enable`) es erlauben.
- Kein automatisches Wiederholen eines Schreibbefehls ohne vorher zu lesen. OkHttp-Retries bleiben aus.
- Zeitpläne: nie „Ein“ bei Alarm, bei Alarm pausieren und Hinweis zeigen. Alarm quittieren bleibt am Gerät.
- Zugangsdaten nur verschlüsselt (Tink), nie im Log, nie im Backup. TLS-Prüfung nie abschalten.
- Keine Tracking-/Werbe-SDKs, keine Herstellernamen oder -logos.
- Nie ändern ohne ausdrücklichen Auftrag: Signing, Keystores (`*.keystore`, `keystore.properties`), Manifest-Berechtigungen.

## Arbeitsweise
- Erst Gerätedaten auswerten (Registerkarte-JSON, Verlauf-CSV, Logcat), dann bauen. Bei Fehlern zuerst einen Test schreiben, der ihn zeigt.
- Testdaten aus Nutzerdateien nur als Auszug ohne Geräte-ID/Seriennummer übernehmen.
- Version (`versionCode`/`versionName` in `app/build.gradle.kts`) bei jeder APK für den Nutzer erhöhen.
- README (Funktionsumfang, Tests-Zahlen, Bekannte Grenzen) bei Funktionsänderungen mitpflegen.
- Commits auf Deutsch. Nur pushen, wenn der Nutzer es möchte (Remote `github`, Branch `main`).
- Antworten an den Nutzer auf Deutsch, knapp: was geändert, was getestet, was nicht.

Themenregeln: `.claude/rules/` (Domänenwissen Register/Zustand, Tests, UI).
