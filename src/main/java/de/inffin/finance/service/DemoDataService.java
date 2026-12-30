package de.inffin.finance.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@Service
public class DemoDataService {
    private final WorkspaceService workspace;

    public DemoDataService(WorkspaceService workspace) {
        this.workspace = workspace;
    }

    public int seedDemoInput() throws IOException {
        Files.createDirectories(workspace.inputDir());
        List<DemoDoc> docs = List.of(giroDemo(), tagesgeldDemo(), depotDemo());
        int created = 0;
        for (DemoDoc doc : docs) {
            Path out = workspace.inputDir().resolve(doc.fileName);
            if (Files.exists(out)) continue;
            writeSimplePdf(out, doc.lines);
            created++;
        }
        return created;
    }

    private DemoDoc giroDemo() {
        return new DemoDoc("demo_giro.pdf", List.of(
                "Bank: Demo Bank",
                "Kontotyp: Giro",
                "IBAN: DE00111122223333444455",
                "Kontoinhaber: Max Mustermann",
                "Erstellt am: 2026-03-31",
                "",
                "---BUCHUNGEN---",
                "Buchungsdatum;Wertstellung;Buchungsart;Beschreibung;Gegenkonto;GegenkontoName;Betrag;Richtung;Saldo;Referenz",
                "2026-03-01;2026-03-01;SEPA;Gehalt Maerz;DE00999988887777666655;Arbeitgeber GmbH;3200.00;Haben;5200.00;G001",
                "2026-03-02;2026-03-02;Karte;ALDI SUED Einkauf; ;ALDI SUED;54.32;Soll;5145.68;G002",
                "2026-03-05;2026-03-05;Lastschrift;Strom Abschlag Stadtwerke; ;Stadtwerke Musterstadt;89.00;Soll;5056.68;G003",
                "2026-03-10;2026-03-10;Lastschrift;Miete Wohnung; ;Vermieter Schmidt;980.00;Soll;4076.68;G004",
                "2026-03-15;2026-03-15;Karte;Tanken ARAL; ;ARAL Station;71.45;Soll;4005.23;G005",
                "2026-03-20;2026-03-20;SEPA;Internet Telekom; ;Telekom;39.99;Soll;3965.24;G006",
                "2026-03-25;2026-03-25;SEPA;Rueckerstattung; ;Versicherung;120.00;Haben;4085.24;G007",
                "---ENDE---"
        ));
    }

    private DemoDoc tagesgeldDemo() {
        return new DemoDoc("demo_tagesgeld.pdf", List.of(
                "Bank: Demo Sparbank",
                "Kontotyp: Tagesgeld",
                "IBAN: DE00777766665555444433",
                "Kontoinhaber: Max Mustermann",
                "Erstellt am: 2026-03-31",
                "",
                "---BUCHUNGEN---",
                "Buchungsdatum;Wertstellung;Buchungsart;Beschreibung;Gegenkonto;GegenkontoName;Betrag;Richtung;Saldo;Referenz",
                "2026-01-31;2026-01-31;Zins;Zinsgutschrift Januar; ;Demo Sparbank;18.50;Haben;10018.50;T001",
                "2026-02-28;2026-02-28;Zins;Zinsgutschrift Februar; ;Demo Sparbank;18.70;Haben;10037.20;T002",
                "2026-03-31;2026-03-31;Zins;Zinsgutschrift Maerz; ;Demo Sparbank;19.10;Haben;10056.30;T003",
                "---ENDE---"
        ));
    }

    private DemoDoc depotDemo() {
        return new DemoDoc("demo_depot.pdf", List.of(
                "Bank: Demo Broker",
                "Kontotyp: Depot",
                "IBAN: DE00555544443333222211",
                "Kontoinhaber: Max Mustermann",
                "Erstellt am: 2026-03-31",
                "",
                "---BESTAENDE---",
                "Valuta_Datum;ISIN;Wertpapiername;Stueckzahl;Kurs;Kursdatum;Marktwert;Waehrung",
                "2026-03-31;IE00B3RBWM25;Vanguard FTSE All-World;20;120.50;2026-03-31;2410.00;EUR",
                "2026-03-31;IE00B5BMR087;iShares Core S&P 500;5;520.00;2026-03-31;2600.00;EUR",
                "---ENDE---",
                "---UMSAETZE---",
                "Valuta_Datum;Umsatzart;ISIN;Wertpapiername;Stueckzahl;Kurs;Umsatzbetrag;Gebuehren;Steuern;Referenz",
                "2026-03-15;Dividende;IE00B3RBWM25;Vanguard FTSE All-World;20;0.45;9.00;0.00;0.00;D001",
                "2026-02-10;Kauf;IE00B5BMR087;iShares Core S&P 500;1;510.00;-510.00;1.00;0.00;D002",
                "---ENDE---"
        ));
    }

    private void writeSimplePdf(Path out, List<String> lines) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                cs.newLineAtOffset(50, 780);
                for (String line : lines) {
                    cs.showText(sanitize(line));
                    cs.newLineAtOffset(0, -14);
                }
                cs.endText();
            }
            Files.createDirectories(out.getParent());
            doc.save(out.toFile());
        }
    }

    private String sanitize(String s) {
        // Type1 Helvetica supports WinAnsi; replace unsupported chars simply
        if (s == null) return "";
        return s.replace("ä", "ae").replace("ö", "oe").replace("ü", "ue")
                .replace("Ä", "Ae").replace("Ö", "Oe").replace("Ü", "Ue").replace("ß", "ss");
    }

    private record DemoDoc(String fileName, List<String> lines) {}
}
