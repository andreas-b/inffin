# Spec v1 – Lokale Finanzübersicht

**Status:** Entwurf v1 (Arbeitsgrundlage)  
**Stand:** 2026-12-30  
**Prinzip:** Diese Spec ist die fortlaufend verbindliche Grundlage für Planung, Umsetzung und Abnahme. Änderungen nur über aktualisierte Spec.

## 1. Ziel & Rahmen

- **REQ-GOAL-001:** Lokale Software zur Übersicht über persönliche Finanzen auf Basis lokal abgelegter Kontoauszüge.
- **REQ-PRIV-001 (Spec als Grundlage):** Alle Anforderungen werden in dieser Spec dokumentiert. Die Spec ist die fortlaufend verbindliche Grundlage für Planung, Umsetzung und Abnahme.
- **REQ-PRIV-002 (Datenklassifikation):** Personenbezogene/Finanzdaten (Konten, Umsätze, Salden, IBANs, Namen, Buchungstexte etc.) sind vertrauliche Produktivdaten.
- **REQ-PRIV-003 (Datensparsamkeit):** Nur für die Finanzübersicht notwendige Daten werden verarbeitet.
- **REQ-PRIV-004 (Einzelnutzer):** Genau ein lokaler Nutzer, keine Mehrbenutzer-/Kontoverwaltung.

## 2. Datenschutz, Sicherheit & Offline

- **REQ-PRIV-010 (Kein Datenabfluss – Produktiv):** Produktiv werden keine personenbezogenen/Finanzdaten über das Internet übertragen (kein Upload, keine Syncs, keine externen APIs, keine Cloud-Backends).
- **REQ-PRIV-011 (Kein Datenabfluss – Entwicklung/Test):** Auch während der Entwicklung werden keine personenbezogenen/Finanzdaten über das Internet übertragen. Entwicklungs- und Testumgebungen verwenden ausschließlich synthetische/anonymisierte Testdaten.
- **REQ-PRIV-012 (Keine Telemetrie):** Keine Telemetrie, kein Tracking, keine Analytics, kein Crash-Reporting, keine externen Diagnose-Uploads.
- **REQ-PRIV-013 (Keine externen Laufzeit-Abhängigkeiten):** Zur Laufzeit werden keine externen Ressourcen geladen (keine CDNs, Webfonts, Skripte o. Ä.). Alle benötigten Assets sind lokal gebündelt.
- **REQ-PRIV-014 (Keine Drittverarbeitung):** Produktivdaten werden nicht an externe Dienste (inkl. Cloud-KI) übergeben.
- **REQ-PRIV-015 (Build-Abhängigkeiten):** Während der Entwicklung dürfen öffentliche Build-/Paketabhängigkeiten aus dem Internet geladen werden. Dabei dürfen keine Projekt-, Personen- oder Finanzdaten übertragen werden.
- **REQ-OFF-001 (Offline-Produktivbetrieb):** Produktivbetrieb vollständig lokal, ohne Internetanbindung. Alle Kernfunktionen (Import, Auswertung, Anzeige, Export, LLM-Analyse) sind offline nutzbar.
- **REQ-OFF-002 (Netzwerkverhalten):** Die Anwendung stellt standardmäßig keine ausgehenden Netzwerkverbindungen her. Abnahmetest: Kernfunktionen funktionieren bei gesperrtem Netz. Ausnahme technisch bedingt: lokale Verbindung zum konfigurierten Ollama-Endpoint auf `localhost`.
- **REQ-OFF-003 (Lokale Bindung):** WebUI/Server bindet ausschließlich an `localhost` (nicht an das Netzwerk).
- **REQ-OFF-004 (Lokale Datenhaltung):** Alle Daten werden ausschließlich lokal im Arbeitsverzeichnis gespeichert. Zugriffsschutz erfolgt über OS-Berechtigungen/verschlüsselten Speicher; keine anwendungsseitige DB-Verschlüsselung erforderlich.
- **REQ-SEC-002 (Logging):** Logs sind lokal und enthalten keine vertraulichen Rohdaten (keine vollständigen IBANs/Umsätze/Buchungstexte im Klartext).
- **REQ-TEST-001 (Nur Testdaten):** Automatisierte und manuelle Tests laufen ausschließlich mit synthetischen/anonymisierten Testdaten.
- **REQ-TEST-002 (Keine Echtdaten im Repo):** Echte Kontoauszüge/Exporte/Zugangsdaten dürfen nicht ins Repository oder in Build-Artefakte gelangen.

## 3. Technik & Betrieb

- **REQ-APP-001 (Auslieferung):** Auslieferung als einzelnes ausführbares Spring-Boot-JAR.
- **REQ-APP-002 (Lokale WebUI):** Lokale WebUI zur Einsicht der Inhalte jeder Stufe und für Auswertungen.
- **REQ-APP-003 (Arbeitsverzeichnis):** Standardmäßig arbeitet die Anwendung im aktuellen Verzeichnis (`.`) mit Unterordnern `Input/`, `Sorted/`, `Converted/`, `Interpreted/`.
- **REQ-APP-004 (Lokales LLM / Ollama):** Interpretation und LLM-Funktionen erfolgen über Ollama mit lokalem LLM. Ollama wird immer verwendet; ein konkretes Modell wird nicht fest vorgegeben. Es wird eine Anleitung bereitgestellt, wie Ollama lokal gestartet wird (Voraussetzung, Modell lokal beziehen/starten). Alle LLM-Aufrufe gehen ausschließlich an die lokale Ollama-Instanz.
- **REQ-APP-005 (Verarbeitung auslösen):** Verarbeitung ist über die WebUI auslösbar (optional zusätzlich beim Start). Status/Fehler je Datei werden angezeigt.
- **REQ-APP-006 (Nachvollziehbarkeit):** Nachvollziehbare lokale Protokollierung (Zeitpunkt, Quelle, Ziel, Status, Fehler) ohne sensible Rohdaten.
- **REQ-APP-007 (Idempotenz):** Wiederholte Läufe erzeugen keine ungewollten Duplikate; bereits verarbeitete Dateien werden erkannt (Dateiname + Inhalt/Hash).
- **REQ-APP-008 (Fehlerbehandlung):** Fehlerhafte/nicht lesbare PDFs blockieren den Lauf nicht; sie werden als fehlgeschlagen markiert und bleiben zur Nachbearbeitung erhalten.
- **REQ-APP-009 (Automatische Eingangserkennung):** Während die Anwendung läuft, prüft sie regelmäßig, ob neue/veränderte Dateien in `Input/` vorliegen. Werden neue Dateien erkannt, startet die Verarbeitung automatisch und durchläuft alle relevanten Stufen (1→2→3→4) inkrementell.
- **REQ-APP-010 (Überwachungsintervall):** Das Prüfintervall ist konfigurierbar (Standard: 30 Sekunden). Die Prüfung erfolgt lokal.
- **REQ-APP-011 (Keine parallelen Konfliktläufe):** Maximal ein aktiver Verarbeitungslauf gleichzeitig. Neue Eingaben während eines laufenden Durchlaufs werden im nächsten Zyklus verarbeitet.
- **REQ-APP-012 (Sichtbarkeit):** Letzter Prüfzeitpunkt, erkannte neue Dateien und Laufstatus sind in der WebUI sichtbar.
- **REQ-CONF-001 (Lokale Konfiguration):** Einstellungen sind lokal speicherbar in `config.yml` im Arbeitsverzeichnis: Prüfintervall, Ollama-Endpoint, Ollama-Modellname, Pfade, UI-Port.
- **REQ-CONF-002 (Standard-Port):** WebUI startet standardmäßig auf `localhost` mit festem, konfigurierbarem Port (Standard: 8080).

## 4. Pipeline-Stufen

### Stufe 1 – Eingang (`Input/`)

- **REQ-ST1-001:** Nutzer legt Kontoauszüge manuell in `Input/` ab.
- **REQ-ST1-002:** Inkrementelle Ablage möglich (z. B. monatlich neue Auszüge); Bestand wird bei Verarbeitungsläufen aktualisiert.
- **REQ-ST1-003:** Primäres Eingabeformat: PDF-Kontoauszug.

### Stufe 2 – Sortieren/Normalisieren (`Sorted/`)

- **REQ-ST2-001:** Dateiinhalt bleibt unverändert. Nur Dateiname wird normalisiert. Quelldatei wird aus `Input/` nach `Sorted/` verschoben.
- **REQ-ST2-002:** Zielstruktur: `Sorted/<Name_der_Bank>/<Typ>/<IBAN>_<Kontoinhaber>/`.
- **REQ-ST2-003:** `Typ` ist einer von: `Giro`, `Verrechnungskonto`, `Tagesgeld`, `Festgeld`, `Depot`.
- **REQ-ST2-004:** Normalisierung (deterministisch, dateisystem-sicher):
  - Trim von Leerzeichen am Anfang/Ende.
  - Umlaute/ß transliterieren: `ä->ae`, `ö->oe`, `ü->ue`, `Ä->Ae`, `Ö->Oe`, `Ü->Ue`, `ß->ss`.
  - Leerzeichen und alle nicht-alphanumerischen Zeichen (außer bereits `_`) werden zu `_`.
  - Mehrere aufeinanderfolgende `_` werden zu einem `_` zusammengefasst.
  - Führende/abschließende `_` werden entfernt.
  - Leere Segmente sind unzulässig; bei leerem Ergebnis wird `Unbekannt` verwendet und der Fall markiert.
- **REQ-ST2-005:** Dateiname: `<IBAN>_<Datum>.<Dateiendung>`, Datum `YYYY-MM-DD`.
- **REQ-ST2-006:** Metadaten (`Bank`, `Typ`, `IBAN`, `Kontoinhaber`, `Datum`) werden automatisch aus dem PDF ermittelt (Dokumentinhalt; lokale LLM-Unterstützung erlaubt).
- **REQ-ST2-010 (Ollama bei uneindeutigem Mapping):** Wenn Metadaten nicht eindeutig anhand vorhandener Mappings/Regeln ausgelesen werden können, wird zwingend das lokale Ollama zur Auswertung genutzt und ein tragfähiges Mapping lokal erstellt/aktualisiert. In der UI sind die Schritte pro Datei sichtbar (z. B. „Kein Mapping vorhanden…“, „Mapping wurde mit Hilfe von Ollama erfolgreich erstellt…“).
- **REQ-ST2-011 (Ollama-Validierung):** Die für das Einsortieren ermittelten Metadaten werden zwingend lokal per Ollama gegen den Dokumentinhalt validiert (z. B. korrektes Auszugs-Erstellungsdatum, IBAN/Bank/Typ/Kontoinhaber). Ohne erfolgreiche Validierung erfolgt kein falsches Einsortieren, sondern Klärung nötig.
- **REQ-ST2-012 (Klärfall-Retry mit Ollama):** Wenn noch kein Mapping existiert oder die Ollama-gestützte Zuordnung fehlschlägt, wird ein klarer Status angezeigt und das Dokument bleibt in Klärung. In der Klärfall-UI gibt es einen Button, um die automatische Einsortierung erneut zu versuchen (lokales Ollama erstellt/optimiert Mapping und validiert erneut).
- **REQ-ST2-007 (Datumsregel):** Verwendetes Datum ist das **Erstellungsdatum des Kontoauszugs**. Fallback-Reihenfolge:
  1. Explizites Feld im Dokument (z. B. „Erstellt am“, „Erstellungsdatum“, „Datum“ des Auszugs im Kopfbereich).
  2. Auszugs-/Abschlussdatum des Dokumentzeitraums (z. B. „Kontoauszug vom …“, Zeitraumende).
  3. Wenn nicht eindeutig ermittelbar: Status „Klärung nötig“ (kein Raten).
  PDF-Metadaten werden nicht als alleinige Quelle verwendet.
- **REQ-ST2-008 (Unklare Erkennung – MVP):** Bei nicht sicher extrahierbaren Pflichtmetadaten wird die Datei nicht stillschweigend falsch einsortiert. Sie wird als `Klärung nötig` markiert, in der UI mit erkannten Vorschlagswerten angezeigt und kann dort manuell bestätigt/korrigiert werden; danach wird die Verarbeitung fortgesetzt.
- **REQ-ST2-009:** Duplikate (gleicher Inhalt/Ziel) werden nicht doppelt angelegt. Namenskollision mit abweichendem Inhalt → konfliktbewusst ablegen (Suffix `_konflikt_1`, `_konflikt_2`, …) und markieren.

### Stufe 3 – Konvertieren (`Converted/`)

- **REQ-ST3-001:** Quelle ausschließlich `Sorted/`; `Sorted/` bleibt unverändert.
- **REQ-ST3-002:** Zielstruktur spiegelt `Sorted/` unter `Converted/`.
- **REQ-ST3-003:** Ausgabeformat CSV, UTF-8, Header, Trennzeichen `;`, Dezimaltrennzeichen `.`, Datum `YYYY-MM-DD`, RFC-4180-konformes Quoting. Eine CSV pro Quelldatei.
- **REQ-ST3-004:** Granularität: eine Zeile = eine konkrete Buchung bzw. eine konkrete Depot-Position/Depot-Umsatzzeile. Keine Gesamtsummen/Konsolidierungen/Metadaten-Zusammenfassungen als eigene Zeilen.
- **REQ-ST3-005:** Alle buchungs-/positionsrelevanten Inhalte werden übernommen. Nicht zuordenbare Inhalte werden nicht verworfen, sondern in `rohdaten`/`extraktionshinweis` erhalten.
- **REQ-ST3-006:** Typspezifische Schemas sind erlaubt.
- **REQ-ST3-007:** Herkunft pro Zeile: `datensatz_id`, `quelle_datei`, `quellseite` (falls ermittelbar), `extraktionshinweis`.
- **REQ-ST3-008 (Depot und Verrechnungskonto):** Wenn ein Depotauszug zusätzlich eine erkennbare Verrechnungskonto-Buchungstabelle mit laufendem Saldo enthält, werden Depotpositionen/-umsätze und der zeitliche Kontosaldo getrennt erfasst. Depotpositionen dürfen nicht anstelle der Saldenhistorie oder umgekehrt ausgegeben werden.

**Schema Stufe 3 (verbindlicher v1-Ausgangspunkt):**

*Gemeinsame Spalten (alle):*  
`datensatz_id;schema_version;quelle_datei;bank;kontotyp;iban;kontoinhaber;auszugsdatum;waehrung;quellseite;extraktionshinweis;rohdaten`

*A. `Giro/Verrechnungskonto/Tagesgeld/Festgeld` (Buchungen):*  
gemeinsame Spalten + `buchungsdatum;wertstellungsdatum;buchungsart;beschreibung;gegenkonto_iban;gegenkonto_name;betrag;betrag_richtung;saldo_nach_buchung;referenz`

*B. `Depot` (getrennte Dateien pro Quelldatei):*
- `<IBAN>_<Datum>_bestaende.csv`: gemeinsame Spalten + `valuta_datum;isin;wertpapiername;stueckzahl;kurs;kursdatum;marktwert`
- `<IBAN>_<Datum>_umsaetze.csv`: gemeinsame Spalten + `valuta_datum;umsatzart;isin;wertpapiername;stueckzahl;kurs;umsatzbetrag;gebuehren;steuern;referenz`

### Stufe 4 – Interpretieren (`Interpreted/`)

- **REQ-ST4-001:** Quelle ausschließlich `Converted/`; `Converted/` bleibt unverändert.
- **REQ-ST4-002:** Zielstruktur spiegelt `Sorted/` unter `Interpreted/`.
- **REQ-ST4-003:** Ausgabe ebenfalls CSV (gleiche technische CSV-Konventionen wie Stufe 3).
- **REQ-ST4-004:** Kanonisches, auswertbares Modell: normalisierte Datums-/Betragsformate, eindeutige Vorzeichenlogik, einheitliche Felder.
- **REQ-ST4-005:** Ollama (lokal) wird für die Interpretation immer verwendet. Ergebnisse werden strukturiert validiert; bei Unsicherheit nachvollziehbarer Fallback (`unkategorisiert`, niedriger Vertrauensgrad) statt stillschweigend falscher Zuordnung.
- **REQ-ST4-006:** Reproduzierbar/nachvollziehbar: Neuinterpretation möglich, ohne `Sorted/`/`Converted/` zu ändern.
- **REQ-ST4-007:** Auswertungsfähigkeit mindestens für: Ausgaben pro Gegenpartei (z. B. Aldi), Ausgaben pro Kategorie (z. B. Versorger), Einnahmen (gesamt/periodisch), Kapitalerträge, Gesamtvermögen (Stichtag), Vermögensentwicklung.
- **REQ-ST4-008 (Prognose gesamt):** „Entwicklung in 1 Jahr“ = **gleitender Durchschnitt der letzten 12 Monate**.
  - Cashflow-Prognose: durchschnittlicher monatlicher Netto-Cashflow der letzten 12 Monate × 12.
  - Vermögensprognose: aktuelles Gesamtvermögen + (durchschnittlicher monatlicher Netto-Cashflow × 12) + prognostizierte Zins-/Renditeeffekte gemäß REQ-ST4-010 bis REQ-ST4-012.
  - Depot-Bestände werden zum aktuellen Stichtag bewertet; Kurswertschwankungen werden nicht als Marktprognose modelliert, sondern nur transparent als Renditeannahme ausgewiesen (D18).
  - Die UI zeigt Methode, Zeitraum und Datenbasis transparent an.
- **REQ-ST4-010 (Zinsen Tagesgeld/Festgeld):** Für `Tagesgeld` und `Festgeld` ermittelt das System:
  - aktuelle Zinserträge (mindestens: letzte 12 Monate und letztes bekanntes Jahr/Monat),
  - aktuellen effektiven Durchschnittszinssatz p. a. pro Konto (auf Basis der erkannten Zinsgutschriften und des im Zeitraum ermittelten durchschnittlichen Kontostands; falls nicht exakt berechenbar, bestmögliche Näherung mit transparentem Hinweis),
  - gewichteten Durchschnittszinssatz über alle Tagesgeld-/Festgeld-Konten (gewichtet nach Guthaben).
- **REQ-ST4-011 (Zinsvergleich/Optimierungspotenzial):** Tagesgeld-/Festgeld-Konten werden nach effektivem Zinssatz p. a. und Zinsertrag vergleichbar dargestellt. Konten mit den niedrigsten Zinsen (bzw. unter dem gewichteten Durchschnitt) werden als Optimierungspotenzial markiert.
- **REQ-ST4-012 (Konto-Prognose je Konto):** Für **alle** Konten wird eine 12-Monats-Prognose erstellt, jeweils mit angenommenem jährlichem Zinssatz/Rendite-Satz (`prognose_satz_pa`) und nachvollziehbarer Berechnung:
  - `Tagesgeld`/`Festgeld`: prognostizierte Zinsen = aktueller effektiver Zinssatz p. a. × aktueller/Ø Kontostand (Methode transparent).
  - `Giro`/`Verrechnungskonto`: prognostizierter Zinssatz/Rendite in der Regel 0,00 % p. a., sofern keine Zinsbuchungen/anderen Hinweise vorliegen; bei erkannten Zinsen/Entgelten entsprechend ableiten.
  - `Depot`: prognostizierte Renditeannahme auf Basis historischer lokaler Daten (z. B. Dividenden, Zinsen, realisierte Gewinne/Verluste, Gebühren/Steuern) als annualisierte Rendite auf den aktuellen Depotwert; keine Kursprognose.
  - Die Ermittlung darf regelbasiert und/oder durch lokales LLM unterstützt werden (LLM nur lokal). Quelle (`regel`/`llm`/`manuell`), Annahme und Vertrauensgrad werden gespeichert.
- **REQ-ST4-013 (Prognose-Transparenz):** Jede Prognose zeigt Datenbasis (Zeitraum), verwendeten Satz, Formel/Annahme, Konfidenz und Ausschlüsse (z. B. keine Kursprognose).
- **REQ-ST4-014 (Bank-Fallback):** Bei der Auswertung und CSV-Ansicht wird ein leeres Bankfeld aus dem Bank-Verzeichnis der gespiegelten `Converted/`- bzw. `Interpreted/`-Pfadstruktur ergänzt, ohne die CSV-Datei zu verändern.

**Kanonisches Interpreted-Schema (v1):**

*A. Buchungen (`Giro/Verrechnungskonto/Tagesgeld/Festgeld`):*  
`datensatz_id;schema_version;quelle_datei;bank;kontotyp;iban;kontoinhaber;buchungsdatum;wertstellungsdatum;monat;jahr;betrag;betrag_abs;betrag_vorzeichen;saldo_nach_buchung;waehrung;buchungsart;beschreibung_raw;gegenpartei_raw;gegenpartei_normalisiert;verwendungszweck_normalisiert;kategorie_haupt;kategorie_unter;buchungstyp;steuerrelevant;zinssatz_pa;prognose_satz_pa;prognose_quelle;konfidenz;klassifikation_quelle;modell_oder_regel;interpretationszeitpunkt;override_aktiv;rohdaten`  

Hinweis: `saldo_nach_buchung` ist die Saldenbasis für Gesamtvermögen, Vermögensentwicklung, Ø Saldo sowie Zins-/Konto-Prognosen (REQ-ST4-007/010/012, REQ-ZINS-003/005) und wird aus Stufe 3 unverändert normalisiert übernommen.

*B. Depot-Bestände (`*_bestaende.csv`):*  
`datensatz_id;schema_version;quelle_datei;bank;kontotyp;iban;kontoinhaber;stichtag;monat;jahr;isin;wertpapiername;stueckzahl;kurs;kursdatum;marktwert;waehrung;kategorie_haupt;kategorie_unter;prognose_satz_pa;prognose_quelle;konfidenz;klassifikation_quelle;modell_oder_regel;interpretationszeitpunkt;override_aktiv;rohdaten`

*C. Depot-Umsätze (`*_umsaetze.csv`):*  
`datensatz_id;schema_version;quelle_datei;bank;kontotyp;iban;kontoinhaber;buchungsdatum;monat;jahr;umsatzart;isin;wertpapiername;stueckzahl;kurs;umsatzbetrag;betrag_abs;betrag_vorzeichen;gebuehren;steuern;waehrung;beschreibung_raw;gegenpartei_normalisiert;kategorie_haupt;kategorie_unter;buchungstyp;steuerrelevant;prognose_satz_pa;prognose_quelle;konfidenz;klassifikation_quelle;modell_oder_regel;interpretationszeitpunkt;override_aktiv;rohdaten`

## 4b. Lernende PDF-Formatkonfiguration (M4)

- **REQ-M4L-001 (Lokale Format-Profile):** PDF-Extraktionsmappings werden lokal als Konfiguration/Profile gespeichert (pro Bank/Kontotyp/Formatversion), z. B. Erkennungsmerkmale, Feldzuordnung, Datum/Betragsformat, Regex-/Heuristikregeln.
- **REQ-M4L-002 (Lernen aus Bestätigung/Korrektur):** Profile werden aus Nutzerbestätigungen und Korrekturen erzeugt/aktualisiert (lokales Lernen durch Beispiele). Die Klärungs-UI ist der primäre Feedback-Kanal.
- **REQ-M4L-003 (Datenschutz):** PDF-Inhalte, echte Auszüge und daraus gelernte Profile mit Echtdatenbezug verlassen den lokalen Rechner nicht. Keine Übertragung nach extern, kein Cloud-Training.
- **REQ-M4L-004 (Versionierung/Kontrolle):** Profile sind lokal versioniert, einsehbar, deaktivierbar, löschbar und optional lokal exportierbar. Fehlerhafte Lernstände können zurückgesetzt werden.
- **REQ-M4L-005 (Konfidenz & Fallback):** Jede Extraktion liefert eine Konfidenz. Bei niedriger Konfidenz oder Validierungsfehlern wird kein falsches Einsortieren/Zuordnen vorgenommen, sondern „Klärung nötig“ ausgelöst.
- **REQ-M4L-006 (Nachvollziehbarkeit/Tests):** Jede Anwendung eines Profils wird lokal protokolliert (Profil/Version, ohne Rohdaten). Für Tests werden nur anonymisierte/synthetische Fixtures verwendet; Echtdaten bleiben lokal.
- **REQ-M4L-010 (Wiederverwendung gleicher Formate):** Für dieselbe Bank werden Bestätigungen mit gleichem PDF-Tabellenlayout in einem Mapping-Profil weiterentwickelt. Ein separates Formatprofil wird nur bei abweichender Layout-Signatur angelegt; identische Bestandsprofile werden beim Lernen zusammengeführt.

## 5. Kategorien & manuelle Korrekturen

- **REQ-CAT-001 (Start-Taxonomie):** Feste Startliste (versioniert in `categories.yml`). Baseline: `Einkommen`, `Wohnen`, `Versorger`, `Lebensmittel`, `Mobilität`, `Gesundheit`, `Versicherungen`, `Freizeit`, `Shopping`, `Abos/Kommunikation`, `Steuern`, `Kapitalerträge`, `Gebühren`, `Umbuchung`, `Sonstiges`.
- **REQ-CAT-002 (Erweiterung):** Kategorien sind kontrolliert erweiterbar: bei der Interpretation kann Software/LLM neue Kategorien vorschlagen/anlegen. Neue Kategorien werden lokal in `categories.yml` persistiert und sind in der UI sichtbar.
- **REQ-CAT-003 (Konsolidierung):** Kategorien können konsolidiert werden (zusammenführen/umbenennen). Bei Konsolidierung müssen alle betroffenen bestehenden Auswertungen/Interpretationen konsistent nachgezogen werden (Re-Interpretation oder regelbasierte Massenaktualisierung über alle betroffenen Datensätze).
- **REQ-CAT-004 (Manuelle Korrekturen):** Nutzer kann Zuordnungen (Kategorie/Gegenpartei/Buchungstyp) in der UI manuell korrigieren.
- **REQ-CAT-005 (Overrides):** Manuelle Korrekturen werden lokal als `overrides.json` gespeichert und bei Neuinterpretation vorrangig angewendet.
- **REQ-CAT-006 (Keine Daten nach extern):** Kategorie-Vorschläge/LLM-Prompts enthalten nur lokal verarbeitete Daten; keine externen Aufrufe.
- **REQ-CAT-007 (Nachvollziehbarkeit):** Bei LLM-neuen Kategorien wird ein kurzer Grund/Beleg (z. B. Muster/Beispielbuchung) lokal gespeichert.
- **REQ-CAT-008 (Konfliktregel):** Zuordnungspriorität ist definiert: **manuelles Override > Regel > LLM-Vorschlag**.

## 6. WebUI

- **REQ-UI-001 (Stufenansicht):** Bestand, Status, Fehler pro `Input/Sorted/Converted/Interpreted`.
- **REQ-UI-002 (Datenansicht):** Metadaten/Dateien (Sorted), CSV-Tabellen (Converted/Interpreted) einsehbar.
- **REQ-UI-003 (Auswertungen):** Filter (Zeitraum, Konto, Typ, Kategorie, Gegenpartei) und Kennzahlen für REQ-ST4-007/008.
- **REQ-UI-004 (Aktionen):** Verarbeitung starten, Neuinterpretation starten, Kategorie korrigieren/konsolidieren.
- **REQ-UI-005 (Nur lokal):** Nur lokal erreichbar, keine externen Assets.
- **REQ-UI-006 (Gesamtvermögen ausblendbar):** Gut erreichbarer Schalter zum Aus-/Einblenden des Gesamtvermögens (Privacy-/Diskretionsmodus). Einstellung gilt mindestens für die Sitzung; bevorzugte Einstellung kann lokal gespeichert werden.
- **REQ-UI-007 (Ollama-Status):** UI zeigt, ob Ollama erreichbar ist, welches Endpoint/Modell konfiguriert ist, und liefert bei Fehlern verständliche lokale Fehlermeldungen.
- **REQ-UI-008 (Verarbeitungsprotokoll):** Pro Datei einsehbar: erkannte Metadaten (inkl. Vorschlagswerte), Verarbeitungsstatus je Stufe, Fehlergrund.
- **REQ-UI-009 (Filter-Defaults):** Auswertungen haben sinnvolle Defaults (z. B. letzte 12 Monate) und zeigen die verwendete Datenbasis.
- **REQ-UI-010 (Lokaler Export):** Auswertungstabellen können lokal als CSV exportiert werden (nur auf Nutzeraktion).
- **REQ-UI-011 (Sprache/Format):** UI-Sprache ist Deutsch. Datumsanzeige in der UI: `DD.MM.YYYY`. Beträge in UI mit deutschem Zahlenformat (z. B. `1.234,56 €`), Speicherung intern/CSV im definierten ISO/Dezimalpunkt-Format.
- **REQ-UI-012 (Zins-Dashboard Tagesgeld/Festgeld):** Die UI zeigt für `Tagesgeld` und `Festgeld` pro Konto: aktueller Zinsertrag, effektiver Durchschnittszinssatz p. a., zugrunde liegender Zeitraum/Bestand sowie den gewichteten Durchschnitt über alle betroffenen Konten. Konten mit den niedrigsten Zinsen werden als Optimierungspotenzial hervorgehoben.
- **REQ-UI-013 (Konto-Prognosen):** Die UI zeigt für jedes Konto eine 12-Monats-Prognose inkl. angenommenem Zinssatz/Rendite-Satz, Berechnungsgrundlage, Konfidenz und Kennzeichnung der Datenquelle (Regel/LLM/manuell).

- **REQ-UI-014 (Zeitraumfilter Auswertung):** Die Auswertung bietet einen auswählbaren Betrachtungszeitraum. Nur Umsätze/Bewegungen mit Buchungsdatum im gewählten Zeitraum fließen in umsatzbasierte Kennzahlen, Top-Listen, Tabellen und Cashflow-Auswertungen ein.
- **REQ-UI-015 (Freier Zeitraum):** Freie Eingabe `Von`/`Bis` (Datum bis Datum) ist möglich; Validierung: `Von <= Bis`.
- **REQ-UI-016 (Schnellauswahl Zeitraum):**
  - `Aktuelles Kalenderjahr` (tatsächliches aktuelles Jahr, dynamisch).
  - `3 Vorjahre` als drei separate Schaltflächen, relativ zum aktuellen Jahr (z. B. 2026 -> 2025, 2024, 2023; wechselt automatisch mit dem Kalenderjahr), jeweils als Jahresübersicht für das gewählte Jahr.
  - `Letzte 12 Monate` als Klickliste (rollierend, 12 einzelne Monate), jeder Monat separat auswählbar.
  - `Gesamt` (ohne Datumsfilter).
- **REQ-UI-017 (Zeitraum-Transparenz):** Der aktive Zeitraum wird prominent angezeigt (z. B. „Zeitraum: 01.01.2026–31.12.2026“ bzw. Monatsname/Jahr) und bei Exporten mitgeführt.
- **REQ-UI-018 (Depotbestand):** Die Auswertung zeigt Depotpositionen des neuesten erkannten Stichtags je Konto und Wertpapier einschließlich Bank, ISIN, Bestand, Kurs und Marktwert.
- **REQ-UI-019 (Leere CSV-Ansicht):** CSV-Dateien ohne Datensätze zeigen weiterhin den Header und einen Hinweis statt einer scheinbar leeren Tabelle.
- **REQ-AN-001 (Filtersemantik):** Der Zeitraumfilter wirkt einheitlich auf Einnahmen, Ausgaben, Netto, Kategorien, Gegenparteien, Zins-/Kapitalerträge, Buchungslisten und Depot-Umsätze. Depot-Bestände sind stichtagsbezogen und werden nicht als Umsatzzeitraum gefiltert (in der UI entsprechend gekennzeichnet).

## 6a. Zinsen (manuelle Historie, rückwirkend)

- **REQ-ZINS-001 (Zinssatz-Gültigkeit):** Zinssätze pro Konto haben eine Gültigkeitsdauer (gueltig_von, gueltig_bis optional/offen). Mehrere Zeiträume pro Konto sind möglich (Historie). Zeiträume dürfen sich nicht überlappen.
- **REQ-ZINS-002 (Manuelle Pflege):** Zinssätze sind ausschließlich manuell pflegbar (nicht aus Kontoauszügen ableitbar). Pflege erfolgt in der UI und lokal in overrides.json (oder gleichwertiger lokaler Datei gemäß D20).
- **REQ-ZINS-003 (Rückwirkende Auswertung):** Für den aktiven Betrachtungszeitraum zeigt die Auswertung pro Konto: Zinsertrag im Zeitraum, effektiver Zinssatz im Zeitraum (aus Zinsbuchungen/Ø Saldo im Zeitraum; annualisiert bei abweichender Zeitraumlänge) sowie den hinterlegten manuellen Zinssatz im Zeitraum.
- **REQ-ZINS-004 (Zinswechsel im Zeitraum):** Wechselt ein manueller Zinssatz innerhalb des Betrachtungszeitraums, wird dies transparent ausgewiesen (Segmentierung nach Gültigkeitszeitraum; zusätzlich effektiver Zeitraum-Mischzins, gewichtet nach Tagen/Saldo).
- **REQ-ZINS-005 (Durchschnittszins):** Die Auswertung zeigt einen gewichteten Durchschnittszins im Betrachtungszeitraum über alle Tagesgeld/Festgeld-Konten (Gewicht = Ø Saldo je Konto im Zeitraum). Datenbasis/Gewichtung werden transparent angezeigt.
- **REQ-ZINS-006 (Historie):** Die Zins-Historie pro Konto ist einsehbar (Tabelle der Gültigkeitszeiträume mit von/bis/Satz/Quelle).

## 7. LLM-Analyse (Finanzoptimierung)

- **REQ-LLM-001 (Lokaler Chat):** WebUI bietet freien Chat zur Analyse/Optimierung der Finanzen auf Basis lokal vorhandener (interpretierter) Daten. Ausschließlich lokale Ollama-Instanz.
- **REQ-LLM-002 (Vordefinierte Analysen):** Mindestens:
  - „Auffälligkeiten identifizieren“ (ungewöhnliche/duplizierte Abbuchungen, neue Händler, starke Abweichungen zum 12-Monats-Durchschnitt, auffällige Gebühren)
  - „Empfehlungen zur Finanzoptimierung“ (Einsparpotenziale bei wiederkehrenden Ausgaben/Abos/Versorgern, Kostenmuster, Liquiditäts-/Rücklagenhinweise auf Basis lokaler Daten)
  - „Zins- und Rendite-Check“ (Tagesgeld/Festgeld-Vergleich, niedrigste Zinsen, Optimierungspotenzial, plausible Renditeannahmen für andere Konten)
- **REQ-LLM-003 (Datenbasis transparent):** Vor Ausführung ist sichtbar, welcher Datenbereich als Kontext verwendet wird (Zeitraum/Konten/Kategorien).
- **REQ-LLM-004 (Datenschutz):** Prompts/Antworten verlassen das lokale System nicht. Chatverläufe werden, falls gespeichert, nur lokal und vom Nutzer löschbar gespeichert.
- **REQ-LLM-005 (Kein Automatikvollzug):** Empfehlungen sind beratend; keine automatischen Bank-Transaktionen.
- **REQ-LLM-006 (Nachvollziehbarkeit):** Analyseergebnisse verweisen nach Möglichkeit auf zugrunde liegende Buchungen/Zeiträume/Filter.
- **REQ-LLM-007 (Verfügbarkeit):** LLM-Bereich verfügbar, wenn Ollama lokal läuft; UI zeigt Erreichbarkeitsstatus klar an.

## 8. Robustheit, Datenintegrität & Rebuild

- **REQ-DATA-010 (Rebuildbarkeit):** Abgeleitete Daten (`Converted/`, `Interpreted/`) können jederzeit aus `Sorted/` (bzw. `Converted/`) vollständig neu aufgebaut werden, ohne Datenverlust.
- **REQ-DATA-011 (Atomare Schreibvorgänge):** Dateien werden atomar geschrieben (temp + rename), damit bei Abbruch keine halb geschriebenen CSVs entstehen.
- **REQ-DATA-012 (Stabile IDs):** `datensatz_id` ist deterministisch/stabil über Neuverarbeitungen hinweg (abgeleitet aus Quelle + stabilen Zeileninhalten, z. B. Hash), damit Overrides/Auswertungen referenzierbar bleiben.
- **REQ-DATA-013 (Schema-Version):** Converted/Interpreted-CSV enthalten `schema_version`, damit spätere Änderungen migrierbar sind.
- **REQ-OPS-001 (Backup):** UI bietet einen klaren lokalen Backup-Hinweis und/oder einfache lokale Backup-Funktion; Backups nur lokal, nur auf Nutzeraktion.

## 9. Testbarkeit & Demo-Modus (ohne Echtdaten)

- **REQ-QA-001 (Synthetische Testfixtures):** Projekt enthält synthetische PDF/CSV-Testfixtures, die typische Bankauszugsfälle abdecken (keine Echtdaten).
- **REQ-QA-002 (Demo-Modus / Beispieldaten):** Die Anwendung kann mit mitgelieferten Beispieldaten gestartet/befüllt werden, damit sie vor dem Ablegen echter Kontoauszüge vollständig angesehen und ausprobiert werden kann.
- **REQ-QA-003 (Isolierter Demo-Arbeitsbereich):** Demo-Daten laufen in einem klar getrennten Arbeitsverzeichnis/Modus und vermischen sich nicht mit produktiven Daten.
- **REQ-QA-004 (Automatisierte Tests):** Kernlogik (Normalisierung, Metadatenextraktion-Mapping, CSV-Schreiben/Lesen, Kategorisierung, Aggregation/Prognose, Zinsberechnung, Deduplikation) ist durch automatisierte Tests mit synthetischen Daten abgedeckt.
- **REQ-QA-005 (End-to-End-Test):** Ein End-to-End-Test prüft den Durchlauf Stufe 1→4 mit synthetischen PDFs und prüft erwartete Struktur/CSV-Inhalte.
- **REQ-QA-006 (Lokale Testausführung):** Tests laufen lokal ohne Internet und ohne Echtdaten.
- **REQ-QA-007 (Automatisierte Testabdeckung jeder Anforderung):** Jede in dieser Spec spezifizierte Anforderung (`REQ-*`) muss durch mindestens einen automatisierten Test mit synthetischen/anonymisierten Daten abgedeckt sein. Die Zuordnung REQ-ID → Testklasse/-methode wird in `docs/testabdeckung.md` geführt und bei Änderungen mitgepflegt. Rein deklarative Anforderungen (z. B. Bindung, Offline-Verhalten, keine externen Assets) sind durch automatisierte Konfigurations-/Statiktests nachzuweisen. `mvn test` muss vor Abschluss jeder Änderung grün sein; eine neue oder geänderte Anforderung ohne automatisierten Test gilt als nicht abgeschlossen.

## 10. Abnahme (v1)

- **REQ-ACC-001:** Testlauf mit synthetischen PDF-Testdaten durchläuft Stufe 1–4 und erzeugt erwartete Struktur/CSV-Dateien.
- **REQ-ACC-002:** Kernfunktionen laufen bei deaktiviertem Netzwerk; Ollama-Kommunikation nur lokal.
- **REQ-ACC-003:** Keine externen Requests der Anwendung zur Laufzeit (keine Telemetrie).
- **REQ-ACC-004:** Definierte Auswertungen (Gegenpartei z. B. Aldi, Kategorie z. B. Versorger, Einnahmen, Kapitalerträge, Gesamtvermögen, 1-Jahres-Prognose) sind über die UI nachvollziehbar darstellbar.
- **REQ-ACC-005:** Kategorie-Konsolidierung aktualisiert bestehende Auswertungen konsistent.
- **REQ-ACC-006:** Demo-Modus erlaubt vollständiges Ansehen/Testen der Anwendung ohne echte Kontoauszüge.
- **REQ-ACC-007:** Gesamtvermögen kann per Schalter ausgeblendet werden.
- **REQ-ACC-008:** Bei unklarer PDF-Metadaten-Erkennung wird kein falsches Einsortieren durchgeführt; der Fall ist in der UI klärbar.
- **REQ-ACC-009:** Für Tagesgeld/Festgeld werden Zinsertrag und effektiver Durchschnittszinssatz p. a. angezeigt; Niedrigzins-Konten sind als Optimierungspotenzial erkennbar.
- **REQ-ACC-010:** Jede Konto-Prognose zeigt den angenommenen Zinssatz/Rendite-Satz und dessen Datenbasis/Annahme transparent an.
- **REQ-ACC-011:** Auswertungen lassen sich per freiem Zeitraum, aktuellem Kalenderjahr, 3 Vorjahren (relativ), letzten 12 Monaten (Klickliste pro Monat) und Gesamt filtern; Kennzahlen/Buchungslisten respektieren den aktiven Zeitraum.
- **REQ-ACC-012:** Zinssätze können manuell mit Gültigkeitszeitraum gepflegt werden; die Auswertung zeigt rückwirkend für den Betrachtungszeitraum Zinssatz pro Konto und gewichteten Durchschnittszins (Ø-Saldo-gewichtet).

## 11. Entscheidungen (festgehalten)

- D1: Zugriffsschutz über OS/verschlüsselten Speicher; keine anwendungsseitige DB-Verschlüsselung.
- D2: Build-Abhängigkeiten dürfen während Entwicklung aus dem Internet geladen werden (keine Projekt-/Personen-/Finanzdaten).
- D3: Import primär als PDF-Kontoauszüge.
- D4: Ein lokaler Nutzer.
- D5: Metadaten werden automatisch aus dem PDF ermittelt.
- D6: Dateidatum = Erstellungsdatum des Kontoauszugs. Fallback: explizites Erstellungs-/Auszugsdatum im Dokument → Zeitraumende → `Klärung nötig` (kein Raten, keine PDF-Metadaten als alleinige Quelle).
- D7: CSV-Konvention: `;`, UTF-8, Dezimal `.`, Datum ISO `YYYY-MM-DD`, eine CSV pro Quelldatei.
- D8: Depot-Converted getrennt in `_bestaende.csv` und `_umsaetze.csv`.
- D9: Interpreted ebenfalls CSV.
- D10: Feste Start-Taxonomie; neue Kategorien können durch LLM/Software ergänzt werden; Konsolidierung zieht Bestandsauswertungen nach.
- D11: Prognose = gleitender Durchschnitt der letzten 12 Monate plus Zins-/Renditeeffekte. Cashflow-Prognose = Ø Monatsnetto × 12; Vermögensprognose = aktuelles Gesamtvermögen + (Ø Monatsnetto × 12) + prognostizierte Zinsen/Renditen.
- D12: Ollama wird immer verwendet; kein festes Modell vorgegeben; lokale Start-Anleitung wird bereitgestellt.
- D13: Arbeitsverzeichnis ist das aktuelle Verzeichnis.
- D14: Automatische regelmäßige Prüfung von `Input/` bei laufender Anwendung.
- D15 (O1): Normalisierung ist deterministisch/dateisystem-sicher: Trim, Umlaut-Transliteration (`ä/ö/ü/ß` → `ae/oe/ue/ss`), Nicht-Alphanumerisch → `_`, `_`-Kollaps, keine leeren Segmente.
- D16 (O2/O3): Unklare Auto-Extraktion führt zu Status `Klärung nötig` mit UI-Vorschlagswerten und manueller Bestätigung/Korrektur vor finalem Einsortieren.
- D17 (O4): Kanonische Interpreted-Schemas sind pro Datentyp festgelegt (Buchungen, Depot-Bestände, Depot-Umsätze), siehe Abschnitt 4.
- D18 (O5): Depot-Kurswertschwankungen werden nicht als Marktprognose modelliert; Renditeannahmen nur auf Basis historischer lokaler Daten (Dividenden/Zinsen/Realisierungen/Gebühren/Steuern), transparent ausgewiesen.
- D19 (O6): Standard-Ollama-Endpoint `http://localhost:11434`; Modellname konfigurierbar. Mindestanforderung: lokales Chat-Modell mit brauchbarer strukturierter JSON-Ausgabe.
- D20 (O7): Lokale Dateiformate: `config.yml` (Konfiguration), `categories.yml` (Kategorien), `overrides.json` (manuelle Korrekturen), CSV für Datenstände.
- D21 (O8): UI Deutsch; Anzeige Datum `DD.MM.YYYY`, Beträge `1.234,56 €`; Speicherung in CSV/Modell nach D7.
- D22: Zins-/Renditekennzahlen pro Konto sind Pflichtausgabe: für Tagesgeld/Festgeld effektiver Zinssatz p. a. + Zinsertrag + Niedrigzins-Markierung; für alle anderen Konten ebenfalls ein prognostizierter Zinssatz/Rendite-Satz p. a. mit Quelle/Annahme/Konfidenz.
- D23: Auswertungs-Zeitraum ist auswählbar (frei Von/Bis, aktuelles Kalenderjahr, 3 Vorjahre relativ zum aktuellen Jahr, letzte 12 Monate als Monats-Klickliste, Gesamt). Umsatz-/Bewegungskennzahlen filtern nach Buchungsdatum; Depot-Bestände bleiben stichtagsbezogen.
- D24: Zinssätze sind nur manuell pflegbar, mit Gültigkeitszeitraum/Historie pro Konto. Rückwirkend zeigt die Auswertung pro Konto und als gewichteten Durchschnitt (Gewicht: Ø Saldo im Betrachtungszeitraum) die Zinsen im gewählten Zeitraum; bei Zinswechsel erfolgt transparente Segmentierung.
- D25: M4-Formatunterstützung wird lokal lernfähig umgesetzt (Mapping-Profile aus Nutzerbestätigungen/Korrekturen, versioniert, nur lokal; keine Cloud-Übertragung/Echtdaten in Tests).

## 12. Offene Punkte (nach MVP / Backlog)

- B1: Konkrete Feld-Mapping-Regeln pro Bank/PDF-Layout (iterativ anhand synthetischer Fixtures erweitern).
- B2: Optionaler Import zusätzlicher Formate (CAMT/MT940/CSV) als spätere Erweiterung.
- B3: Optionaler lokaler Passwortschutz zusätzlich zum OS-Schutz.
- B4: Visualisierung der Vermögensentwicklung als Zeitreihe (Charts lokal gebündelt).
- B5: Export eines lokalen Jahresreports (PDF/HTML lokal generiert) ohne externe Tools/Services.
- B6: Definierte Migrationsstrategie bei Schema-Version-Erhöhung (`schema_version`).
- B7: Präzisere Festgeld-Modellierung (Laufzeit, Zinsbindung, Fälligkeit) falls in Auszügen vorhanden.
- B8: Extraktionsqualität pro Datei mit Zahlen für erkannte und verworfene Datensätze ergänzen. Eine prozentuale Abdeckung nur ausweisen, wenn das Quelldokument eine belastbare erwartete Gesamtzahl liefert; andernfalls wäre ein Coverage-Prozent ohne unabhängigen Nenner irreführend.
