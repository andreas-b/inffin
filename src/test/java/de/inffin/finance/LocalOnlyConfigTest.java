package de.inffin.finance;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Automatisierte Konfigurations-/Statiktests fuer deklarative Anforderungen
 * (REQ-PRIV-010..015, REQ-OFF-001..004, REQ-SEC-002, REQ-UI-005, REQ-CONF-001,
 * REQ-TEST-001/002, REQ-APP-001/003, REQ-QA-006/007).
 */
class LocalOnlyConfigTest {

    private static Path root() {
        return Path.of("").toAbsolutePath().normalize();
    }

    private static List<Path> files(String subdir, String suffix) throws Exception {
        Path dir = root().resolve(subdir);
        if (!Files.exists(dir)) return List.of();
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(suffix)).toList();
        }
    }

    @Test
    void serverAndOllamaAreBoundToLocalhostOnly() throws Exception {
        String appYml = Files.readString(root().resolve("src/main/resources/application.yml"));
        assertTrue(appYml.contains("address: 127.0.0.1"), "WebUI darf nur lokal binden (REQ-OFF-003)");
        assertTrue(appYml.contains("ollama-endpoint: \"http://localhost:11434\""), "Ollama nur lokal (REQ-APP-004)");
        assertTrue(appYml.contains("optional:file:./config.yml"), "Lokale Konfiguration (REQ-CONF-001)");
        assertTrue(appYml.contains("workdir: \".\""), "Standard-Arbeitsverzeichnis (REQ-APP-003)");

        String configYml = Files.readString(root().resolve("config.yml"));
        assertTrue(appYml.contains("scan-interval-seconds: 30"), "Konfigurierbares Prüfintervall (REQ-APP-010)");
        assertTrue(configYml.contains("ollama-endpoint: \"http://localhost:11434\""));
        assertTrue(configYml.contains("workdir:"));
    }

    @Test
    void templatesAndStaticAssetsHaveNoExternalRuntimeDependencies() throws Exception {
        List<Path> assets = new ArrayList<>(files("src/main/resources/templates", ".html"));
        assets.addAll(files("src/main/resources/static", ".css"));
        assertFalse(assets.isEmpty());

        Pattern external = Pattern.compile("(?i)(https?://(?!localhost|127\\.0\\.0\\.1)|<script[^>]+src=|@import|cdn\\.|fonts\\.googleapis|google-analytics|telemetry|sentry)", Pattern.DOTALL);
        for (Path p : assets) {
            // xmlns:th ist eine XML-Namespace-Deklaration, keine Laufzeit-Abfrage
            String text = Files.readString(p).replace("xmlns:th=\"http://www.thymeleaf.org\"", "");
            assertFalse(external.matcher(text).find(), "Externe Laufzeit-Abhaengigkeit in " + p.getFileName() + " (REQ-PRIV-013 / REQ-UI-005)");
        }
    }

    @Test
    void pomHasNoTelemetryDependenciesAndProjectIsDeliverableAsJar() throws Exception {
        String pom = Files.readString(root().resolve("pom.xml"));
        assertFalse(Pattern.compile("(?i)(telemetry|analytics|sentry|mixpanel|segment|newrelic)").matcher(pom).find(),
                "Keine Telemetrie-Abhaengigkeiten (REQ-PRIV-012)");
        assertTrue(pom.contains("spring-boot-maven-plugin"), "Auslieferung als Spring-Boot-JAR (REQ-APP-001)");
    }

    @Test
    void outboundNetworkCodeIsRestrictedToLocalOllamaService() throws Exception {
        List<Path> sources = files("src/main/java", ".java");
        assertFalse(sources.isEmpty());
        for (Path p : sources) {
            String text = Files.readString(p);
            if (p.getFileName().toString().equals("OllamaService.java")) {
                assertTrue(text.contains("isLocalEndpoint"), "Ollama-Endpoint muss lokal erzwungen werden (REQ-OFF-002)");
            } else {
                assertFalse(text.contains("HttpClient.new"), "Unbekannter HTTP-Client in " + p.getFileName() + " (REQ-OFF-002)");
                assertFalse(text.contains("openConnection("), "Unbekannte Netzwerkverbindung in " + p.getFileName());
                assertFalse(text.contains("java.net.Socket"), "Unbekannter Socket in " + p.getFileName());
            }
        }
    }

    @Test
    void logsAndTestFixturesContainNoRealFinancialData() throws Exception {
        for (Path p : files("src/main/java", ".java")) {
            String text = Files.readString(p);
            for (String line : text.lines().toList()) {
                if (line.contains("log.")) {
                    assertFalse(line.contains("beschreibung_raw") || line.contains("rohdaten") || line.contains("betrag"),
                            "Logs duerfen keine Rohbuchungen enthalten: " + p.getFileName() + " (REQ-SEC-002)");
                }
            }
        }
        // Alle Test-PDFs werden synthetisch erzeugt; kein eingechecktes Echt-PDF
        assertTrue(files("src/test/resources", ".pdf").isEmpty(), "Keine Echt-PDFs im Repo (REQ-TEST-002)");
        assertTrue(files("src/test/java", ".java").stream().anyMatch(p -> p.getFileName().toString().equals("SyntheticPdf.java")),
                "Synthetische Fixtures vorhanden (REQ-TEST-001)");
    }
}
