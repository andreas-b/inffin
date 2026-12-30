package de.inffin.finance.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NameNormalizerTest {

    @Test
    void normalizesGermanCharactersAndSpaces() {
        assertEquals("Max_Mustermann", NameNormalizer.normalizeSegment("Max Mustermann"));
        assertEquals("Muenchen_Koeln", NameNormalizer.normalizeSegment("München Köln"));
        assertEquals("Strasse", NameNormalizer.normalizeSegment("Straße"));
        assertEquals("Deutsche_Bank", NameNormalizer.normalizeSegment("Deutsche Bank"));
    }

    @Test
    void collapsesSpecialCharacters() {
        assertEquals("A_B_C", NameNormalizer.normalizeSegment("A***B__C"));
        assertEquals("Unbekannt", NameNormalizer.normalizeSegment("   "));
        assertEquals("Unbekannt", NameNormalizer.normalizeSegment(null));
    }

    @Test
    void normalizesIban() {
        assertEquals("DE0012345678", NameNormalizer.normalizeIban("de00 1234 5678"));
        assertEquals("UNBEKANNT_IBAN", NameNormalizer.normalizeIban(" "));
    }
}
