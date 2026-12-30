package de.inffin.finance.service;

import de.inffin.finance.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChartSvgServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void rendersSvgsAndHandlesEmptyData() {
        ChartSvgService charts = new ChartSvgService();

        String emptyCash = charts.monthlyCashflowChart(List.of());
        assertTrue(emptyCash.contains("<svg"));
        assertTrue(emptyCash.contains("Keine Cashflow-Daten"));

        String cash = charts.monthlyCashflowChart(List.of(
                new AnalysisService.MonthlyCashflowPoint("2026-01", "Januar 2026", 1000.0, 400.0, 600.0),
                new AnalysisService.MonthlyCashflowPoint("2026-02", "Februar 2026", 1200.0, 900.0, 300.0)
        ));
        assertTrue(cash.contains("<svg"));
        assertTrue(cash.contains("Einnahmen"));
        assertTrue(cash.contains("Jan 26"));

        String cat = charts.categoryChart(List.of(
                new AnalysisService.CategoryAmountPoint("Lebensmittel", 123.45),
                new AnalysisService.CategoryAmountPoint("Wohnen", 980.0)
        ));
        assertTrue(cat.contains("Lebensmittel"));
        assertTrue(cat.contains("980,00"));

        String wealthHidden = charts.wealthChart(List.of(new AnalysisService.WealthPoint("Januar 2026", 1000.0, "x")), true);
        assertTrue(wealthHidden.contains("ausgeblendet"));

        String wealth = charts.wealthChart(List.of(
                new AnalysisService.WealthPoint("Januar 2026", 1000.0, "x"),
                new AnalysisService.WealthPoint("Februar 2026", 1500.0, "x")
        ), false);
        assertTrue(wealth.contains("<polyline"));
        assertTrue(wealth.contains("Vermögensentwicklung"));
    }

    @Test
    void analysisServiceAggregatesMonthlySeriesFromSyntheticCsv() throws Exception {
        AppProperties props = new AppProperties();
        props.setWorkdir(tempDir.toString());
        WorkspaceService ws = new WorkspaceService(props);
        ws.init();
        OverridesService overrides = new OverridesService(ws);
        AnalysisService analysis = new AnalysisService(ws, overrides);

        // create a synthetic interpreted CSV
        Path dir = ws.interpretedDir().resolve("Demo/Giro/DE001");
        Files.createDirectories(dir);
        String csv = String.join("\n",
                "datensatz_id;schema_version;quelle_datei;bank;kontotyp;iban;kontoinhaber;buchungsdatum;wertstellungsdatum;monat;jahr;betrag;betrag_abs;betrag_vorzeichen;waehrung;buchungsart;beschreibung_raw;gegenpartei_raw;gegenpartei_normalisiert;verwendungszweck_normalisiert;kategorie_haupt;kategorie_unter;buchungstyp;steuerrelevant;zinssatz_pa;prognose_satz_pa;prognose_quelle;konfidenz;klassifikation_quelle;modell_oder_regel;interpretationszeitpunkt;override_aktiv;rohdaten",
                "1;1;d.pdf;Demo;Giro;DE001;Max;2026-01-10;2026-01-10;01;2026;1000.00;1000.00;+;EUR;SEPA;Gehalt;Arbeitgeber;Arbeitgeber;Gehalt;Einkommen;;Einnahme;false;;0.00;regel;0.8;regel;rules-v1;2026-01-01T00:00:00Z;false;r",
                "2;1;d.pdf;Demo;Giro;DE001;Max;2026-01-15;2026-01-15;01;2026;-200.00;200.00;-;EUR;SEPA;Miete;Vermieter;Vermieter;Miete;Wohnen;;Ausgabe;false;;0.00;regel;0.8;regel;rules-v1;2026-01-01T00:00:00Z;false;r",
                "3;1;d.pdf;Demo;Giro;DE001;Max;2026-02-10;2026-02-10;02;2026;-50.00;50.00;-;EUR;SEPA;Strom;Stadtwerk;Stadtwerk;Strom;Versorger;;Ausgabe;false;;0.00;regel;0.8;regel;rules-v1;2026-01-01T00:00:00Z;false;r"
        );
        Files.writeString(dir.resolve("DE001_2026-02.csv"), csv);

        var monthly = analysis.monthlyCashflow(LocalDate.of(2026,1,1), LocalDate.of(2026,12,31));
        assertEquals(2, monthly.size());
        assertEquals("2026-01", monthly.get(0).month());
        assertEquals(1000.0, monthly.get(0).income(), 0.001);
        assertEquals(200.0, monthly.get(0).expenses(), 0.001);
        assertEquals(800.0, monthly.get(0).net(), 0.001);
        assertEquals(50.0, monthly.get(1).expenses(), 0.001);

        var cats = analysis.topExpenseCategories(LocalDate.of(2026,1,1), LocalDate.of(2026,12,31), 10);
        assertFalse(cats.isEmpty());
        assertEquals("Wohnen", cats.get(0).category());
        assertEquals(200.0, cats.get(0).amount(), 0.001);
    }
}
