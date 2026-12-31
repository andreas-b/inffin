package de.inffin.finance.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.inffin.finance.config.AppProperties;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

@Service
public class OllamaService {
    private static final Set<String> BASELINE_CATEGORIES = Set.of(
            "Einkommen", "Wohnen", "Versorger", "Lebensmittel", "Mobilität", "Gesundheit",
            "Versicherungen", "Freizeit", "Shopping", "Abos/Kommunikation", "Steuern",
            "Kapitalerträge", "Gebühren", "Umbuchung", "Sonstiges");
    private static final Set<String> ALLOWED_BOOKING_TYPES = Set.of(
            "Einnahme", "Ausgabe", "Umbuchung", "Zins", "Dividende", "Steuer", "Gebuehr", "Gebühr", "Sonstiges");

    private final AppProperties props;
    private final HttpClient client;
    private final ObjectMapper mapper = new ObjectMapper();

    public OllamaService(AppProperties props) {
        this.props = props;
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build();
    }

    /** REQ-OFF-002 / REQ-APP-004 / REQ-LLM-001: outbound LLM traffic is strictly local. */
    public static boolean isLocalEndpoint(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) return false;
        try {
            URI uri = URI.create(endpoint.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) return false;
            return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host)
                    || "::1".equals(host) || "[::1]".equals(host);
        } catch (Exception e) {
            return false;
        }
    }

    private String blockedEndpointMessage(String endpoint) {
        return "Ollama-Endpoint nicht erlaubt: nur localhost/127.0.0.1 (konfiguriert: " + endpoint + ").";
    }

    public OllamaStatus status() {
        String endpoint = props.getOllamaEndpoint();
        if (endpoint == null || endpoint.isBlank()) {
            return new OllamaStatus(false, "(nicht konfiguriert)", props.getOllamaModel(), "Kein Ollama-Endpoint konfiguriert.");
        }
        if (!isLocalEndpoint(endpoint)) {
            return new OllamaStatus(false, endpoint, props.getOllamaModel(), blockedEndpointMessage(endpoint));
        }
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint.replaceAll("/$", "") + "/api/tags"))
                    .timeout(Duration.ofMillis(800))
                    .GET()
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                String modelInfo = props.getOllamaModel();
                try {
                    JsonNode root = mapper.readTree(resp.body());
                    int count = root.path("models").isArray() ? root.path("models").size() : 0;
                    modelInfo = (modelInfo == null || modelInfo.isBlank() ? "(kein Modell konfiguriert)" : modelInfo) + " | Modelle lokal: " + count;
                } catch (Exception ignored) {}
                return new OllamaStatus(true, endpoint, modelInfo, "Ollama erreichbar.");
            }
            return new OllamaStatus(false, endpoint, props.getOllamaModel(), "Ollama antwortet nicht erfolgreich (HTTP " + resp.statusCode() + ").");
        } catch (Exception e) {
            return new OllamaStatus(false, endpoint, props.getOllamaModel(), "Ollama nicht erreichbar: " + e.getClass().getSimpleName());
        }
    }

    public ClassificationResult classifyBooking(String description, String counterparty, String amount, String bookingType) {
        String endpoint = props.getOllamaEndpoint();
        String model = props.getOllamaModel();
        if (endpoint == null || endpoint.isBlank()) {
            return ClassificationResult.fallback("Ollama nicht konfiguriert");
        }
        if (model == null || model.isBlank()) {
            return ClassificationResult.fallback("Kein Ollama-Modell konfiguriert");
        }
        if (!isLocalEndpoint(endpoint)) {
            return ClassificationResult.fallback(blockedEndpointMessage(endpoint));
        }
        try {
            String prompt = "Klassifiziere diese Bankbuchung für eine lokale Finanzübersicht. " +
                    "Antworte NUR als JSON mit Feldern: kategorie_haupt, kategorie_unter, buchungstyp, gegenpartei_normalisiert, konfidenz (0-1), begruendung. " +
                    "buchungstyp muss einer sein von: Einnahme, Ausgabe, Umbuchung, Zins, Dividende, Steuer, Gebuehr, Sonstiges. " +
                    "Kategorie-Haupt soll aus der Basistaxonomie kommen wenn passend: Einkommen,Wohnen,Versorger,Lebensmittel,Mobilität,Gesundheit,Versicherungen,Freizeit,Shopping,Abos/Kommunikation,Steuern,Kapitalerträge,Gebühren,Umbuchung,Sonstiges. " +
                    "Buchung: beschreibung=" + safe(description) + "; gegenpartei=" + safe(counterparty) + "; betrag=" + safe(amount) + "; typ_hinweis=" + safe(bookingType);
            ObjectNode body = mapper.createObjectNode();
            body.put("model", model);
            body.put("stream", false);
            body.put("prompt", prompt);
            body.put("format", "json");
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint.replaceAll("/$", "") + "/api/generate"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return ClassificationResult.fallback("Ollama HTTP " + resp.statusCode());
            }
            JsonNode root = mapper.readTree(resp.body());
            String responseText = root.path("response").asText("");
            JsonNode json = mapper.readTree(responseText);
            if (!json.isObject()) {
                return ClassificationResult.fallback("Ungueltige LLM-Antwort (kein JSON-Objekt)");
            }
            String kat = text(json, "kategorie_haupt", "");
            String unter = text(json, "kategorie_unter", "");
            String btyp = text(json, "buchungstyp", "");
            String cp = text(json, "gegenpartei_normalisiert", counterparty == null ? "" : counterparty);
            JsonNode confNode = json.path("konfidenz");
            double conf = confNode.isNumber() ? Math.max(0.0, Math.min(1.0, confNode.asDouble())) : 0.2;
            String reason = text(json, "begruendung", "");
            if (!isValidCategory(kat) || !ALLOWED_BOOKING_TYPES.contains(btyp)) {
                return ClassificationResult.fallback("Ungueltige LLM-Klassifikation (Kategorie oder Buchungstyp)");
            }
            // REQ-CAT-002: new categories are allowed but treated as uncertain proposals.
            if (!BASELINE_CATEGORIES.contains(kat)) conf = Math.min(conf, 0.5);
            return new ClassificationResult(kat, unter, btyp, cp, conf, "llm", model, reason, null);
        } catch (Exception e) {
            return ClassificationResult.fallback("Ollama-Fehler: " + e.getClass().getSimpleName());
        }
    }

    private String text(JsonNode n, String field, String def) {
        JsonNode v = n.get(field);
        if (v == null || v.isNull() || v.asText().isBlank()) return def;
        return v.asText().trim();
    }

    private String safe(String s) {
        if (s == null) return "";
        return s.replaceAll("\\s+", " ").trim();
    }

    public record ClassificationResult(String kategorieHaupt, String kategorieUnter, String buchungstyp,
                                      String gegenparteiNormalisiert, double konfidenz, String quelle,
                                      String modell, String begruendung, String error) {
        public static ClassificationResult fallback(String error) {
            return new ClassificationResult("unkategorisiert", "", "Sonstiges", "", 0.2, "regel", "", "", error);
        }
        public boolean ok() { return error == null; }
    }

    private boolean isValidCategory(String kat) {
        return kat != null && !kat.isBlank() && kat.length() <= 60
                && kat.matches("[\\p{L}\\p{N}/&+ .-]+") && !kat.contains("..");
    }

    public String chat(String systemContext, String userPrompt) {
        String endpoint = props.getOllamaEndpoint();
        String model = props.getOllamaModel();
        if (endpoint == null || endpoint.isBlank()) return "Ollama nicht konfiguriert (lokaler Endpoint fehlt).";
        if (model == null || model.isBlank()) return "Kein Ollama-Modell konfiguriert. Bitte in config.yml `inffin.ollama-model` setzen.";
        if (!isLocalEndpoint(endpoint)) return blockedEndpointMessage(endpoint);
        try {
            ObjectNode body = mapper.createObjectNode();
            body.put("model", model);
            body.put("stream", false);
            var messages = mapper.createArrayNode();
            ObjectNode sys = mapper.createObjectNode();
            sys.put("role", "system");
            sys.put("content", "Du bist ein lokaler Finanzanalyse-Assistent. Nutze nur die bereitgestellten Daten. Keine externen Fakten erfinden. Antworte auf Deutsch, strukturiert und nachvollziehbar.");
            messages.add(sys);
            ObjectNode ctx = mapper.createObjectNode();
            ctx.put("role", "user");
            ctx.put("content", "Datenkontext (lokal):\n" + systemContext + "\n\nAufgabe/Frage:\n" + userPrompt);
            messages.add(ctx);
            body.set("messages", messages);
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint.replaceAll("/$", "") + "/api/chat"))
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) return "Ollama-Fehler HTTP " + resp.statusCode() + ": " + resp.body();
            JsonNode root = mapper.readTree(resp.body());
            return root.path("message").path("content").asText("(keine Antwort)");
        } catch (Exception e) {
            return "Ollama nicht erreichbar oder Fehler: " + e.getClass().getSimpleName() + " - " + (e.getMessage() == null ? "" : e.getMessage());
        }
    }

    public record OllamaStatus(boolean reachable, String endpoint, String model, String message) {}
}
