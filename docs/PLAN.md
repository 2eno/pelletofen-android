# Plan: Pelletofen strukturiert mit Claude verbessern

Stand: 0.4.0 (Dezember 2026). Regeln für Claude: `CLAUDE.md`. Skills: `.claude/skills/`.

## Arbeitsweise

Jede Verbesserung läuft gleich ab. Kleine Versionen, damit man am Ofen sieht, was wirkt.

1. **Daten vom Gerät** anhängen: Verlauf-CSV (Verlauf → Export), Logcat oder Absturzbericht,
   Registerkarte-JSON (Ofen → Registerbrowser → JSON), Screenshot.
2. **Ziel in einem Satz** nennen.
3. **Plan zuerst:** Claude wertet aus, schlägt vor, nennt Risiken. Erst nach deinem „Ja“ wird gebaut.
4. **Test zuerst:** ein Test, der den Fehler oder das Ziel zeigt, dann die Umsetzung.
5. **`verify`**, bei Schreibbefehlen/Zeitplänen/Zustand zusätzlich **`safety-review`**.
6. **`ship`:** neue APK. Du testest am Handy und schickst Rückmeldung oder Daten.

Was Claude nicht kann: am Handy oder am Ofen testen. Deine Rückmeldung ist der einzige echte Test.

## Skills

| Skill | Status | Zweck |
|---|---|---|
| `verify` | angelegt | Format, Lint, alle Tests, Build, kurze Auswertung |
| `ship` | angelegt | Version, verify, Commit, Push, APK |
| `safety-review` | angelegt | Änderungen gegen die Sicherheitsregeln prüfen |
| `analyse-register-map` | geplant | Registerkarte auswerten, Test-Fixture ohne Geräte-ID |
| `analyse-history-csv` | geplant | Brennstarts, Stand-by-Zyklen, Alarme mit Vorlauf |
| `android-portability-review` | geplant | JVM/Android-Unterschiede (Regex/ICU, Locale, API-Level) |

Eingebaut: `/code-review` und `/security-review` vor größeren Änderungen, `/simplify` danach.

## Prompt-Vorlagen

```
Ziel: <ein Satz>. Daten: <angehängt>.
Erst auswerten und einen Plan mit Risiken vorschlagen, noch nichts bauen.
```
```
Fehler: <was du siehst>. Logcat/Bericht angehängt.
Ursache finden, zuerst einen Test, der sie zeigt, dann der Fix. Danach ship.
```
```
UI: <Bildschirm>. Screenshot angehängt. Was stört: <…>.
Vorher/Nachher als Screenshot-Test zeigen, dann umsetzen.
```
```
safety-review für die letzten Änderungen, und sag mir, was ich am Ofen als Erstes prüfen soll.
```

## Backlog (Reihenfolge = Vorschlag)

### 1. Zeitpläne: Bedienung (größter Hebel)
Befund aus den Screenshots (`app/screenshots/schedules_*.png`):
- Drei Hinweiskarten (Benachrichtigungen, Akku, „läuft auf diesem Handy“) stehen auf **jedem** Tab
  vor dem Inhalt und belegen den halben Bildschirm.
- Fünf Tabs, der fünfte („Ofen-Zeitschaltuhr“) ist abgeschnitten.
- Einträge zeigen nur Text („Ein · Stufe P3“), keinen Ablauf über den Tag.
- Die Wochenansicht zeigt nur Ein/Aus-Punkte, keine Stufen oder Temperaturen, kein „Jetzt“, nicht antippbar.
- Das Preset „Effizient“ liegt ganz unten, halb unter dem „+ Profil“-Knopf.
- Der Eintrags-Editor ist ein langes Formular mit Checkboxen.

Deine Antwort: wichtigster Punkt ist der schnelle Überblick „Was passiert heute?“; die
Ofen-Zeitschaltuhr wird nicht genutzt und ist weg.

Erledigt in 0.4.0: Punkt 3 (Ansicht „Heute“), Punkt 2 als vier Tabs Heute · Woche · Profile ·
Protokoll (Ausnahmen stehen unter der Woche, Ofen-Zeitschaltuhr entfernt), Punkt 1 teilweise
(Info-Hinweise nur noch auf dem Tab Profile; Warnungen bleiben überall).

Vorschlag:
1. **Ein Status-Kopf statt drei Karten:** Schalter „Zeitpläne an“, nächste Aktion, „Heute überspringen“.
   Hinweise als eine einklappbare Zeile („2 Hinweise“), nur auf dem Profile-Tab, einzeln ausblendbar.
2. ~~**Tabs reduzieren**~~ (erledigt, siehe oben).
3. ~~**Neue Ansicht „Heute“**~~ (erledigt): Zeitleiste des Tages mit Blöcken (Aus / Heizen Stufe 3 / Heizen Stufe 2),
   Linie „jetzt“, darunter die nächsten Aktionen. Antippen eines Blocks öffnet den Eintrag.
4. **Wochenansicht als Raster:** Tage × Stunden, Farbe = geplante Stufe, Wasser-Soll als Beschriftung,
   Ausnahmen markiert, Antippen öffnet den Eintrag, Lücken antippen legt einen neuen an.
5. **Eintrags-Editor als Schritte:** Uhrzeit (Zeitrad) → Tage (Chips, Vorauswahl Mo–Fr / Sa–So / täglich)
   → Aktionen als Kacheln (Ein, Aus, Stufe, Wasser, Raum) mit den Grenzen der Registerkarte.
   Vorschau-Satz unten („Mo–Fr um 5:30: einschalten, Stufe 3“).
6. **Presets sichtbar:** Karte „Vorlagen“ oben auf dem Profile-Tab (Effizient, Werktag/Wochenende,
   Urlaub), mit Vorschau der Einträge vor dem Anlegen.
7. **Für deinen Ofen ausblenden, was er nicht hat:** Raum-Soll (nur H2O), Modus-Register (die Karte
   enthält keine). Nur anbieten, was die Registerkarte hergibt.
8. **Konflikte direkt am Eintrag** zeigen statt in einer Sammelmeldung.
Jeder Schritt mit Screenshot-Test (vorher/nachher) und Compose-Test.

### 2. Alarm-Protokoll
Jeder Alarm mit Uhrzeit, Code (z. B. AL 6), Zustand und Abgas-/Wasserverlauf der Stunde davor.
Häufigkeit pro Woche. Benachrichtigung mit Hinweis „Brenntopf prüfen“. Kein Quittieren aus der App.

### 3. Effizienz-Auswertung
Pro Tag: Brennstarts, Stand-by-Phasen, Heizdauer, maximale Wassertemperatur. Vergleich vor/nach
Aktivieren eines Profils, damit sichtbar ist, ob das Preset wirkt.

### 4. Übrige UI
- Übersicht: Zustand groß mit Dauer („Stand-by seit 25 min“), nächste Zeitplan-Aktion, Brennstarts heute.
- Verlauf: Zeitraum frei wählbar, Alarme als Markierung in den Diagrammen.
- Ofen-Einstellungen: für deinen Ofen nur die vorhandenen Register, Registerbrowser nur in der Expertenansicht.

### 5. Qualität
- GitHub Actions: Build und alle Tests bei jedem Push.
- Release-Build (R8), Widget, Kachel und Neustart am Handy prüfen (bisher nicht getestet).
- Skill `android-portability-review` und ein Test, der Robolectric-Lücken abdeckt, wo möglich.

## Offene Fragen an dich
- Passt die Ansicht „Heute“ am Handy? Was fehlt dir dort (z. B. tatsächlicher Zustand aus dem
  Verlauf unter dem Plan, Brennstarts heute)?
