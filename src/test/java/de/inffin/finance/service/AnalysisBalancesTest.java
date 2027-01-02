package de.inffin.finance.service;

import de.inffin.finance.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** REQ-ST4-007/008/010/011/012, REQ-ZINS-003/004/005, REQ-AN-001: Salden-, Zins- und Vermögensauswertung. */
class AnalysisBalancesTest {

    @TempDir
    Path tempDir;

    @Test
    void interpretedSaldoDrivesInterestWealthAndForecasts() throws Exception {
        try (MockOllama mock = new MockOllama()) {
            AppProperties props = new AppProperties();
            props.setWorkdir(tempDir.toString());
            props.setOllamaEndpoint(mock.endpoint());
            props.setOllamaModel("mock");
            WorkspaceService workspace = new WorkspaceService(props);
            workspace.init();

            StatusStore statusStore = new StatusStore();
            PdfTextExtractor extractor = new PdfTextExtractor();
            MappingService mappingService = new MappingService(workspace);
            MetadataExtractor metadataExtractor = new MetadataExtractor(mappingService);
            OllamaService ollamaService = new OllamaService(props);
            OverridesService overridesService = new OverridesService(workspace);
            PipelineService pipeline = new PipelineService(workspace, extractor, metadataExtractor, statusStore,
                    ollamaService, overridesService, mappingService);
            AnalysisService analysis = new AnalysisService(workspace, overridesService);

            new DemoDataService(workspace).seedDemoInput();
            pipeline.runPipeline("test");

        // Interpreted enthaelt die Saldenbasis (Spec-Schema A)
        Path interpretedBooking = findCsv(workspace.interpretedDir(), "_bestaende.csv");
        String csv = Files.readString(interpretedBooking);
        assertTrue(csv.startsWith("datensatz_id;schema_version;"));
        assertTrue(csv.contains(";saldo_nach_buchung;"), "Saldenbasis fehlt im Interpreted-Schema");
        assertTrue(csv.contains("4085.24"), "Letzter Giro-Saldo muss normalisiert im CSV stehen");

        LocalDate from = LocalDate.of(2026, 1, 1);
        LocalDate to = LocalDate.of(2026, 3, 31);

        var summary = analysis.summarize(from, to);
        assertEquals(65.30, summary.interest(), 0.01, "Zinsen + Depot-Dividende (REQ-AN-001)");
        assertEquals(5010.00, summary.depotValue(), 0.01);
        assertEquals(19151.54, summary.totalAssets(), 0.01,
                "Gesamtvermoegen = letzte Kontosalden + Depotmarktwert (Stichtag)");
        assertTrue(summary.projectionWealth12Months() > summary.totalAssets(),
                "Vermögensprognose muss Stichtagsvermögen + Cashflow + Zins-/Renditeeffekte enthalten");

        var interests = analysis.interestByAccount(from, to);
        assertEquals(2, interests.size());
        var tagesgeld = interests.stream().filter(i -> "Tagesgeld".equals(i.type())).findFirst().orElseThrow();
        assertEquals(56.30, tagesgeld.interest(), 0.01);
        assertEquals(10037.33, tagesgeld.avgBalance(), 0.02);
        assertNotNull(tagesgeld.ratePa(), "Effektiver Zinssatz darf bei Saldenbasis nicht null sein");
        assertEquals(2.28, tagesgeld.ratePa(), 0.05);
        assertNotNull(analysis.interestOverview(from, to).weightedAvgRatePa(),
                "Gewichteter Durchschnittszins muss berechenbar sein");

        var wealth = analysis.wealthSeries(from, to);
        assertEquals(3, wealth.size());
        assertEquals(19151.54, wealth.get(2).totalAssets(), 0.01,
                "Vermögensentwicklung muss Kontosalden + Depotmarktwert zeigen");

        var forecasts = analysis.accountForecasts();
        var tgForecast = forecasts.stream().filter(f -> "Tagesgeld".equals(f.type())).findFirst().orElseThrow();
        assertEquals(10056.30, tgForecast.lastSaldo(), 0.01);
        assertTrue(tgForecast.ratePa() > 0);
        assertTrue(tgForecast.forecast12Months() > 0);
        var depotForecast = forecasts.stream().filter(f -> "Depot".equals(f.type())).findFirst().orElseThrow();
        assertTrue(depotForecast.ratePa() > 0, "Depot-Prognose muss lokale Dividenden berücksichtigen");
        assertTrue(depotForecast.forecast12Months() > 0);

        // REQ-AN-001: Depot-Umsaetze sind zeitraumgefiltert auswertbar
        assertEquals(2, analysis.readInterpretedDepotUmsatz(null, null).size());
        assertEquals(1, analysis.readInterpretedDepotUmsatz(LocalDate.of(2026, 3, 1), to).size());
        }
    }

    @Test
    void manualRateChangesAreShownSegmentedAndRetroactively() throws Exception {
        try (MockOllama mock = new MockOllama()) {
            AppProperties props = new AppProperties();
            props.setWorkdir(tempDir.toString());
            props.setOllamaEndpoint(mock.endpoint());
            props.setOllamaModel("mock");
            WorkspaceService workspace = new WorkspaceService(props);
            workspace.init();

            OverridesService overridesService = new OverridesService(workspace);
            AnalysisService analysis = new AnalysisService(workspace, overridesService);
            new DemoDataService(workspace).seedDemoInput();
            PipelineService pipeline = new PipelineService(workspace, new PdfTextExtractor(),
                    new MetadataExtractor(new MappingService(workspace)), new StatusStore(),
                    new OllamaService(props), overridesService, new MappingService(workspace));
            pipeline.runPipeline("test");

        String iban = "DE00777766665555444433";
        overridesService.addRateEntry(iban, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 28), 2.0);
        overridesService.addRateEntry(iban, LocalDate.of(2026, 3, 1), null, 3.0);

        var row = analysis.interestByAccount(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31)).stream()
                .filter(i -> iban.equals(i.iban())).findFirst().orElseThrow();
        assertEquals(2.34, row.manualRatePa(), 0.02, "Tagegewichteter Mischzins über beide Zinsperioden");
        assertEquals(2, row.segments().size(), "Zinswechsel muss segmentiert ausgewiesen werden");
        assertTrue(row.rateNote().contains("Zinswechsel"));
        assertEquals(2.28, row.ratePa(), 0.05, "Effektiver Zinssatz aus Buchungen bleibt sichtbar");
        }
    }

    @Test
    void depotForecastNetsFeesAndTaxesAndIncludesTransactionOnlyAccounts() throws Exception {
        AppProperties props = new AppProperties();
        props.setWorkdir(tempDir.toString());
        WorkspaceService workspace = new WorkspaceService(props);
        workspace.init();
        Files.createDirectories(workspace.interpretedDir());

        Files.writeString(workspace.interpretedDir().resolve("depot_bestaende.csv"),
                "kontotyp;iban;bank;kontoinhaber;marktwert\n"
                        + "Depot;DE00111122223333444455;Demo Bank;Max Mustermann;1000.00\n");
        Files.writeString(workspace.interpretedDir().resolve("depot_umsaetze.csv"),
                "kontotyp;iban;bank;kontoinhaber;buchungsdatum;umsatzbetrag;betrag_abs;"
                        + "betrag_vorzeichen;gebuehren;steuern;buchungstyp\n"
                        + "Depot;DE00111122223333444455;Demo Bank;Max Mustermann;2026-01-15;"
                        + "100.00;100.00;+;10.00;5.00;Dividende\n"
                        + "Depot;DE00999988887777666655;Demo Bank;Erika Musterfrau;2026-01-15;"
                        + "25.00;25.00;+;0.00;0.00;Dividende\n");

        AnalysisService analysis = new AnalysisService(workspace, new OverridesService(workspace));
        var forecasts = analysis.accountForecasts();
        var dividendForecast = forecasts.stream()
                .filter(f -> "DE00111122223333444455".equals(f.iban())).findFirst().orElseThrow();
        assertEquals(85.00, dividendForecast.interest(), 0.01,
                "Depot-Prognose muss Gebühren und Steuern von der Dividende abziehen");
        assertEquals(8.50, dividendForecast.ratePa(), 0.01);
        assertTrue(forecasts.stream().anyMatch(f -> "DE00999988887777666655".equals(f.iban())),
                "Depot-Umsatzkonten müssen auch ohne zugehörige Position in der Prognose erscheinen");
    }

    @Test
    void analysisUsesLatestDepotPositionAndDoesNotSumHistoricalSnapshots() throws Exception {
        AppProperties props = new AppProperties();
        props.setWorkdir(tempDir.toString());
        WorkspaceService workspace = new WorkspaceService(props);
        workspace.init();
        Files.createDirectories(workspace.interpretedDir());
        Files.writeString(workspace.interpretedDir().resolve("depot_bestaende.csv"),
                "bank;kontotyp;iban;kontoinhaber;stichtag;isin;wertpapiername;marktwert\n"
                        + "Demo Bank;Depot;DE00111122223333444455;Max Mustermann;2026-01-31;"
                        + "IE00B3RBWM25;Vanguard ETF;100.00\n"
                        + "Demo Bank;Depot;DE00111122223333444455;Max Mustermann;2026-02-28;"
                        + "IE00B3RBWM25;Vanguard ETF;125.00\n");

        AnalysisService analysis = new AnalysisService(workspace, new OverridesService(workspace));

        assertEquals(1, analysis.currentDepotHoldings().size());
        assertEquals("2026-02-28", analysis.currentDepotHoldings().get(0).get("stichtag"));
        assertEquals(125.00, analysis.summarize(null, null).depotValue(), 0.01,
                "Depotwert soll die jüngste Wertpapierposition und nicht alle historischen Snapshots summieren");
    }

    @Test
    void legacyCsvUsesBankNameFromItsStagePathWhenBankColumnIsBlank() throws Exception {
        AppProperties props = new AppProperties();
        props.setWorkdir(tempDir.toString());
        WorkspaceService workspace = new WorkspaceService(props);
        workspace.init();
        Path csv = workspace.interpretedDir()
                .resolve("Demo_Bank/Giro/DE00111122223333444455_Max_Mustermann/legacy.csv");
        Files.createDirectories(csv.getParent());
        Files.writeString(csv, "bank;iban;beschreibung_raw\n;DE00111122223333444455;Gehalt\n");

        AnalysisService analysis = new AnalysisService(workspace, new OverridesService(workspace));

        assertEquals("Demo Bank", analysis.readCsvTable(csv).rows().get(0).get("bank"));
    }

    private Path findCsv(Path dir, String excludeSuffix) throws Exception {
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".csv")
                            && !p.toString().endsWith(excludeSuffix)
                            && !p.toString().endsWith("_umsaetze.csv"))
                    .findFirst().orElseThrow();
        }
    }
}
