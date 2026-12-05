---
paths:
  - "core/src/**/*.kt"
  - "cloud/src/**/*.kt"
---
# Registerkarte und Zustand
- Englische `enc_val`-Texte der Registerkarten sind teils falsch (NEW YORK: „START“ = aus, „OFF“ = Stand-by). Zustand kommt zuerst aus dem italienischen Text (`StatusClassifier`).
- `format_string` ist oft nur `{0}`: Temperaturen über `is_temperature` erkennen.
- Raum-Soll 40,5 °C = „H2O“ (nur Anzeige; `set_max` ist 40, die App schreibt 40,5 nie).
