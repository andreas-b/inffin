package de.inffin.finance.service;

import de.inffin.finance.config.AppProperties;
import de.inffin.finance.model.AccountType;
import de.inffin.finance.model.DocumentMetadata;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MappingServiceTest {

    @TempDir
    Path tempDir;

    private static final String SYNTHETIC_PDF_TEXT = String.join("\n",
            "Bank: Demo Bank",
            "Kontotyp: Giro",
            "IBAN: DE00111122223333444455",
            "Kontoinhaber: Max Mustermann",
            "Erstellt am: 2026-03-31",
            "",
            "---BUCHUNGEN---",
            "Buchungsdatum;Wertstellung;Buchungsart;Beschreibung;Gegenkonto;GegenkontoName;Betrag;Richtung;Saldo;Referenz",
            "2026-03-01;2026-03-01;SEPA;Gehalt Maerz;DE00999988887777666655;Arbeitgeber GmbH;3200.00;Haben;5200.00;G001",
            "---ENDE---"
    );

    private static final String UNKLAR_TEXT = "Dies ist ein unbekanntes Dokument ohne klare Felder.";

    private WorkspaceService workspace() throws Exception {
        AppProperties props = new AppProperties();
        props.setWorkdir(tempDir.toString());
        WorkspaceService ws = new WorkspaceService(props);
        ws.init();
        return ws;
    }

    @Test
    void learnsProfileFromConfirmationAndAppliesItAgain() throws Exception {
        WorkspaceService ws = workspace();
        MappingService mapping = new MappingService(ws);

        // learn from confirmation
        MappingService.ProfileSummary learned = mapping.learnFromConfirmation(
                SYNTHETIC_PDF_TEXT, "synthetic_giro.pdf",
                "Demo Bank", "Giro", "DE00111122223333444455", "Max Mustermann", LocalDate.of(2026, 3, 31));

        assertNotNull(learned);
        assertTrue(learned.active());
        assertEquals("demo_bank-giro", learned.id());
        assertEquals(1, learned.version());

        // index + profile file exist
        assertTrue(Files.exists(ws.mappingIndexFile()));
        Path profilePath = ws.mappingsDir().resolve(learned.path());
        assertTrue(Files.exists(profilePath));
        String profileJson = Files.readString(profilePath);
        assertTrue(profileJson.contains("\"bank\""));
        assertTrue(profileJson.contains("\"Demo Bank\""));
        // no raw booking lines in profile
        assertFalse(profileJson.contains("Gehalt Maerz"));
        assertFalse(profileJson.contains("3200.00"));

        // re-apply: should match and extract with high confidence
        MappingService.ExtractionResult result = mapping.extract(SYNTHETIC_PDF_TEXT, "next_giro.pdf");
        assertEquals("demo_bank-giro", result.profileId());
        assertEquals(1, result.profileVersion());
        assertTrue(result.confidence() >= 0.95);
        assertNotNull(result.metadata());
        assertEquals("Demo Bank", result.metadata().bank());
        assertEquals(AccountType.GIRO, result.metadata().type());
        assertEquals("DE00111122223333444455", result.metadata().iban());
        assertEquals("Max Mustermann", result.metadata().accountHolder());
        assertEquals(LocalDate.of(2026, 3, 31), result.metadata().statementDate());
        assertFalse(mapping.isLowConfidence(result));
    }

    @Test
    void lowConfidenceOrUnknownLeadsToClarification() throws Exception {
        WorkspaceService ws = workspace();
        MappingService mapping = new MappingService(ws);

        MappingService.ExtractionResult result = mapping.extract(UNKLAR_TEXT, "unknown.pdf");
        assertNull(result.profileId());
        assertTrue(mapping.isLowConfidence(result));
        assertTrue(result.confidence() < 0.80);
        // incomplete metadata
        assertTrue(result.metadata().bank() == null || result.metadata().iban() == null);
    }

    @Test
    void profileVersionIncrementsOnUpdateAndCanBeDisabledDeleted() throws Exception {
        WorkspaceService ws = workspace();
        MappingService mapping = new MappingService(ws);

        mapping.learnFromConfirmation(SYNTHETIC_PDF_TEXT, "a.pdf", "Demo Bank", "Giro", "DE00111122223333444455", "Max Mustermann", LocalDate.of(2026, 3, 31));
        MappingService.ProfileSummary v2 = mapping.learnFromConfirmation(SYNTHETIC_PDF_TEXT, "b.pdf", "Demo Bank", "Giro", "DE00111122223333444455", "Max Mustermann", LocalDate.of(2026, 3, 31));

        assertEquals(2, v2.version());
        List<MappingService.ProfileSummary> profiles = mapping.listProfiles();
        assertEquals(1, profiles.size());
        assertEquals(2, profiles.get(0).version());
        assertTrue(profiles.get(0).active());

        // disable -> no match
        mapping.setActive(v2.id(), false);
        MappingService.ExtractionResult noMatch = mapping.extract(SYNTHETIC_PDF_TEXT, "c.pdf");
        assertNull(noMatch.profileId(), "Deaktiviertes Profil darf nicht angewendet werden");

        // re-enable -> match again
        mapping.setActive(v2.id(), true);
        MappingService.ExtractionResult match = mapping.extract(SYNTHETIC_PDF_TEXT, "d.pdf");
        assertEquals(v2.id(), match.profileId());

        // delete
        mapping.deleteProfile(v2.id());
        assertTrue(mapping.listProfiles().isEmpty());
        MappingService.ExtractionResult afterDelete = mapping.extract(SYNTHETIC_PDF_TEXT, "e.pdf");
        assertNull(afterDelete.profileId());
    }

    @Test
    void applicationLogContainsNoRawFinancialData() throws Exception {
        WorkspaceService ws = workspace();
        MappingService mapping = new MappingService(ws);

        mapping.learnFromConfirmation(SYNTHETIC_PDF_TEXT, "a.pdf", "Demo Bank", "Giro", "DE00111122223333444455", "Max Mustermann", LocalDate.of(2026, 3, 31));
        mapping.extract(SYNTHETIC_PDF_TEXT, "b.pdf"); // applies profile, logs

        String log = Files.readString(ws.mappingLogFile());
        assertTrue(log.contains("profile=demo_bank-giro"));
        assertTrue(log.contains("version="));
        // must not contain raw booking data / amounts / booking text
        assertFalse(log.contains("3200.00"));
        assertFalse(log.contains("Gehalt Maerz"));
        assertFalse(log.contains("Arbeitgeber GmbH"));
        // should not contain full IBAN or account holder name
        assertFalse(log.contains("DE00111122223333444455"));
        assertFalse(log.contains("Max Mustermann"));
    }
}
