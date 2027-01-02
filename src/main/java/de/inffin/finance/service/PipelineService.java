package de.inffin.finance.service;

import de.inffin.finance.model.AccountType;
import de.inffin.finance.model.DocumentMetadata;
import de.inffin.finance.model.StageStatus;
import de.inffin.finance.util.FileUtil;
import de.inffin.finance.util.HashUtil;
import de.inffin.finance.util.NameNormalizer;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

@Service
public class PipelineService {
    private static final Logger log = LoggerFactory.getLogger(PipelineService.class);
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final String SCHEMA_VERSION = "1";

    private final WorkspaceService workspace;
    private final PdfTextExtractor pdfTextExtractor;
    private final MetadataExtractor metadataExtractor;
    private final StatusStore statusStore;
    private final OllamaService ollamaService;
    private final OverridesService overridesService;
    private final MappingService mappingService;
    private final CategoryService categoryService;
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Autowired
    public PipelineService(WorkspaceService workspace, PdfTextExtractor pdfTextExtractor,
                           MetadataExtractor metadataExtractor, StatusStore statusStore,
                           OllamaService ollamaService, OverridesService overridesService,
                           MappingService mappingService, CategoryService categoryService) {
        this.workspace = workspace;
        this.pdfTextExtractor = pdfTextExtractor;
        this.metadataExtractor = metadataExtractor;
        this.statusStore = statusStore;
        this.ollamaService = ollamaService;
        this.overridesService = overridesService;
        this.mappingService = mappingService;
        this.categoryService = categoryService;
    }

    /** Komfortkonstruktor fuer Tests mit Standard-Taxonomie. */
    public PipelineService(WorkspaceService workspace, PdfTextExtractor pdfTextExtractor,
                           MetadataExtractor metadataExtractor, StatusStore statusStore,
                           OllamaService ollamaService, OverridesService overridesService,
                           MappingService mappingService) {
        this(workspace, pdfTextExtractor, metadataExtractor, statusStore, ollamaService,
                overridesService, mappingService, new CategoryService(workspace));
    }

    @Scheduled(fixedDelayString = "${inffin.scan-interval-seconds:30}000", initialDelayString = "${inffin.scan-interval-seconds:30}000")
    public void scheduledScan() {
        runPipeline("Scheduler");
    }

    public synchronized PipelineRunSummary runPipeline(String trigger) {
        if (!running.compareAndSet(false, true)) {
            return new PipelineRunSummary(false, "Lauf bereits aktiv", 0, 0, 0);
        }
        try {
            statusStore.markScan();
            List<Path> inputs = listInputPdfs();
            int processed = 0;
            int failed = 0;
            int clarification = 0;
            for (Path input : inputs) {
                try {
                    StageOutcome outcome = processInputFile(input);
                    processed++;
                    if (outcome == StageOutcome.CLARIFICATION) clarification++;
                } catch (Exception e) {
                    failed++;
                    log.warn("Fehler bei Verarbeitung {}: {}", input.getFileName(), e.toString());
                    statusStore.add(new StageStatus("Pipeline", input.getFileName().toString(), "FEHLER", safeMsg(e), null));
                }
            }
            int converted = convertAllSorted();
            int interpreted = interpretAllConverted();
            String msg = "Lauf (" + trigger + "): Input neu=" + processed + ", Klärung=" + clarification + ", Fehler=" + failed
                    + ", Converted=" + converted + ", Interpreted=" + interpreted;
            statusStore.setLastRunMessage(msg);
            if (processed > 0 || converted > 0 || interpreted > 0 || "manuell".equalsIgnoreCase(trigger)) {
                log.info(msg);
            }
            return new PipelineRunSummary(true, msg, processed, converted, interpreted);
        } finally {
            running.set(false);
        }
    }

    private List<Path> listInputPdfs() {
        try (Stream<Path> s = Files.list(workspace.inputDir())) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .toList();
        } catch (IOException e) {
            log.warn("Input-Verzeichnis nicht lesbar: {}", e.toString());
            return List.of();
        }
    }

    private StageOutcome processInputFile(Path input) throws IOException {
        String fileName = input.getFileName().toString();
        String text;
        try {
            text = pdfTextExtractor.extractText(input);
        } catch (Exception e) {
            moveToClarification(input, "PDF konnte nicht gelesen werden: " + safeMsg(e), null, null);
            return StageOutcome.CLARIFICATION;
        }

        MappingService.ExtractionResult result = metadataExtractor.extractResult(text, fileName);
        DocumentMetadata meta = result.metadata();
        boolean hasUsableMapping = result.profileId() != null && !isIncomplete(meta) && !mappingService.isLowConfidence(result);
        if (hasUsableMapping) {
            statusStore.add(new StageStatus("Stufe2", fileName, "INFO",
                    "Mapping-Profil angewendet: " + result.profileId() + " v" + result.profileVersion()
                            + " (Konfidenz " + String.format(Locale.US, "%.2f", result.confidence()) + ")", null));
        } else {
            statusStore.add(new StageStatus("Stufe2", fileName, "INFO",
                    "Kein eindeutiges Mapping vorhanden für " + fileName + " - Ollama-Auswertung wird gestartet.", null));
            OllamaService.MetadataExtraction llm = ollamaService.extractMetadataFromDocument(text, fileName);
            if (!llm.ok()) {
                String reason = "Klaerung noetig: " + llm.error()
                        + (llm.reason() == null || llm.reason().isBlank() ? "" : " | " + llm.reason());
                moveToClarification(input, reason, result, text);
                statusStore.add(new StageStatus("Stufe2", fileName, "KLAERUNG_NOETIG", "Ollama konnte kein tragfähiges Mapping erstellen: " + llm.error(), null));
                return StageOutcome.CLARIFICATION;
            }
            AccountType llmType = AccountType.fromLabel(llm.type());
            LocalDate llmDate = parseIsoDateSafe(llm.statementDate());
            if (llmType == null || llmDate == null || isBlank(llm.bank()) || isBlank(llm.iban()) || isBlank(llm.accountHolder())) {
                String reason = "Klaerung noetig: Ollama-Ergebnis unvollständig/ungültig.";
                moveToClarification(input, reason, result, text);
                return StageOutcome.CLARIFICATION;
            }
            meta = new DocumentMetadata(llm.bank(), llmType, llm.iban(), llm.accountHolder(), llmDate, fileName, "OLLAMA");
            result = new MappingService.ExtractionResult(meta, llm.confidence(), result.profileId(), result.profileVersion(), result.recognizedFields(), "Ollama-Extraktion");
            try {
                MappingService.ProfileSummary snap = mappingService.learnFromConfirmation(text, fileName,
                        llm.bank(), llm.type(), llm.iban(), llm.accountHolder(), llmDate);
                statusStore.add(new StageStatus("Stufe2", fileName, "OK",
                        "Mapping wurde mit Hilfe von Ollama erfolgreich erstellt: " + snap.id() + " v" + snap.version(), null));
                result = new MappingService.ExtractionResult(meta, Math.max(llm.confidence(), 0.8), snap.id(), snap.version(), result.recognizedFields(), "Ollama-Extraktion + Mapping erstellt");
            } catch (Exception e) {
                statusStore.add(new StageStatus("Stufe2", fileName, "WARN", "Ollama-Mapping konnte nicht gespeichert werden: " + safeMsg(e), null));
            }
        }

        statusStore.add(new StageStatus("Stufe2", fileName, "INFO", "Ollama-Validierung gestartet für " + fileName, null));
        OllamaService.MetadataValidation validation = ollamaService.validateMetadata(text, fileName,
                n(meta.bank()), meta.type() != null ? meta.type().label() : "", n(meta.iban()), n(meta.accountHolder()), fmtDate(meta.statementDate()));
        if (!validation.ok() || !validation.valid()) {
            String reason = "Klaerung noetig: Ollama-Validierung fehlgeschlagen - " + (validation.error() != null ? validation.error() : validation.reason());
            moveToClarification(input, reason, result, text);
            statusStore.add(new StageStatus("Stufe2", fileName, "KLAERUNG_NOETIG",
                    "Ollama-Validierung nicht bestanden: " + (validation.error() != null ? validation.error() : validation.reason()), null));
            return StageOutcome.CLARIFICATION;
        }
        // Falls Ollama ein korrigiertes Datum eindeutig nennt, nur bei gültigem ISO-Datum übernehmen und erneut als bestätigt behandeln.
        if (validation.correctedDate() != null && !validation.correctedDate().isBlank() && !validation.correctedDate().equals(fmtDate(meta.statementDate()))) {
            LocalDate corrected = parseIsoDateSafe(validation.correctedDate());
            if (corrected != null) {
                meta = new DocumentMetadata(meta.bank(), meta.type(), meta.iban(), meta.accountHolder(), corrected, fileName, meta.confidenceNote());
                statusStore.add(new StageStatus("Stufe2", fileName, "INFO", "Ollama-Validierung: Datum auf " + corrected + " korrigiert.", null));
            }
        }
        statusStore.add(new StageStatus("Stufe2", fileName, "INFO", "Ollama-Validierung erfolgreich: Sortierdaten bestätigt.", null));

        Path targetDir = workspace.sortedDir()
                .resolve(NameNormalizer.normalizeSegment(meta.bank()))
                .resolve(meta.type().label())
                .resolve(NameNormalizer.normalizeIban(meta.iban()) + "_" + NameNormalizer.normalizeSegment(meta.accountHolder()));
        Files.createDirectories(targetDir);

        String ext = extension(fileName);
        String date = meta.statementDate().format(ISO);
        String baseName = NameNormalizer.normalizeIban(meta.iban()) + "_" + date;
        Path target = targetDir.resolve(baseName + ext);

        if (Files.exists(target)) {
            String existingHash = HashUtil.sha256(target);
            String newHash = HashUtil.sha256(input);
            if (existingHash.equals(newHash)) {
                Files.deleteIfExists(input);
                statusStore.add(new StageStatus("Stufe2", fileName, "UEBERSPRUNGEN", "Duplikat bereits vorhanden", rel(target)));
                return StageOutcome.SKIPPED;
            } else {
                target = nextConflict(targetDir, baseName, ext);
            }
        }

        Files.move(input, target, StandardCopyOption.ATOMIC_MOVE);
        statusStore.add(new StageStatus("Stufe2", fileName, "OK", "Nach Sorted verschoben (" + meta.bank() + ", " + meta.type().label() + ")", rel(target)));
        return StageOutcome.OK;
    }

    public synchronized void retryClarificationWithOllama(String fileName) throws Exception {
        Path clar = workspace.sortedDir().resolve("_Klaerung_noetig");
        Path src = clar.resolve(fileName).normalize();
        if (!src.startsWith(clar) || !Files.exists(src) || !Files.isRegularFile(src)) {
            throw new IllegalArgumentException("Datei nicht gefunden");
        }
        statusStore.add(new StageStatus("Stufe2", fileName, "INFO", "Retry gestartet: erneuter Ollama-Versuch für " + fileName, null));

        String text;
        try {
            text = pdfTextExtractor.extractText(src);
        } catch (Exception e) {
            updateClarificationSidecarMessage(src, "Retry fehlgeschlagen: PDF konnte nicht gelesen werden: " + safeMsg(e));
            statusStore.add(new StageStatus("Stufe2", fileName, "FEHLER", "Retry fehlgeschlagen: PDF konnte nicht gelesen werden: " + safeMsg(e), rel(src)));
            return;
        }

        MappingService.ExtractionResult base = metadataExtractor.extractResult(text, fileName);
        DocumentMetadata meta = base.metadata();
        boolean hasUsableMapping = base.profileId() != null && !isIncomplete(meta) && !mappingService.isLowConfidence(base);
        if (!hasUsableMapping) {
            statusStore.add(new StageStatus("Stufe2", fileName, "INFO", "Kein eindeutiges Mapping vorhanden für " + fileName + " - Mapping wird mit Ollama angelegt/optimiert.", null));
            OllamaService.MetadataExtraction llm = ollamaService.extractMetadataFromDocument(text, fileName);
            if (!llm.ok()) {
                String reason = "Mapping konnte nicht mit Ollama erstellt werden: " + llm.error();
                updateClarificationSidecarMessage(src, reason);
                statusStore.add(new StageStatus("Stufe2", fileName, "KLAERUNG_NOETIG", reason, rel(src)));
                return;
            }
            AccountType llmType = AccountType.fromLabel(llm.type());
            LocalDate llmDate = parseIsoDateSafe(llm.statementDate());
            if (llmType == null || llmDate == null || isBlank(llm.bank()) || isBlank(llm.iban()) || isBlank(llm.accountHolder())) {
                String reason = "Mapping konnte nicht mit Ollama erstellt werden: unvollständiges/ungültiges Ergebnis.";
                updateClarificationSidecarMessage(src, reason);
                statusStore.add(new StageStatus("Stufe2", fileName, "KLAERUNG_NOETIG", reason, rel(src)));
                return;
            }
            meta = new DocumentMetadata(llm.bank(), llmType, llm.iban(), llm.accountHolder(), llmDate, fileName, "OLLAMA_RETRY");
            try {
                MappingService.ProfileSummary snap = mappingService.learnFromConfirmation(text, fileName,
                        llm.bank(), llm.type(), llm.iban(), llm.accountHolder(), llmDate);
                statusStore.add(new StageStatus("Stufe2", fileName, "OK",
                        "Mapping wurde mit Hilfe von Ollama erfolgreich erstellt/aktualisiert: " + snap.id() + " v" + snap.version(), null));
            } catch (Exception e) {
                statusStore.add(new StageStatus("Stufe2", fileName, "WARN", "Ollama-Mapping konnte nicht gespeichert werden: " + safeMsg(e), null));
            }
        } else {
            statusStore.add(new StageStatus("Stufe2", fileName, "INFO", "Vorhandenes Mapping wird für Retry verwendet: " + base.profileId() + " v" + base.profileVersion(), null));
            meta = base.metadata();
        }

        statusStore.add(new StageStatus("Stufe2", fileName, "INFO", "Ollama-Validierung gestartet für " + fileName, null));
        OllamaService.MetadataValidation validation = ollamaService.validateMetadata(text, fileName,
                n(meta.bank()), meta.type() != null ? meta.type().label() : "", n(meta.iban()), n(meta.accountHolder()), fmtDate(meta.statementDate()));
        if (!validation.ok() || !validation.valid()) {
            String reason = "Ollama-Validierung fehlgeschlagen: " + (validation.error() != null ? validation.error() : validation.reason());
            updateClarificationSidecarMessage(src, reason);
            statusStore.add(new StageStatus("Stufe2", fileName, "KLAERUNG_NOETIG", reason, rel(src)));
            return;
        }
        if (validation.correctedDate() != null && !validation.correctedDate().isBlank() && !validation.correctedDate().equals(fmtDate(meta.statementDate()))) {
            LocalDate corrected = parseIsoDateSafe(validation.correctedDate());
            if (corrected != null) {
                meta = new DocumentMetadata(meta.bank(), meta.type(), meta.iban(), meta.accountHolder(), corrected, fileName, meta.confidenceNote());
                statusStore.add(new StageStatus("Stufe2", fileName, "INFO", "Ollama-Validierung: Datum auf " + corrected + " korrigiert.", null));
            }
        }
        statusStore.add(new StageStatus("Stufe2", fileName, "INFO", "Ollama-Validierung erfolgreich: Sortierdaten bestätigt.", null));

        Path targetDir = workspace.sortedDir()
                .resolve(NameNormalizer.normalizeSegment(meta.bank()))
                .resolve(meta.type().label())
                .resolve(NameNormalizer.normalizeIban(meta.iban()) + "_" + NameNormalizer.normalizeSegment(meta.accountHolder()));
        Files.createDirectories(targetDir);
        String ext = extension(fileName);
        String date = meta.statementDate().format(ISO);
        String baseName = NameNormalizer.normalizeIban(meta.iban()) + "_" + date;
        Path target = targetDir.resolve(baseName + ext);
        if (Files.exists(target)) {
            String existingHash = HashUtil.sha256(target);
            String newHash = HashUtil.sha256(src);
            if (existingHash.equals(newHash)) {
                Files.deleteIfExists(src);
            } else {
                target = nextConflict(targetDir, baseName, ext);
                Files.move(src, target, StandardCopyOption.ATOMIC_MOVE);
            }
        } else {
            Files.move(src, target, StandardCopyOption.ATOMIC_MOVE);
        }
        Files.deleteIfExists(src.resolveSibling(fileName + ".meta.json"));
        statusStore.add(new StageStatus("Stufe2", fileName, "OK", "Retry erfolgreich: automatisch einsortiert", rel(target)));
    }

    private void updateClarificationSidecarMessage(Path pdf, String message) {
        try {
            Path side = pdf.resolveSibling(pdf.getFileName().toString() + ".meta.json");
            Map<String, Object> node;
            if (Files.exists(side)) {
                node = mapper.readValue(side.toFile(), new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
            } else {
                node = new LinkedHashMap<>();
                node.put("file", pdf.getFileName().toString());
            }
            node.put("reason", message);
            node.put("lastAttempt", Instant.now().toString());
            FileUtil.writeAtomically(side, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(node));
        } catch (Exception ignored) {
        }
    }

    private void moveToClarification(Path input, String reason, MappingService.ExtractionResult result, String text) throws IOException {
        Path dir = workspace.sortedDir().resolve("_Klaerung_noetig");
        Files.createDirectories(dir);
        Path target = dir.resolve(input.getFileName().toString());
        if (Files.exists(target)) {
            target = nextConflict(dir, stripExt(input.getFileName().toString()), extension(input.getFileName().toString()));
        }
        Files.move(input, target, StandardCopyOption.ATOMIC_MOVE);
        writeClarificationSidecar(target, reason, result);
        statusStore.add(new StageStatus("Stufe2", input.getFileName().toString(), "KLAERUNG_NOETIG", reason, rel(target)));
    }

    private void writeClarificationSidecar(Path pdfTarget, String reason, MappingService.ExtractionResult result) {
        try {
            Map<String, Object> sidecar = new LinkedHashMap<>();
            sidecar.put("file", pdfTarget.getFileName().toString());
            sidecar.put("reason", reason);
            if (result != null) {
                sidecar.put("confidence", result.confidence());
                sidecar.put("profileId", result.profileId());
                sidecar.put("profileVersion", result.profileVersion());
                sidecar.put("recognizedFields", result.recognizedFields());
                if (result.metadata() != null) {
                    Map<String, Object> meta = new LinkedHashMap<>();
                    meta.put("bank", result.metadata().bank());
                    meta.put("type", result.metadata().type() != null ? result.metadata().type().label() : null);
                    meta.put("iban", result.metadata().iban());
                    meta.put("accountHolder", result.metadata().accountHolder());
                    meta.put("statementDate", result.metadata().statementDate() != null ? result.metadata().statementDate().toString() : null);
                    sidecar.put("suggested", meta);
                }
            }
            Path sidecarPath = pdfTarget.resolveSibling(pdfTarget.getFileName().toString() + ".meta.json");
            FileUtil.writeAtomically(sidecarPath, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(sidecar));
        } catch (Exception e) {
            log.warn("Sidecar konnte nicht geschrieben werden: {}", e.toString());
        }
    }

    public record ClarificationCase(String fileName, String relativePath, double confidence, String reason,
                                    String bank, String type, String iban, String accountHolder, String statementDate,
                                    String profileId, Integer profileVersion) {}

    public List<ClarificationCase> listClarificationCases() {
        Path clar = workspace.sortedDir().resolve("_Klaerung_noetig");
        List<ClarificationCase> out = new ArrayList<>();
        if (!Files.exists(clar)) return out;
        try (Stream<Path> st = Files.list(clar)) {
            List<Path> pdfs = st.filter(Files::isRegularFile)
                    .filter(pth -> pth.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf"))
                    .sorted(Comparator.comparing(pth -> pth.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .toList();
            for (Path pdf : pdfs) {
                out.add(readClarificationCase(pdf));
            }
        } catch (Exception e) {
            log.warn("Klaerungsfaelle nicht lesbar: {}", e.toString());
        }
        return out;
    }

    private ClarificationCase readClarificationCase(Path pdf) {
        String fileName = pdf.getFileName().toString();
        String rel = rel(pdf);
        double confidence = 0.0;
        String reason = "";
        String bank = ""; String type = ""; String iban = ""; String holder = ""; String date = ""; String profileId = null; Integer profileVersion = null;
        Path side = pdf.resolveSibling(fileName + ".meta.json");
        if (Files.exists(side)) {
            try {
                var node = mapper.readTree(side.toFile());
                confidence = node.path("confidence").asDouble(0.0);
                reason = node.path("reason").asText("");
                profileId = node.hasNonNull("profileId") ? node.path("profileId").asText() : null;
                profileVersion = node.hasNonNull("profileVersion") ? node.path("profileVersion").asInt() : null;
                var sug = node.path("suggested");
                bank = sug.path("bank").asText("");
                type = sug.path("type").asText("");
                iban = sug.path("iban").asText("");
                holder = sug.path("accountHolder").asText("");
                date = sug.path("statementDate").asText("");
            } catch (Exception ignored) {}
        }
        return new ClarificationCase(fileName, rel, confidence, reason, bank, type, iban, holder, date, profileId, profileVersion);
    }

    public synchronized void resolveClarification(String fileName, String bank, String type, String iban,
                                                  String accountHolder, LocalDate statementDate, boolean learnMapping) throws Exception {
        resolveClarification(fileName, bank, type, iban, accountHolder, statementDate, learnMapping, "update");
    }

    public synchronized void resolveClarification(String fileName, String bank, String type, String iban,
                                                  String accountHolder, LocalDate statementDate, boolean learnMapping, String learnMode) throws Exception {
        Path clar = workspace.sortedDir().resolve("_Klaerung_noetig");
        Path src = clar.resolve(fileName).normalize();
        if (!src.startsWith(clar) || !Files.exists(src)) throw new IllegalArgumentException("Datei nicht gefunden");
        AccountType t = AccountType.fromLabel(type);
        if (t == null) throw new IllegalArgumentException("Ungueltiger Kontotyp");

        if (learnMapping) {
            try {
                String text = pdfTextExtractor.extractText(src);
                mappingService.learnFromConfirmation(text, fileName, bank, type, iban, accountHolder, statementDate, learnMode);
                statusStore.add(new StageStatus("Mapping", fileName, "OK", "Mapping-Profil aus Klaerung gelernt/aktualisiert (" + (learnMode == null ? "update" : learnMode) + ")", null));
            } catch (Exception e) {
                statusStore.add(new StageStatus("Mapping", fileName, "WARNUNG", "Profil konnte nicht gelernt werden: " + safeMsg(e), null));
            }
        }

        Path targetDir = workspace.sortedDir()
                .resolve(NameNormalizer.normalizeSegment(bank))
                .resolve(t.label())
                .resolve(NameNormalizer.normalizeIban(iban) + "_" + NameNormalizer.normalizeSegment(accountHolder));
        Files.createDirectories(targetDir);
        String ext = fileName.contains(".") ? fileName.substring(fileName.lastIndexOf('.')) : ".pdf";
        String baseName = NameNormalizer.normalizeIban(iban) + "_" + statementDate.format(ISO);
        Path target = targetDir.resolve(baseName + ext);
        if (Files.exists(target)) {
            target = nextConflict(targetDir, baseName, ext);
        }
        Files.move(src, target, StandardCopyOption.ATOMIC_MOVE);
        try { Files.deleteIfExists(clar.resolve(fileName + ".meta.json")); } catch (Exception ignored) {}
        statusStore.add(new StageStatus("Stufe2", fileName, "OK", "Klaerung geloest und nach Sorted verschoben", rel(target)));
    }

    private boolean isIncomplete(DocumentMetadata meta) {
        return meta.bank() == null || meta.bank().isBlank()
                || meta.type() == null
                || meta.iban() == null || meta.iban().isBlank()
                || meta.accountHolder() == null || meta.accountHolder().isBlank()
                || meta.statementDate() == null;
    }

    private String describeMissing(DocumentMetadata meta) {
        List<String> missing = new ArrayList<>();
        if (meta == null) return "Metadaten fehlen";
        if (meta.bank() == null || meta.bank().isBlank()) missing.add("Bank");
        if (meta.type() == null) missing.add("Typ");
        if (meta.iban() == null || meta.iban().isBlank()) missing.add("IBAN");
        if (meta.accountHolder() == null || meta.accountHolder().isBlank()) missing.add("Kontoinhaber");
        if (meta.statementDate() == null) missing.add("Datum");
        if (missing.isEmpty()) return "keine (aber Konfidenz niedrig)";
        return "fehlend: " + String.join(", ", missing);
    }
    public synchronized void retryConversionWithOllama(String relativePath) throws Exception {
        Path rel = safeRelative(relativePath);
        Path src = resolveAgainstStageDir(workspace.sortedDir(), rel);
        if (!src.startsWith(workspace.sortedDir()) || !Files.exists(src) || !Files.isRegularFile(src)) {
            throw new IllegalArgumentException("Quelldatei nicht gefunden: " + relativePath);
        }
        Path stageRel = workspace.sortedDir().relativize(src);
        statusStore.add(new StageStatus("Stufe3", src.getFileName().toString(), "INFO", "Retry gestartet: erneute Ollama-Konvertierung für " + src.getFileName(), rel(src)));
        deleteConvertedOutputs(stageRel);
        clearConversionClarification(stageRel);
        boolean ok = convertOneForced(src);
        if (!ok) {
            markConversionClarification(stageRel, "Konvertierung lieferte kein Ergebnis");
            statusStore.add(new StageStatus("Stufe3", src.getFileName().toString(), "KLAERUNG_NOETIG", "Konvertierung lieferte kein Ergebnis", rel(src)));
        }
    }

    public synchronized void retryInterpretationWithOllama(String relativePath) throws Exception {
        Path rel = safeRelative(relativePath);
        Path src = resolveAgainstStageDir(workspace.convertedDir(), rel);
        if (!src.startsWith(workspace.convertedDir()) || !Files.exists(src) || !Files.isRegularFile(src)) {
            throw new IllegalArgumentException("Quelldatei nicht gefunden: " + relativePath);
        }
        Path stageRel = workspace.convertedDir().relativize(src);
        statusStore.add(new StageStatus("Stufe4", src.getFileName().toString(), "INFO", "Retry gestartet: erneute Ollama-Interpretation für " + src.getFileName(), rel(src)));
        Path out = workspace.interpretedDir().resolve(stageRel);
        Files.deleteIfExists(out);
        clearInterpretationClarification(stageRel);
        boolean ok = interpretOne(src, true);
        if (!ok) {
            markInterpretationClarification(stageRel, "Interpretation lieferte kein Ergebnis");
            statusStore.add(new StageStatus("Stufe4", src.getFileName().toString(), "KLAERUNG_NOETIG", "Interpretation lieferte kein Ergebnis", rel(src)));
        }
    }

    public List<ClarificationCase> listConversionClarificationCases() {
        return listClarificationCases(workspace.convertedClarificationDir(), workspace.convertedDir());
    }

    public List<ClarificationCase> listInterpretationClarificationCases() {
        return listClarificationCases(workspace.interpretedClarificationDir(), workspace.interpretedDir());
    }

    private List<ClarificationCase> listClarificationCases(Path clarDir, Path baseDir) {
        if (!Files.exists(clarDir)) return List.of();
        try (Stream<Path> s = Files.list(clarDir)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .map(p -> readGenericClarificationCase(p, baseDir))
                    .filter(c -> c != null)
                    .sorted(Comparator.comparing(ClarificationCase::fileName, String.CASE_INSENSITIVE_ORDER))
                    .toList();
        } catch (IOException e) {
            log.warn("Kann Klärfälle nicht lesen {}: {}", clarDir, e.toString());
            return List.of();
        }
    }

    private ClarificationCase readGenericClarificationCase(Path json, Path baseDir) {
        try {
            var n = mapper.readTree(json.toFile());
            String rel = n.path("relativePath").asText(json.getFileName().toString().replace(".json", ""));
            String msg = n.path("message").asText("");
            String file = Path.of(rel).getFileName().toString();
            return new ClarificationCase(file, rel, 0.0, msg, "", "", "", "", "", null, null);
        } catch (Exception e) {
            return null;
        }
    }

    private void markConversionClarification(Path relative, String message) {
        writeClarificationMarker(workspace.convertedClarificationDir(), relative, message);
    }
    private void clearConversionClarification(Path relative) {
        deleteClarificationMarker(workspace.convertedClarificationDir(), relative);
    }
    private void markInterpretationClarification(Path relative, String message) {
        writeClarificationMarker(workspace.interpretedClarificationDir(), relative, message);
    }
    private void clearInterpretationClarification(Path relative) {
        deleteClarificationMarker(workspace.interpretedClarificationDir(), relative);
    }

    private void writeClarificationMarker(Path clarDir, Path relative, String message) {
        try {
            Files.createDirectories(clarDir);
            Path marker = clarDir.resolve(relative.toString().replace('/', '_').replace('\\', '_') + ".json");
            var n = mapper.createObjectNode();
            n.put("relativePath", relative.toString().replace('\\', '/'));
            n.put("message", message == null ? "" : message);
            n.put("updatedAt", Instant.now().toString());
            FileUtil.writeAtomically(marker, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(n));
        } catch (Exception e) {
            log.warn("Konnte Klärungsmarker nicht schreiben: {}", e.toString());
        }
    }
    private void deleteClarificationMarker(Path clarDir, Path relative) {
        try {
            Path marker = clarDir.resolve(relative.toString().replace('/', '_').replace('\\', '_') + ".json");
            Files.deleteIfExists(marker);
        } catch (Exception ignored) {}
    }

    private Path safeRelative(String relativePath) {
        Path rel = Path.of(relativePath).normalize();
        if (rel.isAbsolute() || rel.toString().contains("..")) throw new IllegalArgumentException("Ungültiger Pfad");
        return rel;
    }

    private Path resolveAgainstStageDir(Path stageDir, Path rel) {
        Path direct = stageDir.resolve(rel).normalize();
        if (Files.exists(direct) && direct.startsWith(stageDir)) return direct;
        Path base = workspace.baseDir().toAbsolutePath().normalize();
        Path fromBase = base.resolve(rel).normalize();
        if (Files.exists(fromBase) && fromBase.startsWith(stageDir)) return fromBase;
        if (rel.getNameCount() > 1) {
            String first = rel.getName(0).toString();
            if (first.equalsIgnoreCase(stageDir.getFileName().toString())) {
                Path stripped = stageDir.resolve(rel.subpath(1, rel.getNameCount())).normalize();
                if (stripped.startsWith(stageDir)) return stripped;
            }
        }
        return direct;
    }

    private void deleteConvertedOutputs(Path relative) throws IOException {
        String baseName = stripExt(relative.getFileName().toString());
        Path outDir = workspace.convertedDir().resolve(relative).getParent();
        if (outDir == null) return;
        Path bookingsCsv = outDir.resolve(baseName + ".csv");
        if (Files.exists(bookingsCsv)) migrateBookingOverrides(bookingsCsv, relative);
        Files.deleteIfExists(bookingsCsv);
        Files.deleteIfExists(outDir.resolve(baseName + "_bestaende.csv"));
        Files.deleteIfExists(outDir.resolve(baseName + "_umsaetze.csv"));
    }

    public synchronized void prepareForRebuild() throws IOException {
        for (Path csv : listFilesRecursive(workspace.convertedDir(), ".csv")) {
            String fileName = csv.getFileName().toString();
            if (fileName.endsWith("_bestaende.csv") || fileName.endsWith("_umsaetze.csv")) continue;
            Path relative = workspace.convertedDir().relativize(csv);
            migrateBookingOverrides(csv, relative);
        }
    }

    private void migrateBookingOverrides(Path convertedCsv, Path sourceRelativePath) throws IOException {
        Path source = workspace.sortedDir().resolve(sourceRelativePath).normalize();
        if (!source.startsWith(workspace.sortedDir().normalize()) || !Files.exists(source)) return;
        Map<String, List<String>> remapping = new HashMap<>();
        Map<String, Integer> occurrences = new HashMap<>();
        try (java.io.Reader reader = Files.newBufferedReader(convertedCsv);
             org.apache.commons.csv.CSVParser records = CSVFormat.DEFAULT.builder()
                     .setDelimiter(';').setHeader().setSkipHeaderRecord(true).build().parse(reader)) {
            Map<String, Integer> headers = records.getHeaderMap();
            if (headers == null || !headers.containsKey("datensatz_id") || !headers.containsKey("rohdaten")) return;
            for (org.apache.commons.csv.CSVRecord row : records) {
                String oldId = row.get("datensatz_id");
                String raw = row.get("rohdaten");
                if (raw.isBlank()) raw = fallbackBookingRaw(row);
                String newId = stableDatasetId(source, "buchung", raw, occurrences);
                remapping.computeIfAbsent(oldId, ignored -> new ArrayList<>()).add(newId);
            }
        }
        overridesService.remapBookingOverrides(remapping);
    }

    private boolean convertOneForced(Path sortedPdf) throws IOException {
        // force regeneration by removing existing outputs for this source
        Path relative = workspace.sortedDir().relativize(sortedPdf);
        deleteConvertedOutputs(relative);
        return convertOne(sortedPdf);
    }

    private int convertAllSorted() {
        int count = 0;
        for (Path pdf : listFilesRecursive(workspace.sortedDir(), ".pdf")) {
            if (pdf.toString().contains("_Klaerung_noetig")) continue;
            try {
                if (convertOne(pdf)) count++;
            } catch (Exception e) {
                log.warn("Konvertierung fehlgeschlagen {}: {}", pdf.getFileName(), e.toString());
                try { markConversionClarification(workspace.sortedDir().relativize(pdf), "Konvertierung fehlgeschlagen: " + safeMsg(e)); } catch (Exception ignored) {}
                statusStore.add(new StageStatus("Stufe3", pdf.getFileName().toString(), "FEHLER", safeMsg(e), null));
            }
        }
        return count;
    }

    private boolean convertOne(Path sortedPdf) throws IOException {
        Path relative = workspace.sortedDir().relativize(sortedPdf);
        Path outDir = workspace.convertedDir().resolve(relative).getParent();
        Files.createDirectories(outDir);

        String baseName = stripExt(sortedPdf.getFileName().toString());
        String text = pdfTextExtractor.extractText(sortedPdf);
        DocumentMetadata meta = metadataExtractor.extract(text, sortedPdf.getFileName().toString());
        String bank = n(meta.bank());
        if (bank.isBlank()) bank = bankFromSortedPath(relative);
        if (!bank.equals(n(meta.bank()))) {
            meta = new DocumentMetadata(bank, meta.type(), meta.iban(), meta.accountHolder(),
                    meta.statementDate(), meta.sourceFileName(), meta.confidenceNote());
        }
        AccountType sortedType = inferTypeFromPath(sortedPdf);
        AccountType type = sortedType != null ? sortedType : meta.type();
        boolean depotHoldingsEvidence = hasDepotHoldingsEvidence(text);
        if (type != AccountType.DEPOT && depotHoldingsEvidence) {
            statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "WARN",
                    "Depot-Bestandsdaten im Dokument erkannt; Depot-Extraktion wird zusätzlich ausgeführt.",
                    rel(sortedPdf)));
            type = AccountType.DEPOT;
        }
        if (type == null) type = AccountType.GIRO;
        if (sortedType != null && meta.type() != null && sortedType != meta.type()) {
            statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "WARN",
                    "Kontotyp aus Sorted-Pfad (" + sortedType.label() + ") weicht von erneuter Texterkennung ("
                            + meta.type().label() + ") ab; der bestätigte Sortiertyp wird verwendet.",
                    rel(sortedPdf)));
        }

        if (type == AccountType.DEPOT) {
            Path best = outDir.resolve(baseName + "_bestaende.csv");
            Path ums = outDir.resolve(baseName + "_umsaetze.csv");
            Path bookings = outDir.resolve(baseName + ".csv");
            boolean needBest = !Files.exists(best);
            boolean needUms = !Files.exists(ums);
            boolean needBookings = hasAccountBalanceHistoryEvidence(text) && !Files.exists(bookings);
            if (!needBest && !needUms && !needBookings) return false;
            String hints = mappingService.getConversionHints(n(meta.bank()), type.label());
            OllamaService.ConversionExtraction llm = ollamaService.extractDepotFromDocument(text, sortedPdf.getFileName().toString(),
                    n(meta.bank()), type.label(), n(meta.iban()), n(meta.accountHolder()), fmtDate(meta.statementDate()), hints);
            if (llm.ok()) {
                try { mappingService.learnConversionHints(n(meta.bank()), type.label(), text); } catch (Exception ignored) {}
                if (needBest) {
                    FileUtil.writeAtomically(best, renderDepotBestand(meta, sortedPdf, llm.rows(), type));
                    statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "OK", "Depot-Bestände CSV per Ollama erzeugt (" + llm.rows().size() + " Zeilen)", rel(best)));
                }
                if (needUms) {
                    FileUtil.writeAtomically(ums, renderDepotUmsaetze(meta, sortedPdf, llm.rows2(), type));
                    statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "OK", "Depot-Umsätze CSV per Ollama erzeugt (" + llm.rows2().size() + " Zeilen)", rel(ums)));
                }
                if (needBookings) convertAccountBalanceHistory(meta, sortedPdf, text, bookings);
                clearConversionClarification(relative);
                return true;
            }
            // Ollama fehlgeschlagen -> deterministischer Fallback + Retry-Marker
            ParsedDepot depot = parseDepot(text);
            boolean detHas = !depot.positions().isEmpty() || !depot.transactions().isEmpty();
            if (!detHas && !depotHoldingsEvidence) {
                // Typ-Fallback: als Depot erkannt, aber keine Depotdaten; evtl. Giro-Buchungsauszug falsch einsortiert
                List<Map<String, String>> bookingRows = parseBookings(text);
                if (!bookingRows.isEmpty()) {
                    Path out = outDir.resolve(baseName + ".csv");
                    Files.deleteIfExists(best);
                    Files.deleteIfExists(ums);
                    FileUtil.writeAtomically(out, renderBookingCsv(meta, sortedPdf, bookingRows, AccountType.GIRO));
                    markConversionClarification(relative, "[TYPE_FALLBACK_GIRO] Als Depot einsortiert, aber Buchungszeilen erkannt; als Giro-CSV konvertiert.");
                    statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "WARN", "[TYPE_FALLBACK_GIRO] Keine Depotdaten, aber Buchungen erkannt. Als Giro-CSV konvertiert (bitte Sortierung/Typ prüfen).", rel(out)));
                    return true;
                }
                markConversionClarification(relative, "[NO_ROWS] Ollama und Parser lieferten keine Depotdaten: " + llm.error());
                statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "KLAERUNG_NOETIG", "[NO_ROWS] Keine Depotdaten erkannt (Ollama+Parser): " + llm.error(), rel(sortedPdf)));
            } else {
                statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "WARN", "[FALLBACK_DETERMINISTIC] Ollama fehlgeschlagen, deterministischer Parser genutzt: " + llm.error(), rel(sortedPdf)));
                markConversionClarification(relative, "[FALLBACK_DETERMINISTIC] Ollama-Konvertierung fehlgeschlagen: " + llm.error());
            }
            if (needBest) {
                FileUtil.writeAtomically(best, renderDepotBestand(meta, sortedPdf, depot.positions(), type));
                statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "OK", "Depot-Bestände CSV per Fallback erzeugt (" + depot.positions().size() + " Zeilen)", rel(best)));
            }
            if (needUms) {
                FileUtil.writeAtomically(ums, renderDepotUmsaetze(meta, sortedPdf, depot.transactions(), type));
                statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "OK", "Depot-Umsätze CSV per Fallback erzeugt (" + depot.transactions().size() + " Zeilen)", rel(ums)));
            }
            if (needBookings) convertAccountBalanceHistory(meta, sortedPdf, text, bookings);
            return needBest || needUms || needBookings;
        } else {
            Path out = outDir.resolve(baseName + ".csv");
            if (Files.exists(out)) return false;
            String hints = mappingService.getConversionHints(n(meta.bank()), type.label());
            OllamaService.ConversionExtraction llm = ollamaService.extractBookingsFromDocument(text, sortedPdf.getFileName().toString(),
                    n(meta.bank()), type.label(), n(meta.iban()), n(meta.accountHolder()), fmtDate(meta.statementDate()), hints);
            if (llm.ok()) {
                try { mappingService.learnConversionHints(n(meta.bank()), type.label(), text); } catch (Exception ignored) {}
                FileUtil.writeAtomically(out, renderBookingCsv(meta, sortedPdf, llm.rows(), type));
                statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "OK", "CSV per Ollama erzeugt (" + llm.rows().size() + " Zeilen)", rel(out)));
                clearConversionClarification(relative);
                return true;
            }
            List<Map<String, String>> rows = parseBookings(text);
            if (!rows.isEmpty()) {
                statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "WARN", "[FALLBACK_DETERMINISTIC] Ollama fehlgeschlagen, deterministischer Parser genutzt: " + llm.error(), rel(sortedPdf)));
                markConversionClarification(relative, "[FALLBACK_DETERMINISTIC] Ollama-Konvertierung fehlgeschlagen: " + llm.error());
                FileUtil.writeAtomically(out, renderBookingCsv(meta, sortedPdf, rows, type));
                statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "OK", "CSV per Fallback erzeugt (" + rows.size() + " Zeilen)", rel(out)));
                return true;
            }
            markConversionClarification(relative, "[NO_ROWS] Ollama und Parser lieferten keine Buchungen: " + llm.error());
            statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "KLAERUNG_NOETIG", "[NO_ROWS] Keine Buchungen erkannt (Ollama+Parser): " + llm.error(), rel(sortedPdf)));
            FileUtil.writeAtomically(out, renderBookingCsv(meta, sortedPdf, rows, type));
            return true;
        }
    }

    private void convertAccountBalanceHistory(DocumentMetadata meta, Path source, String text, Path output)
            throws IOException {
        AccountType cashAccountType = AccountType.VERRECHNUNGSKONTO;
        String hints = mappingService.getConversionHints(n(meta.bank()), cashAccountType.label());
        OllamaService.ConversionExtraction extraction = ollamaService.extractBookingsFromDocument(text,
                source.getFileName().toString(), n(meta.bank()), cashAccountType.label(), n(meta.iban()),
                n(meta.accountHolder()), fmtDate(meta.statementDate()), hints);
        List<Map<String, String>> rows = extraction.ok() ? extraction.rows() : List.of();
        if (rows.isEmpty()) rows = parseBookings(text);
        if (rows.isEmpty()) {
            statusStore.add(new StageStatus("Stufe3", source.getFileName().toString(), "WARN",
                    "Kein separater Kontosaldo-Verlauf im Depotauszug erkannt.", rel(source)));
            return;
        }
        FileUtil.writeAtomically(output, renderBookingCsv(meta, source, rows, cashAccountType));
        statusStore.add(new StageStatus("Stufe3", source.getFileName().toString(), "OK",
                "Verrechnungskonto-Buchungen mit Salden erzeugt (" + rows.size() + " Zeilen)", rel(output)));
    }

    private boolean hasDepotHoldingsEvidence(String text) {
        if (text == null || text.isBlank()) return false;
        String compact = text.toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
        boolean hasIsin = compact.matches("(?s).*\\b[A-Z]{2}[A-Z0-9]{10}\\b.*");
        String lower = text.toLowerCase(Locale.ROOT);
        boolean hasHoldingTerms = lower.contains("marktwert") || lower.contains("wertpapier")
                || lower.contains("stückzahl") || lower.contains("stueckzahl")
                || lower.contains("---bestaende---") || lower.contains("depotbestand");
        boolean hasHoldingsSection = lower.contains("---bestaende---") || lower.contains("depotbestand");
        return hasHoldingTerms && (hasIsin || hasHoldingsSection
                || (lower.contains("isin") && lower.contains("marktwert")
                && (lower.contains("stückzahl") || lower.contains("stueckzahl"))));
    }

    private boolean hasAccountBalanceHistoryEvidence(String text) {
        if (text == null || text.isBlank()) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        boolean hasBalance = lower.contains("saldo") || lower.contains("kontostand");
        boolean hasMovements = lower.contains("---buchungen---") || lower.contains("buchungsdatum")
                || lower.contains("buchungstag") || lower.contains("kontobewegung");
        return hasBalance && hasMovements;
    }

    private String renderBookingCsv(DocumentMetadata meta, Path source, List<Map<String, String>> rows, AccountType type) throws IOException {
        String[] header = {"datensatz_id","schema_version","quelle_datei","bank","kontotyp","iban","kontoinhaber","auszugsdatum","waehrung","quellseite","extraktionshinweis","rohdaten",
                "buchungsdatum","wertstellungsdatum","buchungsart","beschreibung","gegenkonto_iban","gegenkonto_name","betrag","betrag_richtung","saldo_nach_buchung","referenz"};
        StringWriter sw = new StringWriter();
        try (CSVPrinter p = new CSVPrinter(sw, CSVFormat.DEFAULT.builder().setDelimiter(';').setHeader(header).build())) {
            Map<String, Integer> occurrences = new HashMap<>();
            for (Map<String, String> r : rows) {
                String raw = nvl(r.get("raw"), "");
                if (raw.isBlank()) raw = fallbackBookingRaw(r);
                String id = stableDatasetId(source, "buchung", raw, occurrences);
                p.printRecord(id, SCHEMA_VERSION, source.getFileName().toString(), n(meta.bank()), type.label(), n(meta.iban()), n(meta.accountHolder()), fmtDate(meta.statementDate()), nvl(r.get("waehrung"), "EUR"), nvl(r.get("seite"), ""), nvl(r.get("hinweis"), ""), raw,
                        fmtDateOrEmpty(r.get("buchungsdatum")), fmtDateOrEmpty(r.get("wertstellung")), nvl(r.get("buchungsart"), ""), nvl(r.get("beschreibung"), ""), nvl(r.get("gegenkonto_iban"), ""), nvl(r.get("gegenkonto_name"), ""), fmtAmountOrEmpty(r.get("betrag")), nvl(r.get("richtung"), ""), fmtAmountOrEmpty(r.get("saldo")), nvl(r.get("referenz"), ""));
            }
        }
        return sw.toString();
    }

    private String renderDepotBestand(DocumentMetadata meta, Path source, List<Map<String, String>> rows, AccountType type) throws IOException {
        String[] header = {"datensatz_id","schema_version","quelle_datei","bank","kontotyp","iban","kontoinhaber","auszugsdatum","waehrung","quellseite","extraktionshinweis","rohdaten",
                "valuta_datum","isin","wertpapiername","stueckzahl","kurs","kursdatum","marktwert"};
        StringWriter sw = new StringWriter();
        try (CSVPrinter p = new CSVPrinter(sw, CSVFormat.DEFAULT.builder().setDelimiter(';').setHeader(header).build())) {
            Map<String, Integer> occurrences = new HashMap<>();
            for (Map<String, String> r : rows) {
                String raw = nvl(r.get("raw"), "");
                if (raw.isBlank()) raw = flatten(r);
                String id = stableDatasetId(source, "bestand", raw, occurrences);
                p.printRecord(id, SCHEMA_VERSION, source.getFileName().toString(), n(meta.bank()), type.label(), n(meta.iban()), n(meta.accountHolder()), fmtDate(meta.statementDate()), nvl(r.get("waehrung"), "EUR"), nvl(r.get("seite"), ""), "", raw,
                        fmtDateOrEmpty(nvl(r.get("valuta_datum"), fmtDate(meta.statementDate()))), nvl(r.get("isin"), ""), nvl(r.get("wertpapiername"), ""), fmtAmountOrEmpty(r.get("stueckzahl")), fmtAmountOrEmpty(r.get("kurs")), fmtDateOrEmpty(r.get("kursdatum")), fmtAmountOrEmpty(r.get("marktwert")));
            }
        }
        return sw.toString();
    }

    private String renderDepotUmsaetze(DocumentMetadata meta, Path source, List<Map<String, String>> rows, AccountType type) throws IOException {
        String[] header = {"datensatz_id","schema_version","quelle_datei","bank","kontotyp","iban","kontoinhaber","auszugsdatum","waehrung","quellseite","extraktionshinweis","rohdaten",
                "valuta_datum","umsatzart","isin","wertpapiername","stueckzahl","kurs","umsatzbetrag","gebuehren","steuern","referenz"};
        StringWriter sw = new StringWriter();
        try (CSVPrinter p = new CSVPrinter(sw, CSVFormat.DEFAULT.builder().setDelimiter(';').setHeader(header).build())) {
            Map<String, Integer> occurrences = new HashMap<>();
            for (Map<String, String> r : rows) {
                String raw = nvl(r.get("raw"), "");
                if (raw.isBlank()) raw = flatten(r);
                String id = stableDatasetId(source, "umsatz", raw, occurrences);
                p.printRecord(id, SCHEMA_VERSION, source.getFileName().toString(), n(meta.bank()), type.label(), n(meta.iban()), n(meta.accountHolder()), fmtDate(meta.statementDate()), nvl(r.get("waehrung"), "EUR"), nvl(r.get("seite"), ""), "", raw,
                        fmtDateOrEmpty(r.get("valuta_datum")), nvl(r.get("umsatzart"), ""), nvl(r.get("isin"), ""), nvl(r.get("wertpapiername"), ""), fmtAmountOrEmpty(r.get("stueckzahl")), fmtAmountOrEmpty(r.get("kurs")), fmtAmountOrEmpty(r.get("umsatzbetrag")), fmtAmountOrEmpty(r.get("gebuehren")), fmtAmountOrEmpty(r.get("steuern")), nvl(r.get("referenz"), ""));
            }
        }
        return sw.toString();
    }

    private String stableDatasetId(Path source, String kind, String raw, Map<String, Integer> occurrences) {
        String row = raw == null ? "" : raw;
        int occurrence = occurrences.merge(row, 1, Integer::sum);
        Path sorted = workspace.sortedDir().toAbsolutePath().normalize();
        Path normalizedSource = source.toAbsolutePath().normalize();
        String sourceKey = normalizedSource.startsWith(sorted)
                ? sorted.relativize(normalizedSource).toString().replace('\\', '/')
                : source.getFileName().toString();
        return HashUtil.sha256(sourceKey + "|" + kind + "|" + row + "|" + occurrence);
    }

    private String fallbackBookingRaw(Map<String, String> row) {
        return fallbackIdentity(
                nvl(row.get("waehrung"), "EUR"), nvl(row.get("seite"), ""), nvl(row.get("hinweis"), ""),
                fmtDateOrEmpty(row.get("buchungsdatum")), fmtDateOrEmpty(row.get("wertstellung")),
                nvl(row.get("buchungsart"), ""), nvl(row.get("beschreibung"), ""),
                nvl(row.get("gegenkonto_iban"), ""), nvl(row.get("gegenkonto_name"), ""),
                fmtAmountOrEmpty(row.get("betrag")), nvl(row.get("richtung"), ""),
                fmtAmountOrEmpty(row.get("saldo")), nvl(row.get("referenz"), ""));
    }

    private String fallbackBookingRaw(org.apache.commons.csv.CSVRecord row) {
        return fallbackIdentity(
                csvValue(row, "waehrung"), csvValue(row, "quellseite"), csvValue(row, "extraktionshinweis"),
                csvValue(row, "buchungsdatum"), csvValue(row, "wertstellungsdatum"),
                csvValue(row, "buchungsart"), csvValue(row, "beschreibung"),
                csvValue(row, "gegenkonto_iban"), csvValue(row, "gegenkonto_name"),
                csvValue(row, "betrag"), csvValue(row, "betrag_richtung"),
                csvValue(row, "saldo_nach_buchung"), csvValue(row, "referenz"));
    }

    private String fallbackIdentity(String... values) {
        StringBuilder identity = new StringBuilder();
        for (String value : values) {
            String part = value == null ? "" : value;
            identity.append(part.length()).append(':').append(part);
        }
        return identity.toString();
    }

    private String csvValue(org.apache.commons.csv.CSVRecord row, String header) {
        return row.isMapped(header) ? row.get(header) : "";
    }

    private List<Map<String, String>> parseBookings(String text) {
        List<Map<String, String>> rows = new ArrayList<>();
        if (text == null) return rows;
        String[] lines = text.split("\\R");
        boolean inSection = false;
        String[] header = null;
        for (String line : lines) {
            String t = line.trim();
            if (t.equalsIgnoreCase("---BUCHUNGEN---")) { inSection = true; header = null; continue; }
            if (t.equalsIgnoreCase("---ENDE---")) { inSection = false; header = null; continue; }
            if (!inSection || t.isEmpty()) continue;
            if (t.startsWith("#")) continue;
            if (header == null) { header = splitSemi(t); continue; }
            String[] cols = splitSemi(t);
            Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < header.length && i < cols.length; i++) {
                String value = cols[i].trim();
                row.put(canonicalBookingKey(header[i], value), value);
            }
            row.put("raw", t);
            rows.add(row);
        }
        return rows;
    }

    private ParsedDepot parseDepot(String text) {
        List<Map<String, String>> positions = new ArrayList<>();
        List<Map<String, String>> ums = new ArrayList<>();
        if (text == null) return new ParsedDepot(positions, ums);
        String[] lines = text.split("\\R");
        String section = "";
        String[] header = null;
        for (String line : lines) {
            String t = line.trim();
            if (t.equalsIgnoreCase("---BESTAENDE---")) { section = "best"; header = null; continue; }
            if (t.equalsIgnoreCase("---UMSAETZE---")) { section = "ums"; header = null; continue; }
            if (t.equalsIgnoreCase("---ENDE---")) { section = ""; header = null; continue; }
            if (section.isEmpty() || t.isEmpty() || t.startsWith("#")) continue;
            if (header == null) { header = splitSemi(t); continue; }
            String[] cols = splitSemi(t);
            Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < header.length && i < cols.length; i++) row.put(normalizeKey(header[i]), cols[i].trim());
            row.put("raw", t);
            if ("best".equals(section)) positions.add(row); else ums.add(row);
        }
        return new ParsedDepot(positions, ums);
    }

    private int interpretAllConverted() {
        int count = 0;
        for (Path csv : listFilesRecursive(workspace.convertedDir(), ".csv")) {
            try {
                if (interpretOne(csv, false)) count++;
            } catch (Exception e) {
                log.warn("Interpretation fehlgeschlagen {}: {}", csv.getFileName(), e.toString());
                try { markInterpretationClarification(workspace.convertedDir().relativize(csv), "Interpretation fehlgeschlagen: " + safeMsg(e)); } catch (Exception ignored) {}
                statusStore.add(new StageStatus("Stufe4", csv.getFileName().toString(), "FEHLER", safeMsg(e), null));
            }
        }
        return count;
    }

    private boolean interpretOne(Path convertedCsv) throws IOException { return interpretOne(convertedCsv, false); }

    private boolean interpretOne(Path convertedCsv, boolean force) throws IOException {
        Path relative = workspace.convertedDir().relativize(convertedCsv);
        Path out = workspace.interpretedDir().resolve(relative);
        if (!force && Files.exists(out)) return false;
        Files.createDirectories(out.getParent());

        List<String> lines = Files.readAllLines(convertedCsv);
        if (lines.isEmpty()) {
            FileUtil.writeAtomically(out, "");
            clearInterpretationClarification(relative);
            return true;
        }
        // Parse CSV minimally by using commons-csv
        String content = Files.readString(convertedCsv);
        List<org.apache.commons.csv.CSVRecord> records;
        org.apache.commons.csv.CSVFormat fmt = CSVFormat.DEFAULT.builder().setDelimiter(';').setHeader().setSkipHeaderRecord(true).build();
        try (java.io.Reader r = new java.io.StringReader(content)) {
            records = fmt.parse(r).getRecords();
        }

        boolean isBestand = convertedCsv.getFileName().toString().endsWith("_bestaende.csv");
        boolean isDepotUmsatz = convertedCsv.getFileName().toString().endsWith("_umsaetze.csv");
        String csv;
        if (isBestand) csv = renderInterpretedDepotBestand(records);
        else if (isDepotUmsatz) csv = renderInterpretedDepotUmsatz(records);
        else csv = renderInterpretedBooking(records);

        FileUtil.writeAtomically(out, csv);
        clearInterpretationClarification(relative);
        statusStore.add(new StageStatus("Stufe4", convertedCsv.getFileName().toString(), "OK", "Interpretiert (" + records.size() + " Zeilen, Ollama immer verwendet)", rel(out)));
        return true;
    }

    private String renderInterpretedBooking(List<org.apache.commons.csv.CSVRecord> records) throws IOException {
        String[] header = {"datensatz_id","schema_version","quelle_datei","bank","kontotyp","iban","kontoinhaber","buchungsdatum","wertstellungsdatum","monat","jahr","betrag","betrag_abs","betrag_vorzeichen","saldo_nach_buchung","waehrung","buchungsart","beschreibung_raw","gegenpartei_raw","gegenpartei_normalisiert","verwendungszweck_normalisiert","kategorie_haupt","kategorie_unter","buchungstyp","steuerrelevant","zinssatz_pa","prognose_satz_pa","prognose_quelle","konfidenz","klassifikation_quelle","modell_oder_regel","interpretationszeitpunkt","override_aktiv","rohdaten"};
        StringWriter sw = new StringWriter();
        java.util.Map<String, OllamaService.ClassificationResult> llmCache = new java.util.HashMap<>();
        try (CSVPrinter p = new CSVPrinter(sw, CSVFormat.DEFAULT.builder().setDelimiter(';').setHeader(header).build())) {
            for (org.apache.commons.csv.CSVRecord r : records) {
                String buchungsdatum = fmtDateOrEmpty(get(r, "buchungsdatum"));
                LocalDate d = parseIsoDate(buchungsdatum);
                String month = d != null ? String.format("%02d", d.getMonthValue()) : "";
                String year = d != null ? String.valueOf(d.getYear()) : "";
                String rawDesc = get(r, "beschreibung");
                String cpRaw = get(r, "gegenkonto_name");
                String cpNorm = normalizeParty(cpRaw);
                String amountStr = get(r, "betrag");
                String direction = get(r, "betrag_richtung");
                Double amount = parseAmount(amountStr);
                String sign = resolveSign(amount, direction, rawDesc);
                double abs = amount == null ? 0.0 : Math.abs(amount);
                String ruleBuchungstyp = classifyBookingType(rawDesc, get(r, "buchungsart"), sign);
                String ruleKat = classifyCategory(rawDesc, ruleBuchungstyp);
                String buchungstyp = ruleBuchungstyp;
                String kat = ruleKat;
                String source = "regel";
                String modelOrRule = "rules-v1";
                double confidence = "Sonstiges".equals(kat) ? 0.55 : 0.75;
                String cpNormFinal = cpNorm;
                // REQ-ST4-005: Ollama wird für die Interpretation immer verwendet (validiert, mit Regel-Fallback/Guardrails)
                String cacheKey = (normalizeParty(rawDesc) + "|" + normalizeParty(cpRaw) + "|" + sign + "|" + buchungstyp).toLowerCase(Locale.ROOT);
                OllamaService.ClassificationResult llm = llmCache.get(cacheKey);
                if (llm == null) {
                    llm = ollamaService.classifyBooking(rawDesc, cpRaw, amountStr, buchungstyp);
                    llmCache.put(cacheKey, llm);
                }
                if (llm.ok()) {
                    boolean llmUsed = false;
                    boolean ruleIsSpecific = !"Sonstiges".equals(ruleKat) && !"unkategorisiert".equals(ruleKat);
                    if (llm.kategorieHaupt() != null && !llm.kategorieHaupt().isBlank()) {
                        String llmKat = llm.kategorieHaupt();
                        if (!CategoryService.BASELINE_CATEGORIES.contains(llmKat)
                                && !categoryService.activeNames().contains(llmKat)) {
                            try { categoryService.propose(llmKat, llm.begruendung(), "llm"); }
                            catch (Exception ignored) { llmKat = "unkategorisiert"; }
                        }
                        boolean llmIsSpecific = !"Sonstiges".equals(llmKat) && !"unkategorisiert".equals(llmKat);
                        if (llmIsSpecific && (!ruleIsSpecific || (!isStrongRuleCategory(ruleKat) && llm.konfidenz() >= 0.5))) {
                            kat = llmKat;
                            llmUsed = true;
                        }
                    }
                    boolean ruleTypeSpecific = !"Sonstiges".equals(ruleBuchungstyp);
                    boolean llmTypeSpecific = llm.buchungstyp() != null && !llm.buchungstyp().isBlank() && !"Sonstiges".equals(llm.buchungstyp());
                    if (llmTypeSpecific && (!ruleTypeSpecific || (!isStrongRuleBookingType(ruleBuchungstyp) && llm.konfidenz() >= 0.5))) {
                        buchungstyp = llm.buchungstyp();
                        llmUsed = true;
                    }
                    if (llm.gegenparteiNormalisiert() != null && !llm.gegenparteiNormalisiert().isBlank()
                            && !"Sonstiges".equals(llm.gegenparteiNormalisiert())) {
                        cpNormFinal = normalizeParty(llm.gegenparteiNormalisiert());
                        llmUsed = true;
                    }
                    if (llmUsed) {
                        source = "llm";
                        modelOrRule = llm.modell() == null ? "" : llm.modell();
                        confidence = llm.konfidenz();
                    } else {
                        source = "regel+llm";
                        modelOrRule = "rules-v1+llm-validated";
                        confidence = Math.max(confidence, llm.konfidenz());
                    }
                } else {
                    if ("Sonstiges".equals(kat)) {
                        kat = "unkategorisiert";
                        modelOrRule = "rules-v1+llm-unavailable";
                        confidence = 0.20;
                    } else {
                        modelOrRule = "rules-v1+llm-unavailable";
                        confidence = Math.min(confidence, 0.60);
                    }
                    source = "regel";
                }
                String kontoTyp = get(r, "kontotyp");
                String iban = get(r, "iban");
                String prognoseSatz = prognoseSatzFor(kontoTyp, buchungstyp);
                String zinssatz = "";
                if (isInterestBooking(buchungstyp, rawDesc)
                        && ("Tagesgeld".equalsIgnoreCase(kontoTyp) || "Festgeld".equalsIgnoreCase(kontoTyp))) {
                    zinssatz = manualRateAt(iban, d);
                }
                String datensatzId = get(r,"datensatz_id");
                var ovr = overridesService.bookingOverride(datensatzId);
                boolean overrideAktiv = false;
                if (ovr.getOrDefault("kategorie_haupt", "").trim().length() > 0) { kat = ovr.get("kategorie_haupt").trim(); overrideAktiv = true; source = "manuell"; modelOrRule = "override"; confidence = 1.0; }
                if (ovr.getOrDefault("gegenpartei_normalisiert", "").trim().length() > 0) { cpNormFinal = normalizeParty(ovr.get("gegenpartei_normalisiert")); overrideAktiv = true; source = "manuell"; modelOrRule = "override"; confidence = 1.0; }
                p.printRecord(datensatzId, SCHEMA_VERSION, get(r,"quelle_datei"), get(r,"bank"), kontoTyp, iban, get(r,"kontoinhaber"),
                        buchungsdatum, fmtDateOrEmpty(get(r,"wertstellung")), month, year, fmtAmountOrEmpty(amountStr), fmtNum(abs), sign,
                        fmtAmountOrEmpty(get(r,"saldo_nach_buchung")), get(r,"waehrung"), get(r,"buchungsart"),
                        rawDesc, cpRaw, cpNormFinal, normalizePurpose(rawDesc), kat, "", buchungstyp, isTaxRelevant(buchungstyp) ? "true" : "false",
                        zinssatz, prognoseSatz, "regel", fmtNum(confidence), source, modelOrRule, java.time.Instant.now().toString(), String.valueOf(overrideAktiv), get(r,"rohdaten"));
            }
        }
        return sw.toString();
    }

    private String renderInterpretedDepotBestand(List<org.apache.commons.csv.CSVRecord> records) throws IOException {
        String[] header = {"datensatz_id","schema_version","quelle_datei","bank","kontotyp","iban","kontoinhaber","stichtag","monat","jahr","isin","wertpapiername","stueckzahl","kurs","kursdatum","marktwert","waehrung","kategorie_haupt","kategorie_unter","prognose_satz_pa","prognose_quelle","konfidenz","klassifikation_quelle","modell_oder_regel","interpretationszeitpunkt","override_aktiv","rohdaten"};
        StringWriter sw = new StringWriter();
        java.util.Map<String, OllamaService.ClassificationResult> llmCache = new java.util.HashMap<>();
        try (CSVPrinter p = new CSVPrinter(sw, CSVFormat.DEFAULT.builder().setDelimiter(';').setHeader(header).build())) {
            for (org.apache.commons.csv.CSVRecord r : records) {
                LocalDate d = parseIsoDate(get(r,"auszugsdatum"));
                p.printRecord(get(r,"datensatz_id"), SCHEMA_VERSION, get(r,"quelle_datei"), get(r,"bank"), get(r,"kontotyp"), get(r,"iban"), get(r,"kontoinhaber"),
                        get(r,"auszugsdatum"), d!=null?String.format("%02d",d.getMonthValue()):"", d!=null?String.valueOf(d.getYear()):"",
                        get(r,"isin"), get(r,"wertpapiername"), get(r,"stueckzahl"), get(r,"kurs"), get(r,"kursdatum"), get(r,"marktwert"), get(r,"waehrung"),
                        "Kapitalerträge", "Depotbestand", "", "regel", "0.60", "regel", "rules-v1", java.time.Instant.now().toString(), "false", get(r,"rohdaten"));
            }
        }
        return sw.toString();
    }

    private String renderInterpretedDepotUmsatz(List<org.apache.commons.csv.CSVRecord> records) throws IOException {
        String[] header = {"datensatz_id","schema_version","quelle_datei","bank","kontotyp","iban","kontoinhaber","buchungsdatum","monat","jahr","umsatzart","isin","wertpapiername","stueckzahl","kurs","umsatzbetrag","betrag_abs","betrag_vorzeichen","gebuehren","steuern","waehrung","beschreibung_raw","gegenpartei_normalisiert","kategorie_haupt","kategorie_unter","buchungstyp","steuerrelevant","prognose_satz_pa","prognose_quelle","konfidenz","klassifikation_quelle","modell_oder_regel","interpretationszeitpunkt","override_aktiv","rohdaten"};
        StringWriter sw = new StringWriter();
        java.util.Map<String, OllamaService.ClassificationResult> llmCache = new java.util.HashMap<>();
        try (CSVPrinter p = new CSVPrinter(sw, CSVFormat.DEFAULT.builder().setDelimiter(';').setHeader(header).build())) {
            for (org.apache.commons.csv.CSVRecord r : records) {
                LocalDate d = parseIsoDate(get(r,"valuta_datum"));
                String umsatzart = get(r,"umsatzart");
                Double amount = parseAmount(get(r,"umsatzbetrag"));
                String sign = amount != null && amount < 0 ? "-" : "+";
                String typ = classifyDepotUmsatzType(umsatzart);
                String kat = switch (typ) {
                    case "Dividende", "Zins", "Kapitalertrag" -> "Kapitalerträge";
                    case "Steuer" -> "Steuern";
                    case "Gebühr" -> "Gebühren";
                    default -> "Kapitalerträge";
                };
                p.printRecord(get(r,"datensatz_id"), SCHEMA_VERSION, get(r,"quelle_datei"), get(r,"bank"), get(r,"kontotyp"), get(r,"iban"), get(r,"kontoinhaber"),
                        get(r,"valuta_datum"), d!=null?String.format("%02d",d.getMonthValue()):"", d!=null?String.valueOf(d.getYear()):"",
                        umsatzart, get(r,"isin"), get(r,"wertpapiername"), get(r,"stueckzahl"), get(r,"kurs"), get(r,"umsatzbetrag"),
                        fmtNum(amount==null?0.0:Math.abs(amount)), sign, get(r,"gebuehren"), get(r,"steuern"), get(r,"waehrung"),
                        umsatzart + " " + get(r,"wertpapiername"), normalizeParty(get(r,"wertpapiername")), kat, umsatzart, typ,
                        "true".equalsIgnoreCase(isTaxRelevant(typ)?"true":"false")?"true":"false", "", "regel", "0.65", "regel", "rules-v1", java.time.Instant.now().toString(), "false", get(r,"rohdaten"));
            }
        }
        return sw.toString();
    }

    // ---- helpers ----
    private String prognoseSatzFor(String kontotyp, String buchungstyp) {
        if ("Tagesgeld".equalsIgnoreCase(kontotyp) || "Festgeld".equalsIgnoreCase(kontotyp)) return ""; // computed at account level later
        if ("Giro".equalsIgnoreCase(kontotyp) || "Verrechnungskonto".equalsIgnoreCase(kontotyp)) return "0.00";
        if ("Depot".equalsIgnoreCase(kontotyp)) return ""; // computed at account level later
        return "0.00";
    }

    private boolean isInterestBooking(String buchungstyp, String desc) {
        String l = ((desc == null ? "" : desc) + " " + buchungstyp).toLowerCase(Locale.ROOT);
        return l.contains("zins") || l.contains("interest");
    }

    private String classifyBookingType(String desc, String buchungsart, String sign) {
        String l = ((desc == null ? "" : desc) + " " + (buchungsart == null ? "" : buchungsart)).toLowerCase(Locale.ROOT);
        if (l.contains("zinsen") || l.contains("zinsgutschrift") || l.contains("habenzins")) return "Zins";
        if (l.contains("dividende")) return "Dividende";
        if (l.contains("steuer") || l.contains("kapitalertragsteuer") || l.contains("solidar")) return "Steuer";
        if (l.contains("gebühr") || l.contains("entgelt") || l.contains("gebuehr")) return "Gebühr";
        if (l.contains("umbuchung") || l.contains("übertrag") || l.contains("uebertrag")) return "Umbuchung";
        if ("-".equals(sign)) return "Ausgabe";
        if ("+".equals(sign)) return "Einnahme";
        return "Sonstiges";
    }

    private String classifyCategory(String desc, String buchungstyp) {
        String l = desc == null ? "" : desc.toLowerCase(Locale.ROOT);
        if ("Zins".equals(buchungstyp) || "Dividende".equals(buchungstyp) || "Kapitalertrag".equals(buchungstyp)) return "Kapitalerträge";
        if ("Steuer".equals(buchungstyp)) return "Steuern";
        if ("Gebühr".equals(buchungstyp)) return "Gebühren";
        if ("Umbuchung".equals(buchungstyp)) return "Umbuchung";
        if (l.contains("aldi") || l.contains("rewe") || l.contains("edeka") || l.contains("lidl") || l.contains("netto")) return "Lebensmittel";
        if (l.contains("miete") || l.contains("vermieter")) return "Wohnen";
        if (l.contains("strom") || l.contains("gas") || l.contains("wasser") || l.contains("stadtwerk") || l.contains("versorger")) return "Versorger";
        if (l.contains("versicherung")) return "Versicherungen";
        if (l.contains("gehalt") || l.contains("lohn") || l.contains("besoldung")) return "Einkommen";
        if (l.contains("apotheke") || l.contains("arzt")) return "Gesundheit";
        if (l.contains("tanken") || l.contains("shell") || l.contains("aral") || l.contains("bahn") || l.contains("deutsche bahn")) return "Mobilität";
        if (l.contains("telekom") || l.contains("vodafone") || l.contains("o2") || l.contains("spotify") || l.contains("netflix")) return "Abos/Kommunikation";
        if (l.contains("kino") || l.contains("museum") || l.contains("fitness") || l.contains("sport") || l.contains("freizeit")) return "Freizeit";
        if (l.contains("amazon") || l.contains("ikea") || l.contains("kleidung") || l.contains("shop") || l.contains("zalando")) return "Shopping";
        // REQ-CAT-001/002: lokal erweiterte Kategorien per Namens-/Musterabgleich in der Regelklassifikation
        for (String kat : categoryService.activeNames()) {
            if (CategoryService.BASELINE_CATEGORIES.contains(kat)) continue;
            String key = kat.toLowerCase(Locale.ROOT).replace('/', ' ').trim();
            if (key.length() >= 4 && l.contains(key)) return kat;
        }
        if ("Einnahme".equals(buchungstyp)) return "Einkommen";
        return "Sonstiges";
    }

    private String classifyDepotUmsatzType(String umsatzart) {
        String l = umsatzart == null ? "" : umsatzart.toLowerCase(Locale.ROOT);
        if (l.contains("divid")) return "Dividende";
        if (l.contains("zins")) return "Zins";
        if (l.contains("kauf")) return "Kauf";
        if (l.contains("verkauf")) return "Verkauf";
        if (l.contains("steuer")) return "Steuer";
        if (l.contains("gebühr") || l.contains("gebuehr")) return "Gebühr";
        return "Sonstiges";
    }

    private boolean isStrongRuleCategory(String kat) {
        return java.util.Set.of("Kapitalerträge", "Steuern", "Gebühren", "Umbuchung").contains(kat);
    }

    private boolean isStrongRuleBookingType(String t) {
        return java.util.Set.of("Zins", "Dividende", "Steuer", "Gebühr", "Umbuchung").contains(t);
    }

    private boolean isTaxRelevant(String buchungstyp) {
        return "Zins".equals(buchungstyp) || "Dividende".equals(buchungstyp) || "Kapitalertrag".equals(buchungstyp) || "Steuer".equals(buchungstyp);
    }

    private String resolveSign(Double amount, String direction, String desc) {
        if (direction != null) {
            String d = direction.trim().toLowerCase(Locale.ROOT);
            if (d.equals("soll") || d.equals("debit") || d.equals("-") || d.equals("ausgabe")) return "-";
            if (d.equals("haben") || d.equals("credit") || d.equals("+") || d.equals("eingang") || d.equals("einnahme")) return "+";
        }
        if (amount != null) return amount < 0 ? "-" : "+";
        return "";
    }

    private Double parseAmount(String value) {
        if (value == null || value.isBlank()) return null;
        String v = value.trim().replace("€", "").replace(" ", "");
        // support 1.234,56 and 1234.56
        boolean hasComma = v.contains(",");
        boolean hasDot = v.contains(".");
        if (hasComma && hasDot) {
            if (v.lastIndexOf(',') > v.lastIndexOf('.')) { v = v.replace(".", ""); v = v.replace(",", "."); }
            else { v = v.replace(",", ""); }
        } else if (hasComma) {
            v = v.replace(".", "");
            v = v.replace(",", ".");
        }
        try { return Double.parseDouble(v); } catch (NumberFormatException e) { return null; }
    }

    private LocalDate parseIsoDate(String value) {
        if (value == null || value.isBlank()) return null;
        try { return LocalDate.parse(value.trim(), ISO); } catch (Exception ignored) {}
        try { return LocalDate.parse(value.trim(), DateTimeFormatter.ofPattern("dd.MM.yyyy")); } catch (Exception ignored) {}
        return null;
    }

    private String normalizeParty(String in) {
        if (in == null) return "";
        String s = in.trim();
        if (s.isEmpty()) return "";
        s = s.replaceAll("\\s+", " ");
        return s;
    }

    private String normalizePurpose(String in) {
        if (in == null) return "";
        return in.trim().replaceAll("\\s+", " ");
    }

    private List<Path> listFilesRecursive(Path dir, String suffix) {
        if (!Files.exists(dir)) return List.of();
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(suffix))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            log.warn("Kann Verzeichnis nicht lesen {}: {}", dir, e.toString());
            return List.of();
        }
    }

    private AccountType inferTypeFromPath(Path p) {
        Path sortedDir = workspace.sortedDir().toAbsolutePath().normalize();
        Path source = p.toAbsolutePath().normalize();
        if (!source.startsWith(sortedDir)) return null;
        Path relative = sortedDir.relativize(source);
        // Sorted/<Bank>/<Typ>/<IBAN>_<Kontoinhaber>/<Datei>; ancestor names and filenames are not type evidence.
        return relative.getNameCount() >= 2 ? AccountType.fromLabel(relative.getName(1).toString()) : null;
    }

    private String bankFromSortedPath(Path relative) {
        return relative.getNameCount() > 0
                ? relative.getName(0).toString().replace('_', ' ')
                : "";
    }

    private String canonicalBookingKey(String header, String value) {
        String key = normalizeKey(header);
        if ("gegenkontoname".equals(key)) return "gegenkonto_name";
        if ("gegenkontoiban".equals(key)) return "gegenkonto_iban";
        if ("gegenkonto".equals(key)) {
            String compact = value == null ? "" : value.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
            return compact.matches("[A-Z]{2}\\d{2}[A-Z0-9]{10,30}")
                    ? "gegenkonto_iban" : "gegenkonto_name";
        }
        return key;
    }

    private String extension(String name) {
        int i = name.lastIndexOf('.');
        return i >= 0 ? name.substring(i) : "";
    }

    private String stripExt(String name) {
        int i = name.lastIndexOf('.');
        return i >= 0 ? name.substring(0, i) : name;
    }

    private Path nextConflict(Path dir, String baseName, String ext) {
        int n = 1;
        while (true) {
            Path c = dir.resolve(baseName + "_konflikt_" + n + ext);
            if (!Files.exists(c)) return c;
            n++;
        }
    }

    private String fmtDate(LocalDate d) { return d == null ? "" : d.format(ISO); }
    private String fmtDateOrEmpty(String value) {
        if (value == null || value.isBlank()) return "";
        LocalDate d = parseIsoDate(value);
        return d != null ? fmtDate(d) : value.trim();
    }
    private String fmtAmountOrEmpty(String value) {
        if (value == null || value.isBlank()) return "";
        Double a = parseAmount(value);
        return a != null ? fmtNum(a) : value.trim();
    }
    private String manualRateAt(String iban, LocalDate date) {
        if (iban == null || iban.isBlank() || date == null) return "";
        var rate = overridesService.manualRatePaForDate(iban, date);
        return rate.isPresent() ? fmtNum(rate.getAsDouble()) : "";
    }
    private String n(String v) { return v == null ? "" : v; }
    private String nvl(String v, String def) { return (v == null || v.isBlank()) ? def : v; }
    private String fmtNum(double v) { return String.format(Locale.US, "%.2f", v); }
    private String safeMsg(Exception e) { String m = e.getMessage(); return m == null ? e.getClass().getSimpleName() : e.getClass().getSimpleName() + ": " + m; }

    private boolean isBlank(String s) { return s == null || s.isBlank(); }

    private LocalDate parseIsoDateSafe(String s) {
        try {
            if (s == null || s.isBlank()) return null;
            return LocalDate.parse(s.trim());
        } catch (Exception e) {
            return null;
        }
    }
    private String rel(Path p) { try { return workspace.baseDir().relativize(p.toAbsolutePath().normalize()).toString(); } catch (Exception e) { return p.toString(); } }
    private String get(org.apache.commons.csv.CSVRecord r, String col) { return r.isMapped(col) && r.get(col) != null ? r.get(col) : ""; }
    private String[] splitSemi(String line) { return line.split(";", -1); }
    private String normalizeKey(String k) { return k.trim().toLowerCase(Locale.ROOT).replace(" ", "_").replace("-", "_"); }
    private String flatten(Map<String,String> row) { return String.join(" | ", row.values()); }
    private String firstNonBlank(String a, String b) { return (a != null && !a.isBlank()) ? a : (b == null ? "" : b); }

    private enum StageOutcome { OK, SKIPPED, CLARIFICATION }

    public record PipelineRunSummary(boolean accepted, String message, int processed, int converted, int interpreted) {}
    public record ParsedDepot(List<Map<String, String>> positions, List<Map<String, String>> transactions) {}
}
