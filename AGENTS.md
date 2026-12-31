# AGENTS.md – Inffin (lokale Finanzübersicht)

Diese Datei ist die Arbeitsanweisung für Coding-Agenten in diesem Repository.  
Verbindliche fachliche Grundlage ist die Spec: [`docs/finanzuebersicht-spec-v1.md`](docs/finanzuebersicht-spec-v1.md) (insb. REQ-PRIV/OFF/CONF/ST2/ST4/M4L/UI/ZINS/LLM).

## 1) Projektüberblick

- **Zweck:** Lokale Webanwendung zur Übersicht persönlicher Finanzen auf Basis lokal abgelegter Kontoauszüge (PDF).
- **Stack:** Java 21+, Spring Boot 3.4, Thymeleaf, PDFBox, Commons CSV, Jackson, Maven.
- **Ablage/Artefakt:** ausführbares Spring-Boot-JAR (`mvn clean package`).
- **UI:** lokale WebUI (Deutsch), Standard `http://127.0.0.1:8080`.

## 2) Harte Randbedingungen (nicht verletzen)

- **Keine personenbezogenen/Finanzdaten über das Internet übertragen** (weder Produktivbetrieb noch Entwicklung/Test). Keine Uploads, keine Cloud-APIs, kein Cloud-LLM.
- **Keine Telemetrie/kein Tracking/keine externen Diagnose-Uploads.**
- **Produktiv nur lokal/offline.** Keine externen Laufzeit-Abhängigkeiten (keine CDNs/Webfonts/Skripte). Alle Assets lokal bundlen.
- **LLM nur lokal:** Ollama nur über lokalen Endpoint (`localhost`/`127.0.0.1`), niemals echte Daten an externe Dienste.
- **WebUI/Server nur lokal binden** (`server.address=127.0.0.1`).
- **Tests nur mit synthetischen/anonymisierten Testdaten.** **Niemals** echte Kontoauszüge/Exporte/Zugangsdaten ins Repo oder in Build-Artefakte legen.
- **Logs ohne vertrauliche Rohdaten** (keine vollständigen IBANs/Umsätze/Buchungstexte im Klartext protokollieren).
- **Keine destruktiven Git-Aktionen** ohne ausdrückliche Anweisung. Keine Secrets committen.

## 3) Build, Test, Run

```bash
mvn test                  # Tests (lokal, synthetisch)
mvn -DskipTests package   # JAR bauen
mvn spring-boot:run       # lokal starten
```

- Tests laufen offline; Ollama darf in Tests nicht erforderlich sein (Endpoint in Tests leer/Mock-fähig halten).
- Vor Abschluss von Codeänderungen: `mvn test` ausführen und grün bekommen.

## 4) Konfiguration & Arbeitsverzeichnis

- Spring-Konfig: `src/main/resources/application.yml` (Defaults). Optionaler Import: `optional:file:./config.yml` (Start-/Arbeitsverzeichnis).
- Relevante Keys:
  - `server.port` (UI-Port, Default 8080) / `server.address` (muss lokal bleiben)
  - `inffin.workdir` (Default `.`; im Repo-`config.yml` z. B. `../inffin_workspace`)
  - `inffin.scan-interval-seconds`, `inffin.ollama-endpoint`, `inffin.ollama-model`
- **Arbeitsverzeichnis-Struktur** (unter `inffin.workdir`):
  - `Input/` – abgelegte PDF-Kontoauszüge (Eingang)
  - `Sorted/` – normalisiert einsortiert (`Sorted/<Bank>/<Typ>/<IBAN>_<Kontoinhaber>/<IBAN>_<YYYY-MM-DD>.pdf`), unklare Fälle: `Sorted/_Klaerung_noetig/`
  - `Converted/` – CSV (Stufe 3)
  - `Interpreted/` – interpretierte CSV (Stufe 4)
  - `mappings/` – lokale PDF-Mapping-Profile (M4)

## 5) Pipeline / Architektur (Ist-Stand)

- **Stufe 1 Input:** PDFs aus `Input/` (Scanner + manueller Trigger in UI).
- **Stufe 2 Sorted:** PDF-Inhalt unverändert, Metadaten extrahieren, normalisierte Ablage; Duplikat = gleicher Hash; Konflikt = Suffix `_konflikt_n`.
- **Stufe 3 Converted:** CSV pro Quelldatei aus `Sorted/` (Depot getrennt in `_bestaende.csv` / `_umsaetze.csv`), UTF-8, `;`, Dezimal `.`, ISO-Datum.
- **Stufe 4 Interpreted:** kanonische CSVs, Regelklassifikation + optional lokale Ollama-Klassifikation, Overrides vorrangig.
- **Idempotenz:** bereits verarbeitete Zieldateien nicht doppelt erzeugen; Rebuild löscht abgeleitete Stufen kontrolliert neu.

Wichtige Packages/Klassen:
- `de.inffin.finance.service` – `PipelineService`, `MetadataExtractor`, `MappingService`, `AnalysisService`, `ChartSvgService`, `OllamaService`, `OverridesService`, `WorkspaceService`, `StatusStore`
- `de.inffin.finance.web.DashboardController` + Thymeleaf-Templates unter `src/main/resources/templates/`
- `de.inffin.finance.util` – `NameNormalizer`, `FileUtil` (atomare Writes), `HashUtil`

## 6) M4 Mapping-Lernen (lokal)

- **Ablage (nur lokal im Workdir):** `mappings/index.json` (Profilindex) + `mappings/<bank>_<typ>_v<nr>.json` (versionierte Profile) + `mappings/applications.log` (Anwendungs-/Lernprotokoll).
- **Verhalten:** Extraktion liefert Konfidenz + erkannte Felder. Bei niedriger Konfidenz/fehlenden Pflichtmetadaten => **Klärung nötig** (kein falsches Einsortieren), Sidecar `*.meta.json` neben der PDF in `_Klaerung_noetig/`.
- **Lernen:** Klärungs-UI bestätigt/korrigiert Metadaten; optional wird daraus ein Profil gelernt/aktualisiert. Nächstes passendes PDF nutzt aktives Profil automatisch.
- **Kontrolle:** Profile versioniert, aktivierbar/deaktivierbar, löschbar, resetbar (UI „Mappings“).
- **Datenschutz:** keine PDF-Inhalte/Rohbuchungen in Profile/Logs schreiben; Log nur Profil/Version/Aktion/Ergebnis (keine IBAN/Beträge/Buchungstexte).

## 7) UI / Analyse

- Stufenansicht, CSV-Ansicht, manuelle Verarbeitung/Rebuild/Demo, Backup-ZIP.
- Auswertung mit Zeitraumfilter (frei/Monat/Jahr/Vorjahre/Gesamt), Zinsübersicht, Prognosen, Overrides, LLM-Analyse (lokal).
- Diagramme sind **serverseitig als SVG** gerendert (lokal, keine externen JS/CDN-Assets).
- „Gesamtvermögen ausblenden“ blendet Vermögenswerte/-grafik aus (Datenschutzmodus).

## 8) Entwicklungsregeln

- Änderungen klein, nachvollziehbar, Spec-konform (REQ-IDs in Commits/Notizen referenzieren wenn sinnvoll).
- Bestehendes Verhalten nicht unbeabsichtigt brechen; bei Pipeline-Änderungen Idempotenz/Fehlerfall/kein-Datenverlust beachten.
- Neue Abhängigkeiten nur bewusst und lokal/offline verträglich; keine Telemetrie-Dependencies.
- Dateischreibvorgänge für abgeleitete Daten atomar (`FileUtil.writeAtomically`).
- Bei UI-Texten Deutsch; bei Geld/Datum Anzeige DE-Format, Speicherung/CSV nach Spec.
- Keine echten Nutzerdaten in Tests/Fixtures/Beispielen verwenden; Demo-Fixtures synthetisch halten.
- **REQ-QA-007:** Jede spezifizierte Anforderung benötigt mindestens einen automatisierten Test; die Zuordnung wird in `docs/testabdeckung.md` gepflegt.

## 9) Schnell-Check bei Änderungen

- [ ] `mvn test` grün (inkl. automatisierter Testabdeckung gemäß REQ-QA-007 / `docs/testabdeckung.md`)
- [ ] Kein Netzwerk-/Telemetry-Pfad hinzugefügt
- [ ] Keine echten Daten in Repo/Logs/Tests
- [ ] Klärfall statt falschem Einsortieren bei Unsicherheit
- [ ] README/Spec-Hinweise aktualisiert, wenn Verhalten/Config betroffen
