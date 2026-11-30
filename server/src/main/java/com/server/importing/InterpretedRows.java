package com.server.importing;

import java.util.List;

/**
 * Stage 4's answer for one table ({@link RowInterpreter#rows}).
 *
 * @param rows   every row from {@link ColumnMapping#firstRow()} to {@link ColumnMapping#endRow()}, in
 *               order, skipped ones included (status SKIPPED_TOTAL) so the counts add up
 * @param header the document header for PURCHASE_LINES and SALE_LINES; null for the other targets
 * @param notes  notes on the whole table ("Lines add up to ₹6,240, the invoice says ₹6,300")
 */
public record InterpretedRows(List<ImportRow> rows, DocumentHeader header, List<String> notes) {

    public InterpretedRows {
        rows = List.copyOf(rows);
        notes = notes == null ? List.of() : List.copyOf(notes);
    }
}
