package de.inffin.finance.service;

import com.sun.net.httpserver.HttpServer;
import de.inffin.finance.config.AppProperties;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** REQ-OFF-002, REQ-APP-004, REQ-ST4-005, REQ-LLM-001/004, REQ-CAT-006: nur lokaler Ollama-Endpoint. */
class OllamaServiceLocalOnlyTest {

    @Test
    void onlyLocalEndpointsAreAllowed() {
        assertTrue(OllamaService.isLocalEndpoint("http://localhost:11434"));
        assertTrue(OllamaService.isLocalEndpoint("http://127.0.0.1:11434"));
        assertTrue(OllamaService.isLocalEndpoint("http://[::1]:11434"));
        assertTrue(OllamaService.isLocalEndpoint("https://localhost:11434/"));
        assertFalse(OllamaService.isLocalEndpoint(null));
        assertFalse(OllamaService.isLocalEndpoint(""));
        assertFalse(OllamaService.isLocalEndpoint("http://example.com:11434"));
        assertFalse(OllamaService.isLocalEndpoint("http://192.168.1.10:11434"));
        assertFalse(OllamaService.isLocalEndpoint("http://localhost.evil.example:11434"));
        assertFalse(OllamaService.isLocalEndpoint("ftp://localhost:11434"));
        assertFalse(OllamaService.isLocalEndpoint("not-a-uri"));
    }

    @Test
    void externalEndpointIsBlockedWithoutNetworkCall() {
        AppProperties props = new AppProperties();
        props.setOllamaEndpoint("http://external.example.invalid:11434");
        props.setOllamaModel("test-model");
        OllamaService service = new OllamaService(props);

        var status = service.status();
        assertFalse(status.reachable());
        assertTrue(status.message().contains("nicht erlaubt"));

        var classification = service.classifyBooking("Miete Wohnung", "Vermieter", "-980.00", "Ausgabe");
        assertFalse(classification.ok());
        assertEquals("unkategorisiert", classification.kategorieHaupt());
        assertEquals(0.2, classification.konfidenz(), 0.0001);

        assertTrue(service.chat("lokale Daten", "Frage").contains("nicht erlaubt"));
    }

    @Test
    void extractMetadataReportsHttpErrorDetail() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/generate", exchange -> {
            byte[] bytes = "{\"error\":\"model 'missing-model' not found\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(404, bytes.length);
            try (var os = exchange.getResponseBody()) { os.write(bytes); }
        });
        server.start();
        try {
            AppProperties props = new AppProperties();
            props.setOllamaEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
            props.setOllamaModel("missing-model");
            OllamaService service = new OllamaService(props);

            var ex = service.extractMetadataFromDocument("Bank: Demo Bank\nIBAN: DE00111122223333444455\nErstellt am: 2026-03-31", "test.pdf");
            assertFalse(ex.ok());
            assertTrue(ex.error().contains("HTTP 404"), ex.error());
            assertTrue(ex.error().contains("model 'missing-model' not found"), ex.error());
            assertFalse(ex.error().equals("Ollama-Extraktion fehlgeschlagen: IllegalStateException"), ex.error());

            var val = service.validateMetadata("Bank: Demo Bank\nIBAN: DE00111122223333444455", "test.pdf",
                    "Demo Bank", "Giro", "DE00111122223333444455", "Max Mustermann", "2026-03-31");
            assertFalse(val.ok());
            assertTrue(val.error().contains("HTTP 404"), val.error());
            assertTrue(val.error().contains("model 'missing-model' not found"), val.error());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void localOllamaClassificationIsValidated() throws Exception {
        String[] nextResponse = {"""
                {"kategorie_haupt":"Versorger","kategorie_unter":"Strom","buchungstyp":"Ausgabe","gegenpartei_normalisiert":"Stadtwerke","konfidenz":0.9,"begruendung":"Stromabschlag"}
                """};
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/generate", exchange -> {
            String body = nextResponse[0];
            byte[] bytes = ("{\"response\":" + quote(body) + "}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var os = exchange.getResponseBody()) { os.write(bytes); }
        });
        server.start();
        try {
            AppProperties props = new AppProperties();
            props.setOllamaEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
            props.setOllamaModel("synthetik-modell");
            OllamaService service = new OllamaService(props);

            var ok = service.classifyBooking("Strom Abschlag", "Stadtwerke", "-89.00", "Ausgabe");
            assertTrue(ok.ok());
            assertEquals("Versorger", ok.kategorieHaupt());
            assertEquals("Ausgabe", ok.buchungstyp());
            assertEquals(0.9, ok.konfidenz(), 0.0001);
            assertEquals("Stromabschlag", ok.begruendung());

            // unbekannte, aber syntaktisch plausible Kategorie: Vorschlag mit reduzierter Konfidenz
            nextResponse[0] = """
                    {"kategorie_haupt":"Hobby","buchungstyp":"Ausgabe","konfidenz":0.95,"begruendung":"Neue Kategorie"}
                    """;
            var newCategory = service.classifyBooking("Modellbau", "Hobby Shop", "-20.00", "Ausgabe");
            assertTrue(newCategory.ok());
            assertEquals("Hobby", newCategory.kategorieHaupt());
            assertTrue(newCategory.konfidenz() <= 0.5, "Neue Kategorie muss als unsicher markiert werden");

            // ungueltiger Buchungstyp -> unsicherer Fallback statt stillschweigender Fehlzuordnung
            nextResponse[0] = """
                    {"kategorie_haupt":"Lebensmittel","buchungstyp":"Ausgabe","konfidenz":5.0,"begruendung":""}
                    """ ;
            var clampedConfidence = service.classifyBooking("Test", "Test", "-1.00", "Sonstiges");
            assertTrue(clampedConfidence.ok());
            assertEquals("Lebensmittel", clampedConfidence.kategorieHaupt());
            assertEquals(1.0, clampedConfidence.konfidenz(), 0.0001);

            nextResponse[0] = """
                    {"kategorie_haupt":"<ungueltig>","buchungstyp":"Ausgabe","konfidenz":0.9}
                    """;
            var invalidCategory = service.classifyBooking("Test", "Test", "-1.00", "Sonstiges");
            assertFalse(invalidCategory.ok());
            assertEquals("unkategorisiert", invalidCategory.kategorieHaupt());
        } finally {
            server.stop(0);
        }
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }
}
