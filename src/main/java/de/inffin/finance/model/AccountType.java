package de.inffin.finance.model;

public enum AccountType {
    GIRO("Giro"),
    VERRECHNUNGSKONTO("Verrechnungskonto"),
    TAGESGELD("Tagesgeld"),
    FESTGELD("Festgeld"),
    DEPOT("Depot");

    private final String label;

    AccountType(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static AccountType fromLabel(String value) {
        if (value == null) return null;
        String v = value.trim();
        for (AccountType t : values()) {
            if (t.label.equalsIgnoreCase(v) || t.name().equalsIgnoreCase(v)) return t;
        }
        return null;
    }
}
