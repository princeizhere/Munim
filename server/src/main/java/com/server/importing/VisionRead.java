package com.server.importing;

import java.util.List;

/**
 * What {@link DocumentVision} read from a photo or scanned PDF, shaped like a parsed file so it goes
 * through Stage 4 ({@link RowInterpreter}) exactly as parsed rows do.
 *
 * @param table        one row per line the model read, with no heading row: the columns are the
 *                     target's non-IGNORED fields in {@link ImportTarget#fields()} order (values as
 *                     text), then a last column with the line's text as seen (for an unread row);
 *                     {@link RawTable#page()} 0, each row's page in {@code pages}
 * @param pages        the page (1-based) each row came from, same length as the table's rows
 * @param mapping      the one-to-one mapping for that table (source VISION, confidence 1, headerRow -1)
 * @param docKind      the model's {@code doc_kind}
 * @param headingsSeen the column headings the model saw on the page ({@code headings_seen}), for the
 *                     preview's "what we understood"
 * @param header       the document header the model read (PURCHASE_LINES, SALE_LINES); null otherwise
 * @param notes        e.g. "Pages 6 to 9 were not read (5 pages at most)"
 * @param rowChecks    a text read's rows (table row index) with a number or name not found in the file: CHECK with these notes
 * @param shortNames   a bill line's short name as the model suggested it (table row index → "Kit Kat"), not yet
 *                     checked: {@code LineRows#shortNames} keeps only one made of the line's own words (15 Nov 2026)
 * @param own          a bill line's values for the firm's own Products columns, as the model read them (table row
 *                     index → column name → value, owner, 22 Nov 2026): only what is printed; the import puts them
 *                     on the row by column key ({@code UniversalImportService})
 */
public record VisionRead(RawTable table, List<Integer> pages, ColumnMapping mapping, DocKind docKind,
                         List<String> headingsSeen, DocumentHeader header, List<String> notes,
                         java.util.Map<Integer, List<String>> rowChecks, java.util.Map<Integer, String> shortNames,
                         java.util.Map<Integer, java.util.Map<String, String>> own) {

    public VisionRead {
        pages = List.copyOf(pages);
        headingsSeen = headingsSeen == null ? List.of() : List.copyOf(headingsSeen);
        notes = notes == null ? List.of() : List.copyOf(notes);
        rowChecks = rowChecks == null ? java.util.Map.of() : java.util.Map.copyOf(rowChecks);
        shortNames = shortNames == null ? java.util.Map.of() : java.util.Map.copyOf(shortNames);
        own = own == null ? java.util.Map.of() : java.util.Map.copyOf(own);
    }

    /** A read with no own columns' values. */
    public VisionRead(RawTable table, List<Integer> pages, ColumnMapping mapping, DocKind docKind,
                      List<String> headingsSeen, DocumentHeader header, List<String> notes,
                      java.util.Map<Integer, List<String>> rowChecks, java.util.Map<Integer, String> shortNames) {
        this(table, pages, mapping, docKind, headingsSeen, header, notes, rowChecks, shortNames, null);
    }

    /** A read with no short names. */
    public VisionRead(RawTable table, List<Integer> pages, ColumnMapping mapping, DocKind docKind,
                      List<String> headingsSeen, DocumentHeader header, List<String> notes,
                      java.util.Map<Integer, List<String>> rowChecks) {
        this(table, pages, mapping, docKind, headingsSeen, header, notes, rowChecks, null);
    }

    /** A read with no row to check (a photo's). */
    public VisionRead(RawTable table, List<Integer> pages, ColumnMapping mapping, DocKind docKind,
                      List<String> headingsSeen, DocumentHeader header, List<String> notes) {
        this(table, pages, mapping, docKind, headingsSeen, header, notes, null, null);
    }
}
