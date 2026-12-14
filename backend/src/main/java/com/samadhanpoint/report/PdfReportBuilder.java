package com.samadhanpoint.report;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Dependency-free multi-page PDF-1.4 report builder.
 */
public final class PdfReportBuilder {
    private static final int LINES_PER_PAGE = 48;

    private PdfReportBuilder() {}

    public static byte[] build(List<String> lines) throws Exception {
        List<List<String>> pages = new ArrayList<>();
        if (lines != null) {
            for (int i = 0; i < lines.size(); i += LINES_PER_PAGE) {
                pages.add(lines.subList(i, Math.min(lines.size(), i + LINES_PER_PAGE)));
            }
        }
        if (pages.isEmpty()) pages.add(List.of("SamadhanPoint - Complaint Report"));

        List<String> objs = new ArrayList<>();
        objs.add("<< /Type /Catalog /Pages 2 0 R >>");
        int pageCount = pages.size();
        StringBuilder kids = new StringBuilder();
        for (int p = 0; p < pageCount; p++) {
            if (p > 0) kids.append(' ');
            kids.append(4 + p * 2).append(" 0 R");
        }
        objs.add("<< /Type /Pages /Kids [" + kids + "] /Count " + pageCount + " >>");
        objs.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");

        for (int p = 0; p < pageCount; p++) {
            int contentObjNum = 5 + p * 2;
            objs.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 3 0 R >> >> /Contents " + contentObjNum + " 0 R >>");
            StringBuilder content = new StringBuilder("BT\n/F1 9 Tf\n45 760 Td\n");
            List<String> pageLines = pages.get(p);
            for (int i = 0; i < pageLines.size(); i++) {
                if (i > 0) content.append("0 -14 Td\n");
                content.append("(").append(escape(pageLines.get(i))).append(") Tj\n");
            }
            content.append("0 -18 Td\n(Page ").append(p + 1).append(" of ").append(pageCount).append(") Tj\n");
            content.append("ET\n");
            byte[] stream = content.toString().getBytes(StandardCharsets.ISO_8859_1);
            objs.add("<< /Length " + stream.length + " >>\nstream\n" + new String(stream, StandardCharsets.ISO_8859_1) + "endstream");
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("%PDF-1.4\n%".getBytes(StandardCharsets.ISO_8859_1));
        List<Integer> offsets = new ArrayList<>();
        offsets.add(0);
        for (int i = 0; i < objs.size(); i++) {
            offsets.add(out.size());
            out.write((i + 1 + " 0 obj\n").getBytes(StandardCharsets.ISO_8859_1));
            out.write(objs.get(i).getBytes(StandardCharsets.ISO_8859_1));
            out.write("\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
        }
        int xref = out.size();
        out.write(("xref\n0 " + (objs.size() + 1) + "\n").getBytes(StandardCharsets.ISO_8859_1));
        out.write("0000000000 65535 f \n".getBytes(StandardCharsets.ISO_8859_1));
        for (int i = 1; i < offsets.size(); i++) {
            out.write(String.format(Locale.ROOT, "%010d 00000 n \n", offsets.get(i)).getBytes(StandardCharsets.ISO_8859_1));
        }
        out.write(("trailer\n<< /Size " + (objs.size() + 1) + " /Root 1 0 R >>\nstartxref\n" + xref + "\n%%EOF\n").getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static String escape(String s) {
        if (s == null) return "";
        String ascii = transliterateDevanagari(s);
        return ascii.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)").replaceAll("[^\\x20-\\x7E]", "?");
    }

    private static String transliterateDevanagari(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c < '\u0900' || c > '\u097F') {
                sb.append(c);
                continue;
            }
            sb.append(switch (c) {
                case 'अ' -> "a"; case 'आ', 'ा' -> "aa"; case 'इ', 'ि' -> "i"; case 'ई', 'ी' -> "ee";
                case 'उ', 'ु' -> "u"; case 'ऊ', 'ू' -> "oo"; case 'ए', 'े' -> "e"; case 'ऐ', 'ै' -> "ai";
                case 'ओ', 'ो' -> "o"; case 'औ', 'ौ' -> "au"; case 'ं' -> "n"; case 'ः' -> "h"; case '्' -> "";
                case 'क' -> "k"; case 'ख' -> "kh"; case 'ग' -> "g"; case 'घ' -> "gh";
                case 'च' -> "ch"; case 'छ' -> "chh"; case 'ज' -> "j"; case 'झ' -> "jh";
                case 'ट' -> "t"; case 'ठ' -> "th"; case 'ड' -> "d"; case 'ढ' -> "dh"; case 'ण' -> "n";
                case 'त' -> "t"; case 'थ' -> "th"; case 'द' -> "d"; case 'ध' -> "dh"; case 'न' -> "n";
                case 'प' -> "p"; case 'फ' -> "ph"; case 'ब' -> "b"; case 'भ' -> "bh"; case 'म' -> "m";
                case 'य' -> "y"; case 'र' -> "r"; case 'ल', 'ळ' -> "l"; case 'व' -> "v";
                case 'श', 'ष' -> "sh"; case 'स' -> "s"; case 'ह' -> "h";
                case '०' -> "0"; case '१' -> "1"; case '२' -> "2"; case '३' -> "3"; case '४' -> "4";
                case '५' -> "5"; case '६' -> "6"; case '७' -> "7"; case '८' -> "8"; case '९' -> "9";
                default -> "";
            });
        }
        return sb.toString();
    }
}
