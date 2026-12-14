package com.samadhanpoint.report;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PdfReportBuilderTest {
    @Test
    void buildsMultiPagePdfWithoutTruncatingPastFiftyLines() throws Exception {
        List<String> lines = new ArrayList<>();
        for (int i = 1; i <= 110; i++) {
            lines.add("MUM-2026-" + String.format("%06d", i) + " | ROADS_POTHOLES | Ward A | OPEN");
        }
        byte[] pdf = PdfReportBuilder.build(lines);
        String text = new String(pdf, StandardCharsets.ISO_8859_1);

        assertTrue(text.startsWith("%PDF-1.4"));
        assertTrue(text.contains("/Count 3"));
        assertTrue(text.contains("Page 1 of 3"));
        assertTrue(text.contains("Page 3 of 3"));
        assertTrue(text.contains("MUM-2026-000110"));
    }

    @Test
    void transliteratesDevanagariInsteadOfDroppingToQuestionMarks() throws Exception {
        byte[] pdf = PdfReportBuilder.build(List.of("MUM-2026-000001 | कचरा | Ward A"));
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        assertFalse(text.contains("???"));
        assertTrue(text.contains("kchraa"));
    }
}
