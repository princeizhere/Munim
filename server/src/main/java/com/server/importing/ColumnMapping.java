package com.server.importing;

import java.util.List;

/**
 * Which field each column of a table holds. An AI read's table has the target's fields as its
 * columns, one to one ({@link VisionRead#mapping()}); a Tally file's rows need none. Rows are then
 * read with it ({@link RowInterpreter}).
 *
 * @param target     what it maps to
 * @param table      the index of the table used, in {@link RawDocument#tables()}
 * @param headerRow  the heading row's index in that table's cells; -1 when the file has none (columns
 *                   then mapped from their values alone)
 * @param headerRows 1, or 2 when two heading rows were joined ("Opening" + "Qty" = "Opening Qty"); 0
 *                   when {@code headerRow} is -1
 * @param firstRow   the first data row (after the headings)
 * @param endRow     one past the last data row (the totals row, or the end of the table)
 * @param columns    one per column of the table, left to right, mapped or not
 * @param confidence the lowest score among the required fields (0 when one is missing)
 * @param level      what the preview does with it, from {@code confidence} ({@link #ACCEPT}, {@link #CHECK})
 * @param source     where the mapping came from
 * @param signature  the heading signature: hex SHA-256 of the normalised headings in column order,
 *                   joined by U+001F; null when there is no heading row
 * @param titles     the title lines above the table (firm name, "List of Items", "As on 31-Mar", the
 *                   supplier on an invoice), the reader's and the skipped rows', top to bottom
 * @param missing    keys of required fields no column is mapped to; non-empty means nothing can be
 *                   imported until the owner picks a column
 */
public record ColumnMapping(ImportTarget target, int table, int headerRow, int headerRows, int firstRow, int endRow,
                            List<Column> columns, double confidence, Level level, Source source, String signature,
                            List<String> titles, List<String> missing) {

    /** At or above: accepted as it is. */
    public static final double ACCEPT = 0.80;
    /** At or above (and below {@link #ACCEPT}): accepted, marked "check". Below, for a required field: the owner picks. */
    public static final double CHECK = 0.55;

    public ColumnMapping {
        columns = List.copyOf(columns);
        titles = titles == null ? List.of() : List.copyOf(titles);
        missing = missing == null ? List.of() : List.copyOf(missing);
    }

    /** {@link Level} for a confidence. */
    public static Level levelOf(double confidence) {
        return confidence >= ACCEPT ? Level.OK : confidence >= CHECK ? Level.CHECK : Level.ASK;
    }

    /** The column a field is mapped to, or -1. */
    public int columnOf(String field) {
        for (Column c : columns) {
            if (field.equals(c.field())) return c.index();
        }
        return -1;
    }

    /**
     * One column's mapping.
     *
     * @param index    0-based column in the table
     * @param heading  its heading as shown (two rows joined with a space); "" with no heading row
     * @param field    the {@link TargetField#key()} it holds; null = ignored
     * @param score    0..1 (Stage 3's combined score; 1.0 for a saved or user choice)
     * @param reason   one line for the chip, never cell text: "heading 'Maal' = Item name",
     *                 "values look like mobile numbers", "MRP is not used as cost"
     * @param unitHint a unit read from the heading ("Qty (Kg)" = KG); null when none
     */
    public record Column(int index, String heading, String field, double score, String reason, String unitHint) {}

    /** What the preview does with a mapping. */
    public enum Level {
        /** ≥ {@link #ACCEPT}: accepted. */
        OK,
        /** {@link #CHECK} to {@link #ACCEPT}: accepted, marked "check" (and one LLM call when set up). */
        CHECK,
        /** Below {@link #CHECK} for a required field, even after the LLM: the owner picks the column. */
        ASK
    }

    /** Where a mapping came from. */
    public enum Source {
        /** Fixed by the code (a Tally file's masters). */
        DICTIONARY,
        /** No longer made (the old remembered mapping); kept so old values still read. */
        SAVED,
        /** No longer made (the old AI column mapping); kept so old values still read. */
        LLM,
        /** A fix's row read again with the owner's values (TableRows#fix). */
        USER,
        /** A vision read: its columns are the target's fields, one to one ({@link DocumentVision}). */
        VISION
    }
}
