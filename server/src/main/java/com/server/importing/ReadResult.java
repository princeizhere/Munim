package com.server.importing;

import java.math.BigDecimal;
import java.util.List;

/**
 * The preview: what the "Check the columns" step shows (plan §4 Stage 5), answered by
 * {@code /imports/read} (inside {@link ReadResponse}) and {@code /imports/{uploadId}/preview}.
 * Built by the orchestrator (Task D) from Stages 1-4; nothing is saved until {@code /start}.
 *
 * @param target          what is being imported
 * @param suggestedTarget the target the file looks like when it isn't {@code target} (an invoice on
 *                        the Purchases import: PURCHASE_LINES, opened in the Update Inventory review);
 *                        null when it fits
 * @param fileName        as uploaded
 * @param format          what the bytes are
 * @param kind            TEXT, SCANNED or IMAGE (the last two were read by vision)
 * @param docKind         what the document looks like
 * @param pages           the file's pages (sheets for a workbook)
 * @param pagesRead       pages actually read ({@link RawDocument#MAX_VISION_PAGES} at most by vision)
 * @param fields          the target's fields, for the column chips' choices
 * @param mapping         the mapping in use (with each column's score and reason); for a vision read,
 *                        the one-to-one mapping (source VISION)
 * @param headingsSeen    for a vision read, the headings the model saw; else the mapped table's headings
 * @param titles          the title lines above the table ({@link ColumnMapping#titles()})
 * @param header          a purchase or sale document's header; null for the other targets
 * @param rows            every row up to {@link #MAX_FIX_ROWS} (16 Nov 2026: the review shows the file in pages):
 *                        the CHECK and UNREAD rows first, then the rest, in file order
 * @param counts          over every row of the file, not only those in {@code rows}
 * @param canImport       false while {@link ColumnMapping#missing()} isn't empty (the owner must pick a column)
 * @param notes           the reader's, mapper's and interpreter's notes, deduplicated; never cell text
 * @param mrpMissing      products: new products in the whole file with no MRP (each must get one, owner
 *                        13 Nov 2026); they're in {@code rows} up to {@link #MAX_FIX_ROWS}. 0 for other targets
 */
public record ReadResult(ImportTarget target, ImportTarget suggestedTarget, String fileName, RawDocument.Format format,
                         RawDocument.Kind kind, DocKind docKind, int pages, int pagesRead, List<TargetField> fields,
                         ColumnMapping mapping, List<String> headingsSeen, List<String> titles, DocumentHeader header,
                         List<ImportRow> rows, Counts counts, boolean canImport, List<String> notes, int mrpMissing) {

    /** Rows sent in all, the ones to check or fix included. */
    public static final int MAX_FIX_ROWS = 500;

    public ReadResult {
        fields = fields == null ? List.of() : List.copyOf(fields);
        headingsSeen = headingsSeen == null ? List.of() : List.copyOf(headingsSeen);
        titles = titles == null ? List.of() : List.copyOf(titles);
        rows = rows == null ? List.of() : List.copyOf(rows);
        notes = notes == null ? List.of() : List.copyOf(notes);
    }

    /**
     * How many rows of each kind the whole file has: "212 products · 6 unread · 4 total rows
     * skipped · 3 already in Munim".
     *
     * @param rows         every row read (all statuses)
     * @param ok           OK
     * @param check        CHECK
     * @param unread       UNREAD
     * @param skippedTotal SKIPPED_TOTAL
     * @param duplicate    DUPLICATE
     * @param withBalance  CUSTOMERS and SUPPLIERS: rows with a balance above 0 (the "Also add
     *                     balances as opening dues" box shows only when this isn't 0); 0 otherwise
     */
    public record Counts(int rows, int ok, int check, int unread, int skippedTotal, int duplicate, int withBalance) {

        /** The counts of these rows. */
        public static Counts of(List<ImportRow> rows) {
            int ok = 0, check = 0, unread = 0, skipped = 0, duplicate = 0, balance = 0;
            for (ImportRow r : rows) {
                switch (r.status()) {
                    case OK -> ok++;
                    case CHECK -> check++;
                    case UNREAD -> unread++;
                    case SKIPPED_TOTAL -> skipped++;
                    case DUPLICATE -> duplicate++;
                }
                if (r.values().get("balance") instanceof BigDecimal b && b.signum() > 0) balance++;
            }
            return new Counts(rows.size(), ok, check, unread, skipped, duplicate, balance);
        }
    }
}
