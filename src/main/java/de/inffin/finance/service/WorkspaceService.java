package de.inffin.finance.service;

import de.inffin.finance.config.AppProperties;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Service
public class WorkspaceService {
    private final AppProperties props;
    private Path baseDir;

    public WorkspaceService(AppProperties props) {
        this.props = props;
    }

    @PostConstruct
    public void init() throws IOException {
        Path configured = Path.of(props.getWorkdir()).toAbsolutePath().normalize();
        baseDir = props.isDemoMode() ? configured.resolve("Demo").normalize() : configured;
        Files.createDirectories(inputDir());
        Files.createDirectories(sortedDir());
        Files.createDirectories(convertedDir());
        Files.createDirectories(interpretedDir());
        Files.createDirectories(mappingsDir());
    }

    public Path baseDir() { return baseDir; }
    public Path inputDir() { return baseDir.resolve(props.getInputDir()); }
    public Path sortedDir() { return baseDir.resolve(props.getSortedDir()); }
    public Path convertedDir() { return baseDir.resolve(props.getConvertedDir()); }
    public Path interpretedDir() { return baseDir.resolve(props.getInterpretedDir()); }
    public Path mappingsDir() { return baseDir.resolve("mappings"); }
    public Path mappingIndexFile() { return mappingsDir().resolve("index.json"); }
    public Path mappingLogFile() { return mappingsDir().resolve("applications.log"); }
    public Path configFile() { return baseDir.resolve("config.yml"); }
    public Path categoriesFile() { return baseDir.resolve("categories.yml"); }
    public Path overridesFile() { return baseDir.resolve("overrides.json"); }
    public Path statusFile() { return baseDir.resolve("status.json"); }
    public Path convertedClarificationDir() { return convertedDir().resolve("_Klaerung_noetig"); }
    public Path interpretedClarificationDir() { return interpretedDir().resolve("_Klaerung_noetig"); }

    public AppProperties props() { return props; }
}
