package de.inffin.finance.service;

import de.inffin.finance.config.AppProperties;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MappingManualAndDryRunTest {

    @TempDir
    Path tempDir;

    @Test
    void manualSaveAndDryRun_workWithSyntheticPdf() throws Exception {
        AppProperties props = new AppProperties();
        props.setWorkdir(tempDir.toString());
        WorkspaceService workspace = new WorkspaceService(props);
        workspace.init();
        MappingService mappingService = new MappingService(workspace);

        var saved = mappingService.saveProfileManual(
                "", "Demo Bank", "Giro", true,
                "Demo Bank,IBAN", "Kontoauszug", "",
                "Bank", "Kontotyp", "IBAN", "Kontoinhaber", "Erstellt am",
                "yyyy-MM-dd|dd.MM.yyyy",
                "", "", "DE\\d{20}", "", "\\d{4}-\\d{2}-\\d{2}");
        assertNotNull(saved.id());
        assertTrue(saved.version() >= 1);
        assertEquals(1, mappingService.listProfiles().size());

        Path pdf = workspace.inputDir().resolve("synthetic.pdf");
        writePdf(pdf, List.of(
                "Bank: Demo Bank",
                "Kontotyp: Giro",
                "IBAN: DE00111122223333444455",
                "Kontoinhaber: Max Mustermann",
                "Erstellt am: 2026-03-31"
        ));

        var dry = mappingService.dryRunProfile(saved.id(), "Input/synthetic.pdf");
        assertTrue(dry.complete(), dry.reason());
        assertEquals("DE00111122223333444455", dry.recognizedFields().get("iban"));
        assertEquals("2026-03-31", dry.recognizedFields().get("statementDate"));
        assertTrue(dry.confidence() >= 0.8);
    }

    private static void writePdf(Path out, List<String> lines) throws Exception {
        Files.createDirectories(out.getParent());
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                cs.newLineAtOffset(50, 780);
                for (String line : lines) {
                    cs.showText(sanitize(line));
                    cs.newLineAtOffset(0, -14);
                }
                cs.endText();
            }
            doc.save(out.toFile());
        }
    }

    private static String sanitize(String s) {
        return s == null ? "" : s.replace("ä","ae").replace("Ä","Ae").replace("ö","oe").replace("Ö","Oe").replace("ü","ue").replace("Ü","Ue").replace("ß","ss");
    }
}
