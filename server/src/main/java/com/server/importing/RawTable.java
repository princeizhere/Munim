package com.server.importing;

import java.util.List;

/**
 * One grid of cells as Stage 1 read it, before anything is known about headings: a sheet of a
 * workbook, a CSV, or a PDF page's text lines split into cells (plan §3, "How the PDF fix fits in").
 * Rows may have different lengths; a missing cell is {@code ""}, never null.
 *
 * @param name   the sheet's name, or "Page 2" for a PDF page, or the file name for a CSV
 * @param page   the PDF page (1-based) the rows come from; 0 for anything that isn't a PDF
 * @param cells  the rows, top to bottom, each cell's text as shown (trimmed; numbers as formatted,
 *               Dr/Cr kept; a merged cell's value copied into every cell it covers)
 * @param x      for PDF text only: each cell's left edge in PDF points, in the same shape as
 *               {@code cells}, so Stage 2 can align columns when a wrapped name or a blank cell
 *               shifts the count; null where positions aren't known (spreadsheets, CSV)
 * @param merged the merged ranges (spreadsheets only), so Stage 2 can tell a title or a two-row
 *               heading ("Opening" over "Qty | Value") from data; empty when none or not known
 * @param titles text the reader knows sits outside the grid (a PDF's lines above the first table
 *               line: firm name, "Tax Invoice", the supplier); Stage 2 adds the title rows it skips
 *               to {@link ColumnMapping#titles()}; empty when none
 */
public record RawTable(String name, int page, List<List<String>> cells, List<List<Float>> x,
                       List<CellRange> merged, List<String> titles) {

    public RawTable {
        cells = List.copyOf(cells);
        merged = merged == null ? List.of() : List.copyOf(merged);
        titles = titles == null ? List.of() : List.copyOf(titles);
    }

    /** A grid with no positions, merges or titles (a CSV, a test's table). */
    public static RawTable of(String name, List<List<String>> cells) {
        return new RawTable(name, 0, cells, null, List.of(), List.of());
    }

    /** A merged range, 0-based and inclusive. */
    public record CellRange(int firstRow, int lastRow, int firstCol, int lastCol) {}
}
