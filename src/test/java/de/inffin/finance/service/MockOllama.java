package de.inffin.finance.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/** Lokaler Mock-Ollama-Endpunkt für Tests (synthetisch, kein Netzwerk nach außen). */
public final class MockOllama implements AutoCloseable {
    private final HttpServer server;
    private final String endpoint;
    private final ObjectMapper mapper = new ObjectMapper();
    private volatile boolean failExtraction = false;
    private volatile boolean failValidation = false;
    private final AtomicInteger bookingExtractions = new AtomicInteger();
    private final AtomicInteger depotExtractions = new AtomicInteger();

    public void setFailExtraction(boolean v) { this.failExtraction = v; }
    public void setFailValidation(boolean v) { this.failValidation = v; }
    public int bookingExtractions() { return bookingExtractions.get(); }
    public int depotExtractions() { return depotExtractions.get(); }

    public MockOllama() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/api/tags", ex -> respondJson(ex, 200, "{\"models\":[{\"name\":\"mock\"}]}"));
        server.createContext("/api/generate", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String prompt = extractPrompt(body);
            String json = responseForPrompt(prompt);
            ObjectNode envelope = mapper.createObjectNode();
            envelope.put("response", json);
            respondJson(ex, 200, mapper.writeValueAsString(envelope));
        });
        server.createContext("/api/chat", ex -> {
            respondJson(ex, 200, "{\"message\":{\"content\":\"Mock-Antwort\"}}");
        });
        server.start();
    }

    public String endpoint() { return endpoint; }

    private String extractPrompt(String body) {
        try {
            return mapper.readTree(body).path("prompt").asText("");
        } catch (Exception e) {
            return body;
        }
    }

    private String responseForPrompt(String prompt) {
        if (prompt.startsWith("Extrahiere Buchungen aus einem lokalen Kontoauszug.")) {
            bookingExtractions.incrementAndGet();
        } else if (prompt.startsWith("Extrahiere Depotdaten aus einem lokalen Depot-/Kontoauszug.")) {
            depotExtractions.incrementAndGet();
        }
        if (prompt.contains("Prüfe, ob die extrahierten Kontoauszug-Metadaten")) {
            boolean valid = !failValidation && !prompt.contains("auszugserstellungsdatum=1990-01-01");
            String correctedDate = "";
            boolean dateOk = valid;
            return "{\"valid\":" + valid + ",\"konfidenz\":0.95,\"begruendung\":\"" + (valid ? "Metadaten stimmen mit Dokument überein." : "Validierung fehlgeschlagen.") + "\","
                    + "\"datum_korrekt\":" + dateOk + ",\"iban_korrekt\":true,\"bank_korrekt\":true,\"kontotyp_korrekt\":true,\"kontoinhaber_korrekt\":true,"
                    + "\"korrigiertes_auszugserstellungsdatum\":\"" + correctedDate + "\"}";
        }
        if (prompt.contains("Du extrahierst Metadaten aus einem lokalen Kontoauszug-PDF-Text")) {
            if (failExtraction) {
                return "{\"bank\":\"\",\"kontotyp\":\"\",\"iban\":\"\",\"kontoinhaber\":\"\",\"auszugserstellungsdatum\":\"\",\"konfidenz\":0.1,\"begruendung\":\"unsicher\"}";
            }
            String type = extractLabel(prompt, "Kontotyp", "Kontoart", "Typ");
            if (type.isBlank()) type = prompt.contains("Tagesgeld") ? "Tagesgeld" : (prompt.contains("Festgeld") ? "Festgeld" : (prompt.contains("Depot") ? "Depot" : "Giro"));
            String bank = extractLabel(prompt, "Bank", "Institut");
            if (bank.isBlank()) bank = prompt.contains("Demo Sparbank") ? "Demo Sparbank" : "Demo Bank";
            String iban = extractLabel(prompt, "IBAN");
            if (iban.isBlank()) iban = extractIban(prompt);
            if (iban.isBlank()) iban = "DE00111122223333444455";
            String holder = extractLabel(prompt, "Kontoinhaber", "Inhaber", "Name");
            if (holder.isBlank()) holder = "Max Mustermann";
            String date = extractLabel(prompt, "Erstellt am", "Erstellungsdatum", "Kontoauszug vom", "Datum");
            if (date.isBlank()) date = extractDate(prompt);
            if (date.isBlank()) date = "2026-03-31";
            return "{\"bank\":\"" + escape(bank) + "\",\"kontotyp\":\"" + escape(type) + "\",\"iban\":\"" + escape(normalizeIban(iban)) + "\",\"kontoinhaber\":\"" + escape(holder) + "\","
                    + "\"auszugserstellungsdatum\":\"" + escape(normalizeDate(date)) + "\",\"konfidenz\":0.92,\"begruendung\":\"Aus Dokumenttext extrahiert.\"}";
        }
        // Klassifikation (bestehender Pfad)
        if (prompt.contains("Klassifiziere diese Bankbuchung")) {
            return "{\"kategorie_haupt\":\"Sonstiges\",\"kategorie_unter\":\"\",\"buchungstyp\":\"Sonstiges\",\"gegenpartei_normalisiert\":\"\",\"konfidenz\":0.4,\"begruendung\":\"Mock\"}";
        }
        return "{\"ok\":true}";
    }

    private String extractIban(String text) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\b(DE\\d{2}[A-Z0-9 ]{10,30})\\b").matcher(text.replace(" ", ""));
        if (m.find()) return m.group(1);
        m = java.util.regex.Pattern.compile("\\b(DE\\d{2}[0-9 ]{10,30})\\b").matcher(text);
        if (m.find()) return m.group(1).replace(" ", "");
        return "";
    }

    private String extractDate(String text) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(20\\d{2}-\\d{2}-\\d{2})").matcher(text);
        String found = "";
        while (m.find()) found = m.group(1);
        return found;
    }

    private String extractLabel(String text, String... labels) {
        if (text == null) return "";
        for (String line : text.split("\\R")) {
            String t = line.trim();
            for (String label : labels) {
                String lower = t.toLowerCase();
                String needle = label.toLowerCase() + ":";
                if (lower.startsWith(needle)) return t.substring(t.indexOf(':') + 1).trim();
            }
        }
        return "";
    }

    private String normalizeIban(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toUpperCase().trim();
    }

    private String normalizeDate(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.matches("\\d{4}-\\d{2}-\\d{2}")) return t;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{2})\\.(\\d{2})\\.(\\d{4})").matcher(t);
        if (m.find()) return m.group(3) + "-" + m.group(2) + "-" + m.group(1);
        return t;
    }

    private String escape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private void respondJson(com.sun.net.httpserver.HttpExchange ex, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
        ex.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
