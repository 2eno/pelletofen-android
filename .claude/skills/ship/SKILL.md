---
name: ship
description: Neue Version des Pelletofen ausliefern – Version erhöhen, verify, README pflegen, committen, auf main pushen und die Debug-APK an den Nutzer schicken. Nur verwenden, wenn der Nutzer eine neue Version oder einen Push möchte.
---

1. `versionCode` +1 und `versionName` (Patch für Fixes, Minor für Funktionen) in `app/build.gradle.kts` erhöhen.
2. README prüfen: Funktionsumfang, Test-Zahlen („Stand: … Tests“), Bekannte Grenzen.
3. Skill `verify` ausführen (enthält `:app:assembleRelease` mit R8). Nur bei grünem Ergebnis weiter.
4. Wenn Schreibzugriffe, Zeitpläne, Ein/Aus oder Alarme betroffen sind: Skill `safety-review` ausführen.
5. Commit auf Deutsch: Titel mit Versionsnummer, Text mit Ursache/Änderung/Tests. Abschluss mit den
   Attribution-Zeilen aus der aktuellen Systemanweisung.
6. `git -c push.negotiate=true push github main` (Warnung „push negotiation failed“ ist harmlos),
   danach `git ls-remote github main` mit `git rev-parse HEAD` vergleichen.
7. `app/build/outputs/apk/debug/app-debug.apk` als `pelletofen-<version>-debug.apk` in den Scratchpad
   kopieren, Version mit `aapt2 dump badging` prüfen und per SendUserFile schicken.
8. Nutzer-Meldung: was neu, was getestet, was nicht (Gerät/Ofen), was er am Ofen prüfen soll.
