package de.inffin.finance.service;

import de.inffin.finance.config.AppProperties;
import de.inffin.finance.util.FileUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** REQ-CAT-001/002/003/007, REQ-ACC-005: Taxonomie, Erweiterung, Konsolidierung. */
class CategoryServiceTest {

    @TempDir
    Path tempDir;

    private WorkspaceService workspace() throws Exception {
        AppProperties props = new AppProperties();
        props.setWorkdir(tempDir.toString());
        WorkspaceService ws = new WorkspaceService(props);
        ws.init();
        return ws;
    }

    @Test
    void baselineTaxonomyIsPersistedLocally() throws Exception {
        WorkspaceService ws = workspace();
        CategoryService service = new CategoryService(ws);

        assertEquals(1, service.load().schemaVersion());
        assertEquals(15, service.activeNames().size());
        assertTrue(service.activeNames().containsAll(CategoryService.BASELINE_CATEGORIES));
        assertTrue(Files.exists(ws.categoriesFile()), "categories.yml muss lokal angelegt werden");
        assertTrue(Files.readString(ws.categoriesFile()).contains("Freizeit"));
        assertTrue(Files.readString(ws.categoriesFile()).contains("Shopping"));
    }

    @Test
    void newCategoryIsPersistedWithSanitizedReason() throws Exception {
        WorkspaceService ws = workspace();
        CategoryService service = new CategoryService(ws);

        assertTrue(service.propose("Hobby", "Modellbau 12345678901234567 ohne Echtdaten", "llm"));
        assertFalse(service.propose("Hobby", "Duplikat", "llm"));
        assertTrue(service.activeNames().contains("Hobby"));

        String yaml = Files.readString(ws.categoriesFile());
        assertTrue(yaml.matches("(?s).*name:\\s*\"?Hobby\"?.*"));
        assertTrue(yaml.matches("(?s).*source:\\s*\"?llm\"?.*"));
        assertTrue(yaml.contains("[gekuerzt]"), "Lange Zahlenfolgen duerfen nicht als Beleg gespeichert werden");
        assertFalse(yaml.contains("12345678901234567"));
        assertFalse(service.load().categories().stream().filter(c -> c.name().equals("Hobby")).findFirst().orElseThrow().reason().isBlank());
        assertThrows(IllegalArgumentException.class, () -> service.propose("../extern", "", "llm"));
    }

    @Test
    void consolidationUpdatesInterpretedCsvsAndOverrides() throws Exception {
        WorkspaceService ws = workspace();
        CategoryService service = new CategoryService(ws);
        OverridesService overrides = new OverridesService(ws);
        AnalysisService analysis = new AnalysisService(ws, overrides);

        String interpreted = """
                datensatz_id;schema_version;kategorie_haupt;kategorie_unter;buchungstyp
                id-1;1;Hobby;Modellbau;Ausgabe
                id-2;1;Freizeit;Kino;Ausgabe
                """;
        FileUtil.writeAtomically(ws.interpretedDir().resolve("Test_buchungen.csv"), interpreted);
        FileUtil.writeAtomically(ws.interpretedDir().resolve("Test_bestaende.csv"), """
                datensatz_id;kategorie_haupt;kategorie_unter
                best-1;Hobby;Hobby
                """);
        overrides.setBookingOverride("id-1", "Hobby", null);

        assertTrue(service.propose("Hobby", "synthetischer Vorschlag", "llm"));
        int updated = service.consolidate("Hobby", "Freizeit");
        assertEquals(3, updated, "2 Interpreted-CSVs + 1 Buchungs-Override muessen nachgezogen werden");

        var rows = analysis.readInterpretedBookings();
        assertEquals(Set.of("Freizeit"), rows.stream().map(r -> r.get("kategorie_haupt")).collect(Collectors.toSet()));
        assertEquals(Set.of("Modellbau", "Kino"), rows.stream().map(r -> r.get("kategorie_unter")).collect(Collectors.toSet()));
        assertEquals("Freizeit", analysis.readInterpretedDepotBestand().get(0).get("kategorie_haupt"));
        assertEquals("Freizeit", overrides.bookingOverride("id-1").get("kategorie_haupt"));
        assertFalse(service.activeNames().contains("Hobby"));
        assertEquals("Hobby", service.load().consolidations().get(0).from());
        assertEquals("Freizeit", service.load().consolidations().get(0).to());
        assertThrows(IllegalArgumentException.class, () -> service.consolidate("Freizeit", "Freizeit"));
        assertThrows(IllegalArgumentException.class, () -> service.consolidate("Unbekannt", "Freizeit"));
    }
}
