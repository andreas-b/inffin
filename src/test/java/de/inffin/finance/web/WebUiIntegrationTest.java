package de.inffin.finance.web;

import de.inffin.finance.service.DemoDataService;
import de.inffin.finance.service.MockOllama;
import de.inffin.finance.service.WorkspaceService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class WebUiIntegrationTest {

    @TempDir
    static Path tempDir;

    static MockOllama mockOllama;

    @Autowired
    MockMvc mockMvc;

    @Autowired
    WorkspaceService workspace;

    @Autowired
    DemoDataService demoDataService;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) throws Exception {
        mockOllama = new MockOllama();
        registry.add("inffin.workdir", () -> tempDir.toString());
        registry.add("inffin.demo-mode", () -> "true"); // REQ-QA-003: Demo isoliert
        registry.add("inffin.scan-interval-seconds", () -> "3600");
        registry.add("inffin.ollama-endpoint", () -> mockOllama.endpoint());
        registry.add("inffin.ollama-model", () -> "mock");
    }

    @AfterAll
    static void stopMock() {
        if (mockOllama != null) mockOllama.close();
    }

    @BeforeEach
    void cleanWorkspace() throws Exception {
        // ensure clean stage dirs for deterministic assertions
        try (Stream<Path> s = Files.list(workspace.inputDir())) { s.forEach(this::deleteQuietly); }
        deleteRecursive(workspace.sortedDir());
        deleteRecursive(workspace.convertedDir());
        deleteRecursive(workspace.interpretedDir());
        deleteRecursive(workspace.mappingsDir());
        Files.createDirectories(workspace.sortedDir());
        Files.createDirectories(workspace.convertedDir());
        Files.createDirectories(workspace.interpretedDir());
        Files.createDirectories(workspace.mappingsDir());
    }

    @Test
    void dashboardLoads() throws Exception {
        mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Inffin Finance")))
                .andExpect(content().string(containsString("Demo-Daten laden")))
                .andExpect(content().string(containsString("Letzter Scan")))
                .andExpect(content().string(containsString("Letzter Lauf")))
                .andExpect(content().string(containsString("Backup herunterladen")))
                .andExpect(content().string(containsString("v"))); // Versionsanzeige im Header
    }

    @Test
    void demoSeedAndRunProcessesEndToEnd() throws Exception {
        mockMvc.perform(post("/demo"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/"));

        assertEquals(0, Files.list(workspace.inputDir()).count(), "Input should be empty after processing");
        assertTrue(countFiles(workspace.sortedDir(), ".pdf") >= 3, "Sorted PDFs expected");
        assertTrue(countFiles(workspace.convertedDir(), ".csv") >= 3, "Converted CSVs expected");
        assertTrue(countFiles(workspace.interpretedDir(), ".csv") >= 3, "Interpreted CSVs expected");

        mockMvc.perform(get("/analysis"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Auswertung")))
                .andExpect(content().string(containsString("Diagramme")))
                .andExpect(content().string(containsString("<svg")))
                .andExpect(content().string(containsString("Kapitalerträge")))
                .andExpect(content().string(containsString("Gesamtvermögen ausblenden")));

        mockMvc.perform(get("/stage").param("name", "converted"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("converted")));

        // view a converted file
        Path csv = Files.walk(workspace.convertedDir()).filter(p -> p.toString().endsWith(".csv")).findFirst().orElseThrow();
        String rel = workspace.baseDir().relativize(csv).toString().replace('\\', '/');
        mockMvc.perform(get("/view").param("path", rel))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("datensatz_id")));
    }

    @Test
    void invalidPdfIsMarkedAsClarification() throws Exception {
        Path bad = workspace.inputDir().resolve("kaputt.pdf");
        Files.writeString(bad, "not a real pdf");

        mockMvc.perform(post("/run"))
                .andExpect(status().is3xxRedirection());

        assertFalse(Files.exists(bad), "bad input should be moved out of input");
        Path clarificationDir = workspace.sortedDir().resolve("_Klaerung_noetig");
        assertTrue(Files.exists(clarificationDir));
        assertTrue(countFiles(clarificationDir, ".pdf") >= 1, "bad file should be in clarification folder");

        mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("KLAERUNG_NOETIG")));
    }

    @Test
    void analysisPeriodFilterLimitsBookings() throws Exception {
        mockMvc.perform(post("/demo")).andExpect(status().is3xxRedirection());

        // 2026 should contain demo bookings (2026-03)
        mockMvc.perform(get("/analysis").param("preset", "year").param("year", "2026").param("from", "2026-01-01").param("to", "2026-12-31"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Jahr 2026")))
                .andExpect(content().string(containsString("Gehalt Maerz")));

        // 2025 should not contain those bookings
        mockMvc.perform(get("/analysis").param("preset", "year").param("year", "2025").param("from", "2025-01-01").param("to", "2025-12-31"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Jahr 2025")))
                .andExpect(content().string(containsString("Keine Buchungen im gewählten Zeitraum.")));

        // month filter (March 2026)
        mockMvc.perform(get("/analysis").param("preset", "month").param("month", "2026-03").param("from", "2026-03-01").param("to", "2026-03-31"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("März 2026")))
                .andExpect(content().string(containsString("ALDI SUED Einkauf")));

        // custom range
        mockMvc.perform(get("/analysis").param("preset", "custom").param("from", "2026-03-01").param("to", "2026-03-02"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Freier Zeitraum")))
                .andExpect(content().string(containsString("Gehalt Maerz")));
    }

    @Test
    void analysisRendersThreeDistinctChartsAndLocalOllamaStatus() throws Exception {
        mockMvc.perform(post("/demo")).andExpect(status().is3xxRedirection());

        var result = mockMvc.perform(get("/analysis"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Einnahmen / Ausgaben / Netto pro Monat")))
                .andExpect(content().string(containsString("Top-Ausgaben nach Kategorie")))
                .andExpect(content().string(containsString("Vermögensentwicklung")))
                .andExpect(content().string(containsString("Gesamtvermögen (Stichtag)")))
                .andExpect(content().string(containsString("Vermögensprognose in 1 Jahr")))
                .andExpect(content().string(containsString("Depot-Umsätze (gefiltert)")))
                .andExpect(content().string(containsString("erreichbar")))
                .andReturn();
        String html = result.getResponse().getContentAsString();
        assertEquals(1, html.split("Einnahmen / Ausgaben / Netto pro Monat", -1).length - 1,
                "Cashflow-Diagramm genau einmal rendern");
        assertEquals(1, html.split("Top-Ausgaben nach Kategorie", -1).length - 1,
                "Kategorien-Diagramm darf nicht durch Cashflow ersetzt werden");
        assertEquals(2, html.split("Vermögensentwicklung", -1).length - 1,
                "Überschrift + Vermögens-Diagramm, nicht durch Cashflow ersetzt");
        assertTrue(html.contains("Optimierungspotenzial") || html.contains("OK"),
                "Zinsvergleich/Optimierungspotenzial im Zins-Dashboard sichtbar");
        assertTrue(html.contains("Formel:"), "Prognose-Transparenz: Formel/Annahme sichtbar");
        assertTrue(html.contains("19.151,54 €"), "Stichtags-Gesamtvermögen aus Salden + Depot anzeigen");
    }

    @Test
    void invalidCustomPeriodShowsValidationAndExportCarriesPeriod() throws Exception {
        mockMvc.perform(post("/demo")).andExpect(status().is3xxRedirection());
        mockMvc.perform(get("/analysis").param("preset", "custom")
                        .param("from", "2026-12-31").param("to", "2026-01-01"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Ungültiger Zeitraum")));

        mockMvc.perform(get("/export/bookings.csv").param("preset", "custom")
                        .param("from", "2026-03-01").param("to", "2026-03-31"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        containsString("buchungen_export_2026-03-01_2026-03-31.csv")));
    }

    @Test
    void categoriesPageSupportsProposeAndConsolidation() throws Exception {
        mockMvc.perform(post("/demo")).andExpect(status().is3xxRedirection());
        mockMvc.perform(get("/categories"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Start-Taxonomie")))
                .andExpect(content().string(containsString("Freizeit")));

        mockMvc.perform(post("/categories/propose").param("name", "Hobby").param("reason", "synthetischer Test"))
                .andExpect(status().is3xxRedirection());
        assertTrue(Files.readString(workspace.categoriesFile()).matches("(?s).*name:\\s*\"?Hobby\"?.*"));

        mockMvc.perform(post("/categories/consolidate").param("from", "Hobby").param("to", "Freizeit"))
                .andExpect(status().is3xxRedirection());
        String yaml = Files.readString(workspace.categoriesFile());
        assertTrue(yaml.matches("(?s).*from:\\s*\"?Hobby\"?.*"));
        assertTrue(yaml.matches("(?s).*to:\\s*\"?Freizeit\"?.*"));
        assertFalse(yaml.matches("(?s).*name:\\s*\"?Hobby\"?.*"));
    }

    @Test
    void analysisSupportsKontoTypKategorieGegenparteiFilter() throws Exception {
        mockMvc.perform(post("/demo")).andExpect(status().is3xxRedirection());

        mockMvc.perform(get("/analysis").param("preset", "gesamt").param("typ", "Giro"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Lebensmittel")))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("Zinsgutschrift Februar"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("Zinsgutschrift Januar"))));

        mockMvc.perform(get("/export/bookings.csv").param("preset", "gesamt").param("typ", "Giro"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(";Giro;")))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString(";Tagesgeld;"))));

        mockMvc.perform(get("/analysis").param("preset", "gesamt").param("kategorie", "Lebensmittel"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("ALDI SUED Einkauf")))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("Stromabschlag"))));
    }

    @Test
    void reinterpretKeepsConvertedAndRebuildsInterpretedOnly() throws Exception {
        mockMvc.perform(post("/demo")).andExpect(status().is3xxRedirection());
        long convertedBefore = countFiles(workspace.convertedDir(), ".csv");
        long interpretedBefore = countFiles(workspace.interpretedDir(), ".csv");
        assertTrue(convertedBefore >= 3);
        assertTrue(interpretedBefore >= 3);

        mockMvc.perform(post("/reinterpret")).andExpect(status().is3xxRedirection());

        long convertedAfter = countFiles(workspace.convertedDir(), ".csv");
        long interpretedAfter = countFiles(workspace.interpretedDir(), ".csv");
        assertEquals(convertedBefore, convertedAfter, "Converted darf bei Neuinterpretation nicht verändert werden");
        assertTrue(interpretedAfter >= 3, "Interpreted muss neu erzeugt werden");
    }

    @Test
    void rebuildCsvViewOverridesAndLocalChatErrorAreAvailable() throws Exception {
        mockMvc.perform(post("/demo")).andExpect(status().is3xxRedirection());
        mockMvc.perform(post("/rebuild")).andExpect(status().is3xxRedirection());

        // CSV-Ansicht ueber /view (REQ-UI-002)
        Path firstCsv = Files.walk(workspace.interpretedDir())
                .filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".csv")).findFirst().orElseThrow();
        String relative = workspace.baseDir().relativize(firstCsv).toString().replace('\\', '/');
        mockMvc.perform(get("/view").param("path", relative))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("datensatz_id")));
        mockMvc.perform(get("/analysis"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Depotbestand (letzter erkannter Stichtag)")))
                .andExpect(content().string(containsString("Vanguard FTSE All-World")));

        // Buchungs-Override + Rebuild wendet Override vorrangig an (REQ-CAT-004/005/008)
        Path bookingCsvPath = Files.walk(workspace.interpretedDir())
                .filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".csv"))
                .filter(p -> {
                    try { return Files.readString(p).lines().findFirst().orElse("").contains("saldo_nach_buchung"); }
                    catch (Exception e) { return false; }
                }).findFirst().orElseThrow();
        String bookingCsv = Files.readString(bookingCsvPath);
        String datensatzId = bookingCsv.lines().skip(1).findFirst().orElseThrow().split(";")[0];
        mockMvc.perform(post("/overrides/booking").param("datensatzId", datensatzId).param("kategorieHaupt", "Freizeit"))
                .andExpect(status().is3xxRedirection());
        mockMvc.perform(post("/rebuild")).andExpect(status().is3xxRedirection());
        String rebuilt = Files.readString(bookingCsvPath);
        assertTrue(rebuilt.contains(";Freizeit;"), "Override muss nach Rebuild in Interpreted stehen");
        assertTrue(rebuilt.contains(";true"), "Override-Aktiv-Flag muss gesetzt sein");

        // Zins-Historie manuell pflegen (REQ-ZINS-002/006)
        mockMvc.perform(post("/overrides/rate-history/add")
                        .param("iban", "DE00777766665555444433")
                        .param("from", "2026-01-01").param("ratePa", "2.5"))
                .andExpect(status().is3xxRedirection());
        assertTrue(Files.readString(workspace.overridesFile()).contains("zins_historie"));
        mockMvc.perform(get("/analysis"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Zinssatz-Historie")));

        // Freier Chat nur lokal: Anfrage geht an lokalen Mock-Endpunkt (REQ-LLM-001/003/007)
        mockMvc.perform(post("/analysis/ask").param("preset", "gesamt").param("question", "Zusammenfassung?"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("llmAnswer", containsString("Mock-Antwort")));
    }

    @Test
    void csvViewShowsHeadersForEmptyFilesAndExplainsMissingRows() throws Exception {
        Path csv = workspace.interpretedDir().resolve("empty_export.csv");
        Files.writeString(csv, "datensatz_id;bank;saldo_nach_buchung\n");
        String relative = workspace.baseDir().relativize(csv).toString().replace('\\', '/');

        mockMvc.perform(get("/view").param("path", relative))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("datensatz_id")))
                .andExpect(content().string(containsString("saldo_nach_buchung")))
                .andExpect(content().string(containsString("CSV enthält den Header, aber noch keine Datensätze.")));
    }

    private long countFiles(Path dir, String suffix) throws Exception {
        if (!Files.exists(dir)) return 0;
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().endsWith(suffix)).count();
        }
    }

    private void deleteRecursive(Path dir) throws Exception {
        if (!Files.exists(dir)) return;
        try (Stream<Path> s = Files.walk(dir).sorted((a,b) -> b.compareTo(a))) {
            s.forEach(this::deleteQuietly);
        }
    }

    private void deleteQuietly(Path p) {
        try { Files.deleteIfExists(p); } catch (Exception ignored) {}
    }
}
