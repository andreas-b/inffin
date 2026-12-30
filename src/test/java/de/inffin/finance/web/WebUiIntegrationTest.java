package de.inffin.finance.web;

import de.inffin.finance.service.DemoDataService;
import de.inffin.finance.service.WorkspaceService;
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

    @Autowired
    MockMvc mockMvc;

    @Autowired
    WorkspaceService workspace;

    @Autowired
    DemoDataService demoDataService;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("inffin.workdir", () -> tempDir.toString());
        registry.add("inffin.demo-mode", () -> "false");
        registry.add("inffin.scan-interval-seconds", () -> "3600");
        registry.add("inffin.ollama-endpoint", () -> "");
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
                .andExpect(content().string(containsString("Demo-Daten laden")));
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
