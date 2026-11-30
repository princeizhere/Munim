package com.server.importing;

import java.util.Map;
import java.util.Set;

/**
 * Stage 4 (Task C, {@code importing/rows}): a mapped table's rows read for one or more targets,
 * with the shared row filters (totals, round off, freight, taxes, repeated headings), computed fields
 * (cost = amount ÷ qty, the qty × rate check), cleaning (serials, HSN, units in the qty cell; MRP is
 * never cost) and balances (Dr/Cr). There is one bean per target or group of targets; the
 * orchestrator uses the first whose {@link #targets()} has the target.
 * <p>
 * Duplicates ("already in Munim") are marked by the orchestrator (Task D, today's rules in
 * ImportService), not here: this reads the file only and never touches the database.
 */
public interface RowInterpreter {

    /** The targets this reads. */
    Set<ImportTarget> targets();

    /**
     * Reads every row of the mapped table.
     *
     * @param table   the table the mapping is for (a document's table, or a {@link VisionRead#table()})
     * @param mapping the mapping to read it with (its target is one of {@link #targets()})
     * @return every row from {@link ColumnMapping#firstRow()} to {@link ColumnMapping#endRow()}; a
     *         row that can't be read is UNREAD with its raw cells, never an exception. Never null.
     */
    InterpretedRows rows(RawTable table, ColumnMapping mapping);

    /**
     * An UNREAD (or CHECK) row read again with the fields the owner typed in the preview.
     *
     * @param target what it's imported into
     * @param row    the row as last read
     * @param typed  field key → text typed ({@link FixedRow#values()}); a key the target doesn't have
     *               is ignored
     * @return the row read again: OK or CHECK when every required field now reads, else still UNREAD
     *         with a note on what's wrong
     */
    ImportRow fix(ImportTarget target, ImportRow row, Map<String, String> typed);
}
