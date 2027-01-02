package de.inffin.finance.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.inffin.finance.model.AccountType;
import de.inffin.finance.model.DocumentMetadata;
import de.inffin.finance.util.FileUtil;
import de.inffin.finance.util.HashUtil;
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
        int originalProfileCount = profiles.size();
        List<String> obsoletePaths = consolidateCompatibleProfiles(profiles);
        if (profiles.size() != originalProfileCount) {
            saveIndex(root);
            for (String path : obsoletePaths) {
                try { Files.deleteIfExists(workspace.mappingsDir().resolve(path)); }
                catch (IOException e) { log.warn("Zusammengeführtes Mapping konnte nicht entfernt werden: {}", path); }
            }
        }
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
        return learnFromConfirmation(pdfText, fileName, bank, type, iban, accountHolder, statementDate, "update");
    }

    public synchronized ProfileSummary learnFromConfirmation(String pdfText, String fileName,
                                                             String bank, String type, String iban,
                                                             String accountHolder, LocalDate statementDate,
                                                             String learnMode) {
        String normBank = safe(bank);
        String normType = safe(type);
        String normIban = iban == null ? "" : iban.replace(" ", "").toUpperCase(Locale.ROOT);
        String normHolder = safe(accountHolder);
        AccountType at = AccountType.fromLabel(normType);
        String typeLabel = at != null ? at.label() : normType;

        ObjectNode root = readIndex();
        ArrayNode profiles = root.withArray("profiles");
        String baseId = makeId(normBank, typeLabel);
        String layoutSignature = layoutSignature(pdfText);
        String lower = safeLower(pdfText);
        String dateFormat = "yyyy-MM-dd|dd.MM.yyyy|dd.MM.yy";
        ObjectNode learnedBookingSection = mapper.createObjectNode();
        learnedBookingSection.put("start", "---BUCHUNGEN---");
        learnedBookingSection.put("end", "---ENDE---");
        ObjectNode learnedFields = mapper.createObjectNode();
        putFieldMapping(learnedFields, "bank", detectLabelForValue(pdfText, normBank, "Bank", "Institut", "Kreditinstitut"));
        putFieldMapping(learnedFields, "type", detectLabelForValue(pdfText, typeLabel, "Kontotyp", "Kontoart", "Typ"));
        putFieldMapping(learnedFields, "iban", detectLabelForValue(pdfText, normIban, "IBAN"));
        putFieldMapping(learnedFields, "accountHolder", detectLabelForValue(pdfText, normHolder, "Kontoinhaber", "Inhaber", "Name"));
        String dateValue = statementDate != null ? statementDate.toString() : "";
        putFieldMapping(learnedFields, "statementDate", detectLabelForValue(pdfText, dateValue, "Erstellt am", "Erstellungsdatum", "Kontoauszug vom", "Datum"));

        String id = baseId;
        ObjectNode existing = null;
        List<String> duplicateProfilePaths = new ArrayList<>();
        List<String> duplicateProfileIds = new ArrayList<>();
        boolean bankHasProfiles = false;
        for (JsonNode n : profiles) {
            if (!n.isObject() || !normBank.equalsIgnoreCase(n.path("bank").asText(""))) continue;
            bankHasProfiles = true;
            ObjectNode candidate = (ObjectNode) n;
            ObjectNode full = loadFullProfile(candidate);
            if (sameLearnedFormat(full, learnedFields, layoutSignature)) {
                if (existing == null || baseId.equals(candidate.path("id").asText())) {
                    if (existing != null) {
                        duplicateProfilePaths.add(existing.path("path").asText(""));
                        duplicateProfileIds.add(existing.path("id").asText(""));
                        mergeProfileStats(candidate, existing);
                    }
                    existing = candidate;
                    id = candidate.path("id").asText(baseId);
                } else {
                    duplicateProfilePaths.add(candidate.path("path").asText(""));
                    duplicateProfileIds.add(candidate.path("id").asText(""));
                    mergeProfileStats(existing, candidate);
                }
            }
        }
        if (existing == null && bankHasProfiles) {
            if (!indexContains(profiles, baseId)) {
                id = baseId;
            } else {
                int suffix = 2;
                while (indexContains(profiles, baseId + "-var" + suffix)) suffix++;
                id = baseId + "-var" + suffix;
            }
        }

        int version = existing == null ? 1 : existing.path("version").asInt(1) + 1;
        String profileFileName = NameNormalizer.normalizeSegment(id) + "_v" + version + ".json";

        ObjectNode profile = mapper.createObjectNode();
        profile.put("id", id);
        profile.put("bank", normBank);
        profile.put("type", typeLabel);
        profile.put("formatVersion", "v" + version);
        profile.put("version", version);
        profile.put("active", existing == null || existing.path("active").asBoolean(true));
        profile.put("last_updated", Instant.now().toString());
        profile.put("path", profileFileName);
        profile.put("layoutSignature", layoutSignature);

        ObjectNode detection = profile.putObject("detection");
        ArrayNode containsAll = detection.putArray("containsAll");
        // detection markers: bank + type label + marker labels present in text
        if (!normBank.isBlank()) containsAll.add(normBank);
        if (!typeLabel.isBlank()) containsAll.add("Kontotyp");
        if (lower.contains("iban")) containsAll.add("IBAN");
        if (lower.contains("erstellt")) containsAll.add("Erstellt");
        ArrayNode containsAny = detection.putArray("containsAny");
        if (!normBank.isBlank()) containsAny.add(normBank);
        if (!typeLabel.isBlank()) containsAny.add(typeLabel);

        profile.set("fields", learnedFields);

        profile.put("dateFormat", dateFormat);
        profile.set("bookingSection", learnedBookingSection);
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
        for (int i = profiles.size() - 1; i >= 0; i--) {
            JsonNode entry = profiles.get(i);
            if (entry.isObject() && duplicateProfileIds.contains(entry.path("id").asText())) {
                profiles.remove(i);
            }
        }
        if (existing != null) {
            for (int i = 0; i < profiles.size(); i++) {
                JsonNode n = profiles.get(i);
                if (n.isObject() && id.equals(n.path("id").asText())) {
                    if (n.has("stats") && !profile.has("stats")) profile.set("stats", n.get("stats").deepCopy());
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
        for (String duplicatePath : duplicateProfilePaths) {
            if (!duplicatePath.isBlank() && !duplicatePath.equals(profileFileName)
                    && !profilesContainPath(profiles, duplicatePath)) {
                try { Files.deleteIfExists(workspace.mappingsDir().resolve(duplicatePath)); }
                catch (IOException e) { log.warn("Zusammengeführtes Mapping konnte nicht entfernt werden: {}", duplicatePath); }
            }
        }
        logApplication(id, version, "LEARNED", "Profil aus Klaerung/Bestaetigung gespeichert");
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
        if (profile.has("stats") && profile.get("stats").isObject()) e.set("stats", profile.get("stats").deepCopy());
        return e;
    }

    private boolean indexContains(ArrayNode profiles, String id) {
        for (JsonNode n : profiles) if (n.isObject() && id.equals(n.path("id").asText())) return true;
        return false;
    }

    private boolean profilesContainPath(ArrayNode profiles, String path) {
        for (JsonNode profile : profiles) {
            if (profile.path("path").asText("").equals(path)) return true;
        }
        return false;
    }

    private boolean sameLearnedFormat(ObjectNode profile, ObjectNode learnedFields, String signature) {
        String storedSignature = profile.path("layoutSignature").asText("");
        if (!signature.isBlank() || !storedSignature.isBlank()) {
            return !signature.isBlank() && signature.equals(storedSignature)
                    && profile.path("fields").equals(learnedFields);
        }
        return profile.path("fields").equals(learnedFields)
                && "yyyy-MM-dd|dd.MM.yyyy|dd.MM.yy".equals(profile.path("dateFormat").asText(""))
                && profile.path("bookingSection").path("start").asText("---BUCHUNGEN---").equals("---BUCHUNGEN---")
                && profile.path("bookingSection").path("end").asText("---ENDE---").equals("---ENDE---");
    }

    private List<String> consolidateCompatibleProfiles(ArrayNode profiles) {
        List<String> obsoletePaths = new ArrayList<>();
        for (int i = 0; i < profiles.size(); i++) {
            JsonNode firstNode = profiles.get(i);
            if (!firstNode.isObject()) continue;
            ObjectNode first = (ObjectNode) firstNode;
            ObjectNode firstFull = loadFullProfile(first);
            for (int j = profiles.size() - 1; j > i; j--) {
                JsonNode nextNode = profiles.get(j);
                if (!nextNode.isObject()) continue;
                ObjectNode next = (ObjectNode) nextNode;
                if (!first.path("bank").asText("").equalsIgnoreCase(next.path("bank").asText(""))) continue;
                ObjectNode nextFull = loadFullProfile(next);
                if (!samePersistedFormat(firstFull, nextFull)) continue;
                if (!first.path("active").asBoolean(true) && next.path("active").asBoolean(true)) {
                    first.put("active", true);
                    firstFull.put("active", true);
                }
                mergeProfileStats(first, next);
                String duplicatePath = next.path("path").asText("");
                if (!duplicatePath.isBlank() && !duplicatePath.equals(first.path("path").asText(""))) {
                    obsoletePaths.add(duplicatePath);
                }
                profiles.remove(j);
            }
        }
        if (!obsoletePaths.isEmpty()) {
            for (int i = 0; i < profiles.size(); i++) {
                if (!profiles.get(i).isObject()) continue;
                ObjectNode entry = (ObjectNode) profiles.get(i);
                ObjectNode full = loadFullProfile(entry);
                if (!full.path("active").asBoolean(true) && entry.path("active").asBoolean(true)) {
                    updateProfileFileActive(entry.path("id").asText(), true);
                }
            }
        }
        return obsoletePaths;
    }

    private boolean samePersistedFormat(ObjectNode first, ObjectNode second) {
        String firstSignature = first.path("layoutSignature").asText("");
        String secondSignature = second.path("layoutSignature").asText("");
        if (!firstSignature.isBlank() || !secondSignature.isBlank()) {
            return !firstSignature.isBlank() && firstSignature.equals(secondSignature)
                    && first.path("fields").equals(second.path("fields"));
        }
        return first.path("fields").equals(second.path("fields"))
                && first.path("dateFormat").equals(second.path("dateFormat"))
                && first.path("bookingSection").equals(second.path("bookingSection"));
    }

    private String layoutSignature(String text) {
        if (text == null || text.isBlank()) return "";
        List<String> markers = new ArrayList<>();
        List<String> headerTerms = List.of(
                "buchungsdatum", "wertstellungsdatum", "wertstellung", "beschreibung", "gegenkonto",
                "gegenkontoname", "gegenkontoiban", "betrag", "richtung", "saldo", "referenz",
                "valutadatum", "isin", "wertpapiername", "stueckzahl", "stückzahl", "kurs",
                "kursdatum", "marktwert", "umsatzart", "gebuehren", "gebühren", "steuern",
                "waehrung", "währung", "bestand", "umsatz", "buchung"
        );
        for (String line : text.split("\\R")) {
            String normalized = line.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}_-]+", "");
            if (normalized.startsWith("---") && normalized.endsWith("---")) {
                markers.add(normalized);
                continue;
            }
            List<String> found = new ArrayList<>();
            for (String term : headerTerms) {
                if (normalized.contains(term)) found.add(term);
            }
            if (found.size() >= 2) markers.add(String.join(",", found));
        }
        return markers.isEmpty() ? "" : HashUtil.sha256(String.join("|", markers));
    }

    private void mergeProfileStats(ObjectNode target, ObjectNode duplicate) {
        JsonNode targetStats = target.path("stats");
        JsonNode duplicateStats = duplicate.path("stats");
        if (!targetStats.isObject() && !duplicateStats.isObject()) return;
        ObjectNode merged = targetStats.isObject() ? (ObjectNode) targetStats.deepCopy() : mapper.createObjectNode();
        if (duplicateStats.isObject()) {
            duplicateStats.fields().forEachRemaining(field -> {
                JsonNode old = merged.get(field.getKey());
                if (field.getValue().isNumber()) {
                    merged.put(field.getKey(), field.getValue().asInt() + (old != null ? old.asInt() : 0));
                } else if (old == null) {
                    merged.set(field.getKey(), field.getValue().deepCopy());
                }
            });
        }
        target.set("stats", merged);
    }

    private ProfileSummary toSummary(JsonNode p) {
        JsonNode s = p.path("stats");
        return new ProfileSummary(
                p.path("id").asText(""),
                p.path("bank").asText(""),
                p.path("type").asText(""),
                p.path("formatVersion").asText(""),
                p.path("active").asBoolean(true),
                p.path("path").asText(""),
                p.path("version").asInt(1),
                p.path("last_updated").asText(""),
                s.path("applied").asInt(0),
                s.path("success").asInt(0),
                s.path("clarification").asInt(0),
                s.path("fail").asInt(0),
                s.path("lastAction").asText(""),
                s.path("lastResult").asText("")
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
        putFieldMapping(fields, fieldName, label, null);
    }

    private void putFieldMapping(ObjectNode fields, String fieldName, String label, String regex) {
        ObjectNode f = fields.putObject(fieldName);
        if (!isBlank(label)) f.put("label", label);
        if (!isBlank(regex)) f.put("regex", regex.trim());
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

    public synchronized java.util.Optional<String> getProfileJson(String profileId) {
        ObjectNode root = readIndex();
        for (JsonNode n : root.withArray("profiles")) {
            if (n.isObject() && profileId.equals(n.path("id").asText())) {
                ObjectNode full = loadFullProfile((ObjectNode) n);
                try { return java.util.Optional.of(mapper.writerWithDefaultPrettyPrinter().writeValueAsString(full)); }
                catch (Exception e) { return java.util.Optional.empty(); }
            }
        }
        return java.util.Optional.empty();
    }

    public synchronized ProfileSummary saveProfileManual(String originalId, String bank, String type, boolean active,
                                                         String containsAll, String containsAny, String containsNone,
                                                         String bankLabel, String typeLabel, String ibanLabel, String holderLabel, String dateLabel,
                                                         String dateFormat,
                                                         String bankRegex, String typeRegex, String ibanRegex, String holderRegex, String dateRegex) {
        String normBank = safe(bank);
        String normType = safe(type);
        AccountType at = AccountType.fromLabel(normType);
        String typeLabelNorm = at != null ? at.label() : normType;
        String id = isBlank(originalId) ? makeId(normBank, typeLabelNorm) : originalId.trim();
        ObjectNode root = readIndex();
        ArrayNode profiles = root.withArray("profiles");
        ObjectNode existing = null;
        for (JsonNode n : profiles) { if (n.isObject() && id.equals(n.path("id").asText())) { existing = (ObjectNode) n; break; } }
        int version = existing == null ? 1 : existing.path("version").asInt(1) + 1;
        String profileFileName = NameNormalizer.normalizeSegment(normBank) + "_" + NameNormalizer.normalizeSegment(typeLabelNorm) + "_v" + version + ".json";
        ObjectNode profile = mapper.createObjectNode();
        profile.put("id", id);
        profile.put("bank", normBank);
        profile.put("type", typeLabelNorm);
        profile.put("formatVersion", "v" + version);
        profile.put("version", version);
        profile.put("active", active);
        profile.put("last_updated", Instant.now().toString());
        profile.put("path", profileFileName);
        ObjectNode detection = profile.putObject("detection");
        ArrayNode all = detection.putArray("containsAll");
        for (String s : splitCsvList(containsAll)) all.add(s);
        ArrayNode any = detection.putArray("containsAny");
        for (String s : splitCsvList(containsAny)) any.add(s);
        ArrayNode none = detection.putArray("containsNone");
        for (String s : splitCsvList(containsNone)) none.add(s);
        ObjectNode fields = profile.putObject("fields");
        putFieldMapping(fields, "bank", firstNonBlank(bankLabel, "Bank"), bankRegex);
        putFieldMapping(fields, "type", firstNonBlank(typeLabel, "Kontotyp"), typeRegex);
        putFieldMapping(fields, "iban", firstNonBlank(ibanLabel, "IBAN"), ibanRegex);
        putFieldMapping(fields, "accountHolder", firstNonBlank(holderLabel, "Kontoinhaber"), holderRegex);
        putFieldMapping(fields, "statementDate", firstNonBlank(dateLabel, "Erstellt am"), dateRegex);
        profile.put("dateFormat", isBlank(dateFormat) ? "yyyy-MM-dd|dd.MM.yyyy|dd.MM.yy" : dateFormat.trim());
        profile.put("notes", "Manuell gespeichert/aktualisiert über UI.");
        try {
            Files.createDirectories(workspace.mappingsDir());
            FileUtil.writeAtomically(workspace.mappingsDir().resolve(profileFileName), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(profile));
        } catch (IOException e) { throw new RuntimeException(e); }
        boolean replaced = false;
        for (int i = 0; i < profiles.size(); i++) {
            JsonNode n = profiles.get(i);
            if (n.isObject() && id.equals(n.path("id").asText())) {
                if (n.has("stats")) profile.set("stats", n.get("stats").deepCopy());
                profiles.set(i, indexEntryFromProfile(profile));
                replaced = true; break;
            }
        }
        if (!replaced) profiles.add(indexEntryFromProfile(profile));
        saveIndex(root);
        logApplication(id, version, "MANUAL_SAVE", "Profil manuell gespeichert");
        return toSummary(indexEntryFromProfile(profile));
    }

    public synchronized DryRunResult dryRunProfile(String profileId, String pdfRelativePath) {
        try {
            Path pdf = workspace.baseDir().resolve(pdfRelativePath).normalize();
            if (!pdf.startsWith(workspace.baseDir()) || !Files.exists(pdf) || !Files.isRegularFile(pdf)) {
                return new DryRunResult(false, "Datei nicht gefunden: " + pdfRelativePath, "", 0.0, java.util.Map.of(), java.util.List.of());
            }
            String text = new de.inffin.finance.service.PdfTextExtractor().extractText(pdf);
            ObjectNode root = readIndex();
            ObjectNode profileNode = null;
            for (JsonNode n : root.withArray("profiles")) {
                if (n.isObject() && profileId.equals(n.path("id").asText())) { profileNode = loadFullProfile((ObjectNode) n); break; }
            }
            if (profileNode == null) return new DryRunResult(false, "Profil nicht gefunden: " + profileId, "", 0.0, java.util.Map.of(), java.util.List.of());
            ExtractionResult r = extractWithProfile(profileNode, text, pdf.getFileName().toString());
            java.util.List<String> markers = new java.util.ArrayList<>();
            JsonNode all = profileNode.path("detection").path("containsAll");
            String lower = safeLower(text);
            if (all.isArray()) for (JsonNode n : all) { String needle = n.asText(""); if (!needle.isBlank()) markers.add((lower.contains(needle.toLowerCase(Locale.ROOT)) ? "✓ " : "✗ ") + needle); }
            JsonNode none = profileNode.path("detection").path("containsNone");
            if (none.isArray()) for (JsonNode n : none) { String needle = n.asText(""); if (!needle.isBlank()) markers.add((!lower.contains(needle.toLowerCase(Locale.ROOT)) ? "✓ nicht vorhanden: " : "✗ unerwartet vorhanden: ") + needle); }
            return new DryRunResult(metaComplete(r.metadata()), r.reason(), r.profileId(), r.confidence(), r.recognizedFields(), markers);
        } catch (Exception e) {
            return new DryRunResult(false, "Dry-Run fehlgeschlagen: " + e.getClass().getSimpleName() + ": " + (e.getMessage()==null?"":e.getMessage()), profileId, 0.0, java.util.Map.of(), java.util.List.of());
        }
    }

    private java.util.List<String> splitCsvList(String s) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (s == null) return out;
        for (String part : s.split("[\\n,;]")) {
            String t = part.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private String firstNonBlank(String... vals) {
        if (vals == null) return "";
        for (String v : vals) if (v != null && !v.isBlank()) return v.trim();
        return "";
    }

    public synchronized void learnConversionHints(String bank, String type, String pdfText) {
        if (isBlank(bank) || isBlank(type) || isBlank(pdfText)) return;
        String id = makeId(bank, type);
        ObjectNode root = readIndex();
        ArrayNode profiles = root.withArray("profiles");
        for (JsonNode n : profiles) {
            if (!n.isObject() || !id.equals(n.path("id").asText())) continue;
            ObjectNode idx = (ObjectNode) n;
            ObjectNode full = loadFullProfile(idx);
            ObjectNode conv = full.has("conversion") && full.get("conversion").isObject() ? (ObjectNode) full.get("conversion") : full.putObject("conversion");
            ArrayNode any = conv.has("containsAny") && conv.get("containsAny").isArray() ? (ArrayNode) conv.get("containsAny") : conv.putArray("containsAny");
            String lower = safeLower(pdfText);
            for (String marker : java.util.List.of("Buchung", "Umsatz", "Valuta", "Saldo", "IBAN", "Depot", "ISIN", "Bestand", "Stueck", "Kurs")) {
                if (lower.contains(marker.toLowerCase(Locale.ROOT)) && !arrayContains(any, marker)) any.add(marker);
            }
            conv.put("lastLearned", Instant.now().toString());
            try {
                String path = full.path("path").asText(idx.path("path").asText(""));
                if (!path.isBlank()) {
                    FileUtil.writeAtomically(workspace.mappingsDir().resolve(path), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(full));
                }
                idx.set("conversion", conv.deepCopy());
                saveIndex(root);
                logApplication(id, full.path("version").asInt(1), "LEARNED_CONVERSION_HINTS", "Konvertierungsmarker aktualisiert");
            } catch (Exception ignored) {}
            return;
        }
    }

    private boolean arrayContains(ArrayNode arr, String value) {
        for (JsonNode n : arr) if (value.equalsIgnoreCase(n.asText(""))) return true;
        return false;
    }

    public synchronized String getConversionHints(String bank, String type) {
        if (isBlank(bank) || isBlank(type)) return "";
        String id = makeId(bank, type);
        ObjectNode root = readIndex();
        for (JsonNode n : root.withArray("profiles")) {
            if (!n.isObject() || !id.equals(n.path("id").asText())) continue;
            ObjectNode full = loadFullProfile((ObjectNode) n);
            JsonNode conv = full.path("conversion").path("containsAny");
            if (conv.isArray()) {
                java.util.List<String> out = new java.util.ArrayList<>();
                for (JsonNode m : conv) if (!m.asText("").isBlank()) out.add(m.asText(""));
                return String.join(", ", out);
            }
        }
        return "";
    }

    public record DryRunResult(boolean complete, String reason, String profileId, double confidence,
                               java.util.Map<String, String> recognizedFields, java.util.List<String> markerChecks) {}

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
            updateProfileStats(profileId, action, result);
        } catch (Exception e) {
            log.warn("Mapping-Log konnte nicht geschrieben werden: {}", e.toString());
        }
    }

    private void updateProfileStats(String profileId, String action, String result) {
        if (profileId == null || profileId.isBlank() || "-".equals(profileId)) return;
        try {
            ObjectNode root = readIndex();
            ArrayNode profiles = root.withArray("profiles");
            boolean changed = false;
            for (JsonNode n : profiles) {
                if (!n.isObject() || !profileId.equals(n.path("id").asText())) continue;
                ObjectNode p = (ObjectNode) n;
                ObjectNode stats = p.has("stats") && p.get("stats").isObject() ? (ObjectNode) p.get("stats") : p.putObject("stats");
                if ("APPLIED".equals(action)) {
                    stats.put("applied", stats.path("applied").asInt(0) + 1);
                    if ("OK".equalsIgnoreCase(result)) stats.put("success", stats.path("success").asInt(0) + 1);
                    else stats.put("clarification", stats.path("clarification").asInt(0) + 1);
                } else if ("LEARNED".equals(action) || "MANUAL_SAVE".equals(action)) {
                    stats.put("learned", stats.path("learned").asInt(0) + 1);
                } else if ("DELETED".equals(action) || "DEACTIVATED".equals(action) || "ACTIVATED".equals(action)) {
                    // no counters
                } else if ("FAILED".equals(action)) {
                    stats.put("fail", stats.path("fail").asInt(0) + 1);
                }
                stats.put("lastAction", safe(action));
                stats.put("lastResult", safe(result));
                stats.put("lastUsed", Instant.now().toString());
                changed = true;
                break;
            }
            if (changed) saveIndex(root);
        } catch (Exception e) {
            // Stats sind optional; Kernfunktion darf nicht scheitern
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
                                 String path, int version, String lastUpdated,
                                 int applied, int success, int clarification, int fail,
                                 String lastAction, String lastResult) {}
}
