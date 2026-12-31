package de.inffin.finance.service;

import de.inffin.finance.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** REQ-QA-002/003, REQ-APP-003, REQ-OFF-004: isolierter Demo-Arbeitsbereich, lokale Pfade. */
class WorkspaceIsolationTest {

    @TempDir
    Path tempDir;

    @Test
    void demoModeUsesDedicatedDemoDirectoryWithoutMixingProductiveData() throws Exception {
        AppProperties demoProps = new AppProperties();
        demoProps.setWorkdir(tempDir.toString());
        demoProps.setDemoMode(true);
        WorkspaceService demoWorkspace = new WorkspaceService(demoProps);
        demoWorkspace.init();

        assertEquals(tempDir.resolve("Demo").normalize(), demoWorkspace.baseDir());
        assertTrue(demoWorkspace.inputDir().startsWith(tempDir.resolve("Demo")));

        DemoDataService demo = new DemoDataService(demoWorkspace);
        assertEquals(3, demo.seedDemoInput());
        try (var s = Files.list(demoWorkspace.inputDir())) {
            assertEquals(3, s.count());
        }

        AppProperties prodProps = new AppProperties();
        prodProps.setWorkdir(tempDir.toString());
        prodProps.setDemoMode(false);
        WorkspaceService prodWorkspace = new WorkspaceService(prodProps);
        prodWorkspace.init();

        assertEquals(tempDir.normalize(), prodWorkspace.baseDir());
        try (var s = Files.list(prodWorkspace.inputDir())) {
            assertEquals(0, s.count(), "Demo-Daten duerfen nicht in den produktiven Eingang gelangen");
        }
    }

    @Test
    void configuredSubdirectoriesStayInsideWorkdir() throws Exception {
        AppProperties props = new AppProperties();
        props.setWorkdir(tempDir.toString());
        props.setDemoMode(false);
        WorkspaceService ws = new WorkspaceService(props);
        ws.init();

        assertEquals(tempDir.resolve("Input"), ws.inputDir());
        assertEquals(tempDir.resolve("Sorted"), ws.sortedDir());
        assertEquals(tempDir.resolve("Converted"), ws.convertedDir());
        assertEquals(tempDir.resolve("Interpreted"), ws.interpretedDir());
        assertEquals(tempDir.resolve("mappings"), ws.mappingsDir());
        assertTrue(Files.isDirectory(ws.mappingsDir()));
    }
}
