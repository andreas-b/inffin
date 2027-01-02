package de.inffin.finance.service;

import de.inffin.finance.config.AppProperties;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class PipelineServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void demoEndToEndCreatesSortedConvertedAndInterpreted() throws Exception {
        try (MockOllama mock = new MockOllama()) {
            AppProperties props = new AppProperties();
            props.setWorkdir(tempDir.toString());
            props.setDemoMode(false);

            WorkspaceService workspace = new WorkspaceService(props);
            workspace.init();

            StatusStore statusStore = new StatusStore();
            PdfTextExtractor extractor = new PdfTextExtractor();
            MappingService mappingService = new MappingService(workspace);
            MetadataExtractor metadataExtractor = new MetadataExtractor(mappingService);
            DemoDataService demo = new DemoDataService(workspace);
            props.setOllamaEndpoint(mock.endpoint());
            props.setOllamaModel("mock");
            OllamaService ollamaService = new OllamaService(props);
            OverridesService overridesService = new OverridesService(workspace);
            PipelineService pipeline = new PipelineService(workspace, extractor, metadataExtractor, statusStore, ollamaService, overridesService, mappingService);

        int created = demo.seedDemoInput();
        assertEquals(3, created);
        assertTrue(Files.list(workspace.inputDir()).findAny().isPresent());

        PipelineService.PipelineRunSummary summary = pipeline.runPipeline("test");
        assertTrue(summary.accepted());
        assertEquals(3, summary.processed());
        Map<String, String> salary = interpretedBookingForDescription(workspace.interpretedDir(), "Gehalt Maerz");
        assertEquals("Demo Bank", salary.get("bank"), "Bank muss aus Metadaten oder Sorted-Pfad übernommen werden");
        assertEquals("Arbeitgeber GmbH", salary.get("gegenpartei_raw"),
                "GegenkontoName muss als Gegenpartei erhalten bleiben");
        assertNotEquals(salary.get("beschreibung_raw"), salary.get("gegenpartei_normalisiert"),
                "Die Gegenpartei darf nicht pauschal aus der Beschreibung kopiert werden");

        // Input should be moved
        try (Stream<Path> in = Files.list(workspace.inputDir())) {
            assertEquals(0, in.count());
        }

        // Sorted should contain PDFs
        try (Stream<Path> sorted = Files.walk(workspace.sortedDir())) {
            assertTrue(sorted.anyMatch(p -> p.toString().endsWith(".pdf")));
        }

        // Converted should contain CSVs
        try (Stream<Path> converted = Files.walk(workspace.convertedDir())) {
            long csvs = converted.filter(p -> p.toString().endsWith(".csv")).count();
            assertTrue(csvs >= 3, "Expected converted csv files, got " + csvs);
        }

        // Interpreted should contain CSVs
        try (Stream<Path> interpreted = Files.walk(workspace.interpretedDir())) {
            long csvs = interpreted.filter(p -> p.toString().endsWith(".csv")).count();
            assertTrue(csvs >= 3, "Expected interpreted csv files, got " + csvs);
        }

        // Idempotent: second run should not create duplicates
        PipelineService.PipelineRunSummary summary2 = pipeline.runPipeline("test2");
        assertTrue(summary2.accepted());
        assertEquals(0, summary2.processed());
        assertEquals(0, summary2.converted());
        assertEquals(0, summary2.interpreted());
        }
    }

    @Test
    void sortedGiroTypeControlsConversionWhenPdfMetadataClaimsDepot() throws Exception {
        try (MockOllama mock = new MockOllama()) {
            AppProperties props = new AppProperties();
            props.setWorkdir(tempDir.resolve("Depot").toString());
            props.setDemoMode(false);
            props.setOllamaEndpoint(mock.endpoint());
            props.setOllamaModel("mock");

            WorkspaceService workspace = new WorkspaceService(props);
            workspace.init();
            MappingService mappingService = new MappingService(workspace);
            PipelineService pipeline = new PipelineService(workspace, new PdfTextExtractor(),
                    new MetadataExtractor(mappingService), new StatusStore(), new OllamaService(props),
                    new OverridesService(workspace), mappingService);

            Path sortedPdf = workspace.sortedDir()
                    .resolve("Demo_Bank/Giro/DE00111122223333444455_Max_Mustermann/statement.pdf");
            SyntheticPdf.write(sortedPdf, List.of(
                    "Bank: Demo Bank",
                    "Kontotyp: Depot",
                    "IBAN: DE00111122223333444455",
                    "Kontoinhaber: Max Mustermann",
                    "Erstellt am: 2026-03-31",
                    "---BUCHUNGEN---",
                    "Buchungsdatum;Wertstellung;Buchungsart;Beschreibung;Gegenkonto;GegenkontoName;Betrag;Richtung;Saldo;Referenz",
                    "2026-03-01;2026-03-01;SEPA;Synthetische Gehaltszahlung;;Arbeitgeber;100.00;Haben;100.00;R001",
                    "---ENDE---"
            ));

            PipelineService.PipelineRunSummary summary = pipeline.runPipeline("regression-test");

            assertTrue(summary.accepted());
            assertEquals(1, mock.bookingExtractions(), "A sorted Giro statement must use the booking extractor");
            assertEquals(0, mock.depotExtractions(), "A workspace ancestor named Depot must not select depot extraction");
            Path converted = workspace.convertedDir()
                    .resolve(workspace.sortedDir().relativize(sortedPdf))
                    .getParent()
                    .resolve("statement.csv");
            assertTrue(Files.exists(converted), "Expected a booking CSV for the sorted Giro statement");
            assertTrue(Files.readString(converted).contains(";Giro;"),
                    "The converted schema must use the validated type from the Sorted path");
        }
    }

    @Test
    void depotHoldingsAndCashBalancesAreBothConvertedWhenSortedAsGiro() throws Exception {
        try (MockOllama mock = new MockOllama()) {
            AppProperties props = new AppProperties();
            props.setWorkdir(tempDir.toString());
            props.setDemoMode(false);
            props.setOllamaEndpoint(mock.endpoint());
            props.setOllamaModel("mock");
            WorkspaceService workspace = new WorkspaceService(props);
            workspace.init();

            Path sortedPdf = workspace.sortedDir()
                    .resolve("Demo_Bank/Giro/DE00111122223333444455_Max_Mustermann/mixed.pdf");
            SyntheticPdf.write(sortedPdf, List.of(
                    "Kontotyp: Giro",
                    "IBAN: DE00111122223333444455",
                    "Kontoinhaber: Max Mustermann",
                    "Erstellt am: 2026-03-31",
                    "---BESTAENDE---",
                    "Valuta_Datum;ISIN;Wertpapiername;Stueckzahl;Kurs;Kursdatum;Marktwert;Waehrung",
                    "2026-03-31;IE00B3RBWM25;Vanguard ETF;2;120.50;2026-03-31;241.00;EUR",
                    "---ENDE---",
                    "---BUCHUNGEN---",
                    "Buchungsdatum;Wertstellung;Buchungsart;Beschreibung;Gegenkonto;GegenkontoName;Betrag;Richtung;Saldo;Referenz",
                    "2026-03-15;2026-03-15;SEPA;Synthetische Einzahlung;;Eigentümer;50.00;Haben;500.00;R001",
                    "---ENDE---"
            ));

            MappingService mappingService = new MappingService(workspace);
            PipelineService pipeline = new PipelineService(workspace, new PdfTextExtractor(),
                    new MetadataExtractor(mappingService), new StatusStore(), new OllamaService(props),
                    new OverridesService(workspace), mappingService);
            pipeline.runPipeline("mixed-depot-balance-test");

            Path convertedDir = workspace.convertedDir()
                    .resolve(workspace.sortedDir().relativize(sortedPdf)).getParent();
            Path holdings = convertedDir.resolve("mixed_bestaende.csv");
            Path balanceHistory = convertedDir.resolve("mixed.csv");
            assertTrue(Files.exists(holdings), "Depotpositionen müssen trotz Giro-Sortierpfad erfasst werden");
            assertTrue(Files.readString(holdings).contains("IE00B3RBWM25"));
            assertTrue(Files.exists(balanceHistory), "Kontosalden müssen zusätzlich zu Depotdaten erfasst werden");
            assertTrue(Files.readString(balanceHistory).contains(";Demo Bank;"),
                    "Bank muss bei fehlendem PDF-Feld aus dem Sorted-Pfad übernommen werden");
            assertTrue(Files.readString(balanceHistory).contains(";Verrechnungskonto;"));
            assertTrue(Files.readString(balanceHistory).contains(";500.00;"),
                    "Der Saldo nach einer Buchung muss für die zeitliche Kontostandsauswertung erhalten bleiben");
            Path interpretedBalanceHistory = workspace.interpretedDir()
                    .resolve(workspace.sortedDir().relativize(sortedPdf)).getParent().resolve("mixed.csv");
            assertTrue(Files.readString(interpretedBalanceHistory).contains(";saldo_nach_buchung;"));
            assertTrue(Files.readString(interpretedBalanceHistory).contains(";500.00;"),
                    "Der Kontostand muss bis in die Auswertungsdaten übernommen werden");
            assertEquals(1, mock.depotExtractions());
            assertEquals(1, mock.bookingExtractions());
        }
    }

    @Test
    void emptyBookingExtractionWritesHeaderOnlyCsv() throws Exception {
        try (MockOllama mock = new MockOllama()) {
            AppProperties props = new AppProperties();
            props.setWorkdir(tempDir.toString());
            props.setDemoMode(false);
            props.setOllamaEndpoint(mock.endpoint());
            props.setOllamaModel("mock");
            WorkspaceService workspace = new WorkspaceService(props);
            workspace.init();

            Path sortedPdf = workspace.sortedDir()
                    .resolve("Demo_Bank/Giro/DE00111122223333444455_Max_Mustermann/empty.pdf");
            SyntheticPdf.write(sortedPdf, List.of(
                    "Bank: Demo Bank",
                    "Kontotyp: Giro",
                    "IBAN: DE00111122223333444455",
                    "Kontoinhaber: Max Mustermann",
                    "Erstellt am: 2026-03-31"
            ));

            PipelineService pipeline = createPipeline(workspace, props);
            pipeline.runPipeline("empty-extraction-test");

            Path converted = workspace.convertedDir()
                    .resolve(workspace.sortedDir().relativize(sortedPdf))
                    .getParent()
                    .resolve("empty.csv");
            assertEquals(1, Files.readAllLines(converted).size(),
                    "A failed extraction must leave a header-only CSV, not a synthetic booking row");
        }
    }

    @Test
    void bookingIdsRemainStableWhenAnEarlierRowIsInserted() throws Exception {
        try (MockOllama mock = new MockOllama()) {
            AppProperties props = new AppProperties();
            props.setWorkdir(tempDir.toString());
            props.setDemoMode(false);
            props.setOllamaEndpoint(mock.endpoint());
            props.setOllamaModel("mock");
            WorkspaceService workspace = new WorkspaceService(props);
            workspace.init();

            Path sortedPdf = workspace.sortedDir()
                    .resolve("Demo_Bank/Giro/DE00111122223333444455_Max_Mustermann/stable.pdf");
            List<String> firstDocument = giroStatement("2026-03-02;2026-03-02;Karte;Stable purchase;;Shop;10.00;Soll;90.00;S001");
            SyntheticPdf.write(sortedPdf, firstDocument);
            OverridesService overridesService = new OverridesService(workspace);
            MappingService mappingService = new MappingService(workspace);
            PipelineService pipeline = new PipelineService(workspace, new PdfTextExtractor(),
                    new MetadataExtractor(mappingService), new StatusStore(), new OllamaService(props),
                    overridesService, mappingService);
            pipeline.runPipeline("stable-id-first-pass");
            Path converted = workspace.convertedDir()
                    .resolve(workspace.sortedDir().relativize(sortedPdf))
                    .getParent()
                    .resolve("stable.csv");
            String firstId = datasetIdForRaw(converted, "Stable purchase");
            overridesService.setBookingOverride(firstId, "Lebensmittel", "Shop");

            List<String> updatedDocument = giroStatement(
                    "2026-03-01;2026-03-01;SEPA;Earlier purchase;;Shop;5.00;Soll;95.00;S000",
                    "2026-03-02;2026-03-02;Karte;Stable purchase;;Shop;10.00;Soll;90.00;S001");
            SyntheticPdf.write(sortedPdf, updatedDocument);
            pipeline.retryConversionWithOllama(
                    workspace.sortedDir().relativize(sortedPdf).toString());

            assertEquals(firstId, datasetIdForRaw(converted, "Stable purchase"),
                    "IDs must not change when another booking is inserted before an existing row");
            assertEquals("Lebensmittel",
                    overridesService.bookingOverride(firstId).get("kategorie_haupt"),
                    "Rebuilding IDs must migrate existing manual overrides");
        }
    }

    private PipelineService createPipeline(WorkspaceService workspace, AppProperties props) {
        MappingService mappingService = new MappingService(workspace);
        return new PipelineService(workspace, new PdfTextExtractor(), new MetadataExtractor(mappingService),
                new StatusStore(), new OllamaService(props), new OverridesService(workspace), mappingService);
    }

    private List<String> giroStatement(String... bookingRows) {
        List<String> lines = new java.util.ArrayList<>(List.of(
                "Bank: Demo Bank",
                "Kontotyp: Giro",
                "IBAN: DE00111122223333444455",
                "Kontoinhaber: Max Mustermann",
                "Erstellt am: 2026-03-31",
                "---BUCHUNGEN---",
                "Buchungsdatum;Wertstellung;Buchungsart;Beschreibung;Gegenkonto;GegenkontoName;Betrag;Richtung;Saldo;Referenz"
        ));
        lines.addAll(List.of(bookingRows));
        lines.add("---ENDE---");
        return lines;
    }

    private String datasetIdForRaw(Path csv, String needle) throws Exception {
        try (Reader reader = Files.newBufferedReader(csv);
             CSVParser parser = CSVFormat.DEFAULT.builder().setDelimiter(';').setHeader().setSkipHeaderRecord(true).build().parse(reader)) {
            for (CSVRecord row : parser) {
                if (row.get("rohdaten").contains(needle)) return row.get("datensatz_id");
            }
        }
        throw new AssertionError("No CSV row contains " + needle);
    }

    private Map<String, String> interpretedBookingForDescription(Path dir, String description) throws Exception {
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path csv : files.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".csv"))
                    .filter(p -> !p.getFileName().toString().endsWith("_bestaende.csv"))
                    .filter(p -> !p.getFileName().toString().endsWith("_umsaetze.csv"))
                    .toList()) {
                try (Reader reader = Files.newBufferedReader(csv);
                     CSVParser parser = CSVFormat.DEFAULT.builder().setDelimiter(';')
                             .setHeader().setSkipHeaderRecord(true).build().parse(reader)) {
                    for (CSVRecord row : parser) {
                        if (row.get("beschreibung_raw").contains(description)) return row.toMap();
                    }
                }
            }
        }
        throw new AssertionError("No interpreted booking contains " + description);
    }
}
