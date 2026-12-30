package de.inffin.finance.model;

import java.time.LocalDate;

public record DocumentMetadata(
        String bank,
        AccountType type,
        String iban,
        String accountHolder,
        LocalDate statementDate,
        String sourceFileName,
        String confidenceNote
) {
}
