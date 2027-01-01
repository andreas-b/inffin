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
            return ClassificationResult.fallback("Ollama-Fehler: " + safeErr(e));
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
            String responseText = generateJson(endpoint, model, prompt, ollamaTimeoutSeconds());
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
            return MetadataExtraction.fail("Ollama-Extraktion fehlgeschlagen: " + safeErr(e));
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
            String responseText = generateJson(endpoint, model, prompt, ollamaTimeoutSeconds());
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
            return MetadataValidation.fail("Ollama-Validierung fehlgeschlagen: " + safeErr(e));
        }
    }

    private String generateJson(String endpoint, String model, String prompt, int timeoutSeconds) throws Exception {
        return generateJson(endpoint, model, prompt, timeoutSeconds, null);
    }

    private String generateJson(String endpoint, String model, String prompt, int timeoutSeconds, JsonNode formatSchema) throws Exception {
        return generateJson(endpoint, model, prompt, timeoutSeconds, formatSchema, -1);
    }

    private String generateJson(String endpoint, String model, String prompt, int timeoutSeconds, JsonNode formatSchema, int numPredictOverride) throws Exception {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", model);
        body.put("stream", false);
        body.put("prompt", prompt);
        if (formatSchema != null && !formatSchema.isMissingNode() && !formatSchema.isNull()) {
            body.set("format", formatSchema);
        } else {
            body.put("format", "json");
        }
        applyCommonOptions(body, numPredictOverride);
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
            String detail = extractOllamaErrorDetail(resp.body());
            log.warn("Ollama generate fehlgeschlagen: http={} dauerMs={} detail={}", resp.statusCode(), ms, detail);
            throw new IllegalStateException("HTTP " + resp.statusCode() + (detail.isBlank() ? "" : ": " + detail));
        }
        JsonNode root = mapper.readTree(resp.body());
        log.info("Ollama generate ok: dauerMs={} loadMs={} evalMs={} model={}",
                ms,
                root.path("load_duration").asLong(0) / 1_000_000,
                root.path("eval_duration").asLong(0) / 1_000_000,
                model);
        return root.path("response").asText("");
    }

    private void applyCommonOptions(ObjectNode body) { applyCommonOptions(body, -1); }

    private void applyCommonOptions(ObjectNode body, int numPredictOverride) {
        String keepAlive = props.getOllamaKeepAlive();
        if (keepAlive != null && !keepAlive.isBlank()) {
            body.put("keep_alive", keepAlive.trim());
        }
        ObjectNode options = body.putObject("options");
        options.put("temperature", props.getOllamaTemperature());
        int numPredict = numPredictOverride > 0 ? numPredictOverride : props.getOllamaNumPredict();
        if (numPredict > 0) options.put("num_predict", numPredict);
    }

    private int ollamaTimeoutSeconds() {
        return Math.max(10, props.getOllamaTimeoutSeconds());
    }

    private String extractOllamaErrorDetail(String body) {
        if (body == null || body.isBlank()) return "";
        try {
            JsonNode root = mapper.readTree(body);
            String err = text(root, "error", "");
            if (!err.isBlank()) return truncate(err, 240);
        } catch (Exception ignored) {
            // kein JSON-Fehlerkörper
        }
        String compact = body.replaceAll("\\s+", " ").trim();
        return truncate(compact, 120);
    }

    private String safeErr(Exception e) {
        if (e == null) return "Unbekannter Fehler";
        String msg = e.getMessage();
        if (msg == null || msg.isBlank()) return e.getClass().getSimpleName();
        return e.getClass().getSimpleName() + ": " + truncate(msg.replaceAll("\\s+", " ").trim(), 300);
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

    public record ConversionExtraction(java.util.List<java.util.Map<String, String>> rows, java.util.List<java.util.Map<String, String>> rows2,
                                        double confidence, String reason, String error) {
        public boolean ok() { return error == null; }
        public static ConversionExtraction fail(String err) { return new ConversionExtraction(java.util.List.of(), java.util.List.of(), 0.0, "", err); }
    }

    public ConversionExtraction extractBookingsFromDocument(String pdfText, String fileName, String bank, String type, String iban, String accountHolder, String statementDate) {
        return extractBookingsFromDocument(pdfText, fileName, bank, type, iban, accountHolder, statementDate, "");
    }

    public ConversionExtraction extractBookingsFromDocument(String pdfText, String fileName, String bank, String type, String iban, String accountHolder, String statementDate, String conversionHints) {
        String endpoint = props.getOllamaEndpoint();
        String model = props.getOllamaModel();
        if (endpoint == null || endpoint.isBlank()) return ConversionExtraction.fail("Ollama nicht konfiguriert (lokaler Endpoint fehlt)");
        if (model == null || model.isBlank()) return ConversionExtraction.fail("Kein Ollama-Modell konfiguriert");
        if (!isLocalEndpoint(endpoint)) return ConversionExtraction.fail(blockedEndpointMessage(endpoint));
        try {
            String relevant = extractRelevantText(pdfText, 12000);
            String prompt = "Extrahiere Buchungen aus einem lokalen Kontoauszug. "
                    + "Antworte NUR als JSON passend zum Schema. "
                    + "Schema-Felder je Buchung (Strings, leer wenn unbekannt): "
                    + "buchungsdatum (YYYY-MM-DD), wertstellungsdatum (YYYY-MM-DD), buchungsart, beschreibung, gegenkonto_iban, gegenkonto_name, betrag (dezimal mit Punkt), betrag_richtung (Soll/Haben oder leer), saldo_nach_buchung (dezimal mit Punkt oder leer), waehrung (z.B. EUR), referenz, raw (Originalzeile kurz). "
                    + "Keine Summenzeilen/Metadaten als Buchung. Keine erfundenen Werte. "
                    + "Wenn keine Buchungen erkennbar sind: buchungen=[] und begruendung setzen. "
                    + "Kontext: bank=" + safe(bank) + ", kontotyp=" + safe(type) + ", iban=" + safe(iban) + ", kontoinhaber=" + safe(accountHolder)
                    + ", auszugserstellungsdatum=" + safe(statementDate) + ", dateiname=" + safe(fileName)
                    + (conversionHints == null || conversionHints.isBlank() ? "" : "\nBekannte Strukturmarker: " + safe(conversionHints))
                    + "\nDokumenttext (relevante Auszüge):\n" + relevant;
            String responseText = generateJson(endpoint, model, prompt, ollamaTimeoutSeconds(), bookingSchema(), props.getOllamaNumPredictExtraction());
            JsonNode json = mapper.readTree(responseText);
            java.util.List<java.util.Map<String, String>> rows = parseRowArray(json.path("buchungen"));
            if (rows.isEmpty()) rows = parseRowArray(json.path("buchung"));
            if (rows.isEmpty()) rows = parseRowArray(json.path("rows"));
            if (rows.isEmpty()) rows = parseRowArray(json.path("transactions"));
            double conf = json.path("konfidenz").isNumber() ? Math.max(0.0, Math.min(1.0, json.path("konfidenz").asDouble())) : 0.0;
            String reason = text(json, "begruendung", "");
            if (rows.isEmpty()) {
                // Repair-Pass einmal versuchen
                try {
                    String repaired = repairJson(endpoint, model, responseText, "leere buchungen / evtl. Schemafehler", bookingSchema(), ollamaTimeoutSeconds());
                    JsonNode json2 = mapper.readTree(repaired);
                    rows = parseRowArray(json2.path("buchungen"));
                    if (rows.isEmpty()) rows = parseRowArray(json2.path("rows"));
                    conf = json2.path("konfidenz").isNumber() ? Math.max(0.0, Math.min(1.0, json2.path("konfidenz").asDouble())) : conf;
                    String reason2 = text(json2, "begruendung", "");
                    if (!reason2.isBlank()) reason = reason2;
                    responseText = repaired;
                } catch (Exception ignored) {}
            }
            if (rows.isEmpty()) return new ConversionExtraction(rows, java.util.List.of(), conf, reason, "Ollama-Konvertierung lieferte keine Buchungen" + (reason.isBlank() ? "" : " (" + reason + ")"));
            for (java.util.Map<String, String> r : rows) normalizeConversionRowDates(r);
            rows = validateAndCleanBookingRows(rows, pdfText);
            if (rows.isEmpty()) return new ConversionExtraction(rows, java.util.List.of(), conf, reason, "Ollama-Konvertierung lieferte keine validen Buchungen" + (reason.isBlank() ? "" : " (" + reason + ")"));
            return new ConversionExtraction(rows, java.util.List.of(), conf, reason, null);
        } catch (Exception e) {
            return ConversionExtraction.fail("Ollama-Konvertierung fehlgeschlagen: " + safeErr(e));
        }
    }

    public ConversionExtraction extractDepotFromDocument(String pdfText, String fileName, String bank, String type, String iban, String accountHolder, String statementDate) {
        return extractDepotFromDocument(pdfText, fileName, bank, type, iban, accountHolder, statementDate, "");
    }

    public ConversionExtraction extractDepotFromDocument(String pdfText, String fileName, String bank, String type, String iban, String accountHolder, String statementDate, String conversionHints) {
        String endpoint = props.getOllamaEndpoint();
        String model = props.getOllamaModel();
        if (endpoint == null || endpoint.isBlank()) return ConversionExtraction.fail("Ollama nicht konfiguriert (lokaler Endpoint fehlt)");
        if (model == null || model.isBlank()) return ConversionExtraction.fail("Kein Ollama-Modell konfiguriert");
        if (!isLocalEndpoint(endpoint)) return ConversionExtraction.fail(blockedEndpointMessage(endpoint));
        try {
            String relevant = extractRelevantText(pdfText, 14000);
            String prompt = "Extrahiere Depotdaten aus einem lokalen Depot-/Kontoauszug. "
                    + "Antworte NUR als JSON passend zum Schema. "
                    + "bestaende: valuta_datum (YYYY-MM-DD), isin, wertpapiername, stueckzahl (dezimal Punkt), kurs (dezimal Punkt), kursdatum (YYYY-MM-DD), marktwert (dezimal Punkt), waehrung, raw. "
                    + "umsaetze: valuta_datum (YYYY-MM-DD), umsatzart, isin, wertpapiername, stueckzahl, kurs, umsatzbetrag (dezimal Punkt), gebuehren, steuern, waehrung, referenz, raw. "
                    + "Keine Summenzeilen. Keine erfundenen Werte. Leere Arrays wenn nicht vorhanden. "
                    + "Kontext: bank=" + safe(bank) + ", kontotyp=" + safe(type) + ", iban=" + safe(iban) + ", kontoinhaber=" + safe(accountHolder)
                    + ", auszugserstellungsdatum=" + safe(statementDate) + ", dateiname=" + safe(fileName)
                    + (conversionHints == null || conversionHints.isBlank() ? "" : "\nBekannte Strukturmarker: " + safe(conversionHints))
                    + "\nDokumenttext (relevante Auszüge):\n" + relevant;
            String responseText = generateJson(endpoint, model, prompt, ollamaTimeoutSeconds(), depotSchema(), props.getOllamaNumPredictExtraction());
            JsonNode json = mapper.readTree(responseText);
            java.util.List<java.util.Map<String, String>> best = parseRowArray(json.path("bestaende"));
            if (best.isEmpty()) best = parseRowArray(json.path("bestand"));
            if (best.isEmpty()) best = parseRowArray(json.path("positions"));
            java.util.List<java.util.Map<String, String>> ums = parseRowArray(json.path("umsaetze"));
            if (ums.isEmpty()) ums = parseRowArray(json.path("umsatz"));
            if (ums.isEmpty()) ums = parseRowArray(json.path("transactions"));
            double conf = json.path("konfidenz").isNumber() ? Math.max(0.0, Math.min(1.0, json.path("konfidenz").asDouble())) : 0.0;
            String reason = text(json, "begruendung", "");
            if (best.isEmpty() && ums.isEmpty()) {
                try {
                    String repaired = repairJson(endpoint, model, responseText, "leere depotdaten / evtl. Schemafehler", depotSchema(), ollamaTimeoutSeconds());
                    JsonNode json2 = mapper.readTree(repaired);
                    best = parseRowArray(json2.path("bestaende"));
                    if (best.isEmpty()) best = parseRowArray(json2.path("positions"));
                    ums = parseRowArray(json2.path("umsaetze"));
                    if (ums.isEmpty()) ums = parseRowArray(json2.path("transactions"));
                    conf = json2.path("konfidenz").isNumber() ? Math.max(0.0, Math.min(1.0, json2.path("konfidenz").asDouble())) : conf;
                    String reason2 = text(json2, "begruendung", "");
                    if (!reason2.isBlank()) reason = reason2;
                } catch (Exception ignored) {}
            }
            for (java.util.Map<String, String> r : best) normalizeConversionRowDates(r);
            for (java.util.Map<String, String> r : ums) normalizeConversionRowDates(r);
            best = validateAndCleanDepotRows(best, true, pdfText);
            ums = validateAndCleanDepotRows(ums, false, pdfText);
            if (best.isEmpty() && ums.isEmpty()) return new ConversionExtraction(best, ums, conf, reason, "Ollama-Konvertierung lieferte keine Depotdaten" + (reason.isBlank() ? "" : " (" + reason + ")"));
            return new ConversionExtraction(best, ums, conf, reason, null);
        } catch (Exception e) {
            return ConversionExtraction.fail("Ollama-Konvertierung fehlgeschlagen: " + safeErr(e));
        }
    }

    private String extractRelevantText(String pdfText, int maxChars) {
        if (pdfText == null) return "";
        String[] lines = pdfText.split("\\R");
        java.util.List<Integer> keep = new java.util.ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].toLowerCase(Locale.ROOT);
            boolean interesting = l.contains("buchung") || l.contains("umsatz") || l.contains("bestand") || l.contains("valuta")
                    || l.contains("betrag") || l.contains("saldo") || l.contains("iban") || l.contains("konto")
                    || l.contains("isin") || l.contains("stueck") || l.contains("stück") || l.contains("kurs")
                    || l.contains("divid") || l.contains("kauf") || l.contains("verkauf") || l.contains("zins")
                    || l.contains("depot") || l.contains("wertpapier") || l.contains("datum") || l.contains("verwendungszweck")
                    || l.matches(".*\\d{2}\\.\\d{2}\\.\\d{4}.*") || l.matches(".*\\d{4}-\\d{2}-\\d{2}.*")
                    || l.contains("---");
            if (interesting) {
                int from = Math.max(0, i - 2);
                int to = Math.min(lines.length - 1, i + 2);
                for (int j = from; j <= to; j++) keepAdd(keep, j);
            }
        }
        // always include head
        for (int i = 0; i < Math.min(lines.length, 40); i++) keepAdd(keep, i);
        if (keep.isEmpty()) return truncate(pdfText, maxChars);
        StringBuilder sb = new StringBuilder();
        int last = -2;
        for (int idx : keep) {
            if (idx != last + 1 && sb.length() > 0) sb.append("\n...\n");
            String line = lines[idx].trim();
            if (!line.isEmpty()) {
                if (sb.length() + line.length() + 2 > maxChars) break;
                sb.append(line).append("\n");
            }
            last = idx;
        }
        String out = sb.toString().trim();
        return out.isBlank() ? truncate(pdfText, maxChars) : out;
    }

    private void keepAdd(java.util.List<Integer> keep, int idx) {
        if (keep.isEmpty() || keep.get(keep.size() - 1) != idx) {
            if (keep.isEmpty() || keep.get(keep.size() - 1) < idx) keep.add(idx);
        }
    }

    private JsonNode bookingSchema() {
        ObjectNode schema = mapper.createObjectNode();
        schema.put("type", "object");
        ObjectNode propsNode = schema.putObject("properties");
        ObjectNode buchungen = propsNode.putObject("buchungen");
        buchungen.put("type", "array");
        ObjectNode items = buchungen.putObject("items");
        items.put("type", "object");
        ObjectNode ip = items.putObject("properties");
        for (String k : java.util.List.of("buchungsdatum","wertstellungsdatum","buchungsart","beschreibung","gegenkonto_iban","gegenkonto_name","betrag","betrag_richtung","saldo_nach_buchung","waehrung","referenz","raw")) {
            ip.putObject(k).put("type", "string");
        }
        propsNode.putObject("konfidenz").put("type", "number");
        propsNode.putObject("begruendung").put("type", "string");
        return schema;
    }

    private JsonNode depotSchema() {
        ObjectNode schema = mapper.createObjectNode();
        schema.put("type", "object");
        ObjectNode propsNode = schema.putObject("properties");
        for (String arrName : java.util.List.of("bestaende","umsaetze")) {
            ObjectNode arr = propsNode.putObject(arrName);
            arr.put("type", "array");
            ObjectNode items = arr.putObject("items");
            items.put("type", "object");
            ObjectNode ip = items.putObject("properties");
            java.util.List<String> keys = arrName.equals("bestaende")
                    ? java.util.List.of("valuta_datum","isin","wertpapiername","stueckzahl","kurs","kursdatum","marktwert","waehrung","raw")
                    : java.util.List.of("valuta_datum","umsatzart","isin","wertpapiername","stueckzahl","kurs","umsatzbetrag","gebuehren","steuern","waehrung","referenz","raw");
            for (String k : keys) ip.putObject(k).put("type", "string");
        }
        propsNode.putObject("konfidenz").put("type", "number");
        propsNode.putObject("begruendung").put("type", "string");
        return schema;
    }

    private String repairJson(String endpoint, String model, String badResponse, String error, JsonNode schema, int timeoutSeconds) throws Exception {
        String prompt = "Korrigiere die folgende JSON-Antwort. Antworte NUR als valides JSON passend zum Schema. "
                + "Fehler: " + safe(error) + "\nVorherige Antwort:\n" + truncate(badResponse, 6000);
        return generateJson(endpoint, model, prompt, Math.min(timeoutSeconds, 60), schema, props.getOllamaNumPredictExtraction());
    }

    private java.util.List<java.util.Map<String, String>> validateAndCleanBookingRows(java.util.List<java.util.Map<String, String>> rows, String sourceText) {
        java.util.List<java.util.Map<String, String>> out = new java.util.ArrayList<>();
        String hay = normalizeForEvidence(sourceText);
        for (java.util.Map<String, String> r : rows) {
            String desc = safe(r.get("beschreibung"));
            String raw = safe(r.get("raw"));
            String amount = safe(r.get("betrag"));
            String date = safe(r.get("buchungsdatum"));
            String valuta = safe(r.get("wertstellungsdatum"));
            boolean hasContent = !desc.isBlank() || !raw.isBlank() || !amount.isBlank();
            String combined = (desc + " " + raw).toLowerCase(Locale.ROOT);
            boolean looksLikeSummary = combined.matches(".*(summe|saldo vortrag|neuer saldo|kontostand|gesamt|übertrag|uebertrag).*") && amount.isBlank();
            if (!hasContent || looksLikeSummary) continue;
            if (date.isBlank() && !valuta.isBlank()) r.put("buchungsdatum", valuta);
            // Evidenzprüfung (locker): Datum/Betrag/Teil des Textes muss im Quelltext vorkommen
            boolean evidence = hay.isEmpty();
            if (!hay.isEmpty()) {
                if (!date.isBlank() && hay.contains(date)) evidence = true;
                String amtToken = amount.replace(",", ".").replace(" ", "");
                if (!amtToken.isBlank() && hay.contains(amtToken)) evidence = true;
                evidence = evidence || hasEvidenceToken(hay, desc) || hasEvidenceToken(hay, raw);
            }
            if (evidence) {
                r.put("evidence_ok", "true");
                out.add(r);
            }
        }
        return out;
    }

    private java.util.List<java.util.Map<String, String>> validateAndCleanDepotRows(java.util.List<java.util.Map<String, String>> rows, boolean isPosition, String sourceText) {
        java.util.List<java.util.Map<String, String>> out = new java.util.ArrayList<>();
        String hay = normalizeForEvidence(sourceText);
        for (java.util.Map<String, String> r : rows) {
            String isin = safe(r.get("isin")).replace(" ", "").toUpperCase(Locale.ROOT);
            String name = safe(r.get("wertpapiername"));
            String raw = safe(r.get("raw"));
            String qty = safe(r.get("stueckzahl"));
            String amount = safe(r.get("marktwert"));
            if (amount.isBlank()) amount = safe(r.get("umsatzbetrag"));
            boolean hasContent = !isin.isBlank() || !name.isBlank() || !raw.isBlank() || !qty.isBlank() || !amount.isBlank();
            String all = (isin + " " + name + " " + raw).toLowerCase(Locale.ROOT);
            boolean looksLikeSummary = all.matches(".*(summe|gesamt|depotwert gesamt|kontoauszug).*") && isin.isBlank();
            if (!hasContent || looksLikeSummary) continue;
            if (!isin.isBlank()) r.put("isin", isin);
            boolean evidence = hay.isEmpty();
            if (!hay.isEmpty()) {
                if (!isin.isBlank() && hay.contains(isin.toLowerCase(Locale.ROOT))) evidence = true;
                evidence = evidence || hasEvidenceToken(hay, name) || hasEvidenceToken(hay, raw);
                String amtToken = amount.replace(",", ".").replace(" ", "");
                if (!amtToken.isBlank() && hay.contains(amtToken)) evidence = true;
            }
            if (evidence) {
                r.put("evidence_ok", "true");
                out.add(r);
            }
        }
        return out;
    }

    private boolean hasEvidenceToken(String hay, String value) {
        if (value == null) return false;
        String v = value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N} ]+", " ").replaceAll("\\s+", " ").trim();
        if (v.length() < 5) return false;
        String[] parts = v.split(" ");
        int hits = 0;
        for (String p : parts) {
            if (p.length() >= 4 && hay.contains(p)) hits++;
            if (hits >= 2) return true;
        }
        // also accept one long token
        for (String p : parts) if (p.length() >= 8 && hay.contains(p)) return true;
        return false;
    }

    private String normalizeForEvidence(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replace("\u00a0", " ").replaceAll("\\s+", " ").trim();
    }

    private java.util.List<java.util.Map<String, String>> parseRowArray(JsonNode node) {
        java.util.List<java.util.Map<String, String>> out = new java.util.ArrayList<>();
        if (node == null || !node.isArray()) return out;
        for (JsonNode item : node) {
            if (!item.isObject()) continue;
            java.util.Map<String, String> row = new java.util.LinkedHashMap<>();
            item.fields().forEachRemaining(e -> row.put(e.getKey(), e.getValue() == null || e.getValue().isNull() ? "" : e.getValue().asText("").trim()));
            // skip completely empty rows
            boolean any = row.values().stream().anyMatch(v -> v != null && !v.isBlank());
            if (any) out.add(row);
        }
        return out;
    }

    private void normalizeConversionRowDates(java.util.Map<String, String> row) {
        for (String key : java.util.List.of("buchungsdatum", "wertstellungsdatum", "valuta_datum", "kursdatum")) {
            if (row.containsKey(key)) row.put(key, normalizeIsoDate(row.get(key)));
        }
    }

    public record OllamaStatus(boolean reachable, String endpoint, String model, String message) {}
}
