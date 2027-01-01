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
        Path clar = workspace.sortedDir().resolve("_Klaerung_noetig");
        Path src = clar.resolve(fileName).normalize();
        if (!src.startsWith(clar) || !Files.exists(src)) throw new IllegalArgumentException("Datei nicht gefunden");
        AccountType t = AccountType.fromLabel(type);
        if (t == null) throw new IllegalArgumentException("Ungueltiger Kontotyp");

        if (learnMapping) {
            try {
                String text = pdfTextExtractor.extractText(src);
                mappingService.learnFromConfirmation(text, fileName, bank, type, iban, accountHolder, statementDate);
                statusStore.add(new StageStatus("Mapping", fileName, "OK", "Mapping-Profil aus Klaerung gelernt/aktualisiert", null));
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
    private int convertAllSorted() {
        int count = 0;
        for (Path pdf : listFilesRecursive(workspace.sortedDir(), ".pdf")) {
            if (pdf.toString().contains("_Klaerung_noetig")) continue;
            try {
                if (convertOne(pdf)) count++;
            } catch (Exception e) {
                log.warn("Konvertierung fehlgeschlagen {}: {}", pdf.getFileName(), e.toString());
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
        AccountType type = meta.type() != null ? meta.type() : inferTypeFromPath(sortedPdf);
        if (type == null) type = AccountType.GIRO;

        if (type == AccountType.DEPOT) {
            Path best = outDir.resolve(baseName + "_bestaende.csv");
            Path ums = outDir.resolve(baseName + "_umsaetze.csv");
            boolean needBest = !Files.exists(best);
            boolean needUms = !Files.exists(ums);
            if (!needBest && !needUms) return false;
            ParsedDepot depot = parseDepot(text);
            if (needBest) {
                FileUtil.writeAtomically(best, renderDepotBestand(meta, sortedPdf, depot.positions(), type));
                statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "OK", "Depot-Bestände CSV erzeugt", rel(best)));
            }
            if (needUms) {
                FileUtil.writeAtomically(ums, renderDepotUmsaetze(meta, sortedPdf, depot.transactions(), type));
                statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "OK", "Depot-Umsätze CSV erzeugt", rel(ums)));
            }
            return needBest || needUms;
        } else {
            Path out = outDir.resolve(baseName + ".csv");
            if (Files.exists(out)) return false;
            List<Map<String, String>> rows = parseBookings(text);
            FileUtil.writeAtomically(out, renderBookingCsv(meta, sortedPdf, rows, type));
            statusStore.add(new StageStatus("Stufe3", sortedPdf.getFileName().toString(), "OK", "CSV erzeugt (" + rows.size() + " Zeilen)", rel(out)));
            return true;
        }
    }

    private String renderBookingCsv(DocumentMetadata meta, Path source, List<Map<String, String>> rows, AccountType type) throws IOException {
        String[] header = {"datensatz_id","schema_version","quelle_datei","bank","kontotyp","iban","kontoinhaber","auszugsdatum","waehrung","quellseite","extraktionshinweis","rohdaten",
                "buchungsdatum","wertstellungsdatum","buchungsart","beschreibung","gegenkonto_iban","gegenkonto_name","betrag","betrag_richtung","saldo_nach_buchung","referenz"};
        StringWriter sw = new StringWriter();
        try (CSVPrinter p = new CSVPrinter(sw, CSVFormat.DEFAULT.builder().setDelimiter(';').setHeader(header).build())) {
            int i = 0;
            for (Map<String, String> r : rows) {
                i++;
                String raw = r.getOrDefault("raw", flatten(r));
                String id = HashUtil.sha256(source.getFileName() + "|" + i + "|" + raw);
                p.printRecord(id, SCHEMA_VERSION, source.getFileName().toString(), n(meta.bank()), type.label(), n(meta.iban()), n(meta.accountHolder()), fmtDate(meta.statementDate()), nvl(r.get("waehrung"), "EUR"), nvl(r.get("seite"), ""), nvl(r.get("hinweis"), ""), raw,
                        fmtDateOrEmpty(r.get("buchungsdatum")), fmtDateOrEmpty(r.get("wertstellung")), nvl(r.get("buchungsart"), ""), nvl(r.get("beschreibung"), ""), nvl(r.get("gegenkonto_iban"), ""), nvl(r.get("gegenkonto_name"), ""), fmtAmountOrEmpty(r.get("betrag")), nvl(r.get("richtung"), ""), fmtAmountOrEmpty(r.get("saldo")), nvl(r.get("referenz"), ""));
            }
            if (rows.isEmpty()) {
                // no rows extracted: keep a trace row
                String raw = "KEINE_BUCHUNGEN_ERKANNT";
                String id = HashUtil.sha256(source.getFileName() + "|0|" + raw);
                p.printRecord(id, SCHEMA_VERSION, source.getFileName().toString(), n(meta.bank()), type.label(), n(meta.iban()), n(meta.accountHolder()), fmtDate(meta.statementDate()), "EUR", "", "Keine Buchungszeilen erkannt", raw,
                        "", "", "", "", "", "", "", "", "", "");
            }
        }
        return sw.toString();
    }

    private String renderDepotBestand(DocumentMetadata meta, Path source, List<Map<String, String>> rows, AccountType type) throws IOException {
        String[] header = {"datensatz_id","schema_version","quelle_datei","bank","kontotyp","iban","kontoinhaber","auszugsdatum","waehrung","quellseite","extraktionshinweis","rohdaten",
                "valuta_datum","isin","wertpapiername","stueckzahl","kurs","kursdatum","marktwert"};
        StringWriter sw = new StringWriter();
        try (CSVPrinter p = new CSVPrinter(sw, CSVFormat.DEFAULT.builder().setDelimiter(';').setHeader(header).build())) {
            int i = 0;
            for (Map<String, String> r : rows) {
                i++;
                String raw = r.getOrDefault("raw", flatten(r));
                String id = HashUtil.sha256(source.getFileName() + "|bestand|" + i + "|" + raw);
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
            int i = 0;
            for (Map<String, String> r : rows) {
                i++;
                String raw = r.getOrDefault("raw", flatten(r));
                String id = HashUtil.sha256(source.getFileName() + "|umsatz|" + i + "|" + raw);
                p.printRecord(id, SCHEMA_VERSION, source.getFileName().toString(), n(meta.bank()), type.label(), n(meta.iban()), n(meta.accountHolder()), fmtDate(meta.statementDate()), nvl(r.get("waehrung"), "EUR"), nvl(r.get("seite"), ""), "", raw,
                        fmtDateOrEmpty(r.get("valuta_datum")), nvl(r.get("umsatzart"), ""), nvl(r.get("isin"), ""), nvl(r.get("wertpapiername"), ""), fmtAmountOrEmpty(r.get("stueckzahl")), fmtAmountOrEmpty(r.get("kurs")), fmtAmountOrEmpty(r.get("umsatzbetrag")), fmtAmountOrEmpty(r.get("gebuehren")), fmtAmountOrEmpty(r.get("steuern")), nvl(r.get("referenz"), ""));
            }
        }
        return sw.toString();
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
                row.put(normalizeKey(header[i]), cols[i].trim());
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
                if (interpretOne(csv)) count++;
            } catch (Exception e) {
                log.warn("Interpretation fehlgeschlagen {}: {}", csv.getFileName(), e.toString());
                statusStore.add(new StageStatus("Stufe4", csv.getFileName().toString(), "FEHLER", safeMsg(e), null));
            }
        }
        return count;
    }

    private boolean interpretOne(Path convertedCsv) throws IOException {
        Path relative = workspace.convertedDir().relativize(convertedCsv);
        Path out = workspace.interpretedDir().resolve(relative);
        if (Files.exists(out)) return false;
        Files.createDirectories(out.getParent());

        List<String> lines = Files.readAllLines(convertedCsv);
        if (lines.isEmpty()) {
            FileUtil.writeAtomically(out, "");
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
        statusStore.add(new StageStatus("Stufe4", convertedCsv.getFileName().toString(), "OK", "Interpretiert (" + records.size() + " Zeilen)", rel(out)));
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
                String cpNorm = normalizeParty(firstNonBlank(cpRaw, rawDesc));
                String amountStr = get(r, "betrag");
                String direction = get(r, "betrag_richtung");
                Double amount = parseAmount(amountStr);
                String sign = resolveSign(amount, direction, rawDesc);
                double abs = amount == null ? 0.0 : Math.abs(amount);
                String buchungstyp = classifyBookingType(rawDesc, get(r, "buchungsart"), sign);
                String kat = classifyCategory(rawDesc, buchungstyp);
                String source = "regel";
                String modelOrRule = "rules-v1";
                double confidence = "Sonstiges".equals(kat) ? 0.55 : 0.75;
                String cpNormFinal = cpNorm;
                // REQ-CAT-008: rule result wins over LLM proposal; LLM only fills gaps.
                if ("Sonstiges".equals(kat) || "Sonstiges".equals(buchungstyp)) {
                    String cacheKey = (normalizeParty(rawDesc) + "|" + normalizeParty(cpRaw) + "|" + sign + "|" + buchungstyp).toLowerCase(Locale.ROOT);
                    OllamaService.ClassificationResult llm = llmCache.get(cacheKey);
                    if (llm == null) {
                        llm = ollamaService.classifyBooking(rawDesc, cpRaw, amountStr, buchungstyp);
                        llmCache.put(cacheKey, llm);
                    }
                    if (llm.ok()) {
                        if ("Sonstiges".equals(kat)) {
                            kat = llm.kategorieHaupt();
                            // REQ-CAT-002/007: neue Kategorie lokal persistieren, Grund/Beleg ablegen
                            if (!CategoryService.BASELINE_CATEGORIES.contains(kat)
                                    && !categoryService.activeNames().contains(kat)) {
                                try {
                                    categoryService.propose(kat, llm.begruendung(), "llm");
                                } catch (Exception ignored) {
                                    kat = "unkategorisiert";
                                    confidence = 0.2;
                                }
                            }
                        }
                        if ("Sonstiges".equals(buchungstyp)) buchungstyp = llm.buchungstyp();
                        if (llm.gegenparteiNormalisiert() != null && !llm.gegenparteiNormalisiert().isBlank()) {
                            cpNormFinal = normalizeParty(llm.gegenparteiNormalisiert());
                        }
                        source = "llm";
                        modelOrRule = llm.modell();
                        confidence = llm.konfidenz();
                    } else {
                        if ("Sonstiges".equals(kat)) {
                            kat = "unkategorisiert";
                            source = "regel";
                            modelOrRule = "rules-v1+llm-unavailable";
                            confidence = 0.20;
                        }
                    }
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
        for (Path part : p) {
            AccountType t = AccountType.fromLabel(part.toString());
            if (t != null) return t;
        }
        return null;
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
