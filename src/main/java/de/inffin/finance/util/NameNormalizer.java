package de.inffin.finance.util;

import java.text.Normalizer;

public final class NameNormalizer {
    private NameNormalizer() {}

    public static String normalizeSegment(String input) {
        if (input == null) return "Unbekannt";
        String s = input.trim();
        if (s.isEmpty()) return "Unbekannt";

        // Transliterate German umlauts/eszett before stripping
        s = s.replace("Ä", "Ae")
             .replace("Ö", "Oe")
             .replace("Ü", "Ue")
             .replace("ä", "ae")
             .replace("ö", "oe")
             .replace("ü", "ue")
             .replace("ß", "ss");

        // Normalize unicode and replace non-alnum with underscore
        s = Normalizer.normalize(s, Normalizer.Form.NFKC);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '_') {
                out.append(c);
            } else {
                out.append('_');
            }
        }
        String result = out.toString().replaceAll("_+", "_");
        result = result.replaceAll("^_+", "").replaceAll("_+$", "");
        return result.isEmpty() ? "Unbekannt" : result;
    }

    public static String normalizeIban(String iban) {
        if (iban == null) return "UNBEKANNT_IBAN";
        String s = iban.replaceAll("\\s+", "").trim();
        return s.isEmpty() ? "UNBEKANNT_IBAN" : s.toUpperCase();
    }
}
