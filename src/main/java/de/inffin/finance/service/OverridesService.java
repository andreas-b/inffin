package de.inffin.finance.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.inffin.finance.util.FileUtil;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

@Service
public class OverridesService {
    private final WorkspaceService workspace;
    private final ObjectMapper mapper = new ObjectMapper();

    public OverridesService(WorkspaceService workspace) {
        this.workspace = workspace;
    }

    public synchronized OptionalDouble manualRatePa(String iban) {
        return manualRatePaForDate(iban, LocalDate.now());
    }

    public synchronized OptionalDouble manualRatePaForDate(String iban, LocalDate date) {
        List<RateEntry> entries = rateHistory(iban);
        for (RateEntry e : entries) {
            if ((e.from() == null || !date.isBefore(e.from())) && (e.to() == null || !date.isAfter(e.to()))) {
                return OptionalDouble.of(e.ratePa());
            }
        }
        return OptionalDouble.empty();
    }

    public synchronized List<RateEntry> rateHistory(String iban) {
        List<RateEntry> out = new ArrayList<>();
        try {
            JsonNode root = readRoot();
            String key = normalizeIban(iban);
            JsonNode acc = root.path("accounts").path(key);
            if (acc.isMissingNode()) acc = root.path("accounts").path(iban == null ? "" : iban);
            JsonNode hist = acc.path("zins_historie");
            if (hist.isArray()) {
                for (JsonNode n : hist) {
                    out.add(new RateEntry(parseDate(n.path("gueltig_von").asText(null)), parseDate(n.path("gueltig_bis").asText(null)), n.path("zinssatz_pa").asDouble(), n.path("quelle").asText("manuell")));
                }
            } else if (acc.path("zinssatz_pa").isNumber()) {
                // backward compat
                out.add(new RateEntry(null, null, acc.path("zinssatz_pa").asDouble(), "manuell"));
            }
        } catch (Exception ignored) {}
        out.sort(Comparator.comparing((RateEntry e) -> e.from() == null ? LocalDate.MIN : e.from()).thenComparing(e -> e.to() == null ? LocalDate.MAX : e.to()));
        return out;
    }

    public synchronized void addRateEntry(String iban, LocalDate from, LocalDate to, double ratePa) throws Exception {
        String key = normalizeIban(iban);
        if (key.isBlank()) throw new IllegalArgumentException("IBAN fehlt");
        if (from == null) throw new IllegalArgumentException("gueltig_von fehlt");
        if (to != null && to.isBefore(from)) throw new IllegalArgumentException("gueltig_bis liegt vor gueltig_von");
        ObjectNode root = readRootMutable();
        ObjectNode accounts = root.withObject("/accounts");
        ObjectNode acc = accounts.withObject("/" + key);
        ArrayNode hist = acc.withArray("zins_historie");
        // migrate legacy single value
        if (hist.isEmpty() && acc.path("zinssatz_pa").isNumber()) {
            ObjectNode legacy = mapper.createObjectNode();
            legacy.putNull("gueltig_von");
            legacy.putNull("gueltig_bis");
            legacy.put("zinssatz_pa", acc.path("zinssatz_pa").asDouble());
            legacy.put("quelle", "manuell");
            // keep legacy as open-ended only if no from given; but better ignore to avoid overlap confusion
        }
        // overlap check
        for (JsonNode n : hist) {
            LocalDate ef = parseDate(n.path("gueltig_von").asText(null));
            LocalDate et = parseDate(n.path("gueltig_bis").asText(null));
            if (overlaps(from, to, ef, et)) throw new IllegalArgumentException("Zeitraum überlappt bestehenden Eintrag");
        }
        ObjectNode entry = mapper.createObjectNode();
        entry.put("gueltig_von", from.toString());
        if (to == null) entry.putNull("gueltig_bis"); else entry.put("gueltig_bis", to.toString());
        entry.put("zinssatz_pa", ratePa);
        entry.put("quelle", "manuell");
        hist.add(entry);
        // keep sorted
        sortArray(hist);
        acc.remove("zinssatz_pa"); // migrate to history model
        Files.createDirectories(workspace.baseDir());
        FileUtil.writeAtomically(workspace.overridesFile(), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root));
    }

    public synchronized java.util.Map<String, String> bookingOverride(String datensatzId) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        try {
            JsonNode root = readRoot();
            JsonNode n = root.path("bookings").path(datensatzId);
            if (n.isObject()) {
                n.fieldNames().forEachRemaining(f -> out.put(f, n.path(f).asText("")));
            }
        } catch (Exception ignored) {}
        return out;
    }

    public synchronized void setBookingOverride(String datensatzId, String kategorieHaupt, String gegenpartei) throws Exception {
        if (datensatzId == null || datensatzId.isBlank()) throw new IllegalArgumentException("datensatz_id fehlt");
        ObjectNode root = readRootMutable();
        ObjectNode bookings = root.withObject("/bookings");
        ObjectNode b = bookings.withObject("/" + datensatzId);
        if (kategorieHaupt != null && !kategorieHaupt.isBlank()) b.put("kategorie_haupt", kategorieHaupt.trim());
        else b.remove("kategorie_haupt");
        if (gegenpartei != null && !gegenpartei.isBlank()) b.put("gegenpartei_normalisiert", gegenpartei.trim());
        else b.remove("gegenpartei_normalisiert");
        b.put("quelle", "manuell");
        FileUtil.writeAtomically(workspace.overridesFile(), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root));
    }

    public synchronized void remapBookingOverrides(Map<String, List<String>> idRemapping) throws java.io.IOException {
        if (idRemapping == null || idRemapping.isEmpty()) return;
        try {
            ObjectNode root = readRootMutable();
            JsonNode bookingsNode = root.path("bookings");
            if (!(bookingsNode instanceof ObjectNode bookings)) return;
            boolean changed = false;
            for (var entry : idRemapping.entrySet()) {
                JsonNode oldValue = bookings.get(entry.getKey());
                if (!(oldValue instanceof ObjectNode oldOverride)
                        || entry.getValue() == null || entry.getValue().isEmpty()) continue;
                boolean canRemoveOldId = true;
                for (String newId : entry.getValue()) {
                    if (entry.getKey().equals(newId)) {
                        canRemoveOldId = false;
                        continue;
                    }
                    JsonNode current = bookings.get(newId);
                    if (!(current instanceof ObjectNode currentOverride)) {
                        bookings.set(newId, oldOverride.deepCopy());
                        changed = true;
                        continue;
                    }
                    var fields = oldOverride.fields();
                    while (fields.hasNext()) {
                        var field = fields.next();
                        JsonNode currentField = currentOverride.get(field.getKey());
                        if (currentField == null) {
                            currentOverride.set(field.getKey(), field.getValue().deepCopy());
                            changed = true;
                        } else if (!currentField.equals(field.getValue())) {
                            canRemoveOldId = false;
                        }
                    }
                }
                if (canRemoveOldId) {
                    bookings.remove(entry.getKey());
                    changed = true;
                }
            }
            if (changed) {
                FileUtil.writeAtomically(workspace.overridesFile(),
                        mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root));
            }
        } catch (Exception e) {
            if (e instanceof java.io.IOException io) throw io;
            throw new java.io.IOException("Buchungs-Overrides konnten nicht migriert werden", e);
        }
    }

    public synchronized void deleteRateEntry(String iban, String from, String to, String ratePa) throws Exception {
        String key = normalizeIban(iban);
        ObjectNode root = readRootMutable();
        ObjectNode acc = root.withObject("/accounts").withObject("/" + key);
        ArrayNode hist = acc.withArray("zins_historie");
        ArrayNode newHist = mapper.createArrayNode();
        boolean removed = false;
        for (JsonNode n : hist) {
            boolean same = String.valueOf(n.path("gueltig_von").asText("")).equals(from == null ? "" : from)
                    && String.valueOf(n.path("gueltig_bis").asText("")).equals(to == null ? "" : to)
                    && String.valueOf(n.path("zinssatz_pa").asDouble()).equals(ratePa);
            if (!removed && same) { removed = true; continue; }
            newHist.add(n);
        }
        acc.set("zins_historie", newHist);
        FileUtil.writeAtomically(workspace.overridesFile(), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root));
    }

    public synchronized void setManualRatePa(String iban, Double ratePa) throws Exception {
        // backward compat: set open-ended current rate
        if (ratePa == null) {
            // remove legacy field; keep history untouched
            ObjectNode root = readRootMutable();
            ObjectNode acc = root.withObject("/accounts").withObject("/" + normalizeIban(iban));
            acc.remove("zinssatz_pa");
            FileUtil.writeAtomically(workspace.overridesFile(), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root));
            return;
        }
        addRateEntry(iban, LocalDate.now().withDayOfYear(1), null, ratePa);
    }

    private boolean overlaps(LocalDate aFrom, LocalDate aTo, LocalDate bFrom, LocalDate bTo) {
        LocalDate aF = aFrom == null ? LocalDate.MIN : aFrom;
        LocalDate aT = aTo == null ? LocalDate.MAX : aTo;
        LocalDate bF = bFrom == null ? LocalDate.MIN : bFrom;
        LocalDate bT = bTo == null ? LocalDate.MAX : bTo;
        return !aT.isBefore(bF) && !bT.isBefore(aF);
    }

    private void sortArray(ArrayNode arr) {
        List<JsonNode> list = new ArrayList<>();
        arr.forEach(list::add);
        list.sort(Comparator.comparing(n -> n.path("gueltig_von").asText("0000-01-01")));
        arr.removeAll();
        list.forEach(arr::add);
    }

    private JsonNode readRoot() throws Exception {
        Path p = workspace.overridesFile();
        if (!Files.exists(p)) return mapper.createObjectNode();
        return mapper.readTree(p.toFile());
    }

    private ObjectNode readRootMutable() throws Exception {
        JsonNode root = readRoot();
        if (root instanceof ObjectNode on) return on;
        return mapper.createObjectNode();
    }

    private String normalizeIban(String iban) {
        if (iban == null) return "";
        return iban.replace(" ", "").toUpperCase();
    }

    private LocalDate parseDate(String v) {
        if (v == null || v.isBlank() || "null".equals(v)) return null;
        try { return LocalDate.parse(v); } catch (Exception e) { return null; }
    }

    public record RateEntry(LocalDate from, LocalDate to, double ratePa, String source) {}
}
