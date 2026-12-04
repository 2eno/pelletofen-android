---
name: verify
description: Volle Prüfung des Pelletofen-Projekts (Format, ktlint, detekt, alle Tests, Android-Lint, Debug-Build) mit kurzer Auswertung. Verwenden vor jedem Commit und vor jeder APK.
---

1. `export ANDROID_HOME=/opt/android-sdk; ./gradlew ktlintFormat --console=plain -q`
2. Im Hintergrund starten (dauert 15–25 Minuten), Ausgabe in eine Datei im Scratchpad:
   `./gradlew ktlintCheck detekt :core:test :cloud:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain -q`
3. Danach auswerten:
   - Test-Zahlen je Modul aus `*/build/test-results/**/*.xml` (tests, failures, errors) und jeden
     Fehlschlag mit Testname und Meldung.
   - `app/build/reports/lint-results-debug.txt` (Ziel: „No issues found.“).
   - Zeilen mit `e: ` (Kompilierfehler) und detekt-/ktlint-Verstöße aus der Ausgabe.
4. Ergebnis in 2–4 Zeilen melden: Tests je Modul, Lint, Build. Nichts als grün melden, was nicht gelaufen ist.
5. Bei Fehlern: Ursache beheben, nicht Tests abschwächen. Danach erneut prüfen.
