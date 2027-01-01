package de.inffin.finance.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.inffin.finance.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Locale;
import java.util.Set;

@Service
public class OllamaService {
    private static final Logger log = LoggerFactory.getLogger(OllamaService.class);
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
            applyCommonOptions(body);
            long started = System.nanoTime();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint.replaceAll("/$", "") + "/api/generate"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            long ms = (System.nanoTime() - started) / 1_000_000;
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                log.warn("Ollama classify fehlgeschlagen: http={} dauerMs={}", resp.statusCode(), ms);
                return ClassificationResult.fallback("Ollama HTTP " + resp.statusCode());
            }
            JsonNode root = mapper.readTree(resp.body());
            log.info("Ollama classify ok: dauerMs={} loadMs={} evalMs={}", ms,
                    root.path("load_duration").asLong(0) / 1_000_000,
                    root.path("eval_duration").asLong(0) / 1_000_000);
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

    public record MetadataExtraction(String bank, String type, String iban, String accountHolder,
                                     String statementDate, double confidence, String reason, String error) {
        public boolean ok() { return error == null; }
        public static MetadataExtraction fail(String err) { return new MetadataExtraction("", "", "", "", "", 0.0, "", err); }
    }

    public record MetadataValidation(boolean valid, boolean ok, double confidence, String reason,
                                     String correctedDate, String error) {
        public static MetadataValidation fail(String err) { return new MetadataValidation(false, false, 0.0, "", null, err); }
    }

    /**
     * REQ-ST2-006 (erweitert): Lokale Ollama-Extraktion für Stufe 2, wenn Mapping/Heuristik nicht eindeutig ist.
     * Gibt nur strukturierte Metadaten zurück; keine Rohdaten werden geloggt.
     */
    public MetadataExtraction extractMetadataFromDocument(String pdfText, String fileName) {
        String endpoint = props.getOllamaEndpoint();
        String model = props.getOllamaModel();
        if (endpoint == null || endpoint.isBlank()) return MetadataExtraction.fail("Ollama nicht konfiguriert (lokaler Endpoint fehlt)");
        if (model == null || model.isBlank()) return MetadataExtraction.fail("Kein Ollama-Modell konfiguriert");
        if (!isLocalEndpoint(endpoint)) return MetadataExtraction.fail(blockedEndpointMessage(endpoint));
        try {
            String prompt = "Du extrahierst Metadaten aus einem lokalen Kontoauszug-PDF-Text. " +
                    "Antworte NUR als JSON mit Feldern: bank, kontotyp, iban, kontoinhaber, auszugserstellungsdatum, konfidenz, begruendung. " +
                    "kontotyp muss genau einer sein von: Giro, Verrechnungskonto, Tagesgeld, Festgeld, Depot. " +
                    "auszugserstellungsdatum muss ISO-Format YYYY-MM-DD haben (Erstellungsdatum des Auszugs, nicht Buchungsdatum). " +
                    "Wenn unsicher: leeres Feld setzen und konfidenz niedrig. " +
                    "Dateiname: " + safe(fileName) + "\nDokumenttext:\n" + truncate(pdfText, 6000);
            String responseText = generateJson(endpoint, model, prompt, 45);
            JsonNode json = mapper.readTree(responseText);
            if (!json.isObject()) return MetadataExtraction.fail("Ungueltige LLM-Antwort (kein JSON-Objekt)");
            String bank = text(json, "bank", "");
            String type = text(json, "kontotyp", "");
            String iban = normalizeIban(text(json, "iban", ""));
            String holder = text(json, "kontoinhaber", "");
            String date = normalizeIsoDate(text(json, "auszugserstellungsdatum", ""));
            JsonNode confNode = json.path("konfidenz");
            double conf = confNode.isNumber() ? Math.max(0.0, Math.min(1.0, confNode.asDouble())) : 0.0;
            String reason = text(json, "begruendung", "");
            if (bank.isBlank() || type.isBlank() || iban.isBlank() || holder.isBlank() || date.isBlank()) {
                return new MetadataExtraction(bank, type, iban, holder, date, conf, reason,
                        "Ollama-Extraktion unvollständig (Pflichtfelder fehlen)");
            }
            if (!isAllowedType(type)) return new MetadataExtraction(bank, type, iban, holder, date, conf, reason, "Ungueltiger Kontotyp aus Ollama");
            if (!iban.matches("[A-Z]{2}[0-9A-Z]{10,32}")) return new MetadataExtraction(bank, type, iban, holder, date, conf, reason, "Ungueltige IBAN aus Ollama");
            return new MetadataExtraction(bank, type, iban, holder, date, conf, reason, null);
        } catch (Exception e) {
            return MetadataExtraction.fail("Ollama-Extraktion fehlgeschlagen: " + e.getClass().getSimpleName());
        }
    }

    /**
     * Zwingende lokale Validierung der Sortier-Metadaten gegen den Dokumenttext.
     */
    public MetadataValidation validateMetadata(String pdfText, String fileName,
                                               String bank, String type, String iban, String accountHolder, String statementDate) {
        String endpoint = props.getOllamaEndpoint();
        String model = props.getOllamaModel();
        if (endpoint == null || endpoint.isBlank()) return MetadataValidation.fail("Ollama nicht konfiguriert (lokaler Endpoint fehlt)");
        if (model == null || model.isBlank()) return MetadataValidation.fail("Kein Ollama-Modell konfiguriert");
        if (!isLocalEndpoint(endpoint)) return MetadataValidation.fail(blockedEndpointMessage(endpoint));
        try {
            String prompt = "Prüfe, ob die extrahierten Kontoauszug-Metadaten zum Dokument passen. " +
                    "Antworte NUR als JSON mit Feldern: valid (boolean), konfidenz (0-1), begruendung, " +
                    "datum_korrekt (boolean), iban_korrekt (boolean), bank_korrekt (boolean), kontotyp_korrekt (boolean), kontoinhaber_korrekt (boolean), " +
                    "korrigiertes_auszugserstellungsdatum (YYYY-MM-DD oder leer). " +
                    "Wichtig: auszugserstellungsdatum muss das Erstellungsdatum/Datum des Kontoauszugs sein, nicht ein beliebiges Buchungsdatum. " +
                    "Kandidat: bank=" + safe(bank) + ", kontotyp=" + safe(type) + ", iban=" + safe(iban)
                    + ", kontoinhaber=" + safe(accountHolder) + ", auszugserstellungsdatum=" + safe(statementDate)
                    + ", dateiname=" + safe(fileName) + "\nDokumenttext:\n" + truncate(pdfText, 6000);
            String responseText = generateJson(endpoint, model, prompt, 45);
            JsonNode json = mapper.readTree(responseText);
            if (!json.isObject()) return MetadataValidation.fail("Ungueltige LLM-Antwort (kein JSON-Objekt)");
            boolean valid = json.path("valid").asBoolean(false);
            double conf = json.path("konfidenz").isNumber() ? Math.max(0.0, Math.min(1.0, json.path("konfidenz").asDouble())) : 0.0;
            String reason = text(json, "begruendung", "");
            String corrected = normalizeIsoDate(text(json, "korrigiertes_auszugserstellungsdatum", ""));
            boolean dateOk = json.path("datum_korrekt").asBoolean(valid);
            boolean ibanOk = json.path("iban_korrekt").asBoolean(valid);
            boolean bankOk = json.path("bank_korrekt").asBoolean(valid);
            boolean typeOk = json.path("kontotyp_korrekt").asBoolean(valid);
            boolean holderOk = json.path("kontoinhaber_korrekt").asBoolean(valid);
            boolean allOk = valid && dateOk && ibanOk && bankOk && typeOk && holderOk;
            return new MetadataValidation(allOk, true, conf, reason, corrected.isBlank() ? null : corrected, null);
        } catch (Exception e) {
            return MetadataValidation.fail("Ollama-Validierung fehlgeschlagen: " + e.getClass().getSimpleName());
        }
    }

    private String generateJson(String endpoint, String model, String prompt, int timeoutSeconds) throws Exception {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", model);
        body.put("stream", false);
        body.put("prompt", prompt);
        body.put("format", "json");
        applyCommonOptions(body);
        long started = System.nanoTime();
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(endpoint.replaceAll("/$", "") + "/api/generate"))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        long ms = (System.nanoTime() - started) / 1_000_000;
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            log.warn("Ollama generate fehlgeschlagen: http={} dauerMs={}", resp.statusCode(), ms);
            throw new IllegalStateException("HTTP " + resp.statusCode());
        }
        JsonNode root = mapper.readTree(resp.body());
        log.info("Ollama generate ok: dauerMs={} loadMs={} evalMs={} model={}",
                ms,
                root.path("load_duration").asLong(0) / 1_000_000,
                root.path("eval_duration").asLong(0) / 1_000_000,
                model);
        return root.path("response").asText("");
    }

    private void applyCommonOptions(ObjectNode body) {
        String keepAlive = props.getOllamaKeepAlive();
        if (keepAlive != null && !keepAlive.isBlank()) {
            body.put("keep_alive", keepAlive.trim());
        }
        ObjectNode options = body.putObject("options");
        options.put("temperature", props.getOllamaTemperature());
        int numPredict = props.getOllamaNumPredict();
        if (numPredict > 0) options.put("num_predict", numPredict);
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }

    private String normalizeIban(String s) {
        if (s == null) return "";
        return s.replaceAll("\\s+", "").toUpperCase(Locale.ROOT).trim();
    }

    private String normalizeIsoDate(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.matches("\\d{4}-\\d{2}-\\d{2}")) return t;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{2})\\.(\\d{2})\\.(\\d{4})").matcher(t);
        if (m.find()) return m.group(3) + "-" + m.group(2) + "-" + m.group(1);
        return "";
    }

    private boolean isAllowedType(String type) {
        return Set.of("Giro", "Verrechnungskonto", "Tagesgeld", "Festgeld", "Depot").contains(type);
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
            applyCommonOptions(body);
            long started = System.nanoTime();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint.replaceAll("/$", "") + "/api/chat"))
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            long ms = (System.nanoTime() - started) / 1_000_000;
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                log.warn("Ollama chat fehlgeschlagen: http={} dauerMs={}", resp.statusCode(), ms);
                return "Ollama-Fehler HTTP " + resp.statusCode() + ": " + resp.body();
            }
            JsonNode root = mapper.readTree(resp.body());
            log.info("Ollama chat ok: dauerMs={} loadMs={} evalMs={}", ms,
                    root.path("load_duration").asLong(0) / 1_000_000,
                    root.path("eval_duration").asLong(0) / 1_000_000);
            return root.path("message").path("content").asText("(keine Antwort)");
        } catch (Exception e) {
            return "Ollama nicht erreichbar oder Fehler: " + e.getClass().getSimpleName() + " - " + (e.getMessage() == null ? "" : e.getMessage());
        }
    }

    public record OllamaStatus(boolean reachable, String endpoint, String model, String message) {}
}
