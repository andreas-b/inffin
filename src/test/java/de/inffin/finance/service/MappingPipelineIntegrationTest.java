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
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class MappingPipelineIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void unknownPdfGoesToClarification_thenLearnAndApplyProfileAutomatically() throws Exception {
        AppProperties props = new AppProperties();
        props.setWorkdir(tempDir.toString());
        WorkspaceService workspace = new WorkspaceService(props);
        workspace.init();

        StatusStore statusStore = new StatusStore();
        PdfTextExtractor extractor = new PdfTextExtractor();
        MappingService mappingService = new MappingService(workspace);
        MetadataExtractor metadataExtractor = new MetadataExtractor(mappingService);
        props.setOllamaEndpoint(""); // no external calls in tests
        OllamaService ollamaService = new OllamaService(props);
        OverridesService overridesService = new OverridesService(workspace);
        PipelineService pipeline = new PipelineService(workspace, extractor, metadataExtractor, statusStore, ollamaService, overridesService, mappingService);

        // 1) PDF with no recognizable labels -> low confidence / incomplete => clarification
        writePdf(workspace.inputDir().resolve("unknown_format.pdf"), List.of(
                "Sonderauszug", "Kunde 123", "Betrag 10,00 EUR"
        ));
        PipelineService.PipelineRunSummary s1 = pipeline.runPipeline("test");
        assertTrue(s1.accepted());
        assertEquals(1, s1.processed());
        Path clarDir = workspace.sortedDir().resolve("_Klaerung_noetig");
        assertTrue(Files.exists(clarDir.resolve("unknown_format.pdf")));
        assertTrue(Files.exists(clarDir.resolve("unknown_format.pdf.meta.json")), "Sidecar mit Vorschlagswerten muss existieren");
        // no sorted business file
        try (Stream<Path> sorted = Files.walk(workspace.sortedDir())) {
            assertEquals(0, sorted.filter(p -> p.toString().endsWith(".pdf"))
                    .filter(p -> !p.toString().contains("_Klaerung_noetig")).count());
        }

        // 2) Resolve clarification manually -> learns profile
        pipeline.resolveClarification("unknown_format.pdf", "Synthetik Bank", "Giro",
                "DE00999988887777666655", "Erika Muster", LocalDate.of(2026, 4, 30), true);

        assertFalse(Files.exists(clarDir.resolve("unknown_format.pdf")));
        try (Stream<Path> sorted = Files.walk(workspace.sortedDir())) {
            assertTrue(sorted.anyMatch(p -> p.getFileName().toString().equals("DE00999988887777666655_2026-04-30.pdf")));
        }
        assertEquals(1, mappingService.listProfiles().size());
        MappingService.ProfileSummary profile = mappingService.listProfiles().get(0);
        assertTrue(profile.active());
        assertEquals("Synthetik Bank", profile.bank());

        // 3) New PDF with same format markers (contains bank/type labels) -> should be auto-sorted by learned profile
        writePdf(workspace.inputDir().resolve("unknown_format_month2.pdf"), List.of(
                "Bank: Synthetik Bank",
                "Kontotyp: Giro",
                "IBAN: DE00999988887777666655",
                "Kontoinhaber: Erika Muster",
                "Erstellt am: 2026-05-31",
                "Sonderauszug Folge"
        ));
        PipelineService.PipelineRunSummary s2 = pipeline.runPipeline("test2");
        assertTrue(s2.accepted());
        assertEquals(1, s2.processed());
        // should NOT end up in clarification
        assertFalse(Files.exists(clarDir.resolve("unknown_format_month2.pdf")));
        try (Stream<Path> sorted = Files.walk(workspace.sortedDir())) {
            assertTrue(sorted.anyMatch(p -> p.getFileName().toString().equals("DE00999988887777666655_2026-05-31.pdf")));
        }

        // 4) application log exists and contains no raw financial data / no PDF content
        String log = Files.readString(workspace.mappingLogFile());
        assertTrue(log.contains("profile="));
        assertFalse(log.contains("Betrag 10,00"));
        assertFalse(log.contains("Kunde 123"));
        assertFalse(log.contains("DE00999988887777666655")); // IBAN must not be logged
        assertFalse(log.contains("Erika Muster"));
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
        if (s == null) return "";
        return s.replace("ä", "ae").replace("ö", "oe").replace("ü", "ue")
                .replace("Ä", "Ae").replace("Ö", "Oe").replace("Ü", "Ue").replace("ß", "ss");
    }
}
