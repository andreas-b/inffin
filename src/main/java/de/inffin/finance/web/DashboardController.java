package de.inffin.finance.web;

import de.inffin.finance.service.AnalysisService;
import de.inffin.finance.service.CategoryService;
import de.inffin.finance.service.ChartSvgService;
import de.inffin.finance.service.DemoDataService;
import de.inffin.finance.service.MappingService;
import de.inffin.finance.service.OllamaService;
import de.inffin.finance.service.OverridesService;
import de.inffin.finance.service.PipelineService;
import de.inffin.finance.service.StatusStore;
import de.inffin.finance.service.WorkspaceService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import jakarta.servlet.http.HttpServletResponse;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.web.bind.annotation.ResponseBody;

@Controller
public class DashboardController {
    private final PipelineService pipelineService;
    private final StatusStore statusStore;
    private final WorkspaceService workspace;
    private final AnalysisService analysisService;
    private final DemoDataService demoDataService;
    private final OllamaService ollamaService;
    private final OverridesService overridesService;
    private final MappingService mappingService;
    private final ChartSvgService chartSvgService;
    private final CategoryService categoryService;
    private static final DateTimeFormatter UI_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private final ExecutorService retryExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "clarification-retry");
        t.setDaemon(true);
        return t;
    });
    private final java.util.Set<String> runningRetries = ConcurrentHashMap.newKeySet();

    public DashboardController(PipelineService pipelineService, StatusStore statusStore, WorkspaceService workspace,
                               AnalysisService analysisService, DemoDataService demoDataService, OllamaService ollamaService,
                               OverridesService overridesService, MappingService mappingService,
                               ChartSvgService chartSvgService, CategoryService categoryService) {
        this.pipelineService = pipelineService;
        this.statusStore = statusStore;
        this.workspace = workspace;
        this.analysisService = analysisService;
        this.demoDataService = demoDataService;
        this.ollamaService = ollamaService;
        this.overridesService = overridesService;
        this.mappingService = mappingService;
        this.chartSvgService = chartSvgService;
        this.categoryService = categoryService;
    }

    @GetMapping("/")
    public String index(Model model) {
        model.addAttribute("lastScan", statusStore.lastScan());
        model.addAttribute("lastRunMessage", statusStore.lastRunMessage());
        model.addAttribute("statuses", statusStore.all().stream().limit(50).toList());
        model.addAttribute("inputFiles", listFiles(workspace.inputDir()));
        model.addAttribute("sortedFiles", listFiles(workspace.sortedDir()));
        model.addAttribute("convertedFiles", listFiles(workspace.convertedDir()));
        model.addAttribute("interpretedFiles", listFiles(workspace.interpretedDir()));
        model.addAttribute("workdir", workspace.baseDir().toString());
        model.addAttribute("demoMode", workspace.props().isDemoMode());
        model.addAttribute("ollama", ollamaService.status());
        return "index";
    }

    @PostMapping("/run")
    public String run(RedirectAttributes ra) {
        var result = pipelineService.runPipeline("manuell");
        ra.addFlashAttribute("message", result.message());
        return "redirect:/";
    }

    @PostMapping("/clarification/resolve")
    public String resolveClarification(@RequestParam String fileName,
                                       @RequestParam String bank,
                                       @RequestParam String type,
                                       @RequestParam String iban,
                                       @RequestParam String accountHolder,
                                       @RequestParam String statementDate,
                                       @RequestParam(name = "learnMapping", defaultValue = "false") boolean learnMapping,
                                       @RequestParam(name = "learnMode", defaultValue = "update") String learnMode,
                                       RedirectAttributes ra) {
        try {
            java.time.LocalDate d = java.time.LocalDate.parse(statementDate);
            pipelineService.resolveClarification(fileName, bank, type, iban, accountHolder, d, learnMapping, learnMode);
            ra.addFlashAttribute("message", "Klaerung geloest: " + fileName + (learnMapping ? " (Mapping-Profil gelernt/aktualisiert, Modus=" + learnMode + ")" : ""));
        } catch (Exception e) {
            ra.addFlashAttribute("message", "Klaerung konnte nicht geloest werden: " + e.getMessage());
        }
        return "redirect:/stage?name=sorted";
    }
    @PostMapping("/clarification/retry")
    public String retryClarification(@RequestParam String fileName, RedirectAttributes ra) {
        String safeName = fileName == null ? "" : fileName.trim();
        if (safeName.isEmpty()) {
            ra.addFlashAttribute("message", "Retry fehlgeschlagen: Dateiname fehlt.");
            return "redirect:/stage?name=sorted";
        }
        String key = "Stufe2:" + safeName;
        if (!runningRetries.add(key)) {
            ra.addFlashAttribute("message", "Retry laeuft bereits fuer " + safeName + ". Bitte Status unten abwarten.");
            return "redirect:/stage?name=sorted&retryFile=" + urlEncode(safeName);
        }
        statusStore.add(new de.inffin.finance.model.StageStatus("Stufe2", safeName, "INFO",
                "Retry angefordert (UI): " + safeName + " wird im Hintergrund verarbeitet.", null));
        retryExecutor.submit(() -> {
            try {
                pipelineService.retryClarificationWithOllama(safeName);
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                statusStore.add(new de.inffin.finance.model.StageStatus("Stufe2", safeName, "FEHLER",
                        "Retry fehlgeschlagen: " + msg, null));
            } finally {
                runningRetries.remove(key);
            }
        });
        ra.addFlashAttribute("message", "Retry gestartet fuer " + safeName + ". Der Live-Status wird unten aktualisiert.");
        return "redirect:/stage?name=sorted&retryFile=" + urlEncode(safeName);
    }

    @PostMapping("/converted/retry")
    public String retryConverted(@RequestParam String relativePath, RedirectAttributes ra) {
        String safeName = relativePath == null ? "" : relativePath.trim();
        if (safeName.isEmpty()) { ra.addFlashAttribute("message", "Retry fehlgeschlagen: Pfad fehlt."); return "redirect:/stage?name=converted"; }
        String fileName = java.nio.file.Path.of(safeName).getFileName().toString();
        String key = "Stufe3:" + safeName;
        if (!runningRetries.add(key)) {
            ra.addFlashAttribute("message", "Retry laeuft bereits fuer " + fileName + ".");
            return "redirect:/stage?name=converted&retryFile=" + urlEncode(safeName);
        }
        statusStore.add(new de.inffin.finance.model.StageStatus("Stufe3", fileName, "INFO", "Retry angefordert (UI): " + fileName + " wird im Hintergrund verarbeitet.", null));
        retryExecutor.submit(() -> {
            try { pipelineService.retryConversionWithOllama(safeName); }
            catch (Exception e) {
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                statusStore.add(new de.inffin.finance.model.StageStatus("Stufe3", fileName, "FEHLER", "Retry fehlgeschlagen: " + msg, null));
            } finally { runningRetries.remove(key); }
        });
        ra.addFlashAttribute("message", "Retry gestartet fuer " + fileName + ". Der Live-Status wird unten aktualisiert.");
        return "redirect:/stage?name=converted&retryFile=" + urlEncode(safeName);
    }

    @PostMapping("/interpreted/retry")
    public String retryInterpreted(@RequestParam String relativePath, RedirectAttributes ra) {
        String safeName = relativePath == null ? "" : relativePath.trim();
        if (safeName.isEmpty()) { ra.addFlashAttribute("message", "Retry fehlgeschlagen: Pfad fehlt."); return "redirect:/stage?name=interpreted"; }
        String fileName = java.nio.file.Path.of(safeName).getFileName().toString();
        String key = "Stufe4:" + safeName;
        if (!runningRetries.add(key)) {
            ra.addFlashAttribute("message", "Retry laeuft bereits fuer " + fileName + ".");
            return "redirect:/stage?name=interpreted&retryFile=" + urlEncode(safeName);
        }
        statusStore.add(new de.inffin.finance.model.StageStatus("Stufe4", fileName, "INFO", "Retry angefordert (UI): " + fileName + " wird im Hintergrund verarbeitet.", null));
        retryExecutor.submit(() -> {
            try { pipelineService.retryInterpretationWithOllama(safeName); }
            catch (Exception e) {
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                statusStore.add(new de.inffin.finance.model.StageStatus("Stufe4", fileName, "FEHLER", "Retry fehlgeschlagen: " + msg, null));
            } finally { runningRetries.remove(key); }
        });
        ra.addFlashAttribute("message", "Retry gestartet fuer " + fileName + ". Der Live-Status wird unten aktualisiert.");
        return "redirect:/stage?name=interpreted&retryFile=" + urlEncode(safeName);
    }

    @GetMapping("/api/status")
    @ResponseBody
    public java.util.List<java.util.Map<String, Object>> apiStatus(@RequestParam(required = false) String file,
                                                                   @RequestParam(required = false) String stage,
                                                                   @RequestParam(required = false, defaultValue = "20") int limit) {
        return statusStore.find(stage, file, limit).stream().map(s -> {
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("timestamp", s.getTimestamp() != null ? s.getTimestamp().toString() : "");
            m.put("stage", s.getStage());
            m.put("file", s.getFile());
            m.put("state", s.getState());
            m.put("message", s.getMessage());
            m.put("target", s.getTarget());
            return m;
        }).toList();
    }

    @GetMapping("/api/retry-status")
    @ResponseBody
    public java.util.Map<String, Object> apiRetryStatus(@RequestParam String file,
                                                        @RequestParam(required = false) String stage) {
        String safeName = file == null ? "" : file.trim();
        String stageName = stage == null ? "" : stage.trim();
        boolean running = runningRetries.contains(safeName) || runningRetries.contains(stageName + ":" + safeName);
        if (!running) {
            for (String k : runningRetries) {
                if (k.equals(safeName) || k.endsWith(":" + safeName)) { running = true; break; }
            }
        }
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("file", safeName);
        m.put("running", running);
        return m;
    }

    private String urlEncode(String s) {
        return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8);
    }

    @PostMapping("/rebuild")
    public String rebuild(RedirectAttributes ra) {
        try {
            pipelineService.prepareForRebuild();
            deleteRecursive(workspace.convertedDir());
            deleteRecursive(workspace.interpretedDir());
            Files.createDirectories(workspace.convertedDir());
            Files.createDirectories(workspace.interpretedDir());
            var result = pipelineService.runPipeline("rebuild");
            ra.addFlashAttribute("message", "Rebuild durchgeführt (Converted/Interpreted neu erzeugt). " + result.message());
        } catch (Exception e) {
            ra.addFlashAttribute("message", "Rebuild fehlgeschlagen: " + e.getMessage());
        }
        return "redirect:/";
    }

    @PostMapping("/reinterpret")
    public String reinterpret(RedirectAttributes ra) {
        try {
            deleteRecursive(workspace.interpretedDir());
            Files.createDirectories(workspace.interpretedDir());
            var result = pipelineService.runPipeline("neuinterpretation");
            ra.addFlashAttribute("message", "Neuinterpretation durchgeführt (nur Interpreted neu erzeugt, Converted/Sorted unverändert). " + result.message());
        } catch (Exception e) {
            ra.addFlashAttribute("message", "Neuinterpretation fehlgeschlagen: " + e.getMessage());
        }
        return "redirect:/";
    }

    @PostMapping("/demo")
    public String demo(RedirectAttributes ra) {
        if (!workspace.props().isDemoMode()) {
            ra.addFlashAttribute("message", "Demo-Daten sind nur im isolierten Demo-Modus erlaubt (inffin.demo-mode=true). Produktive Daten werden nicht vermischt.");
            return "redirect:/";
        }
        try {
            int created = demoDataService.seedDemoInput();
            var result = pipelineService.runPipeline("demo-seed");
            ra.addFlashAttribute("message", "Demo-Dateien erstellt: " + created + ". " + result.message());
        } catch (Exception e) {
            ra.addFlashAttribute("message", "Demo konnte nicht erstellt werden: " + e.getMessage());
        }
        return "redirect:/";
    }

    @PostMapping("/overrides/rate")
    public String overrideRate(@RequestParam String iban,
                               @RequestParam(required = false) String ratePa,
                               @RequestParam(required = false) String returnTo,
                               RedirectAttributes ra) {
        try {
            Double value = null;
            if (ratePa != null && !ratePa.isBlank()) {
                value = Double.parseDouble(ratePa.trim().replace(",", "."));
            }
            overridesService.setManualRatePa(iban, value);
            ra.addFlashAttribute("message", "Zinssatz-Override gespeichert für " + iban + (value == null ? " (entfernt)" : (": " + value + " % p.a.")));
        } catch (Exception e) {
            ra.addFlashAttribute("message", "Override konnte nicht gespeichert werden: " + e.getMessage());
        }
        String target = (returnTo != null && returnTo.startsWith("/analysis")) ? returnTo : "/analysis";
        return "redirect:" + target;
    }

    @PostMapping("/overrides/rate-history/add")
    public String addRateHistory(@RequestParam String iban,
                                 @RequestParam String from,
                                 @RequestParam(required = false) String to,
                                 @RequestParam String ratePa,
                                 RedirectAttributes ra) {
        try {
            LocalDate f = LocalDate.parse(from);
            LocalDate t = (to == null || to.isBlank()) ? null : LocalDate.parse(to);
            double r = Double.parseDouble(ratePa.trim().replace(",", "."));
            overridesService.addRateEntry(iban, f, t, r);
            ra.addFlashAttribute("message", "Zinszeitraum gespeichert für " + iban);
        } catch (Exception e) {
            ra.addFlashAttribute("message", "Zinszeitraum konnte nicht gespeichert werden: " + e.getMessage());
        }
        return "redirect:/analysis";
    }

    @PostMapping("/overrides/booking")
    public String overrideBooking(@RequestParam String datensatzId,
                                  @RequestParam(required = false) String kategorieHaupt,
                                  @RequestParam(required = false) String gegenpartei,
                                  RedirectAttributes ra) {
        try {
            overridesService.setBookingOverride(datensatzId, kategorieHaupt, gegenpartei);
            ra.addFlashAttribute("message", "Buchungs-Override gespeichert. Bitte Rebuild/Neuinterpretation ausführen, damit er in Interpreted sichtbar wird.");
        } catch (Exception e) {
            ra.addFlashAttribute("message", "Buchungs-Override fehlgeschlagen: " + e.getMessage());
        }
        return "redirect:/analysis";
    }

    @PostMapping("/analysis/ask")
    public String askAnalysis(@RequestParam(required = false) String question,
                              @RequestParam(required = false) String questionText,
                              @RequestParam(required = false) String preset,
                              @RequestParam(required = false) String from,
                              @RequestParam(required = false) String to,
                              @RequestParam(required = false) String month,
                              @RequestParam(required = false) String year,
                              @RequestParam(required = false) String konto,
                              @RequestParam(required = false) String typ,
                              @RequestParam(required = false) String kategorie,
                              @RequestParam(required = false) String gegenpartei,
                              RedirectAttributes ra) {
        String q = (question != null && !question.isBlank()) ? question : questionText;
        LocalDate today = LocalDate.now();
        ResolvedPeriod period = resolvePeriod(preset, from, to, month, year, today);
        var summary = analysisService.summarize(period.from(), period.to(), konto, typ, kategorie, gegenpartei);
        var bookings = analysisService.readInterpretedBookings(period.from(), period.to()).stream()
                .filter(r -> matchesFilter(r.get("iban"), konto) || matchesFilter(r.get("kontoinhaber"), konto))
                .filter(r -> matchesFilter(r.get("kontotyp"), typ))
                .filter(r -> matchesFilter(r.get("kategorie_haupt"), kategorie))
                .filter(r -> matchesFilter(r.get("gegenpartei_normalisiert"), gegenpartei) || matchesFilter(r.get("gegenpartei_raw"), gegenpartei))
                .limit(120).toList();
        var interests = analysisService.interestByAccount(period.from(), period.to());
        var forecasts = analysisService.accountForecasts();
        StringBuilder ctx = new StringBuilder();
        ctx.append("Zeitraum: ").append(period.label())
                .append(" | Filter konto=").append(konto == null ? "" : konto)
                .append(" typ=").append(typ == null ? "" : typ)
                .append(" kategorie=").append(kategorie == null ? "" : kategorie)
                .append(" gegenpartei=").append(gegenpartei == null ? "" : gegenpartei)
                .append(" | Konten: ").append(forecasts.size())
                .append(" | Buchungsauszug: ").append(bookings.size()).append(" (gefiltert)\n");
        ctx.append("Einnahmen: ").append(summary.income()).append(", Ausgaben: ").append(summary.expenses()).append(", Netto: ").append(summary.netCashflow()).append("\n");
        ctx.append("Top Kategorien: ").append(summary.topCategories()).append("\n");
        ctx.append("Top Gegenparteien: ").append(summary.topParties()).append("\n");
        ctx.append("Zinsen/Rendite pro Konto: ").append(interests).append("\n");
        ctx.append("Konto-Prognosen (Satz/Annahme): ").append(forecasts.stream().map(f -> f.iban() + ": " + f.ratePa() + "% (" + f.source() + ")").toList()).append("\n");
        ctx.append("Buchungen (Auszug, mit datensatz_id):\n");
        for (var b : bookings) {
            ctx.append("- [").append(b.getOrDefault("datensatz_id", "")).append("] ")
                    .append(b.getOrDefault("buchungsdatum","")).append(" | ")
                    .append(b.getOrDefault("konto_typ", b.getOrDefault("kontotyp",""))).append(" | ")
                    .append(b.getOrDefault("gegenpartei_normalisiert","")).append(" | ")
                    .append(b.getOrDefault("beschreibung_raw","")).append(" | ")
                    .append(b.getOrDefault("betrag_vorzeichen","")).append(b.getOrDefault("betrag_abs",""))
                    .append(" | ").append(b.getOrDefault("kategorie_haupt","")).append(" / ").append(b.getOrDefault("buchungstyp",""))
                    .append("\n");
        }
        if (q == null || q.isBlank()) q = "Gib eine kurze Zusammenfassung.";
        String answer = ollamaService.chat(ctx.toString(), q);
        ra.addFlashAttribute("llmAnswer", answer);
        ra.addFlashAttribute("llmQuestion", q);
        ra.addAttribute("preset", preset == null ? "gesamt" : preset);
        ra.addAttribute("from", from == null ? "" : from);
        ra.addAttribute("to", to == null ? "" : to);
        if (month != null) ra.addAttribute("month", month);
        if (year != null) ra.addAttribute("year", year);
        if (konto != null) ra.addAttribute("konto", konto);
        if (typ != null) ra.addAttribute("typ", typ);
        if (kategorie != null) ra.addAttribute("kategorie", kategorie);
        if (gegenpartei != null) ra.addAttribute("gegenpartei", gegenpartei);
        return "redirect:/analysis";
    }

    @PostMapping("/overrides/rate-history/delete")
    public String deleteRateHistory(@RequestParam String iban,
                                    @RequestParam String from,
                                    @RequestParam(required = false) String to,
                                    @RequestParam String ratePa,
                                    RedirectAttributes ra) {
        try {
            overridesService.deleteRateEntry(iban, from, to == null ? "" : to, ratePa);
            ra.addFlashAttribute("message", "Zinszeitraum gelöscht für " + iban);
        } catch (Exception e) {
            ra.addFlashAttribute("message", "Zinszeitraum konnte nicht gelöscht werden: " + e.getMessage());
        }
        return "redirect:/analysis";
    }

    @GetMapping("/stage")
    public String stage(@RequestParam String name, Model model) {
        model.addAttribute("stageName", name);
        model.addAttribute("files", listFiles(switch (name) {
            case "input" -> workspace.inputDir();
            case "sorted" -> workspace.sortedDir();
            case "converted" -> workspace.convertedDir();
            case "interpreted" -> workspace.interpretedDir();
            default -> workspace.baseDir();
        }));
        model.addAttribute("base", workspace.baseDir().toString());
        model.addAttribute("clarificationCases", pipelineService.listClarificationCases());
        model.addAttribute("convertedClarificationCases", pipelineService.listConversionClarificationCases());
        model.addAttribute("interpretedClarificationCases", pipelineService.listInterpretationClarificationCases());
        model.addAttribute("mappings", mappingService.listProfiles());
        model.addAttribute("sortedPdfFiles", listFiles(workspace.sortedDir()).stream()
                .filter(p -> p.toLowerCase().endsWith(".pdf"))
                .filter(p -> !p.contains("_Klaerung_noetig/"))
                .toList());
        model.addAttribute("convertedCsvFiles", listFiles(workspace.convertedDir()).stream()
                .filter(p -> p.toLowerCase().endsWith(".csv"))
                .toList());
        return "stage";
    }
    @GetMapping("/view")
    public String view(@RequestParam String path, Model model) throws IOException {
        Path base = workspace.baseDir().toAbsolutePath().normalize();
        Path target = base.resolve(path).normalize();
        if (!target.startsWith(base) || !Files.exists(target) || !Files.isRegularFile(target)) {
            model.addAttribute("error", "Datei nicht gefunden oder Zugriff nicht erlaubt.");
            model.addAttribute("rows", List.of());
            model.addAttribute("headers", List.of());
            model.addAttribute("path", path);
            return "view";
        }
        model.addAttribute("path", path);
        model.addAttribute("fileName", target.getFileName().toString());
        String lower = target.getFileName().toString().toLowerCase();
        if (lower.endsWith(".csv")) {
            var table = analysisService.readCsvTable(target);
            model.addAttribute("headers", table.headers());
            model.addAttribute("rows", table.rows());
            model.addAttribute("error", table.error());
            model.addAttribute("raw", null);
        } else {
            model.addAttribute("headers", List.of());
            model.addAttribute("rows", List.of());
            model.addAttribute("raw", readTextSafely(target));
        }
        return "view";
    }

    private String readTextSafely(Path target) throws IOException {
        String lower = target.getFileName().toString().toLowerCase();
        if (lower.endsWith(".pdf")) {
            return "[PDF-Datei] Binärdatei kann hier nicht als Text angezeigt werden. Größe: " + Files.size(target) + " Bytes.";
        }
        byte[] bytes = Files.readAllBytes(target);
        // try UTF-8 first, fall back to ISO-8859-1 for legacy files
        try {
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
        }
    }

    @GetMapping("/log")
    public String log(Model model) {
        java.util.List<String> lines = java.util.List.of();
        Path p = workspace.baseDir().resolve("verarbeitungsprotokoll.jsonl");
        if (Files.exists(p)) {
            try {
                java.util.List<String> all = Files.readAllLines(p);
                int from = Math.max(0, all.size() - 500);
                lines = all.subList(from, all.size());
            } catch (Exception ignored) {}
        }
        model.addAttribute("logLines", lines);
        model.addAttribute("logPath", p.toString());
        model.addAttribute("statuses", statusStore.all());
        return "log";
    }

    @GetMapping("/backup.zip")
    public void backup(HttpServletResponse response) throws IOException {
        response.setContentType("application/zip");
        response.setHeader("Content-Disposition", "attachment; filename=\"inffin-backup.zip\"");
        Path base = workspace.baseDir().toAbsolutePath().normalize();
        try (ZipOutputStream zos = new ZipOutputStream(response.getOutputStream())) {
            if (!Files.exists(base)) return;
            try (Stream<Path> s = Files.walk(base)) {
                for (Path p : (Iterable<Path>) s.filter(Files::isRegularFile)::iterator) {
                    String name = base.relativize(p).toString().replace('\\', '/');
                    zos.putNextEntry(new ZipEntry(name));
                    Files.copy(p, zos);
                    zos.closeEntry();
                }
            }
        }
    }

    @GetMapping("/export/bookings.csv")
    public void exportBookings(@RequestParam(required = false) String preset,
                               @RequestParam(required = false) String from,
                               @RequestParam(required = false) String to,
                               @RequestParam(required = false) String month,
                               @RequestParam(required = false) String year,
                               @RequestParam(required = false) String konto,
                               @RequestParam(required = false) String typ,
                               @RequestParam(required = false) String kategorie,
                               @RequestParam(required = false) String gegenpartei,
                               HttpServletResponse response) throws IOException {
        LocalDate today = LocalDate.now();
        ResolvedPeriod period = resolvePeriod(preset, from, to, month, year, today);
        var rows = analysisService.readInterpretedBookings(period.from(), period.to()).stream()
                .filter(r -> matchesFilter(r.get("iban"), konto) || matchesFilter(r.get("kontoinhaber"), konto))
                .filter(r -> matchesFilter(r.get("kontotyp"), typ))
                .filter(r -> matchesFilter(r.get("kategorie_haupt"), kategorie))
                .filter(r -> matchesFilter(r.get("gegenpartei_normalisiert"), gegenpartei) || matchesFilter(r.get("gegenpartei_raw"), gegenpartei))
                .toList();
        String periodSuffix = period.from() != null
                ? period.from() + "_" + (period.to() != null ? period.to() : "offen") : "gesamt";
        response.setContentType("text/csv; charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=\"buchungen_export_" + periodSuffix + ".csv\"");
        var writer = response.getWriter();
        writer.write("# Zeitraum: " + period.label() + "\n");
        writer.write("# Filter: konto=" + (konto == null ? "" : konto) + ", typ=" + (typ == null ? "" : typ)
                + ", kategorie=" + (kategorie == null ? "" : kategorie) + ", gegenpartei=" + (gegenpartei == null ? "" : gegenpartei) + "\n");
        if (rows.isEmpty()) { writer.write("keine_daten\n"); return; }
        var headers = rows.get(0).keySet();
        writer.write(String.join(";", headers));
        writer.write("\n");
        for (var row : rows) {
            boolean first = true;
            for (String h : headers) {
                if (!first) writer.write(";");
                String v = row.getOrDefault(h, "");
                if (v == null) v = "";
                v = v.replace("\"", "\"\"");
                if (v.contains(";") || v.contains("\"") || v.contains("\n")) v = "\"" + v + "\"";
                writer.write(v);
                first = false;
            }
            writer.write("\n");
        }
    }

    @GetMapping("/mappings")
    public String mappings(Model model) {
        model.addAttribute("mappings", mappingService.listProfiles());
        model.addAttribute("applicationLog", mappingService.readApplicationLogTail(200));
        model.addAttribute("mappingsDir", workspace.mappingsDir().toString());
        return "mappings";
    }

    @PostMapping("/mappings/toggle")
    public String toggleMapping(@RequestParam String id, @RequestParam boolean active, RedirectAttributes ra) {
        mappingService.setActive(id, active);
        ra.addFlashAttribute("message", "Mapping " + id + (active ? " aktiviert." : " deaktiviert."));
        return "redirect:/mappings";
    }

    @PostMapping("/mappings/delete")
    public String deleteMapping(@RequestParam String id, RedirectAttributes ra) {
        mappingService.deleteProfile(id);
        ra.addFlashAttribute("message", "Mapping gelöscht: " + id);
        return "redirect:/mappings";
    }

    @PostMapping("/mappings/save")
    public String saveMapping(@RequestParam(required = false) String originalId,
                              @RequestParam String bank,
                              @RequestParam String type,
                              @RequestParam(name = "active", defaultValue = "false") boolean active,
                              @RequestParam(required = false) String containsAll,
                              @RequestParam(required = false) String containsAny,
                              @RequestParam(required = false) String containsNone,
                              @RequestParam(required = false) String bankLabel,
                              @RequestParam(required = false) String typeLabel,
                              @RequestParam(required = false) String ibanLabel,
                              @RequestParam(required = false) String holderLabel,
                              @RequestParam(required = false) String dateLabel,
                              @RequestParam(required = false) String dateFormat,
                              @RequestParam(required = false) String bankRegex,
                              @RequestParam(required = false) String typeRegex,
                              @RequestParam(required = false) String ibanRegex,
                              @RequestParam(required = false) String holderRegex,
                              @RequestParam(required = false) String dateRegex,
                              RedirectAttributes ra) {
        try {
            var saved = mappingService.saveProfileManual(originalId, bank, type, active, containsAll, containsAny, containsNone,
                    bankLabel, typeLabel, ibanLabel, holderLabel, dateLabel, dateFormat,
                    bankRegex, typeRegex, ibanRegex, holderRegex, dateRegex);
            ra.addFlashAttribute("message", "Mapping gespeichert: " + saved.id() + " v" + saved.version());
        } catch (Exception e) {
            ra.addFlashAttribute("message", "Mapping konnte nicht gespeichert werden: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
        return "redirect:/mappings";
    }

    @PostMapping("/mappings/dry-run")
    public String dryRunMapping(@RequestParam String id,
                                @RequestParam String pdfRelativePath,
                                RedirectAttributes ra) {
        try {
            var res = mappingService.dryRunProfile(id, pdfRelativePath);
            StringBuilder sb = new StringBuilder();
            sb.append("Dry-Run ").append(id).append(" -> ").append(res.complete() ? "VOLLSTÄNDIG" : "UNVOLLSTÄNDIG")
                    .append(" (Confidence ").append(String.format(java.util.Locale.ROOT, "%.2f", res.confidence())).append("). ")
                    .append(res.reason());
            if (res.recognizedFields() != null && !res.recognizedFields().isEmpty()) sb.append(" | Felder: ").append(res.recognizedFields());
            if (res.markerChecks() != null && !res.markerChecks().isEmpty()) sb.append(" | Marker: ").append(res.markerChecks());
            ra.addFlashAttribute("message", sb.toString());
        } catch (Exception e) {
            ra.addFlashAttribute("message", "Dry-Run fehlgeschlagen: " + e.getMessage());
        }
        return "redirect:/mappings";
    }

    @GetMapping("/api/mapping")
    @ResponseBody
    public java.util.Map<String, Object> apiMapping(@RequestParam String id) {
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("id", id);
        out.put("json", mappingService.getProfileJson(id).orElse(""));
        return out;
    }

    @PostMapping("/mappings/reset")
    public String resetMappings(RedirectAttributes ra) {
        mappingService.resetAll();
        ra.addFlashAttribute("message", "Alle Mapping-Profile zurückgesetzt.");
        return "redirect:/mappings";
    }

    @GetMapping("/categories")
    public String categories(Model model) {
        model.addAttribute("categories", categoryService.load());
        model.addAttribute("categoriesFile", workspace.categoriesFile().toString());
        return "categories";
    }

    @PostMapping("/categories/propose")
    public String proposeCategory(@RequestParam String name, @RequestParam(required = false) String reason, RedirectAttributes ra) {
        try {
            boolean created = categoryService.propose(name, reason, "manuell");
            ra.addFlashAttribute("message", created ? "Kategorie gespeichert: " + name.trim() : "Kategorie existiert bereits: " + name.trim());
        } catch (Exception e) {
            ra.addFlashAttribute("message", "Kategorie konnte nicht gespeichert werden: " + e.getMessage());
        }
        return "redirect:/categories";
    }

    @PostMapping("/categories/consolidate")
    public String consolidateCategory(@RequestParam String from, @RequestParam String to, RedirectAttributes ra) {
        try {
            int files = categoryService.consolidate(from, to);
            ra.addFlashAttribute("message", "Konsolidierung " + from + " → " + to + " abgeschlossen (" + files + " Dateien/Overrides aktualisiert).");
        } catch (Exception e) {
            ra.addFlashAttribute("message", "Konsolidierung fehlgeschlagen: " + e.getMessage());
        }
        return "redirect:/categories";
    }

    @GetMapping("/analysis")
    public String analysis(@RequestParam(required = false) String preset,
                           @RequestParam(required = false) String from,
                           @RequestParam(required = false) String to,
                           @RequestParam(required = false) String month,
                           @RequestParam(required = false) String year,
                           @RequestParam(required = false) String konto,
                           @RequestParam(required = false) String typ,
                           @RequestParam(required = false) String kategorie,
                           @RequestParam(required = false) String gegenpartei,
                           Model model, RedirectAttributes ra) {
        LocalDate today = LocalDate.now();
        ResolvedPeriod period = resolvePeriod(preset, from, to, month, year, today);
        if (period.validationError() != null) {
            ra.addFlashAttribute("message", period.validationError());
        }

        var allBookings = analysisService.readInterpretedBookings(period.from(), period.to());
        var filtered = allBookings.stream()
                .filter(r -> matchesFilter(r.get("iban"), konto) || matchesFilter(r.get("kontoinhaber"), konto))
                .filter(r -> matchesFilter(r.get("kontotyp"), typ))
                .filter(r -> matchesFilter(r.get("kategorie_haupt"), kategorie))
                .filter(r -> matchesFilter(r.get("gegenpartei_normalisiert"), gegenpartei) || matchesFilter(r.get("gegenpartei_raw"), gegenpartei))
                .toList();

        var summary = analysisService.summarize(period.from(), period.to(), konto, typ, kategorie, gegenpartei);
        var forecasts = analysisService.accountForecasts();
        java.util.Map<String, java.util.List<de.inffin.finance.service.OverridesService.RateEntry>> rateHistories = new java.util.LinkedHashMap<>();
        for (var f : forecasts) { rateHistories.putIfAbsent(f.iban(), overridesService.rateHistory(f.iban())); }
        model.addAttribute("summary", summary);
        model.addAttribute("interests", analysisService.interestByAccount(period.from(), period.to()));
        model.addAttribute("interestOverview", analysisService.interestOverview(period.from(), period.to()));
        model.addAttribute("forecasts", forecasts);
        model.addAttribute("rateHistories", rateHistories);
        model.addAttribute("bookings", filtered.stream().limit(200).toList());
        model.addAttribute("depotTransactions", analysisService.readInterpretedDepotUmsatz(period.from(), period.to()).stream()
                .filter(r -> matchesFilter(r.get("iban"), konto) || matchesFilter(r.get("kontoinhaber"), konto))
                .filter(r -> matchesFilter(r.get("kontotyp"), typ))
                .filter(r -> matchesFilter(r.get("kategorie_haupt"), kategorie))
                .filter(r -> matchesFilter(r.get("gegenpartei_normalisiert"), gegenpartei) || matchesFilter(r.get("gegenpartei_raw"), gegenpartei) || matchesFilter(r.get("wertpapiername"), gegenpartei))
                .toList());
        model.addAttribute("depotHoldings", analysisService.currentDepotHoldings().stream()
                .filter(r -> matchesFilter(r.get("iban"), konto) || matchesFilter(r.get("kontoinhaber"), konto))
                .filter(r -> matchesFilter(r.get("kontotyp"), typ))
                .toList());
        model.addAttribute("ollama", ollamaService.status());
        model.addAttribute("cashflowChartSvg", chartSvgService.monthlyCashflowChart(analysisService.monthlyCashflow(period.from(), period.to(), konto, typ, kategorie, gegenpartei)));
        model.addAttribute("categoryChartSvg", chartSvgService.categoryChart(analysisService.topExpenseCategories(period.from(), period.to(), 8, konto, typ, kategorie, gegenpartei)));
        model.addAttribute("wealthChartSvg", chartSvgService.wealthChart(analysisService.wealthSeries(period.from(), period.to()), false));
        model.addAttribute("preset", period.preset());
        model.addAttribute("from", period.from() != null ? period.from().toString() : "");
        model.addAttribute("to", period.to() != null ? period.to().toString() : "");
        model.addAttribute("periodLabel", period.label());
        model.addAttribute("monthOptions", analysisService.last12MonthOptions(today));
        model.addAttribute("yearOptions", analysisService.previousYearOptions(today));
        model.addAttribute("currentYear", String.valueOf(today.getYear()));
        model.addAttribute("currentYearFrom", LocalDate.of(today.getYear(), 1, 1).toString());
        model.addAttribute("currentYearTo", LocalDate.of(today.getYear(), 12, 31).toString());
        model.addAttribute("konto", konto == null ? "" : konto);
        model.addAttribute("typ", typ == null ? "" : typ);
        model.addAttribute("kategorie", kategorie == null ? "" : kategorie);
        model.addAttribute("gegenpartei", gegenpartei == null ? "" : gegenpartei);
        model.addAttribute("kontoOptions", distinctValues(allBookings, "iban", "kontoinhaber"));
        model.addAttribute("typOptions", distinctValues(allBookings, "kontotyp"));
        model.addAttribute("kategorieOptions", distinctValues(allBookings, "kategorie_haupt"));
        model.addAttribute("gegenparteiOptions", distinctValues(allBookings, "gegenpartei_normalisiert"));
        return "analysis";
    }

    private ResolvedPeriod resolvePeriod(String preset, String from, String to, String month, String year, LocalDate today) {
        String p = preset == null ? "" : preset.trim();
        if ("gesamt".equalsIgnoreCase(p) || p.isEmpty() && isBlank(from) && isBlank(to) && isBlank(month) && isBlank(year)) {
            return new ResolvedPeriod(null, null, "gesamt", "Gesamt (ohne Datumsfilter)", null);
        }
        if ("current_year".equalsIgnoreCase(p)) {
            LocalDate f = LocalDate.of(today.getYear(), 1, 1);
            LocalDate t = LocalDate.of(today.getYear(), 12, 31);
            return new ResolvedPeriod(f, t, "current_year", "Aktuelles Kalenderjahr " + today.getYear() + " (" + fmt(f) + "–" + fmt(t) + ")", null);
        }
        if ("year".equalsIgnoreCase(p) && !isBlank(year)) {
            int y = Integer.parseInt(year.trim());
            LocalDate f = LocalDate.of(y, 1, 1);
            LocalDate t = LocalDate.of(y, 12, 31);
            return new ResolvedPeriod(f, t, "year", "Jahr " + y + " (" + fmt(f) + "–" + fmt(t) + ")", null);
        }
        if ("month".equalsIgnoreCase(p) && !isBlank(month)) {
            YearMonth ym = YearMonth.parse(month.trim());
            LocalDate f = ym.atDay(1);
            LocalDate t = ym.atEndOfMonth();
            return new ResolvedPeriod(f, t, "month", AnalysisService.labelForMonth(ym) + " (" + fmt(f) + "–" + fmt(t) + ")", null);
        }
        if ("custom".equalsIgnoreCase(p) || !isBlank(from) || !isBlank(to)) {
            LocalDate f = AnalysisService.parseDateParam(from);
            LocalDate t = AnalysisService.parseDateParam(to);
            if (f != null && t != null && f.isAfter(t)) {
                return new ResolvedPeriod(f, t, "custom", "Ungültiger Zeitraum",
                        "Ungültiger Zeitraum: Von (" + fmt(f) + ") muss <= Bis (" + fmt(t) + ") sein.");
            }
            String label = "Freier Zeitraum (" + (f != null ? fmt(f) : "…") + "–" + (t != null ? fmt(t) : "…") + ")";
            return new ResolvedPeriod(f, t, "custom", label, null);
        }
        return new ResolvedPeriod(null, null, "gesamt", "Gesamt (ohne Datumsfilter)", null);
    }

    private String fmt(LocalDate d) { return d.format(UI_DATE); }
    private boolean isBlank(String s) { return s == null || s.isBlank(); }

    private boolean matchesFilter(String value, String filter) {
        if (filter == null || filter.isBlank()) return true;
        if (value == null) return false;
        return value.toLowerCase(Locale.ROOT).contains(filter.trim().toLowerCase(Locale.ROOT));
    }

    private List<String> distinctValues(List<Map<String, String>> rows, String... keys) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (Map<String, String> row : rows) {
            for (String key : keys) {
                String v = row.getOrDefault(key, "");
                if (v != null && !v.isBlank()) out.add(v.trim());
            }
        }
        return out.stream().sorted(String.CASE_INSENSITIVE_ORDER).limit(200).toList();
    }

    private void deleteRecursive(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> s = Files.walk(dir).sorted(Comparator.reverseOrder())) {
            for (Path p : (Iterable<Path>) s::iterator) {
                Files.deleteIfExists(p);
            }
        }
    }

    private List<String> listFiles(Path dir) {
        if (!Files.exists(dir)) return List.of();
        try (Stream<Path> s = Files.walk(dir)) {
            Path base = workspace.baseDir().toAbsolutePath().normalize();
            return s.filter(Files::isRegularFile)
                    .filter(p -> !p.getFileName().toString().toLowerCase().endsWith(".meta.json"))
                    .sorted(Comparator.comparing(Path::toString))
                    .map(p -> base.relativize(p.toAbsolutePath().normalize()).toString().replace('\\', '/'))
                    .limit(200)
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    public record ResolvedPeriod(LocalDate from, LocalDate to, String preset, String label, String validationError) {}
}

