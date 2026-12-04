---
name: safety-review
description: Prüft Änderungen am Pelletofen gegen die verbindlichen Sicherheitsregeln (Verbrennungsgerät) – Schreibwege, Grenzen, Ein/Aus, Wiederholungen, Alarme, Zeitpläne, Zugangsdaten. Verwenden vor jeder Version, die Schreibbefehle, Zeitpläne oder Zustandserkennung berührt.
---

Diff ansehen (`git diff` bzw. `git diff <letzter Release-Commit>..HEAD`) und jede Frage mit Fundstelle beantworten:

1. **Ein Schreibweg:** Wird `StoveBackend.write(device, writes)` (Cloud: `deviceRequestWriting`) irgendwo
   anders aufgerufen als in `StoveRepository` mit Writes aus `CommandPlanner.plan`?
   (`grep -rn "\.write(" app/src/main core/src/main cloud/src/main`)
2. **Grenzen:** Werden neue Werte (Presets, Zeitpläne, UI) vor dem Senden durch `CommandPlanner` geprüft?
   Werden Grenzen aus der Registerkarte gelesen, nicht hart codiert?
3. **Keine geratenen Register:** Neue Registerschlüssel nur, wenn sie in der Karte vorkommen; sonst
   ausblenden. Neue Schlüssel in Allowlists begründet?
4. **Ein/Aus:** nur über `StoveCommand.TurnOn/TurnOff`, Freigaben über `canTurnOn/canTurnOff`, nie bei Alarm.
5. **Keine Wiederholung ohne Lesen:** Retries (WorkManager, Schleifen, OkHttp) senden nie blind erneut.
6. **Zustand:** Änderungen an `StatusClassifier`/`StoveView.state` mit Tests für die echte Karte
   (`OwnerStoveMapTest`) und die Referenzpaare (`StatusClassifierTest`)? Wirkung auf
   `CommandPlanner.isConfirmed` und `ScheduleRunner` (ALREADY_SET) bedacht?
7. **Alarm:** Zeitpläne pausieren, Hinweis/Benachrichtigung vorhanden, kein Quittieren aus der App.
8. **EEPROM:** automatische Schreibvorgänge (Offset ≥ 0x8000) zählen gegen das Tageslimit.
9. **Daten:** keine Zugangsdaten/Token in Logs, Debug-Log, Absturzbericht, Exporten oder Test-Fixtures.

Ergebnis: Liste „OK“ / „Problem“ je Punkt mit Datei:Zeile. Probleme vor dem Ausliefern beheben
oder dem Nutzer ausdrücklich nennen.
