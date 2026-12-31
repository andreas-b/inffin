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
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class MappingPipelineIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void unknownPdfWithoutMapping_usesOllamaToCreateMappingAndSortsAfterValidation() throws Exception {
        try (MockOllama mock = new MockOllama()) {
            AppProperties props = new AppProperties();
            props.setWorkdir(tempDir.toString());
            WorkspaceService workspace = new WorkspaceService(props);
            workspace.init();

            StatusStore statusStore = new StatusStore();
            PdfTextExtractor extractor = new PdfTextExtractor();
            MappingService mappingService = new MappingService(workspace);
            MetadataExtractor metadataExtractor = new MetadataExtractor(mappingService);
            props.setOllamaEndpoint(mock.endpoint());
            props.setOllamaModel("mock");
            OllamaService ollamaService = new OllamaService(props);
            OverridesService overridesService = new OverridesService(workspace);
            PipelineService pipeline = new PipelineService(workspace, extractor, metadataExtractor, statusStore, ollamaService, overridesService, mappingService);

            // 1) PDF ohne klare Labels/Mapping -> Ollama muss Extraktion+Mapping+Validierung liefern
            writePdf(workspace.inputDir().resolve("unknown_format.pdf"), List.of(
                    "Sonderauszug", "Kunde 123", "IBAN DE00999988887777666655", "Erstellt am 2026-04-30", "Max Mustermann"
            ));
            PipelineService.PipelineRunSummary s1 = pipeline.runPipeline("test");
            assertTrue(s1.accepted());
            assertEquals(1, s1.processed());

            Path clarDir = workspace.sortedDir().resolve("_Klaerung_noetig");
            try (Stream<Path> clar = Files.exists(clarDir) ? Files.list(clarDir) : Stream.empty()) {
                assertEquals(0, clar.filter(p -> p.toString().endsWith(".pdf")).count(), "Sollte nicht in Klärung landen");
            }
            try (Stream<Path> sorted = Files.walk(workspace.sortedDir())) {
                assertTrue(sorted.anyMatch(p -> p.getFileName().toString().contains("2026-04-30") && p.toString().endsWith(".pdf")));
            }
            assertTrue(statusStore.all().stream().anyMatch(s -> s.getMessage() != null && s.getMessage().contains("Kein eindeutiges Mapping vorhanden")));
            assertTrue(statusStore.all().stream().anyMatch(s -> s.getMessage() != null && s.getMessage().contains("Mapping wurde mit Hilfe von Ollama erfolgreich erstellt")));
            assertTrue(statusStore.all().stream().anyMatch(s -> s.getMessage() != null && s.getMessage().contains("Ollama-Validierung erfolgreich")));
            assertFalse(mappingService.listProfiles().isEmpty(), "Ollama soll tragfähiges Mapping anlegen");

            // 2) Zweite PDF ähnliches Format -> Profil vorhanden, wird trotzdem validiert und einsortiert
            writePdf(workspace.inputDir().resolve("unknown_format_2.pdf"), List.of(
                    "Sonderauszug", "Kunde 123", "IBAN DE00999988887777666655", "Erstellt am 2026-04-30", "Max Mustermann"
            ));
            PipelineService.PipelineRunSummary s2 = pipeline.runPipeline("test2");
            assertTrue(s2.accepted());
            assertEquals(1, s2.processed());
            try (Stream<Path> sorted = Files.walk(workspace.sortedDir())) {
                assertTrue(sorted.filter(p -> p.toString().endsWith(".pdf"))
                        .filter(p -> !p.toString().contains("_Klaerung_noetig"))
                        .anyMatch(p -> p.getFileName().toString().contains("DE00999988887777666655")));
            }
        }
    }

    @Test
    void clarificationRetry_usesOllamaAgainAndSortsAfterFailure() throws Exception {
        try (MockOllama mock = new MockOllama()) {
            AppProperties props = new AppProperties();
            props.setWorkdir(tempDir.toString());
            WorkspaceService workspace = new WorkspaceService(props);
            workspace.init();
            StatusStore statusStore = new StatusStore();
            PdfTextExtractor extractor = new PdfTextExtractor();
            MappingService mappingService = new MappingService(workspace);
            MetadataExtractor metadataExtractor = new MetadataExtractor(mappingService);
            props.setOllamaEndpoint(mock.endpoint());
            props.setOllamaModel("mock");
            OllamaService ollamaService = new OllamaService(props);
            OverridesService overridesService = new OverridesService(workspace);
            PipelineService pipeline = new PipelineService(workspace, extractor, metadataExtractor, statusStore, ollamaService, overridesService, mappingService);

            mock.setFailExtraction(true);
            writePdf(workspace.inputDir().resolve("retry_case.pdf"), List.of(
                    "Sonderauszug", "ohne klare Labels"
            ));
            PipelineService.PipelineRunSummary s1 = pipeline.runPipeline("test");
            assertEquals(1, s1.processed());
            Path clar = workspace.sortedDir().resolve("_Klaerung_noetig").resolve("retry_case.pdf");
            assertTrue(Files.exists(clar), "Fehlgeschlagene Ollama-Extraktion muss in Klärung landen");
            assertTrue(statusStore.all().stream().anyMatch(s -> s.getMessage() != null && s.getMessage().contains("Ollama konnte kein tragfähiges Mapping erstellen")));

            mock.setFailExtraction(false);
            // Für Retry braucht der Mock genug Infos aus dem PDF-Text; wir legen ein klareres PDF in Klärung ab
            Files.deleteIfExists(clar);
            Files.deleteIfExists(clar.resolveSibling("retry_case.pdf.meta.json"));
            writePdf(workspace.sortedDir().resolve("_Klaerung_noetig").resolve("retry_case.pdf"), List.of(
                    "Bank: Demo Bank", "Kontotyp: Giro", "IBAN: DE00111122223333444455", "Kontoinhaber: Max Mustermann", "Erstellt am: 2026-03-31"
            ));
            pipeline.retryClarificationWithOllama("retry_case.pdf");

            assertFalse(Files.exists(workspace.sortedDir().resolve("_Klaerung_noetig").resolve("retry_case.pdf")));
            try (Stream<Path> sorted = Files.walk(workspace.sortedDir())) {
                assertTrue(sorted.anyMatch(p -> p.getFileName().toString().equals("DE00111122223333444455_2026-03-31.pdf")));
            }
            assertTrue(statusStore.all().stream().anyMatch(s -> s.getMessage() != null && s.getMessage().contains("Retry erfolgreich")));
        }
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
