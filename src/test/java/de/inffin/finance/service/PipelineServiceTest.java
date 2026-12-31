package de.inffin.finance.service;

import de.inffin.finance.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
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
}
