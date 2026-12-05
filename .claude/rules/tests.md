---
paths:
  - "**/src/test/**/*.kt"
---
# Tests
- Tests laufen auf der JVM (Robolectric), nicht auf Android. Android nutzt ICU für Regex: `{`/`}` immer escapen (`RegexPortabilityTest`).
- Ebenso vorsichtig bei anderen JVM/Android-Unterschieden (Locale, API-Level, Hintergrund-Threads).
- Screenshot-Tests: `./gradlew :app:testDebugUnitTest --tests '*ScreenshotTest*' -PrecordScreenshots` (PNGs in `app/screenshots`).
- Testdaten aus Nutzerdateien ohne Geräte-ID/Seriennummer.
