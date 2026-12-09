/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.amazon.lending.uat.report;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

import java.awt.Color;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** A top-to-bottom A4 layout over PDFBox with measured text wrapping, tables, marks and page footers. */
final class PdfCanvas {
    static final PDType1Font REGULAR = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    static final PDType1Font BOLD = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    static final PDType1Font ITALIC = new PDType1Font(Standard14Fonts.FontName.HELVETICA_OBLIQUE);
    /** For commands the reader types. */
    static final PDType1Font MONO = new PDType1Font(Standard14Fonts.FontName.COURIER_BOLD);
    static final float LEFT = 40;
    static final float WIDTH = PDRectangle.A4.getWidth() - 2 * LEFT;
    static final float TOP = 40;
    /** Space kept free at the bottom of each page for the footer. */
    static final float BOTTOM = 56;
    static final float PAD = 3;

    /** A mark drawn before a cell's text. */
    enum Mark { NONE, TICK, CROSS, BULLET }

    /** One line of text before wrapping, in one font, size and colour. */
    record Span(String text, PDType1Font font, float size, Color colour) {
        float leading() {
            return size * 1.3f;
        }
    }

    /** A table cell: spans, each wrapped to the column, and an optional mark before the first. */
    record Cell(List<Span> spans, Mark mark) {
        Cell(Span... spans) {
            this(List.of(spans), Mark.NONE);
        }
    }

    /** A column: header text and width. */
    record Column(String head, float width) {
    }

    /** A table row with cells and an optional background, or a full-width group heading. */
    record Row(List<Cell> cells, Color fill, String heading) {
        static Row of(Color fill, Cell... cells) {
            return new Row(List.of(cells), fill, null);
        }

        static Row heading(String text) {
            return new Row(List.of(), null, text);
        }
    }

    private final PDDocument doc;
    private final List<PDPage> pages = new ArrayList<>();
    private PDPageContentStream out;
    private float y;

    PdfCanvas(PDDocument doc) throws IOException {
        this.doc = doc;
        newPage();
    }

    float y() {
        return y;
    }

    void down(float dy) {
        y -= dy;
    }

    /** Starts a new page unless {@code height} fits above the footer. */
    void need(float height) throws IOException {
        if (y - height < BOTTOM) {
            newPage();
        }
    }

    void newPage() throws IOException {
        if (out != null) {
            out.close();
        }
        PDPage page = new PDPage(PDRectangle.A4);
        doc.addPage(page);
        pages.add(page);
        out = new PDPageContentStream(doc, page);
        y = PDRectangle.A4.getHeight() - TOP;
    }

    /** Closes the last page's stream and writes {@code footer(page, pages)} at the bottom of every page. */
    void finish(Footer footer) throws IOException {
        out.close();
        for (int i = 0; i < pages.size(); i++) {
            try (PDPageContentStream s = new PDPageContentStream(doc, pages.get(i),
                    PDPageContentStream.AppendMode.APPEND, true)) {
                out = s;
                footer.draw(this, i + 1, pages.size());
            }
        }
    }

    /** Draws one page's footer. */
    interface Footer {
        void draw(PdfCanvas canvas, int page, int pages) throws IOException;
    }

    /** {@code s} with its baseline at {@code baseline}. */
    void text(PDType1Font font, float size, Color colour, float x, float baseline, String s) throws IOException {
        out.beginText();
        out.setFont(font, size);
        out.setNonStrokingColor(colour);
        out.newLineAtOffset(x, baseline);
        out.showText(printable(s));
        out.endText();
    }

    void fill(Color colour, float x, float bottom, float w, float h) throws IOException {
        out.setNonStrokingColor(colour);
        out.addRect(x, bottom, w, h);
        out.fill();
    }

    void line(Color colour, float lineWidth, float x1, float y1, float x2, float y2) throws IOException {
        polyline(colour, lineWidth, x1, y1, x2, y2);
    }

    /** A tick, bullet or cross about {@code size} wide, its bottom on {@code baseline}; nothing for NONE. */
    void mark(Mark mark, Color colour, float x, float baseline, float size) throws IOException {
        switch (mark) {
            case TICK -> polyline(colour, 1.4f, x, baseline + size * 0.45f, x + size * 0.35f, baseline + size * 0.1f,
                    x + size * 0.95f, baseline + size * 0.85f);
            case BULLET -> fill(colour, x + size * 0.25f, baseline + size * 0.25f, size * 0.32f, size * 0.32f);
            case CROSS -> {
                float s = size * 0.8f;
                line(colour, 1.4f, x, baseline, x + s, baseline + s);
                line(colour, 1.4f, x, baseline + s, x + s, baseline);
            }
            default -> {
            }
        }
    }

    private void polyline(Color colour, float lineWidth, float... xy) throws IOException {
        out.setStrokingColor(colour);
        out.setLineWidth(lineWidth);
        out.moveTo(xy[0], xy[1]);
        for (int i = 2; i < xy.length; i += 2) {
            out.lineTo(xy[i], xy[i + 1]);
        }
        out.stroke();
    }

    /** A paragraph at {@code x}, wrapped to {@code width}, moving down. */
    void paragraph(Span span, float x, float width) throws IOException {
        for (String part : wrap(span.text(), span.font(), span.size(), width)) {
            need(span.leading());
            text(span.font(), span.size(), span.colour(), x, y - span.size(), part);
            y -= span.leading();
        }
    }

    /** The height {@code spans} take when each is wrapped to {@code width}. */
    static float height(List<Span> spans, float width) throws IOException {
        float h = 0;
        for (Span s : spans) {
            h += wrap(s.text(), s.font(), s.size(), width).size() * s.leading();
        }
        return h;
    }

    /** Draws {@code spans} wrapped to {@code width} from the top {@code top}; returns the height used. */
    float spans(List<Span> spans, float x, float top, float width) throws IOException {
        float at = top;
        for (Span s : spans) {
            for (String part : wrap(s.text(), s.font(), s.size(), width)) {
                text(s.font(), s.size(), s.colour(), x, at - s.size(), part);
                at -= s.leading();
            }
        }
        return top - at;
    }

    static final Color RULE = new Color(0xD0, 0xD0, 0xD0);
    static final Color HEAD_FILL = new Color(0xE8, 0xEB, 0xEF);
    static final Color GROUP_FILL = new Color(0xF5, 0xF6, 0xF8);
    private static final float HEAD_SIZE = 9;
    private static final float MARK_WIDTH = 11;

    /** Draws a table whose header repeats on each new page, keeping a group heading with the row after it. */
    void table(List<Column> columns, List<Row> rows) throws IOException {
        table(columns, rows, null);
    }

    /** As {@link #table(List, List)}; {@code continued}, if set, is printed above the header on a later page. */
    void table(List<Column> columns, List<Row> rows, String continued) throws IOException {
        float headHeight = HEAD_SIZE * 1.3f + 2 * PAD;
        boolean headerDrawn = false;
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            float h = rowHeight(columns, row);
            float keep = row.heading() != null && i + 1 < rows.size() ? rowHeight(columns, rows.get(i + 1)) : 0;
            if (!headerDrawn || y - h - keep < BOTTOM) {
                if (headerDrawn || y - headHeight - h - keep < BOTTOM) {
                    newPage();
                    if (headerDrawn && continued != null) {
                        text(BOLD, 9.5f, Color.GRAY, LEFT, y - 9.5f, continued);
                        y -= 15;
                    }
                }
                header(columns, headHeight);
                headerDrawn = true;
            }
            drawRow(columns, row, h);
        }
    }

    private void header(List<Column> columns, float h) throws IOException {
        fill(HEAD_FILL, LEFT, y - h, WIDTH, h);
        float x = LEFT;
        for (Column c : columns) {
            text(BOLD, HEAD_SIZE, Color.DARK_GRAY, x + PAD, y - PAD - HEAD_SIZE, c.head());
            x += c.width();
        }
        y -= h;
    }

    private static float rowHeight(List<Column> columns, Row row) throws IOException {
        if (row.heading() != null) {
            return 9.5f * 1.3f + 2 * PAD + 2;
        }
        float h = 0;
        for (int c = 0; c < columns.size(); c++) {
            Cell cell = row.cells().get(c);
            h = Math.max(h, height(cell.spans(), textWidth(columns.get(c), cell)));
        }
        return h + 2 * PAD;
    }

    private static float textWidth(Column column, Cell cell) {
        return column.width() - 2 * PAD - (cell.mark() == Mark.NONE ? 0 : MARK_WIDTH);
    }

    private void drawRow(List<Column> columns, Row row, float h) throws IOException {
        if (row.heading() != null) {
            fill(GROUP_FILL, LEFT, y - h, WIDTH, h);
            text(BOLD, 9.5f, Color.BLACK, LEFT + PAD, y - h + PAD + 3, row.heading());
            line(RULE, 0.5f, LEFT, y - h, LEFT + WIDTH, y - h);
            y -= h;
            return;
        }
        if (row.fill() != null) {
            fill(row.fill(), LEFT, y - h, WIDTH, h);
        }
        float x = LEFT;
        for (int c = 0; c < columns.size(); c++) {
            Cell cell = row.cells().get(c);
            float textX = x + PAD;
            if (cell.mark() != Mark.NONE) {
                Span first = cell.spans().get(0);
                mark(cell.mark(), first.colour(), textX, y - PAD - first.size(), first.size() * 0.9f);
                textX += MARK_WIDTH;
            }
            spans(cell.spans(), textX, y - PAD, textWidth(columns.get(c), cell));
            x += columns.get(c).width();
        }
        line(RULE, 0.5f, LEFT, y - h, LEFT + WIDTH, y - h);
        y -= h;
    }

    /** {@code s}, cut short with "..." when it is wider than {@code width}. */
    static String fit(String s, PDType1Font font, float size, float width) throws IOException {
        if (width(s, font, size) <= width) {
            return s;
        }
        String cut = s;
        while (!cut.isEmpty() && width(cut + "...", font, size) > width) {
            cut = cut.substring(0, cut.length() - 1);
        }
        return cut + "...";
    }

    static float width(String s, PDType1Font font, float size) throws IOException {
        return font.getStringWidth(printable(s)) / 1000 * size;
    }

    /** Lines of {@code s} no wider than {@code width}, breaking long words after a separator where one fits. */
    static List<String> wrap(String s, PDType1Font font, float size, float width) throws IOException {
        List<String> lines = new ArrayList<>();
        String line = "";
        for (String word : printable(s).split(" ", -1)) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (width(candidate, font, size) <= width) {
                line = candidate;
                continue;
            }
            if (!line.isEmpty()) {
                lines.add(line);
            }
            line = word;
            while (width(line, font, size) > width) {
                int cut = cut(line, font, size, width);
                lines.add(line.substring(0, cut));
                line = line.substring(cut);
            }
        }
        if (!line.isEmpty() || lines.isEmpty()) {
            lines.add(line);
        }
        return lines;
    }

    /** Where to cut a word too wide for {@code width}: after the last separator that fits, else the last character. */
    private static int cut(String word, PDType1Font font, float size, float width) throws IOException {
        int fits = 1;
        while (fits < word.length() && width(word.substring(0, fits + 1), font, size) <= width) {
            fits++;
        }
        for (int i = fits; i > fits / 2; i--) {
            if (".:/-_=,".indexOf(word.charAt(i - 1)) >= 0) {
                return i;
            }
        }
        return fits;
    }

    /** {@code s} limited to printable ASCII and the middle dot, which the standard fonts can encode. */
    static String printable(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            b.append(c >= 0x20 && c < 0x7F || c == '\u00B7' ? c : (c == '\t' ? ' ' : '?'));
        }
        return b.toString();
    }
}
