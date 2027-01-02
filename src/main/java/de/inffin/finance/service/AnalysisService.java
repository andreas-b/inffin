package de.inffin.finance.service;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class AnalysisService {
    private final WorkspaceService workspace;
    private final OverridesService overridesService;
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE;

    public AnalysisService(WorkspaceService workspace, OverridesService overridesService) {
        this.workspace = workspace;
        this.overridesService = overridesService;
    }

    public List<Map<String, String>> readInterpretedBookings() {
        return readInterpretedBookings(null, null);
    }

    public List<Map<String, String>> readInterpretedBookings(LocalDate from, LocalDate to) {
        return readCsvFilesRecursive(workspace.interpretedDir(), ".csv").stream()
                .filter(p -> !p.getFileName().toString().endsWith("_bestaende.csv") && !p.getFileName().toString().endsWith("_umsaetze.csv"))
                .flatMap(p -> readCsv(p).stream())
                .filter(r -> inPeriod(parseDate(r.get("buchungsdatum")), from, to))
                .collect(Collectors.toList());
    }

    public List<Map<String, String>> readInterpretedDepotBestand() {
        return readCsvFilesRecursive(workspace.interpretedDir(), "_bestaende.csv").stream()
                .flatMap(p -> readCsv(p).stream())
                .collect(Collectors.toList());
    }

    public List<Map<String, String>> currentDepotHoldings() {
        Map<String, Map<String, String>> latest = new LinkedHashMap<>();
        Map<String, LocalDate> latestDates = new HashMap<>();
        for (Map<String, String> row : readInterpretedDepotBestand()) {
            String position = firstNonBlank(row.get("isin"), row.get("wertpapiername"));
            if (position.isBlank() && row.getOrDefault("marktwert", "").isBlank()) continue;
            if (position.isBlank()) position = "_unbekannte_position_";
            String key = accountKey(row) + "|" + position;
            LocalDate date = parseDate(firstNonBlank(row.get("stichtag"), row.get("auszugsdatum")));
            LocalDate previousDate = latestDates.get(key);
            if (!latest.containsKey(key) || (date != null && (previousDate == null || !date.isBefore(previousDate)))) {
                latest.put(key, row);
                if (date != null) latestDates.put(key, date);
            }
        }
        return latest.values().stream()
                .sorted(Comparator.comparing((Map<String, String> row) -> row.getOrDefault("bank", ""),
                                String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(row -> row.getOrDefault("iban", ""))
                        .thenComparing(row -> row.getOrDefault("wertpapiername", ""),
                                String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public List<Map<String, String>> readInterpretedDepotUmsatz(LocalDate from, LocalDate to) {
        return readCsvFilesRecursive(workspace.interpretedDir(), "_umsaetze.csv").stream()
                .flatMap(p -> readCsv(p).stream())
                .filter(r -> inPeriod(parseDate(firstNonBlank(r.get("buchungsdatum"), r.get("valuta_datum"))), from, to))
                .collect(Collectors.toList());
    }

    public List<Path> listStageFiles(String stage) {
        Path dir = switch (stage) {
            case "input" -> workspace.inputDir();
            case "sorted" -> workspace.sortedDir();
            case "converted" -> workspace.convertedDir();
            case "interpreted" -> workspace.interpretedDir();
            default -> workspace.baseDir();
        };
        return readCsvFilesRecursive(dir, null);
    }

    private List<Path> readCsvFilesRecursive(Path dir, String suffix) {
        if (!Files.exists(dir)) return List.of();
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> suffix == null || p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(suffix.toLowerCase(Locale.ROOT)))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    public List<Map<String, String>> readCsv(Path path) {
        CsvTable table = readCsvTable(path);
        if (table.error() != null) {
            Map<String, String> err = new LinkedHashMap<>();
            err.put("error", table.error());
            return List.of(err);
        }
        return table.rows();
    }

    public CsvTable readCsvTable(Path path) {
        List<Map<String, String>> rows = new ArrayList<>();
        if (!Files.exists(path)) return new CsvTable(List.of(), rows, "Datei nicht gefunden.");
        CSVFormat fmt = CSVFormat.DEFAULT.builder().setDelimiter(';').setHeader().setSkipHeaderRecord(true).setTrim(true).build();
        try (Reader r = Files.newBufferedReader(path)) {
            try (org.apache.commons.csv.CSVParser parser = fmt.parse(r)) {
                List<String> headers = parser.getHeaderNames().stream()
                        .map(h -> h.startsWith("\uFEFF") ? h.substring(1) : h)
                        .toList();
                if (headers.isEmpty()) return new CsvTable(List.of(), List.of(), "CSV-Datei enthält keinen Header.");
                String bankColumn = headers.stream()
                        .filter(header -> "bank".equalsIgnoreCase(header))
                        .findFirst().orElse(null);
                String bankFromPath = bankFromStagePath(path);
                for (CSVRecord rec : parser) {
                    Map<String, String> map = new LinkedHashMap<>();
                    for (int i = 0; i < headers.size(); i++) {
                        map.put(headers.get(i), i < rec.size() ? rec.get(i) : "");
                    }
                    if (bankColumn != null && map.getOrDefault(bankColumn, "").isBlank() && !bankFromPath.isBlank()) {
                        map.put(bankColumn, bankFromPath);
                    }
                    rows.add(map);
                }
                return new CsvTable(headers, rows, null);
            }
        } catch (Exception e) {
            return new CsvTable(List.of(), List.of(),
                    "CSV konnte nicht gelesen werden: " + e.getMessage());
        }
    }

    public record CsvTable(List<String> headers, List<Map<String, String>> rows, String error) {}

    private String bankFromStagePath(Path path) {
        Path absolutePath = path.toAbsolutePath().normalize();
        for (Path stageDir : List.of(workspace.interpretedDir(), workspace.convertedDir())) {
            Path absoluteStageDir = stageDir.toAbsolutePath().normalize();
            if (!absolutePath.startsWith(absoluteStageDir)) continue;
            Path relativePath = absoluteStageDir.relativize(absolutePath);
            if (relativePath.getNameCount() < 2) return "";
            return relativePath.getName(0).toString().replace('_', ' ');
        }
        return "";
    }

    public Summary summarize() {
        return summarize(null, null);
    }

    public Summary summarize(LocalDate from, LocalDate to) {
        return summarize(from, to, null, null, null, null);
    }

    public Summary summarize(LocalDate from, LocalDate to, String konto, String typ, String kategorie, String gegenpartei) {
        List<Map<String, String>> bookings = filterBookings(readInterpretedBookings(from, to), konto, typ, kategorie, gegenpartei);
        List<Map<String, String>> depotUms = filterBookings(readInterpretedDepotUmsatz(from, to), konto, typ, kategorie, gegenpartei); // REQ-AN-001
        List<Map<String, String>> bestand = currentDepotHoldings(); // letzter Bestand je Wertpapier/Konto

        double income = 0;
        double expenses = 0;
        double interest = 0;
        Map<String, Double> byCategory = new HashMap<>();
        Map<String, Double> byParty = new HashMap<>();

        for (Map<String, String> b : bookings) {
            double abs = parseDouble(b.get("betrag_abs"));
            String sign = b.getOrDefault("betrag_vorzeichen", "");
            String type = b.getOrDefault("buchungstyp", "");
            String category = b.getOrDefault("kategorie_haupt", "Sonstiges");
            String party = b.getOrDefault("gegenpartei_normalisiert", "");
            if (abs == 0) abs = Math.abs(parseDouble(b.get("betrag")));
            if ("+".equals(sign) || "Einnahme".equalsIgnoreCase(type) || "Zins".equalsIgnoreCase(type) || "Dividende".equalsIgnoreCase(type)) {
                income += abs;
            }
            if ("-".equals(sign) || "Ausgabe".equalsIgnoreCase(type) || "Steuer".equalsIgnoreCase(type) || "Gebühr".equalsIgnoreCase(type)) {
                expenses += abs;
                byCategory.merge(category, abs, Double::sum);
                if (!party.isBlank()) byParty.merge(party, abs, Double::sum);
            }
            if ("Zins".equalsIgnoreCase(type) || "Dividende".equalsIgnoreCase(type) || "Kapitalertrag".equalsIgnoreCase(type)) {
                interest += abs;
            }
        }
        for (Map<String, String> d : depotUms) {
            String type = classifyDepotUmsatzType(d.getOrDefault("umsatzart", ""));
            double abs = parseDouble(d.get("betrag_abs"));
            if (abs == 0) abs = Math.abs(parseDouble(d.get("umsatzbetrag")));
            if ("Zins".equalsIgnoreCase(type) || "Dividende".equalsIgnoreCase(type)) interest += abs;
        }

        double depotValue = 0;
        for (Map<String, String> p : bestand) {
            depotValue += parseDouble(p.get("marktwert"));
        }
        double accountBalances = latestAccountBalances().values().stream().mapToDouble(Double::doubleValue).sum();
        double totalAssets = accountBalances + depotValue;

        double netCashflow = income - expenses;

        List<Map.Entry<String, Double>> topCategories = byCategory.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(10).toList();
        List<Map.Entry<String, Double>> topParties = byParty.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(10).toList();

        // REQ-ST4-008: gleitender Durchschnitt der letzten 12 Monate (alle 12 Monate, auch ohne Buchungen)
        LocalDate now = LocalDate.now();
        YearMonth startYm = YearMonth.from(now.minusMonths(11).withDayOfMonth(1));
        Map<String, Double> monthlyNet = new HashMap<>();
        for (int i = 0; i < 12; i++) monthlyNet.put(startYm.plusMonths(i).toString(), 0.0);
        List<Map<String, String>> allBookings = readInterpretedBookings(null, null);
        for (Map<String, String> b : allBookings) {
            LocalDate d = parseDate(b.get("buchungsdatum"));
            if (d == null) continue;
            String key = YearMonth.from(d).toString();
            if (!monthlyNet.containsKey(key)) continue;
            double abs = parseDouble(b.get("betrag_abs"));
            if (abs == 0) abs = Math.abs(parseDouble(b.get("betrag")));
            String sign = b.getOrDefault("betrag_vorzeichen", "");
            double signed = "+".equals(sign) ? abs : ("-".equals(sign) ? -abs : 0);
            monthlyNet.merge(key, signed, Double::sum);
        }
        double avgMonthlyNet = monthlyNet.values().stream().mapToDouble(Double::doubleValue).average().orElse(0);
        double projection12 = avgMonthlyNet * 12;
        double projectedYield = projectedInterestOrYieldEffects();
        double projectionWealth12 = totalAssets + projection12 + projectedYield;

        return new Summary(income, expenses, netCashflow, interest, depotValue, totalAssets,
                avgMonthlyNet, projection12, projectedYield, projectionWealth12,
                topCategories, topParties, bookings.size() + depotUms.size(), from, to);
    }

    /** Latest known account saldo per IBAN (Stichtag), from Interpreted saldo_nach_buchung. */
    private Map<String, Double> latestAccountBalances() {
        Map<String, Double> out = new LinkedHashMap<>();
        Map<String, LocalDate> dates = new HashMap<>();
        for (Map<String, String> b : readInterpretedBookings(null, null)) {
            if ("Depot".equalsIgnoreCase(b.getOrDefault("kontotyp", ""))) continue;
            String iban = b.getOrDefault("iban", "");
            if (iban.isBlank()) continue;
            if (!b.containsKey("saldo_nach_buchung")) continue;
            double saldo = parseDouble(b.get("saldo_nach_buchung"));
            LocalDate d = parseDate(b.get("buchungsdatum"));
            if (!out.containsKey(iban) || (d != null && (dates.get(iban) == null || !d.isBefore(dates.get(iban))))) {
                out.put(iban, saldo);
                if (d != null) dates.put(iban, d);
            }
        }
        return out;
    }

    /** Projected interest/render effects per account (no market price forecast). */
    private double projectedInterestOrYieldEffects() {
        double sum = 0;
        for (AccountForecast f : accountForecasts()) {
            double basis = "Depot".equalsIgnoreCase(f.type()) ? latestDepotValueForIban(f.iban()) : f.lastSaldo();
            if (basis == 0) basis = f.avgBalance();
            sum += basis * (f.ratePa() / 100.0);
        }
        return round2(sum);
    }

    private double latestDepotValueForIban(String iban) {
        return currentDepotHoldings().stream()
                .filter(p -> iban.equals(p.getOrDefault("iban", "")))
                .mapToDouble(p -> parseDouble(p.get("marktwert")))
                .sum();
    }

    private String classifyDepotUmsatzType(String umsatzart) {
        String l = umsatzart == null ? "" : umsatzart.toLowerCase(Locale.ROOT);
        if (l.contains("divid")) return "Dividende";
        if (l.contains("zins")) return "Zins";
        if (l.contains("steuer")) return "Steuer";
        if (l.contains("gebühr") || l.contains("gebuehr")) return "Gebühr";
        return "Sonstiges";
    }

    public List<AccountInterest> interestByAccount() {
        return interestByAccount(null, null);
    }

    public List<AccountInterest> interestByAccount(LocalDate from, LocalDate to) {
        List<Map<String, String>> bookings = readInterpretedBookings(from, to);
        Map<String, List<Map<String, String>>> byAccount = bookings.stream()
                .collect(Collectors.groupingBy(b -> b.getOrDefault("iban", "") + "|" + b.getOrDefault("kontotyp", "") + "|" + b.getOrDefault("bank", "") + "|" + b.getOrDefault("kontoinhaber", "")));

        List<AccountInterest> result = new ArrayList<>();
        for (var e : byAccount.entrySet()) {
            String[] parts = e.getKey().split("\\|", -1);
            String iban = parts.length > 0 ? parts[0] : "";
            String type = parts.length > 1 ? parts[1] : "";
            String bank = parts.length > 2 ? parts[2] : "";
            String holder = parts.length > 3 ? parts[3] : "";
            double zins = 0;
            double balanceSum = 0;
            int balanceCount = 0;
            LocalDate first = null;
            LocalDate last = null;
            for (Map<String, String> b : e.getValue()) {
                String bt = b.getOrDefault("buchungstyp", "");
                double abs = parseDouble(b.get("betrag_abs"));
                if (abs == 0) abs = Math.abs(parseDouble(b.get("betrag")));
                if ("Zins".equalsIgnoreCase(bt)) zins += abs;
                double saldo = parseDouble(b.get("saldo_nach_buchung"));
                if (saldo != 0) { balanceSum += saldo; balanceCount++; }
                LocalDate d = parseDate(b.get("buchungsdatum"));
                if (d != null) { if (first == null || d.isBefore(first)) first = d; if (last == null || d.isAfter(last)) last = d; }
            }
            double avgBalance = balanceCount > 0 ? balanceSum / balanceCount : 0;
            Double effectiveRate = (avgBalance > 0 && zins > 0) ? (zins / avgBalance) * 100.0 : null;
            // REQ-ZINS-003: annualize to p.a. based on the effective observation period
            if (effectiveRate != null) {
                LocalDate pFrom = from != null ? from : first;
                LocalDate pTo = to != null ? to : last;
                if (pFrom != null && pTo != null) {
                    long days = java.time.temporal.ChronoUnit.DAYS.between(pFrom, pTo) + 1;
                    if (days >= 30) effectiveRate = effectiveRate * (365.0 / days);
                }
            }
            ManualRateResolution manual = resolveManualRateForPeriod(iban, from, to);
            List<RateSegment> segments = rateSegments(iban, from, to);
            String note = manual.note();
            if (segments.size() > 1) note += " | Zinswechsel im Zeitraum (" + segments.size() + " Segmente)";
            Double displayedRate = effectiveRate != null ? Double.valueOf(round2(effectiveRate))
                    : manual.ratePa();
            result.add(new AccountInterest(bank, type, iban, holder, round2(zins), round2(avgBalance),
                    displayedRate, manual.ratePa(), manual.source(), note, segments));
        }
        result.sort(Comparator.comparing((AccountInterest a) -> a.ratePa() == null ? -1.0 : a.ratePa()).thenComparing(AccountInterest::interest));
        return result;
    }

    private List<RateSegment> rateSegments(String iban, LocalDate from, LocalDate to) {
        LocalDate pFrom = from != null ? from : LocalDate.of(2000, 1, 1);
        LocalDate pTo = to != null ? to : LocalDate.now();
        List<RateSegment> out = new ArrayList<>();
        for (OverridesService.RateEntry e : overridesService.rateHistory(iban)) {
            LocalDate eFrom = e.from() == null ? LocalDate.MIN : e.from();
            LocalDate eTo = e.to() == null ? LocalDate.MAX : e.to();
            LocalDate oFrom = pFrom.isAfter(eFrom) ? pFrom : eFrom;
            LocalDate oTo = pTo.isBefore(eTo) ? pTo : eTo;
            if (!oTo.isBefore(oFrom)) {
                out.add(new RateSegment(oFrom.toString(), (e.to() == null || pTo.isBefore(e.to())) ? oTo.toString() : "offen",
                        e.ratePa(), e.source()));
            }
        }
        return out;
    }

    public InterestOverview interestOverview(LocalDate from, LocalDate to) {
        List<AccountInterest> all = interestByAccount(from, to);
        List<AccountInterest> savings = all.stream().filter(a -> "Tagesgeld".equalsIgnoreCase(a.type()) || "Festgeld".equalsIgnoreCase(a.type())).toList();
        double weightedSum = 0;
        double weight = 0;
        double totalInterest = 0;
        for (AccountInterest a : savings) {
            totalInterest += a.interest();
            Double rate = a.ratePa() != null ? a.ratePa() : a.manualRatePa();
            if (rate != null && a.avgBalance() > 0) {
                weightedSum += rate * a.avgBalance();
                weight += a.avgBalance();
            }
        }
        Double weightedAvg = weight > 0 ? round2(weightedSum / weight) : null;
        return new InterestOverview(savings, weightedAvg, round2(totalInterest));
    }

    public List<MonthOption> last12MonthOptions(LocalDate reference) {
        List<MonthOption> out = new ArrayList<>();
        YearMonth start = YearMonth.from(reference.minusMonths(11).withDayOfMonth(1));
        for (int i = 0; i < 12; i++) {
            YearMonth ym = start.plusMonths(i);
            out.add(new MonthOption(ym.toString(), labelForMonth(ym), ym.atDay(1).toString(), ym.atEndOfMonth().toString()));
        }
        return out;
    }

    public List<YearOption> previousYearOptions(LocalDate reference) {
        int y = reference.getYear();
        List<YearOption> out = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            int year = y - i;
            out.add(new YearOption(String.valueOf(year), String.valueOf(year), LocalDate.of(year, 1, 1).toString(), LocalDate.of(year, 12, 31).toString()));
        }
        return out;
    }

    public static String labelForMonth(YearMonth ym) {
        String[] names = {"Januar","Februar","März","April","Mai","Juni","Juli","August","September","Oktober","November","Dezember"};
        return names[ym.getMonthValue()-1] + " " + ym.getYear();
    }

    public static boolean inPeriod(LocalDate date, LocalDate from, LocalDate to) {
        if (date == null) return from == null && to == null; // undated rows only in Gesamt
        if (from != null && date.isBefore(from)) return false;
        if (to != null && date.isAfter(to)) return false;
        return true;
    }

    public static LocalDate parseDateParam(String value) {
        if (value == null || value.isBlank()) return null;
        String v = value.trim();
        try { return LocalDate.parse(v, ISO); } catch (Exception ignored) {}
        try { return LocalDate.parse(v, DateTimeFormatter.ofPattern("dd.MM.yyyy")); } catch (Exception ignored) {}
        return null;
    }

    public List<AccountForecast> accountForecasts() {
        List<Map<String, String>> bookings = readInterpretedBookings(null, null);
        List<Map<String, String>> bestand = currentDepotHoldings();
        List<Map<String, String>> depotTransactions = readInterpretedDepotUmsatz(null, null);
        Map<String, List<Map<String, String>>> byAccount = bookings.stream()
                .collect(Collectors.groupingBy(this::accountKey));
        for (Map<String, String> row : bestand) {
            byAccount.computeIfAbsent(accountKey(row), ignored -> new ArrayList<>()).add(row);
        }
        for (Map<String, String> row : depotTransactions) {
            byAccount.computeIfAbsent(accountKey(row), ignored -> new ArrayList<>()).add(row);
        }

        List<AccountForecast> out = new ArrayList<>();
        for (var e : byAccount.entrySet()) {
            String[] parts = e.getKey().split("\\|", -1);
            String iban = parts.length > 0 ? parts[0] : "";
            String type = parts.length > 1 ? parts[1] : "";
            String bank = parts.length > 2 ? parts[2] : "";
            String holder = parts.length > 3 ? parts[3] : "";

            double zins = 0;
            double balanceSum = 0;
            int balanceCount = 0;
            double lastSaldo = 0;
            LocalDate lastDate = null;
            Map<String, Double> monthlyNet = new HashMap<>();
            for (Map<String, String> b : e.getValue()) {
                String bt = b.getOrDefault("buchungstyp", "");
                double abs = parseDouble(b.get("betrag_abs"));
                if (abs == 0) abs = Math.abs(parseDouble(b.get("betrag")));
                if ("Zins".equalsIgnoreCase(bt) || "Dividende".equalsIgnoreCase(bt)
                        || "Kapitalertrag".equalsIgnoreCase(bt)) {
                    double amount = parseDouble(b.get("umsatzbetrag"));
                    zins += amount != 0 ? amount
                            : ("-".equals(b.get("betrag_vorzeichen")) ? -abs : abs);
                }
                double feesAndTaxes = Math.abs(parseDouble(b.get("gebuehren")))
                        + Math.abs(parseDouble(b.get("steuern")));
                if (feesAndTaxes != 0) {
                    zins -= feesAndTaxes;
                } else if ("Gebühr".equalsIgnoreCase(bt) || "Steuer".equalsIgnoreCase(bt)) {
                    zins -= abs;
                }
                double saldo = parseDouble(b.get("saldo_nach_buchung"));
                if (saldo != 0) { balanceSum += saldo; balanceCount++; }
                LocalDate d = parseDate(b.get("buchungsdatum"));
                if (saldo != 0 && (lastDate == null || (d != null && !d.isBefore(lastDate)))) { lastSaldo = saldo; lastDate = d; }
                if (d != null) {
                    String key = d.getYear() + "-" + String.format("%02d", d.getMonthValue());
                    String sign = b.getOrDefault("betrag_vorzeichen", "");
                    double signed = "+".equals(sign) ? abs : ("-".equals(sign) ? -abs : 0);
                    monthlyNet.merge(key, signed, Double::sum);
                }
            }
            double avgBalance = balanceCount > 0 ? balanceSum / balanceCount : 0;
            double avgMonthlyNet = monthlyNet.isEmpty() ? 0 : monthlyNet.values().stream().mapToDouble(Double::doubleValue).average().orElse(0);

            // annualize like interestByAccount
            LocalDate first = null; LocalDate last = null;
            for (Map<String,String> b : e.getValue()) { LocalDate d = parseDate(b.get("buchungsdatum")); if (d!=null){ if(first==null||d.isBefore(first)) first=d; if(last==null||d.isAfter(last)) last=d; } }
            double ratePa = 0.0;
            String source = "regel";
            String assumption;
            double forecastAmount;
            if ("Tagesgeld".equalsIgnoreCase(type) || "Festgeld".equalsIgnoreCase(type)) {
                ratePa = (avgBalance > 0 && zins > 0) ? (zins / avgBalance) * 100.0 : 0.0;
                if (ratePa > 0 && first != null && last != null) { long days = java.time.temporal.ChronoUnit.DAYS.between(first,last); if (days>=30 && days<330) ratePa = ratePa * (365.0/days); else if (days>400) ratePa = ratePa * (365.0/days); }
                ManualRateResolution manual = resolveManualRateForPeriod(iban, null, null);
                if (manual.ratePa() != null) { ratePa = manual.ratePa(); source = manual.source(); }
                double basis = lastSaldo != 0 ? lastSaldo : avgBalance;
                forecastAmount = (basis * (ratePa / 100.0)) + (avgMonthlyNet * 12);
                assumption = "Zins p.a. aus Zinsgutschriften/Ø Saldo (annualisiert) oder manuellem Override. " + manual.note() + ". Prognose = Bestand*Satz + Ø Monatsnetto*12.";
            } else if ("Depot".equalsIgnoreCase(type)) {
                double market = bestand.stream()
                        .filter(b -> e.getKey().equals(accountKey(b)))
                        .mapToDouble(b -> parseDouble(b.get("marktwert")))
                        .sum();
                double basis = market;
                ratePa = (basis > 0 && zins != 0) ? (zins / basis) * 100.0 : 0.0;
                if (ratePa != 0 && first != null && last != null) { long days = java.time.temporal.ChronoUnit.DAYS.between(first,last); if (days>=30 && days<330) ratePa = ratePa * (365.0/days); else if (days>400) ratePa = ratePa * (365.0/days); }
                ManualRateResolution manual = resolveManualRateForPeriod(iban, null, null);
                if (manual.ratePa() != null) { ratePa = manual.ratePa(); source = manual.source(); }
                forecastAmount = basis * (ratePa / 100.0);
                assumption = "Depot: Netto aus Zins/Dividende/Kapitalertrag abzüglich Gebühren/Steuern relativ zum aktuellen Marktwert (annualisiert) oder manuelles Override; keine Kursprognose. " + manual.note() + ".";
            } else {
                ratePa = 0.0;
                ManualRateResolution manual = resolveManualRateForPeriod(iban, null, null);
                if (manual.ratePa() != null) { ratePa = manual.ratePa(); source = manual.source(); }
                forecastAmount = avgMonthlyNet * 12;
                assumption = "Giro/Verrechnungskonto: Zinssatz 0,00% p.a. sofern kein Override; Prognose = Ø Monatsnetto * 12. " + manual.note() + ".";
            }

            out.add(new AccountForecast(bank, type, iban, holder, round2(lastSaldo), round2(avgBalance), round2(zins), round2(ratePa), round2(avgMonthlyNet), round2(forecastAmount), source, assumption));
        }
        out.sort(Comparator.comparing(AccountForecast::type).thenComparing(AccountForecast::bank));
        return out;
    }

    private List<Map<String, String>> filterBookings(List<Map<String, String>> rows, String konto, String typ, String kategorie, String gegenpartei) {
        if (isBlank(konto) && isBlank(typ) && isBlank(kategorie) && isBlank(gegenpartei)) return rows;
        List<Map<String, String>> out = new ArrayList<>();
        for (Map<String, String> r : rows) {
            if (!isBlank(konto) && !(containsIgnoreCase(r.get("iban"), konto) || containsIgnoreCase(r.get("kontoinhaber"), konto))) continue;
            if (!isBlank(typ) && !containsIgnoreCase(r.get("kontotyp"), typ)) continue;
            if (!isBlank(kategorie) && !containsIgnoreCase(r.get("kategorie_haupt"), kategorie)) continue;
            if (!isBlank(gegenpartei) && !(containsIgnoreCase(r.get("gegenpartei_normalisiert"), gegenpartei) || containsIgnoreCase(r.get("gegenpartei_raw"), gegenpartei))) continue;
            out.add(r);
        }
        return out;
    }

    private String accountKey(Map<String, String> row) {
        return row.getOrDefault("iban", "") + "|" + row.getOrDefault("kontotyp", "") + "|"
                + row.getOrDefault("bank", "") + "|" + row.getOrDefault("kontoinhaber", "");
    }
    private boolean isBlank(String s) { return s == null || s.isBlank(); }
    private boolean containsIgnoreCase(String value, String needle) {
        if (value == null) return false;
        return value.toLowerCase(Locale.ROOT).contains(needle.trim().toLowerCase(Locale.ROOT));
    }

    private ManualRateResolution resolveManualRateForPeriod(String iban, LocalDate from, LocalDate to) {
        List<OverridesService.RateEntry> hist = overridesService.rateHistory(iban);
        if (hist.isEmpty()) return new ManualRateResolution(null, "regel", "kein manueller Zinssatz");
        LocalDate pFrom = from != null ? from : LocalDate.of(2000,1,1);
        LocalDate pTo = to != null ? to : LocalDate.now();
        double weighted = 0;
        long totalDays = 0;
        Double single = null;
        int count = 0;
        for (OverridesService.RateEntry e : hist) {
            LocalDate eFrom = e.from() == null ? LocalDate.MIN : e.from();
            LocalDate eTo = e.to() == null ? LocalDate.MAX : e.to();
            LocalDate oFrom = pFrom.isAfter(eFrom) ? pFrom : eFrom;
            LocalDate oTo = pTo.isBefore(eTo) ? pTo : eTo;
            if (oTo.isBefore(oFrom)) continue;
            long days = java.time.temporal.ChronoUnit.DAYS.between(oFrom, oTo) + 1;
            weighted += e.ratePa() * days;
            totalDays += days;
            single = e.ratePa();
            count++;
        }
        if (count == 0) return new ManualRateResolution(null, "regel", "kein manueller Zinssatz im Zeitraum");
        if (count == 1) return new ManualRateResolution(round2(single), "manuell", "manueller Zinssatz gültig im Zeitraum");
        return new ManualRateResolution(round2(weighted / totalDays), "manuell (wechselnd)", "Mischzins aus " + count + " Zinsperioden (tagegewichtet)");
    }

    private double round2(double v) { return Math.round(v * 100.0) / 100.0; }

    public record ManualRateResolution(Double ratePa, String source, String note) {}

    private double parseDouble(String v) {
        if (v == null || v.isBlank()) return 0.0;
        try { return Double.parseDouble(v.trim().replace(",", ".")); } catch (Exception e) { return 0.0; }
    }
    private LocalDate parseDate(String v) {
        return parseDateParam(v);
    }
    private String firstNonBlank(String a, String b) { return (a != null && !a.isBlank()) ? a : (b == null ? "" : b); }

    public record Summary(double income, double expenses, double netCashflow, double interest, double depotValue,
                          double totalAssets, double avgMonthlyNet, double projection12Months,
                          double projectedYield12Months, double projectionWealth12Months,
                          List<Map.Entry<String, Double>> topCategories,
                          List<Map.Entry<String, Double>> topParties,
                          int bookingCount, LocalDate from, LocalDate to) {}
    public record AccountInterest(String bank, String type, String iban, String holder, double interest, double avgBalance,
                                  Double ratePa, Double manualRatePa, String rateSource, String rateNote,
                                  List<RateSegment> segments) {}
    public record RateSegment(String from, String to, double ratePa, String source) {}
    public record InterestOverview(List<AccountInterest> accounts, Double weightedAvgRatePa, double totalInterest) {}
    public record MonthOption(String key, String label, String from, String to) {}
    public record YearOption(String key, String label, String from, String to) {}
    public record AccountForecast(String bank, String type, String iban, String holder,
                                  double lastSaldo, double avgBalance, double interest,
                                  double ratePa, double avgMonthlyNet, double forecast12Months,
                                  String source, String assumption) {}

    public record MonthlyCashflowPoint(String month, String label, double income, double expenses, double net) {}
    public record CategoryAmountPoint(String category, double amount) {}
    public record WealthPoint(String label, double totalAssets, String note) {}

    public List<MonthlyCashflowPoint> monthlyCashflow(LocalDate from, LocalDate to) {
        return monthlyCashflow(from, to, null, null, null, null);
    }

    public List<MonthlyCashflowPoint> monthlyCashflow(LocalDate from, LocalDate to, String konto, String typ, String kategorie, String gegenpartei) {
        List<Map<String, String>> bookings = filterBookings(readInterpretedBookings(from, to), konto, typ, kategorie, gegenpartei);
        Map<String, double[]> byMonth = new LinkedHashMap<>();
        for (Map<String, String> b : bookings) {
            LocalDate d = parseDate(b.get("buchungsdatum"));
            if (d == null) continue;
            String key = d.getYear() + "-" + String.format("%02d", d.getMonthValue());
            byMonth.putIfAbsent(key, new double[]{0.0, 0.0});
            double abs = parseDouble(b.get("betrag_abs"));
            if (abs == 0) abs = Math.abs(parseDouble(b.get("betrag")));
            String sign = b.getOrDefault("betrag_vorzeichen", "");
            String type = b.getOrDefault("buchungstyp", "");
            boolean isIncome = "+".equals(sign) || "Einnahme".equalsIgnoreCase(type) || "Zins".equalsIgnoreCase(type) || "Dividende".equalsIgnoreCase(type);
            boolean isExpense = "-".equals(sign) || "Ausgabe".equalsIgnoreCase(type) || "Steuer".equalsIgnoreCase(type) || "Gebühr".equalsIgnoreCase(type) || "GebǬhr".equalsIgnoreCase(type);
            double[] v = byMonth.get(key);
            if (isIncome) v[0] += abs;
            if (isExpense) v[1] += abs;
        }
        return byMonth.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> {
                    YearMonth ym = YearMonth.parse(e.getKey());
                    double income = round2(e.getValue()[0]);
                    double expenses = round2(e.getValue()[1]);
                    return new MonthlyCashflowPoint(e.getKey(), labelForMonth(ym), income, expenses, round2(income - expenses));
                })
                .toList();
    }

    public List<CategoryAmountPoint> topExpenseCategories(LocalDate from, LocalDate to, int limit) {
        return topExpenseCategories(from, to, limit, null, null, null, null);
    }

    public List<CategoryAmountPoint> topExpenseCategories(LocalDate from, LocalDate to, int limit, String konto, String typ, String kategorie, String gegenpartei) {
        List<Map<String, String>> bookings = filterBookings(readInterpretedBookings(from, to), konto, typ, kategorie, gegenpartei);
        Map<String, Double> byCategory = new LinkedHashMap<>();
        for (Map<String, String> b : bookings) {
            double abs = parseDouble(b.get("betrag_abs"));
            if (abs == 0) abs = Math.abs(parseDouble(b.get("betrag")));
            String sign = b.getOrDefault("betrag_vorzeichen", "");
            String type = b.getOrDefault("buchungstyp", "");
            boolean isExpense = "-".equals(sign) || "Ausgabe".equalsIgnoreCase(type) || "Steuer".equalsIgnoreCase(type) || "Gebühr".equalsIgnoreCase(type) || "GebǬhr".equalsIgnoreCase(type);
            if (!isExpense) continue;
            String category = b.getOrDefault("kategorie_haupt", "Sonstiges");
            if (category == null || category.isBlank()) category = "Sonstiges";
            byCategory.merge(category, abs, Double::sum);
        }
        return byCategory.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(Math.max(1, limit))
                .map(e -> new CategoryAmountPoint(e.getKey(), round2(e.getValue())))
                .toList();
    }

    public List<WealthPoint> wealthSeries(LocalDate from, LocalDate to) {
        // Build monthly points within range (or last 12 months if no range given)
        LocalDate end = to != null ? to : LocalDate.now();
        LocalDate start = from != null ? from : end.minusMonths(11).withDayOfMonth(1);
        YearMonth startYm = YearMonth.from(start.withDayOfMonth(1));
        YearMonth endYm = YearMonth.from(end.withDayOfMonth(1));

        List<Map<String, String>> allBookings = readInterpretedBookings(null, null);
        List<Map<String, String>> bestands = readInterpretedDepotBestand();

        // precompute latest saldo per iban per month-end (from booking rows that carry saldo)
        Map<String, List<Map.Entry<LocalDate, Double>>> saldoByIban = new HashMap<>();
        for (Map<String, String> b : allBookings) {
            String type = b.getOrDefault("kontotyp", "");
            if ("Depot".equalsIgnoreCase(type)) continue; // depot value comes from bestands
            double saldo = parseDouble(b.get("saldo_nach_buchung"));
            if (saldo == 0 && !b.containsKey("saldo_nach_buchung")) continue;
            LocalDate d = parseDate(b.get("buchungsdatum"));
            if (d == null) continue;
            String iban = b.getOrDefault("iban", "");
            if (iban.isBlank()) continue;
            saldoByIban.computeIfAbsent(iban, k -> new ArrayList<>()).add(Map.entry(d, saldo));
        }
        for (var list : saldoByIban.values()) list.sort(Map.Entry.comparingByKey());

        List<WealthPoint> out = new ArrayList<>();
        for (YearMonth ym = startYm; !ym.isAfter(endYm); ym = ym.plusMonths(1)) {
            LocalDate monthEnd = ym.atEndOfMonth();
            double total = 0.0;
            boolean hasAny = false;
            // last known saldo per non-depot account at/before monthEnd
            for (var e : saldoByIban.entrySet()) {
                Double last = null;
                for (var entry : e.getValue()) {
                    if (!entry.getKey().isAfter(monthEnd)) last = entry.getValue();
                    else break;
                }
                if (last != null) { total += last; hasAny = true; }
            }
            // depot: sum marktwert for positions whose stichtag month == ym (last wins per position)
            Map<String, Double> monthDepot = new LinkedHashMap<>();
            for (Map<String, String> p : bestands) {
                LocalDate d = parseDate(firstNonBlank(p.get("stichtag"), p.get("auszugsdatum")));
                if (d == null) continue;
                if (YearMonth.from(d).equals(ym)) {
                    String key = p.getOrDefault("iban", "") + "|" + p.getOrDefault("isin", "") + "|" + p.getOrDefault("wertpapiername", "");
                    monthDepot.put(key, parseDouble(p.get("marktwert"))); // last wins
                    hasAny = true;
                }
            }
            if (monthDepot.isEmpty()) {
                // fallback: latest month <= ym with depot data
                YearMonth latestYm = null;
                for (Map<String, String> p : bestands) {
                    LocalDate d = parseDate(firstNonBlank(p.get("stichtag"), p.get("auszugsdatum")));
                    if (d == null) continue;
                    YearMonth pym = YearMonth.from(d);
                    if (!pym.isAfter(ym) && (latestYm == null || pym.isAfter(latestYm))) latestYm = pym;
                }
                if (latestYm != null) {
                    for (Map<String, String> p : bestands) {
                        LocalDate d = parseDate(firstNonBlank(p.get("stichtag"), p.get("auszugsdatum")));
                        if (d == null) continue;
                        if (YearMonth.from(d).equals(latestYm)) {
                            String key = p.getOrDefault("iban", "") + "|" + p.getOrDefault("isin", "") + "|" + p.getOrDefault("wertpapiername", "");
                            monthDepot.put(key, parseDouble(p.get("marktwert")));
                            hasAny = true;
                        }
                    }
                }
            }
            for (double v : monthDepot.values()) total += v;

            if (hasAny) {
                out.add(new WealthPoint(labelForMonth(ym), round2(total), "Saldo (letzter bekannter Stand) + Depotmarktwert (Stichtag)"));
            }
        }
        return out;
    }
}
