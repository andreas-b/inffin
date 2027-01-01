package de.inffin.finance.service;

import de.inffin.finance.model.AccountType;
import de.inffin.finance.model.DocumentMetadata;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class MetadataExtractor {

    private static final Pattern IBAN = Pattern.compile("\\b([A-Z]{2}\\d{2}[A-Z0-9 ]{10,34})\\b");
    private static final DateTimeFormatter[] DATE_FORMATS = new DateTimeFormatter[] {
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("dd.MM.yyyy"),
            DateTimeFormatter.ofPattern("dd.MM.yy"),
            DateTimeFormatter.ofPattern("d.M.yyyy")
    };

    private final MappingService mappingService;

    public MetadataExtractor() {
        this.mappingService = null;
    }

    @Autowired
    public MetadataExtractor(MappingService mappingService) {
        this.mappingService = mappingService;
    }

    public DocumentMetadata extract(String text, String sourceFileName) {
        return extractResult(text, sourceFileName).metadata();
    }

    public MappingService.ExtractionResult extractResult(String text, String sourceFileName) {
        if (mappingService != null) {
            return mappingService.extract(text, sourceFileName);
        }
        return heuristicResult(text, sourceFileName);
    }

    /** Fallback for direct construction in tests / no-mapping context. */
    public static MappingService.ExtractionResult heuristicResult(String text, String sourceFileName) {
        String bank = findLabel(text, "Bank", "Institut", "Kreditinstitut");
        String typeStr = findLabel(text, "Kontotyp", "Kontoart", "Typ");
        String iban = findLabel(text, "IBAN");
        String holder = findLabel(text, "Kontoinhaber", "Inhaber", "Name");
        String dateStr = findLabel(text, "Erstellt am", "Erstellungsdatum", "Kontoauszug vom", "Datum");

        if (iban == null) {
            Matcher m = IBAN.matcher(text == null ? "" : text.replace(" ", ""));
            if (m.find()) iban = m.group(1);
        }
        if (iban == null) {
            Matcher m = IBAN.matcher(text == null ? "" : text);
            if (m.find()) iban = m.group(1).replace(" ", "");
        }

        LocalDate date = parseDate(dateStr);
        // REQ-ST2-007: kein Raten aus beliebigen Datumsfunden; fehlendes Erstellungs-/Abschlussdatum => Klaerung noetig
        if (date == null) {
            date = parseDate(findLabel(text, "Zeitraumende", "Abschlussdatum", "Kontoauszug bis"));
        }

        AccountType type = AccountType.fromLabel(typeStr);
        if (type == null) type = inferType(text);

        String confidence = (bank != null && type != null && iban != null && holder != null && date != null)
                ? "OK" : "UNVOLLSTAENDIG";
        DocumentMetadata meta = new DocumentMetadata(bank, type, iban, holder, date, sourceFileName, confidence);
        java.util.Map<String, String> recognized = new java.util.LinkedHashMap<>();
        recognized.put("bank", bank == null ? "" : bank);
        recognized.put("type", type != null ? type.label() : (typeStr == null ? "" : typeStr));
        recognized.put("iban", iban == null ? "" : iban);
        recognized.put("accountHolder", holder == null ? "" : holder);
        recognized.put("statementDate", date != null ? date.toString() : (dateStr == null ? "" : dateStr));
        double conf = "OK".equals(confidence) ? 0.75 : 0.35;
        return new MappingService.ExtractionResult(meta, conf, null, null, recognized, "Heuristik (ohne MappingService)");
    }

    private static String findLabel(String text, String... labels) {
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
                if (lower.startsWith(needle + " ") || lower.equals(needle)) {
                    String value = trimmed.substring(Math.min(trimmed.length(), label.length())).trim();
                    value = value.replaceFirst("^[:\\-]\\s*", "").trim();
                    if (!value.isEmpty()) return value;
                }
            }
        }
        return null;
    }

    private static LocalDate findAnyLabeledDate(String text) {
        if (text == null) return null;
        Pattern p = Pattern.compile("(\\d{4}-\\d{2}-\\d{2}|\\d{2}\\.\\d{2}\\.\\d{4})");
        Matcher m = p.matcher(text);
        if (m.find()) return parseDate(m.group(1));
        return null;
    }

    private static LocalDate parseDate(String value) {
        if (value == null) return null;
        String v = value.trim();
        Matcher m = Pattern.compile("(\\d{4}-\\d{2}-\\d{2}|\\d{2}\\.\\d{2}\\.\\d{4}|\\d{2}\\.\\d{2}\\.\\d{2})").matcher(v);
        if (m.find()) v = m.group(1);
        for (DateTimeFormatter f : DATE_FORMATS) {
            try { return LocalDate.parse(v, f); } catch (DateTimeParseException ignored) {}
        }
        return null;
    }

    private static AccountType inferType(String text) {
        if (text == null) return null;
        String l = text.toLowerCase(Locale.ROOT);
        if (l.contains("tagesgeld")) return AccountType.TAGESGELD;
        if (l.contains("festgeld")) return AccountType.FESTGELD;
        if (l.contains("depot")) return AccountType.DEPOT;
        if (l.contains("verrechnungskonto")) return AccountType.VERRECHNUNGSKONTO;
        if (l.contains("giro")) return AccountType.GIRO;
        return null;
    }
}
