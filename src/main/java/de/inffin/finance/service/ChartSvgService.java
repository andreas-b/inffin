package de.inffin.finance.service;

import org.springframework.stereotype.Service;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.List;
import java.util.Locale;

@Service
public class ChartSvgService {

    private static final DecimalFormat DE = new DecimalFormat("#,##0.00", new DecimalFormatSymbols(Locale.GERMANY));

    public String monthlyCashflowChart(List<AnalysisService.MonthlyCashflowPoint> points) {
        if (points == null || points.isEmpty()) return placeholder("Keine Cashflow-Daten im gewählten Zeitraum.");
        int n = points.size();
        int left = 70, right = 20, top = 20, bottom = 50;
        int plotH = 220;
        int groupW = 54;
        int width = Math.max(520, left + right + n * groupW);
        int height = top + plotH + bottom + 30;

        double max = 0.0;
        for (var p : points) {
            max = Math.max(max, Math.max(p.income(), Math.max(p.expenses(), Math.abs(p.net()))));
        }
        if (max <= 0) max = 1.0;
        max = max * 1.15;

        StringBuilder sb = new StringBuilder();
        sb.append(svgStart(width, height));
        sb.append("<rect x='0' y='0' width='").append(width).append("' height='").append(height).append("' fill='#fff'/>\n");
        sb.append(text(14, 16, "Einnahmen / Ausgaben / Netto pro Monat", "#333", 13, "font-weight:bold"));

        // grid + y axis
        for (int i = 0; i <= 4; i++) {
            double v = max * i / 4.0;
            int y = top + plotH - (int) Math.round(v / max * plotH);
            sb.append(line(left, y, width - right, y, "#e6e6e6", 1));
            sb.append(text(5, y + 4, formatEuroCompact(v), "#666", 10, ""));
        }
        sb.append(line(left, top, left, top + plotH, "#888", 1));
        sb.append(line(left, top + plotH, width - right, top + plotH, "#888", 1));

        for (int i = 0; i < n; i++) {
            var p = points.get(i);
            int gx = left + i * groupW + 10;
            int barW = 10;
            drawBar(sb, gx, top, plotH, max, p.income(), barW, "#4c9a5a");
            drawBar(sb, gx + 12, top, plotH, max, p.expenses(), barW, "#d96c5a");
            // net can be negative
            drawNetBar(sb, gx + 24, top, plotH, max, p.net(), barW, "#3b82c4");
            sb.append(text(gx - 2, top + plotH + 16, esc(shortMonth(p.label())), "#555", 9, ""));
        }

        // legend
        int ly = height - 10;
        legend(sb, left, ly, "#4c9a5a", "Einnahmen");
        legend(sb, left + 90, ly, "#d96c5a", "Ausgaben");
        legend(sb, left + 170, ly, "#3b82c4", "Netto");
        sb.append("</svg>");
        return sb.toString();
    }

    public String categoryChart(List<AnalysisService.CategoryAmountPoint> points) {
        if (points == null || points.isEmpty()) return placeholder("Keine Ausgaben-Kategorien im gewählten Zeitraum.");
        int n = points.size();
        int left = 160, right = 60, top = 24, bottom = 20;
        int rowH = 28;
        int plotW = 360;
        int width = left + plotW + right;
        int height = top + n * rowH + bottom;
        double max = points.stream().mapToDouble(AnalysisService.CategoryAmountPoint::amount).max().orElse(1.0);
        if (max <= 0) max = 1.0;

        StringBuilder sb = new StringBuilder();
        sb.append(svgStart(width, height));
        sb.append("<rect x='0' y='0' width='").append(width).append("' height='").append(height).append("' fill='#fff'/>\n");
        sb.append(text(14, 16, "Top-Ausgaben nach Kategorie", "#333", 13, "font-weight:bold"));
        for (int i = 0; i < n; i++) {
            var p = points.get(i);
            int y = top + i * rowH;
            int bw = (int) Math.round(p.amount() / max * plotW);
            if (bw < 0) bw = 0;
            sb.append(text(10, y + 17, esc(p.category()), "#444", 11, ""));
            sb.append("<rect x='").append(left).append("' y='").append(y + 4).append("' width='").append(bw)
                    .append("' height='18' rx='3' fill='#6aaed6'/>");
            sb.append(text(left + bw + 6, y + 17, esc(formatEuro(p.amount())), "#555", 10, ""));
        }
        sb.append("</svg>");
        return sb.toString();
    }

    public String wealthChart(List<AnalysisService.WealthPoint> points, boolean hidden) {
        if (hidden) return placeholder("Gesamtvermögen ausgeblendet (Datenschutzmodus).");
        if (points == null || points.isEmpty()) return placeholder("Keine Vermögensdaten für eine Zeitreihe verfügbar.");
        int n = points.size();
        int left = 80, right = 20, top = 24, bottom = 55;
        int plotH = 220;
        int step = Math.max(50, (700 - left - right) / Math.max(1, n - 1));
        int width = Math.max(520, left + right + step * Math.max(1, n - 1) + 20);
        int height = top + plotH + bottom + 30;

        double min = points.stream().mapToDouble(AnalysisService.WealthPoint::totalAssets).min().orElse(0);
        double max = points.stream().mapToDouble(AnalysisService.WealthPoint::totalAssets).max().orElse(1);
        if (min > 0) min = 0; // anchor at 0 for clarity
        double range = max - min;
        if (range <= 0) range = 1.0;
        max = max + range * 0.1;
        range = max - min;

        StringBuilder sb = new StringBuilder();
        sb.append(svgStart(width, height));
        sb.append("<rect x='0' y='0' width='").append(width).append("' height='").append(height).append("' fill='#fff'/>\n");
        sb.append(text(14, 16, "Vermögensentwicklung (Näherung)", "#333", 13, "font-weight:bold"));

        for (int i = 0; i <= 4; i++) {
            double v = min + range * i / 4.0;
            int y = top + plotH - (int) Math.round((v - min) / range * plotH);
            sb.append(line(left, y, width - right, y, "#e6e6e6", 1));
            sb.append(text(5, y + 4, formatEuroCompact(v), "#666", 10, ""));
        }
        sb.append(line(left, top, left, top + plotH, "#888", 1));
        sb.append(line(left, top + plotH, width - right, top + plotH, "#888", 1));

        // line
        StringBuilder pointsAttr = new StringBuilder();
        for (int i = 0; i < n; i++) {
            int x = left + (n == 1 ? (width - left - right) / 2 : i * step);
            int y = top + plotH - (int) Math.round((points.get(i).totalAssets() - min) / range * plotH);
            if (i > 0) pointsAttr.append(' ');
            pointsAttr.append(x).append(',').append(y);
        }
        sb.append("<polyline fill='none' stroke='#2f7d4f' stroke-width='2' points='").append(pointsAttr).append("'/>\n");
        for (int i = 0; i < n; i++) {
            int x = left + (n == 1 ? (width - left - right) / 2 : i * step);
            int y = top + plotH - (int) Math.round((points.get(i).totalAssets() - min) / range * plotH);
            sb.append("<circle cx='").append(x).append("' cy='").append(y).append("' r='3' fill='#2f7d4f'/>");
            if (n <= 18 || i % Math.max(1, n / 10) == 0 || i == n - 1) {
                sb.append(text(x - 14, top + plotH + 16, esc(shortMonth(points.get(i).label())), "#555", 9, ""));
            }
        }
        sb.append(text(left, height - 8, "Hinweis: Saldo (letzter bekannter Stand) + Depotmarktwert (Stichtag), keine Kursprognose.", "#777", 9, ""));
        sb.append("</svg>");
        return sb.toString();
    }

    private void drawBar(StringBuilder sb, int x, int top, int plotH, double max, double value, int w, String color) {
        int h = (int) Math.round((Math.max(0, value) / max) * plotH);
        int y = top + plotH - h;
        sb.append("<rect x='").append(x).append("' y='").append(y).append("' width='").append(w).append("' height='").append(h)
                .append("' fill='").append(color).append("' rx='1'/>");
    }

    private void drawNetBar(StringBuilder sb, int x, int top, int plotH, double max, double value, int w, String color) {
        int zeroY = top + plotH; // since we scale 0..max for simplicity
        int h = (int) Math.round((Math.abs(value) / max) * plotH);
        int y = zeroY - h;
        String c = value < 0 ? "#b85c5c" : color;
        sb.append("<rect x='").append(x).append("' y='").append(y).append("' width='").append(w).append("' height='").append(h)
                .append("' fill='").append(c).append("' rx='1'/>");
    }

    private void legend(StringBuilder sb, int x, int y, String color, String label) {
        sb.append("<rect x='").append(x).append("' y='").append(y - 10).append("' width='10' height='10' fill='").append(color).append("'/>");
        sb.append(text(x + 14, y - 1, esc(label), "#555", 10, ""));
    }

    private String svgStart(int w, int h) {
        return "<svg xmlns='http://www.w3.org/2000/svg' width='" + w + "' height='" + h + "' viewBox='0 0 " + w + " " + h + "' role='img'>";
    }

    private String line(int x1, int y1, int x2, int y2, String stroke, int sw) {
        return "<line x1='" + x1 + "' y1='" + y1 + "' x2='" + x2 + "' y2='" + y2 + "' stroke='" + stroke + "' stroke-width='" + sw + "'/>";
    }

    private String text(int x, int y, String value, String fill, int size, String extra) {
        return "<text x='" + x + "' y='" + y + "' fill='" + fill + "' font-size='" + size + "' font-family='Arial,sans-serif'" + (extra == null || extra.isBlank() ? "" : " style='" + extra + "'") + ">" + value + "</text>";
    }

    private String placeholder(String message) {
        String safe = esc(message);
        return "<svg xmlns='http://www.w3.org/2000/svg' width='640' height='80' viewBox='0 0 640 80' role='img'>" +
                "<rect x='0' y='0' width='640' height='80' fill='#fff' stroke='#e5e5e5'/>" +
                "<text x='16' y='45' fill='#666' font-size='13' font-family='Arial,sans-serif'>" + safe + "</text></svg>";
    }

    private String formatEuro(double v) {
        return DE.format(v) + " €";
    }

    private String formatEuroCompact(double v) {
        // compact for axis
        if (Math.abs(v) >= 1000) return String.format(Locale.GERMANY, "%,.0f €", v);
        return String.format(Locale.GERMANY, "%,.0f €", v);
    }

    private String shortMonth(String label) {
        if (label == null) return "";
        // "März 2026" -> "Mär 26" style simplified
        String[] parts = label.trim().split("\\s+");
        if (parts.length == 2) {
            String m = parts[0];
            String y = parts[1];
            String ms = m.length() > 3 ? m.substring(0, 3) : m;
            String ys = y.length() >= 4 ? y.substring(2) : y;
            return ms + " " + ys;
        }
        return label;
    }

    private String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }
}
