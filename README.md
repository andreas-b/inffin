# Inffin Finance (lokale Finanzübersicht)

Lokale Spring-Boot-Anwendung zur Auswertung von Kontoauszügen (PDF) über die Stufen `Input -> Sorted -> Converted -> Interpreted`.

## Datenschutz / Betrieb
- Produktiv lokal, ohne Internetanbindung (Server bindet an `127.0.0.1`).
- Keine Telemetrie, keine externen CDN/Assets.
- Tests nur mit synthetischen/anonymisierten Testdaten.
- Import nur aus lokalen Dateien.
- Keine PDF-Inhalte oder Echtdaten werden an externe Dienste übertragen.

## Voraussetzungen
- Java 21+ (getestet mit JDK 25)
- Maven
- Optional für LLM-Funktionen: Ollama lokal

## Start
```bash
mvn spring-boot:run
```
Oder als JAR:
```bash
mvn clean package
java -jar target/inffin-finance-0.1.0-SNAPSHOT.jar
```

WebUI: http://localhost:8077

## Demo-Daten (ohne echte Kontoauszüge)
In der WebUI auf **"Demo-Daten laden & verarbeiten"** klicken.  
Dadurch werden synthetische Demo-PDFs in `Input/` erzeugt und automatisch verarbeitet.

## Ollama (lokal)
Die Anwendung ist für lokale Ollama-Nutzung vorgesehen (Standard: `http://localhost:11434`).

Beispiel (lokal installieren/starten, Modellname anpassen):
```bash
ollama serve
ollama pull llama3.1
```

In `config.yml` (im Arbeitsverzeichnis) kann konfiguriert werden:
```yaml
inffin:
  ollama-endpoint: "http://localhost:11434"
  ollama-model: "llama3.1"
```

Hinweis: Für produktive Nutzung dürfen keine echten Konto-/Personendaten an externe Dienste gesendet werden. Die Anwendung verwendet nur den lokalen Ollama-Endpoint.

## Tests
```bash
mvn test
```

## Arbeitsverzeichnisse
Konfigurierbar über `config.yml` im Startverzeichnis (`inffin.workdir`). Standard in diesem Projekt: `../inffin_workspace/`.
- `Input/` (Eingang, PDFs)
- `Sorted/` (normalisiert, unverändert; unklare Fälle unter `Sorted/_Klaerung_noetig/`)
- `Converted/` (CSV)
- `Interpreted/` (auswertbare CSV)
- `mappings/` (lokale lernfähige PDF-Formatprofile)

## Lernfähige PDF-Mappings (M4)
- **Ablage (lokal, im Arbeitsverzeichnis):**
  - `mappings/index.json` (Profil-Index: Bank/Typ/Formatversion, aktiv, Erkennungsmerkmale, Pfad, Version, `last_updated`)
  - `mappings/<bank>_<typ>_v<nr>.json` (ein Profil pro Datei, versioniert)
  - `mappings/applications.log` (lokales Protokoll der Profil-Anwendungen/Lernaktionen: Profil/Version/Aktion/Ergebnis, ohne Rohdaten)
- **Erkennung/Konfidenz:** Die Extraktion liefert Konfidenz und erkannte Felder. Bei niedriger Konfidenz oder fehlenden Pflichtmetadaten wird **kein** falsches Einsortieren vorgenommen, sondern der Fall als „Klärung nötig“ abgelegt.
- **Klärung & Lernen:** In der WebUI unter `Sorted` werden Klärfälle mit Vorschlagswerten angezeigt. Der Nutzer kann Metadaten bestätigen/korrigieren und dabei ein Mapping-Profil lernen/aktualisieren. Beim nächsten passenden PDF wird das aktive Profil automatisch angewendet.
- **Versionierung/Kontrolle:** Profile sind versioniert, in der UI unter **Mappings** einsehbar, aktivierbar/deaktivierbar, löschbar und per „Alle Profile zurücksetzen“ zurücksetzbar.
- **Datenschutz:** Profile/Logs bleiben lokal im Arbeitsverzeichnis. Keine Übertragung nach extern, keine Telemetrie. Tests verwenden nur synthetische Fixtures.

Die Spec liegt unter: `C:\Users\a_bue\.opencode\plan\finanzuebersicht-spec-v1.md`
