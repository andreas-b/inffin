package de.inffin.finance.service;

import de.inffin.finance.model.AccountType;
import de.inffin.finance.model.DocumentMetadata;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class MetadataExtractorTest {

    private final MetadataExtractor extractor = new MetadataExtractor();

    @Test
    void extractsLabeledMetadata() {
        String text = "Bank: Demo Bank\nKontotyp: Giro\nIBAN: DE00111122223333444455\nKontoinhaber: Max Mustermann\nErstellt am: 2026-03-31\n";
        DocumentMetadata meta = extractor.extract(text, "test.pdf");

        assertEquals("Demo Bank", meta.bank());
        assertEquals(AccountType.GIRO, meta.type());
        assertEquals("DE00111122223333444455", meta.iban());
        assertEquals("Max Mustermann", meta.accountHolder());
        assertEquals(LocalDate.of(2026, 3, 31), meta.statementDate());
    }

    @Test
    void marksIncompleteWhenMissing() {
        DocumentMetadata meta = extractor.extract("Bank: X\n", "x.pdf");
        assertNull(meta.type());
        assertNull(meta.iban());
        assertEquals("UNVOLLSTAENDIG", meta.confidenceNote());
    }
}
