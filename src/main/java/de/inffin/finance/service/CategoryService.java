package de.inffin.finance.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import de.inffin.finance.util.FileUtil;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * REQ-CAT-001/002/003/007, REQ-ACC-005: lokal versionierte Start-Taxonomie,
 * kontrollierte Erweiterung und konsistente Konsolidierung aller Interpretationen.
 */
@Service
public class CategoryService {
    public static final List<String> BASELINE_CATEGORIES = List.of(
            "Einkommen", "Wohnen", "Versorger", "Lebensmittel", "Mobilität", "Gesundheit",
            "Versicherungen", "Freizeit", "Shopping", "Abos/Kommunikation", "Steuern",
            "Kapitalerträge", "Gebühren", "Umbuchung", "Sonstiges");
    private static final int SCHEMA_VERSION = 1;
    private static final Pattern VALID_NAME = Pattern.compile("[\\p{L}\\p{N}/&+ -]{1,60}");
    private final WorkspaceService workspace;
    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory());

    public CategoryService(WorkspaceService workspace) {
        this.workspace = workspace;
    }

    public record CategoryEntry(String name, String source, String reason, String createdAt) {}
    public record Consolidation(String from, String to, String date) {}
    public record CategoryConfig(int schemaVersion, List<CategoryEntry> categories, List<Consolidation> consolidations) {}

    public synchronized CategoryConfig load() {
        Path file = workspace.categoriesFile();
        if (!Files.exists(file)) {
            CategoryConfig defaults = defaultConfig();
            try {
                writeYaml(toNode(defaults.schemaVersion(), defaults.categories(), defaults.consolidations()));
            } catch (IOException ignored) {
                // lesender Zugriff bleibt auch ohne Schreibrecht moeglich
            }
            return defaults;
        }
        try {
            JsonNode root = yaml.readTree(file.toFile());
            List<CategoryEntry> categories = new ArrayList<>();
            JsonNode list = root.path("categories");
            if (list.isArray()) {
                for (JsonNode n : list) {
                    String name = n.path("name").asText("");
                    if (!name.isBlank()) {
                        categories.add(new CategoryEntry(name, n.path("source").asText("lokal"),
                                n.path("reason").asText(""), n.path("created_at").asText("")));
                    }
                }
            }
            if (categories.isEmpty()) categories = defaultConfig().categories();
            List<Consolidation> consolidations = new ArrayList<>();
            JsonNode cons = root.path("consolidations");
            if (cons.isArray()) {
                for (JsonNode n : cons) {
                    consolidations.add(new Consolidation(n.path("from").asText(""), n.path("to").asText(""), n.path("date").asText("")));
                }
            }
            return new CategoryConfig(root.path("schema_version").asInt(SCHEMA_VERSION), List.copyOf(categories), List.copyOf(consolidations));
        } catch (Exception e) {
            return defaultConfig();
        }
    }

    public List<String> activeNames() {
        return load().categories().stream().map(CategoryEntry::name).toList();
    }

    /** REQ-CAT-002/007: neue Kategorie lokal persistieren (Grund/Beleg gekuerzt, ohne Rohbuchungstext). */
    public synchronized boolean propose(String name, String reason, String source) throws IOException {
        String cleanName = validateName(name);
        if (load().categories().stream().anyMatch(c -> c.name().equals(cleanName))) return false;
        CategoryConfig current = load();
        List<CategoryEntry> entries = new ArrayList<>(current.categories());
        entries.add(new CategoryEntry(cleanName, source == null || source.isBlank() ? "software" : source.trim(),
                sanitizeReason(reason), LocalDate.now().toString()));
        ObjectNode root = toNode(current.schemaVersion(), entries, current.consolidations());
        writeYaml(root);
        return true;
    }

    /** REQ-CAT-003 / REQ-ACC-005: Kategorie zusammenfuehren/umbenennen inkl. Bestandsaktualisierung. */
    public synchronized int consolidate(String from, String to) throws IOException {
        String oldName = validateName(from);
        String newName = validateName(to);
        if (oldName.equals(newName)) throw new IllegalArgumentException("Quell- und Zielkategorie muessen unterschiedlich sein.");
        CategoryConfig current = load();
        if (current.categories().stream().noneMatch(c -> c.name().equals(oldName))) {
            throw new IllegalArgumentException("Quellkategorie nicht vorhanden: " + oldName);
        }
        if (current.categories().stream().noneMatch(c -> c.name().equals(newName))) {
            throw new IllegalArgumentException("Zielkategorie nicht vorhanden: " + newName);
        }
        List<CategoryEntry> entries = current.categories().stream().filter(c -> !c.name().equals(oldName)).toList();
        List<Consolidation> cons = new ArrayList<>(current.consolidations());
        cons.add(new Consolidation(oldName, newName, LocalDate.now().toString()));
        writeYaml(toNode(current.schemaVersion(), entries, cons));

        int changed = updateInterpretedCsvs(oldName, newName);
        changed += updateBookingOverrides(oldName, newName);
        return changed;
    }

    private int updateInterpretedCsvs(String from, String to) throws IOException {
        int changed = 0;
        Path dir = workspace.interpretedDir();
        if (!Files.exists(dir)) return 0;
        try (Stream<Path> s = Files.walk(dir)) {
            List<Path> files = s.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv")).toList();
            for (Path file : files) {
                String content = Files.readString(file);
                String headerLine = content.lines().findFirst().orElse("");
                if (!headerLine.contains("kategorie_haupt")) continue;
                String updated = rewriteCategoryColumn(content, from, to);
                if (!updated.equals(content)) {
                    FileUtil.writeAtomically(file, updated);
                    changed++;
                }
            }
        }
        return changed;
    }

    /** Ersetzt kategorie_haupt (und kategorie_unter bei exaktem Match) zeilenweise, CSV-Struktur bleibt erhalten. */
    String rewriteCategoryColumn(String content, String from, String to) throws IOException {
        CSVFormat inFormat = CSVFormat.DEFAULT.builder().setDelimiter(';').setHeader().get();
        try (StringReader sr = new StringReader(content); CSVParser parser = inFormat.parse(sr)) {
            List<String> header = new ArrayList<>(parser.getHeaderNames());
            int idx = header.indexOf("kategorie_haupt");
            if (idx < 0) return content;
            int unterIdx = header.indexOf("kategorie_unter");
            StringWriter sw = new StringWriter();
            CSVPrinter out = new CSVPrinter(sw, CSVFormat.DEFAULT.builder().setDelimiter(';').setHeader(header.toArray(String[]::new)).build());
            boolean changed = false;
            for (CSVRecord rec : parser) {
                List<String> row = new ArrayList<>();
                for (int i = 0; i < header.size(); i++) row.add(rec.get(i));
                if (from.equals(row.get(idx))) { row.set(idx, to); changed = true; }
                if (unterIdx >= 0 && from.equals(row.get(unterIdx))) { row.set(unterIdx, to); changed = true; }
                out.printRecord(row);
            }
            out.close();
            return changed ? sw.toString() : content;
        }
    }

    private int updateBookingOverrides(String from, String to) throws IOException {
        Path file = workspace.overridesFile();
        if (!Files.exists(file)) return 0;
        ObjectMapper json = new ObjectMapper();
        JsonNode root = json.readTree(file.toFile());
        JsonNode bookings = root.path("bookings");
        if (!bookings.isObject()) return 0;
        int changed = 0;
        for (var it = bookings.fields(); it.hasNext(); ) {
            var e = it.next();
            if (e.getValue().isObject() && from.equals(e.getValue().path("kategorie_haupt").asText(""))) {
                ((ObjectNode) e.getValue()).put("kategorie_haupt", to);
                changed++;
            }
        }
        if (changed > 0) FileUtil.writeAtomically(file, json.writerWithDefaultPrettyPrinter().writeValueAsString(root));
        return changed;
    }

    private CategoryConfig defaultConfig() {
        List<CategoryEntry> entries = BASELINE_CATEGORIES.stream()
                .map(c -> new CategoryEntry(c, "baseline", "", "")).toList();
        return new CategoryConfig(SCHEMA_VERSION, entries, List.of());
    }

    private ObjectNode toNode(int version, List<CategoryEntry> entries, List<Consolidation> cons) {
        ObjectNode root = yaml.createObjectNode();
        root.put("schema_version", version);
        ArrayNode cats = root.putArray("categories");
        for (CategoryEntry c : entries) {
            ObjectNode n = cats.addObject();
            n.put("name", c.name());
            n.put("source", c.source() == null ? "lokal" : c.source());
            if (c.reason() != null && !c.reason().isBlank()) n.put("reason", c.reason());
            if (c.createdAt() != null && !c.createdAt().isBlank()) n.put("created_at", c.createdAt());
        }
        ArrayNode cArr = root.putArray("consolidations");
        for (Consolidation c : cons) {
            ObjectNode n = cArr.addObject();
            n.put("from", c.from());
            n.put("to", c.to());
            n.put("date", c.date());
        }
        return root;
    }

    private void writeYaml(ObjectNode root) throws IOException {
        FileUtil.writeAtomically(workspace.categoriesFile(),
                yaml.writerWithDefaultPrettyPrinter().writeValueAsString(root));
    }

    private String validateName(String name) {
        if (name == null) throw new IllegalArgumentException("Kategoriename fehlt.");
        String clean = name.trim();
        if (!VALID_NAME.matcher(clean).matches()) throw new IllegalArgumentException("Ungueltiger Kategoriename: " + clean);
        return clean;
    }

    private String sanitizeReason(String reason) {
        if (reason == null) return "";
        String s = reason.replaceAll("\\s+", " ").trim().replaceAll("[0-9]{6,}", "[gekuerzt]");
        return s.length() > 160 ? s.substring(0, 160) : s;
    }
}
