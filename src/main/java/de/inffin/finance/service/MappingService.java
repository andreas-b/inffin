package de.inffin.finance.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.inffin.finance.model.AccountType;
import de.inffin.finance.model.DocumentMetadata;
import de.inffin.finance.util.FileUtil;
import de.inffin.finance.util.NameNormalizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class MappingService {
    private static final Logger log = LoggerFactory.getLogger(MappingService.class);
    private static final Pattern IBAN_PATTERN = Pattern.compile("\\b([A-Z]{2}\\d{2}[A-Z0-9 ]{10,34})\\b");
    private static final DateTimeFormatter[] DATE_FORMATS = new DateTimeFormatter[] {
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("dd.MM.yyyy"),
            DateTimeFormatter.ofPattern("dd.MM.yy"),
            DateTimeFormatter.ofPattern("d.M.yyyy")
    };

    private final WorkspaceService workspace;
    private final ObjectMapper mapper = new ObjectMapper();

    public MappingService(WorkspaceService workspace) {
        this.workspace = workspace;
    }

    public synchronized List<ProfileSummary> listProfiles() {
        List<ProfileSummary> out = new ArrayList<>();
        ObjectNode root = readIndex();
        ArrayNode profiles = root.withArray("profiles");
        for (JsonNode p : profiles) {
            out.add(toSummary(p));
        }
        out.sort(Comparator.comparing(ProfileSummary::bank, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(ProfileSummary::type, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(ProfileSummary::version));
        return out;
    }

    public synchronized Optional<ObjectNode> findMatchingProfile(String text, String fileName) {
        ObjectNode root = readIndex();
        ArrayNode profiles = root.withArray("profiles");
        ObjectNode best = null;
        int bestScore = -1;
        String lower = safeLower(text);
        for (JsonNode node : profiles) {
            if (!node.isObject()) continue;
            ObjectNode p = (ObjectNode) node;
            if (!p.path("active").asBoolean(true)) continue;
            int score = matchScore(p, lower, fileName);
            if (score > bestScore) {
                bestScore = score;
                best = p;
            }
        }
        if (bestScore < 2 || best == null) return Optional.empty(); // require minimal evidence
        return Optional.of(best);
    }

    public synchronized ExtractionResult extractWithProfile(ObjectNode profile, String text, String fileName) {
        String profileId = profile.path("id").asText("");
        int version = profile.path("version").asInt(1);
        JsonNode fields = profile.path("fields");
        Map<String, String> recognized = new LinkedHashMap<>();

        String bank = readField(fields, "bank", text);
        if (isBlank(bank)) bank = profile.path("bank").asText(null);
        recognized.put("bank", nvl(bank));

        String typeStr = readField(fields, "type", text);
        AccountType type = AccountType.fromLabel(typeStr);
        if (type == null) type = AccountType.fromLabel(profile.path("type").asText(null));
        recognized.put("type", type != null ? type.label() : nvl(typeStr));

        String iban = readField(fields, "iban", text);
        if (isBlank(iban)) iban = findIban(text);
        if (!isBlank(iban)) iban = iban.replace(" ", "").toUpperCase(Locale.ROOT);
        recognized.put("iban", nvl(iban));

        String holder = readField(fields, "accountHolder", text);
        recognized.put("accountHolder", nvl(holder));

        String dateStr = readField(fields, "statementDate", text);
        LocalDate date = parseDateWithProfile(dateStr, profile);
        // REQ-ST2-007: nur explizites Erstellungs- bzw. Abschlussdatum, kein Raten aus beliebigen Zeilen
        if (date == null) date = parseDateWithProfile(findLabel(text, "Zeitraumende", "Abschlussdatum", "Kontoauszug bis"), profile);
        recognized.put("statementDate", date != null ? date.toString() : nvl(dateStr));

        DocumentMetadata meta = new DocumentMetadata(bank, type, iban, holder, date, fileName, null);
        double confidence = computeConfidence(meta, true);
        String reason = "Profil angewendet: " + profileId + " v" + version;
        logApplication(profileId, version, "APPLIED", metaComplete(meta) ? "OK" : "UNVOLLSTAENDIG");
        return new ExtractionResult(meta, confidence, profileId, version, recognized, reason);
    }

    public synchronized ExtractionResult extractHeuristic(String text, String fileName) {
        Map<String, String> recognized = new LinkedHashMap<>();
        String bank = findLabel(text, "Bank", "Institut", "Kreditinstitut");
        String typeStr = findLabel(text, "Kontotyp", "Kontoart", "Typ");
        String iban = findLabel(text, "IBAN");
        String holder = findLabel(text, "Kontoinhaber", "Inhaber", "Name");
        String dateStr = findLabel(text, "Erstellt am", "Erstellungsdatum", "Kontoauszug vom", "Zeitraumende", "Abschlussdatum", "Datum");

        if (iban == null) {
            Matcher m = IBAN_PATTERN.matcher(text == null ? "" : text.replace(" ", ""));
            if (m.find()) iban = m.group(1);
        }
        if (iban == null) {
            Matcher m = IBAN_PATTERN.matcher(text == null ? "" : text);
            if (m.find()) iban = m.group(1).replace(" ", "");
        }

        LocalDate date = parseDate(dateStr);

        AccountType type = AccountType.fromLabel(typeStr);
        if (type == null) type = inferType(text);

        recognized.put("bank", nvl(bank));
        recognized.put("type", type != null ? type.label() : nvl(typeStr));
        recognized.put("iban", nvl(iban == null ? "" : iban.replace(" ", "")));
        recognized.put("accountHolder", nvl(holder));
        recognized.put("statementDate", date != null ? date.toString() : nvl(dateStr));

        DocumentMetadata meta = new DocumentMetadata(bank, type, iban == null ? null : iban.replace(" ", ""), holder, date, fileName, null);
        double confidence = computeConfidence(meta, false);
        String reason = "Heuristik (kein passendes Profil)";
        return new ExtractionResult(meta, confidence, null, null, recognized, reason);
    }

    public synchronized ExtractionResult extract(String text, String fileName) {
        Optional<ObjectNode> profile = findMatchingProfile(text, fileName);
        if (profile.isPresent()) {
            ObjectNode full = loadFullProfile(profile.get());
            return extractWithProfile(full, text, fileName);
        }
        return extractHeuristic(text, fileName);
    }

    private ObjectNode loadFullProfile(ObjectNode indexEntry) {
        String path = indexEntry.path("path").asText(null);
        if (path != null && !path.isBlank()) {
            Path pf = workspace.mappingsDir().resolve(path);
            if (Files.exists(pf)) {
                try {
                    JsonNode node = mapper.readTree(pf.toFile());
                    if (node.isObject()) return (ObjectNode) node;
                } catch (Exception e) {
                    log.warn("Profil-Datei nicht lesbar {}: {}", path, e.toString());
                }
            }
        }
        return indexEntry;
    }

    public synchronized ProfileSummary learnFromConfirmation(String pdfText, String fileName,
                                                             String bank, String type, String iban,
                                                             String accountHolder, LocalDate statementDate) {
        String normBank = safe(bank);
        String normType = safe(type);
        String normIban = iban == null ? "" : iban.replace(" ", "").toUpperCase(Locale.ROOT);
        String normHolder = safe(accountHolder);
        AccountType at = AccountType.fromLabel(normType);
        String typeLabel = at != null ? at.label() : normType;

        ObjectNode root = readIndex();
        ArrayNode profiles = root.withArray("profiles");
        String id = makeId(normBank, typeLabel);
        ObjectNode existing = null;
        for (JsonNode n : profiles) {
            if (n.isObject() && id.equals(n.path("id").asText())) { existing = (ObjectNode) n; break; }
        }

        int version = existing == null ? 1 : existing.path("version").asInt(1) + 1;
        String profileFileName = NameNormalizer.normalizeSegment(normBank) + "_" + NameNormalizer.normalizeSegment(typeLabel) + "_v" + version + ".json";

        ObjectNode profile = mapper.createObjectNode();
        profile.put("id", id);
        profile.put("bank", normBank);
        profile.put("type", typeLabel);
        profile.put("formatVersion", "v" + version);
        profile.put("version", version);
        profile.put("active", existing == null || existing.path("active").asBoolean(true));
        profile.put("last_updated", Instant.now().toString());
        profile.put("path", profileFileName);

        ObjectNode detection = profile.putObject("detection");
        ArrayNode containsAll = detection.putArray("containsAll");
        // detection markers: bank + type label + marker labels present in text
        if (!normBank.isBlank()) containsAll.add(normBank);
        if (!typeLabel.isBlank()) containsAll.add("Kontotyp");
        // add a second anchor from labels we can detect
        String lower = safeLower(pdfText);
        if (lower.contains("iban")) containsAll.add("IBAN");
        if (lower.contains("erstellt")) containsAll.add("Erstellt");
        ArrayNode containsAny = detection.putArray("containsAny");
        if (!normBank.isBlank()) containsAny.add(normBank);
        if (!typeLabel.isBlank()) containsAny.add(typeLabel);

        ObjectNode fields = profile.putObject("fields");
        putFieldMapping(fields, "bank", detectLabelForValue(pdfText, normBank, "Bank", "Institut", "Kreditinstitut"));
        putFieldMapping(fields, "type", detectLabelForValue(pdfText, typeLabel, "Kontotyp", "Kontoart", "Typ"));
        putFieldMapping(fields, "iban", detectLabelForValue(pdfText, normIban, "IBAN"));
        putFieldMapping(fields, "accountHolder", detectLabelForValue(pdfText, normHolder, "Kontoinhaber", "Inhaber", "Name"));
        String dateValue = statementDate != null ? statementDate.toString() : "";
        putFieldMapping(fields, "statementDate", detectLabelForValue(pdfText, dateValue, "Erstellt am", "Erstellungsdatum", "Kontoauszug vom", "Datum"));

        profile.put("dateFormat", "yyyy-MM-dd|dd.MM.yyyy|dd.MM.yy");
        ObjectNode section = profile.putObject("bookingSection");
        section.put("start", "---BUCHUNGEN---");
        section.put("end", "---ENDE---");
        profile.put("notes", "Automatisch gelernt/aktualisiert aus Nutzerbest��tigung.");

        // persist profile file
        try {
            Files.createDirectories(workspace.mappingsDir());
            FileUtil.writeAtomically(workspace.mappingsDir().resolve(profileFileName),
                    mapper.writerWithDefaultPrettyPrinter().writeValueAsString(profile));
        } catch (IOException e) {
            log.warn("Mapping-Profil konnte nicht gespeichert werden: {}", e.toString());
            throw new RuntimeException(e);
        }

        // update index
        if (existing != null) {
            // replace existing entry
            for (int i = 0; i < profiles.size(); i++) {
                JsonNode n = profiles.get(i);
                if (n.isObject() && id.equals(n.path("id").asText())) {
                    profiles.set(i, indexEntryFromProfile(profile));
                    existing = null;
                    break;
                }
            }
        }
        if (existing == null && !indexContains(profiles, id)) {
            profiles.add(indexEntryFromProfile(profile));
        } else if (existing != null) {
            profiles.add(indexEntryFromProfile(profile));
        }
        saveIndex(root);
        logApplication(id, version, "LEARNED", "Profil aus Kl��rung/Bestaetigung gespeichert");
        return toSummary(indexEntryFromProfile(profile));
    }

    public synchronized void setActive(String profileId, boolean active) {
        ObjectNode root = readIndex();
        ArrayNode profiles = root.withArray("profiles");
        boolean changed = false;
        for (JsonNode n : profiles) {
            if (n.isObject() && profileId.equals(n.path("id").asText())) {
                ((ObjectNode) n).put("active", active);
                ((ObjectNode) n).put("last_updated", Instant.now().toString());
                changed = true;
            }
        }
        if (changed) {
            saveIndex(root);
            // also update profile file
            updateProfileFileActive(profileId, active);
            logApplication(profileId, -1, active ? "ACTIVATED" : "DEACTIVATED", "Profilstatus geaendert");
        }
    }

    public synchronized void deleteProfile(String profileId) {
        ObjectNode root = readIndex();
        ArrayNode profiles = root.withArray("profiles");
        ArrayNode kept = mapper.createArrayNode();
        String pathToDelete = null;
        for (JsonNode n : profiles) {
            if (n.isObject() && profileId.equals(n.path("id").asText())) {
                pathToDelete = n.path("path").asText(null);
            } else {
                kept.add(n);
            }
        }
        root.set("profiles", kept);
        saveIndex(root);
        if (pathToDelete != null) {
            try { Files.deleteIfExists(workspace.mappingsDir().resolve(pathToDelete)); } catch (IOException ignored) {}
        }
        logApplication(profileId, -1, "DELETED", "Profil geloescht");
    }

    public synchronized void resetAll() {
        try {
            Files.createDirectories(workspace.mappingsDir());
            ObjectNode root = mapper.createObjectNode();
            root.putArray("profiles");
            saveIndex(root);
            // delete profile json files but keep applications.log
            try (var s = Files.list(workspace.mappingsDir())) {
                for (Path p : s.toList()) {
                    String name = p.getFileName().toString();
                    if (name.endsWith(".json") && !name.equals("index.json")) {
                        Files.deleteIfExists(p);
                    }
                }
            }
            logApplication("-", 0, "RESET_ALL", "Alle Profile zurueckgesetzt");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized String readApplicationLogTail(int maxLines) {
        Path p = workspace.mappingLogFile();
        if (!Files.exists(p)) return "";
        try {
            List<String> all = Files.readAllLines(p);
            int from = Math.max(0, all.size() - maxLines);
            return String.join("\n", all.subList(from, all.size()));
        } catch (IOException e) {
            return "";
        }
    }

    // --- helpers ---

    private ObjectNode indexEntryFromProfile(ObjectNode profile) {
        ObjectNode e = mapper.createObjectNode();
        e.put("id", profile.path("id").asText());
        e.put("bank", profile.path("bank").asText());
        e.put("type", profile.path("type").asText());
        e.put("formatVersion", profile.path("formatVersion").asText());
        e.put("active", profile.path("active").asBoolean(true));
        e.put("path", profile.path("path").asText());
        e.put("version", profile.path("version").asInt(1));
        e.put("last_updated", profile.path("last_updated").asText(""));
        e.set("detection", profile.path("detection").deepCopy());
        return e;
    }

    private boolean indexContains(ArrayNode profiles, String id) {
        for (JsonNode n : profiles) if (n.isObject() && id.equals(n.path("id").asText())) return true;
        return false;
    }

    private ProfileSummary toSummary(JsonNode p) {
        return new ProfileSummary(
                p.path("id").asText(""),
                p.path("bank").asText(""),
                p.path("type").asText(""),
                p.path("formatVersion").asText(""),
                p.path("active").asBoolean(true),
                p.path("path").asText(""),
                p.path("version").asInt(1),
                p.path("last_updated").asText("")
        );
    }

    private int matchScore(ObjectNode p, String lowerText, String fileName) {
        int score = 0;
        JsonNode det = p.path("detection");
        JsonNode all = det.path("containsAll");
        boolean allOk = true;
        int allCount = 0;
        if (all.isArray()) {
            for (JsonNode n : all) {
                String needle = n.asText("").toLowerCase(Locale.ROOT).trim();
                if (needle.isEmpty()) continue;
                allCount++;
                if (lowerText.contains(needle)) score += 2; else allOk = false;
            }
        }
        if (allCount > 0 && !allOk) return 0;
        JsonNode any = det.path("containsAny");
        if (any.isArray()) {
            for (JsonNode n : any) {
                String needle = n.asText("").toLowerCase(Locale.ROOT).trim();
                if (!needle.isEmpty() && lowerText.contains(needle)) score += 1;
            }
        }
        // bonus if bank/type match
        String bank = p.path("bank").asText("").toLowerCase(Locale.ROOT);
        String type = p.path("type").asText("").toLowerCase(Locale.ROOT);
        if (!bank.isEmpty() && lowerText.contains(bank)) score += 1;
        if (!type.isEmpty() && lowerText.contains(type)) score += 1;
        return score;
    }

    private String readField(JsonNode fields, String fieldName, String text) {
        JsonNode f = fields.path(fieldName);
        if (f.isMissingNode() || f.isNull()) return null;
        String label = f.path("label").asText(null);
        if (!isBlank(label)) {
            String val = findLabel(text, label);
            if (!isBlank(val)) return val;
        }
        JsonNode labels = f.path("labels");
        if (labels.isArray()) {
            for (JsonNode l : labels) {
                String val = findLabel(text, l.asText());
                if (!isBlank(val)) return val;
            }
        }
        String regex = f.path("regex").asText(null);
        if (!isBlank(regex)) {
            try {
                Matcher m = Pattern.compile(regex, Pattern.CASE_INSENSITIVE).matcher(text == null ? "" : text);
                if (m.find()) return m.group(m.groupCount() >= 1 ? 1 : 0).trim();
            } catch (Exception ignored) {}
        }
        return null;
    }

    private void putFieldMapping(ObjectNode fields, String fieldName, String label) {
        ObjectNode f = fields.putObject(fieldName);
        if (!isBlank(label)) f.put("label", label);
    }

    private String detectLabelForValue(String text, String value, String... candidates) {
        if (text == null) return candidates.length > 0 ? candidates[0] : null;
        String lower = text.toLowerCase(Locale.ROOT);
        // prefer a label that appears and whose line also contains the value (or just appears)
        for (String c : candidates) {
            String needle = c.toLowerCase(Locale.ROOT);
            for (String line : text.split("\\R")) {
                String ll = line.toLowerCase(Locale.ROOT);
                if (ll.contains(needle + ":") || ll.contains(needle + " :")) {
                    if (isBlank(value) || ll.contains(value.toLowerCase(Locale.ROOT)) || containsDateLike(line, value)) {
                        return c;
                    }
                }
            }
        }
        for (String c : candidates) {
            if (lower.contains(c.toLowerCase(Locale.ROOT) + ":")) return c;
        }
        return candidates.length > 0 ? candidates[0] : null;
    }

    private boolean containsDateLike(String line, String isoDate) {
        if (isBlank(isoDate)) return false;
        try {
            LocalDate d = LocalDate.parse(isoDate);
            String de = d.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"));
            return line.contains(de) || line.contains(isoDate);
        } catch (Exception e) { return false; }
    }

    private double computeConfidence(DocumentMetadata meta, boolean profileUsed) {
        int score = 0;
        int total = 5;
        if (!isBlank(meta.bank())) score++;
        if (meta.type() != null) score++;
        if (!isBlank(meta.iban())) score++;
        if (!isBlank(meta.accountHolder())) score++;
        if (meta.statementDate() != null) score++;
        double base = (double) score / total; // 0..1
        if (profileUsed && score == total) return 0.99;
        if (profileUsed) return Math.min(0.79, 0.50 + base * 0.3);
        // heuristic: complete clear extraction is accepted automatically; incomplete is low confidence
        if (score == total) return 0.85;
        if (score >= 4) return 0.55;
        return Math.max(0.10, base * 0.5);
    }

    public boolean metaComplete(DocumentMetadata meta) {
        return meta != null && !isBlank(meta.bank()) && meta.type() != null && !isBlank(meta.iban())
                && !isBlank(meta.accountHolder()) && meta.statementDate() != null;
    }

    public boolean isLowConfidence(ExtractionResult r) {
        if (r == null) return true;
        if (!metaComplete(r.metadata())) return true;
        return r.confidence() < 0.80;
    }

    private String findLabel(String text, String... labels) {
        if (text == null) return null;
        String[] lines = text.split("\\R");
        for (String line : lines) {
            String trimmed = line.trim();
            for (String label : labels) {
                String lower = trimmed.toLowerCase(Locale.ROOT);
                String needle = label.toLowerCase(Locale.ROOT);
                if (lower.startsWith(needle + ":") || lower.startsWith(needle + " :")) {
                    String value = trimmed.substring(trimmed.indexOf(':') + 1).trim();
                    if (!value.isEmpty()) return value;
                }
            }
        }
        return null;
    }

    private String findIban(String text) {
        if (text == null) return null;
        Matcher m = IBAN_PATTERN.matcher(text.replace(" ", ""));
        if (m.find()) return m.group(1);
        m = IBAN_PATTERN.matcher(text);
        if (m.find()) return m.group(1).replace(" ", "");
        return null;
    }

    private String findAnyDate(String text) {
        if (text == null) return null;
        Pattern p = Pattern.compile("(\\d{4}-\\d{2}-\\d{2}|\\d{2}\\.\\d{2}\\.\\d{4})");
        Matcher m = p.matcher(text);
        if (m.find()) return m.group(1);
        return null;
    }

    private LocalDate parseDate(String value) {
        if (value == null) return null;
        String v = value.trim();
        Matcher m = Pattern.compile("(\\d{4}-\\d{2}-\\d{2}|\\d{2}\\.\\d{2}\\.\\d{4}|\\d{2}\\.\\d{2}\\.\\d{2})").matcher(v);
        if (m.find()) v = m.group(1);
        for (DateTimeFormatter f : DATE_FORMATS) {
            try { return LocalDate.parse(v, f); } catch (DateTimeParseException ignored) {}
        }
        return null;
    }

    private LocalDate parseDateWithProfile(String value, ObjectNode profile) {
        LocalDate d = parseDate(value);
        if (d != null) return d;
        // could use profile.dateFormat; keep simple fallback
        return null;
    }

    private AccountType inferType(String text) {
        if (text == null) return null;
        String l = text.toLowerCase(Locale.ROOT);
        if (l.contains("tagesgeld")) return AccountType.TAGESGELD;
        if (l.contains("festgeld")) return AccountType.FESTGELD;
        if (l.contains("depot")) return AccountType.DEPOT;
        if (l.contains("verrechnungskonto")) return AccountType.VERRECHNUNGSKONTO;
        if (l.contains("giro")) return AccountType.GIRO;
        return null;
    }

    private void updateProfileFileActive(String profileId, boolean active) {
        ObjectNode root = readIndex();
        ArrayNode profiles = root.withArray("profiles");
        for (JsonNode n : profiles) {
            if (n.isObject() && profileId.equals(n.path("id").asText())) {
                String path = n.path("path").asText(null);
                if (path == null) return;
                Path pf = workspace.mappingsDir().resolve(path);
                if (Files.exists(pf)) {
                    try {
                        JsonNode node = mapper.readTree(pf.toFile());
                        if (node.isObject()) {
                            ((ObjectNode) node).put("active", active);
                            ((ObjectNode) node).put("last_updated", Instant.now().toString());
                            FileUtil.writeAtomically(pf, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(node));
                        }
                    } catch (Exception ignored) {}
                }
                return;
            }
        }
    }

    private synchronized void logApplication(String profileId, int version, String action, String result) {
        try {
            Files.createDirectories(workspace.mappingsDir());
            String line = Instant.now() + " action=" + safe(action)
                    + " profile=" + safe(profileId)
                    + " version=" + version
                    + " result=" + safe(result);
            // no raw data, no IBANs, no amounts
            Path p = workspace.mappingLogFile();
            String existing = Files.exists(p) ? Files.readString(p) : "";
            FileUtil.writeAtomically(p, existing + line + System.lineSeparator());
        } catch (Exception e) {
            log.warn("Mapping-Log konnte nicht geschrieben werden: {}", e.toString());
        }
    }

    private ObjectNode readIndex() {
        try {
            Path p = workspace.mappingIndexFile();
            if (!Files.exists(p)) {
                ObjectNode root = mapper.createObjectNode();
                root.putArray("profiles");
                return root;
            }
            JsonNode n = mapper.readTree(p.toFile());
            if (n instanceof ObjectNode on) {
                if (!on.has("profiles") || !on.get("profiles").isArray()) on.putArray("profiles");
                return on;
            }
        } catch (Exception e) {
            log.warn("Mapping-Index nicht lesbar: {}", e.toString());
        }
        ObjectNode root = mapper.createObjectNode();
        root.putArray("profiles");
        return root;
    }

    private void saveIndex(ObjectNode root) {
        try {
            Files.createDirectories(workspace.mappingsDir());
            FileUtil.writeAtomically(workspace.mappingIndexFile(), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root));
        } catch (Exception e) {
            throw new RuntimeException("Mapping-Index konnte nicht gespeichert werden", e);
        }
    }

    private String makeId(String bank, String type) {
        String b = NameNormalizer.normalizeSegment(bank).toLowerCase(Locale.ROOT);
        String t = NameNormalizer.normalizeSegment(type).toLowerCase(Locale.ROOT);
        if (b.isBlank()) b = "unbekannt";
        if (t.isBlank()) t = "typ";
        return b + "-" + t;
    }

    private String safe(String s) { return s == null ? "" : s.trim(); }
    private String nvl(String s) { return s == null ? "" : s; }
    private boolean isBlank(String s) { return s == null || s.isBlank(); }
    private String safeLower(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }

    public record ExtractionResult(DocumentMetadata metadata, double confidence, String profileId, Integer profileVersion,
                                   Map<String, String> recognizedFields, String reason) {}
    public record ProfileSummary(String id, String bank, String type, String formatVersion, boolean active,
                                 String path, int version, String lastUpdated) {}
}
