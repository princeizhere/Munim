package com.server.dto.importer;

/**
 * Something in the file that couldn't be used as it stands: a record left out, or a value
 * changed (a fraction of stock rounded, an advance not carried over). Never stops the import.
 *
 * @param where   "Ledger 'Ram Traders'", "Row 12", or "File"
 * @param skipped true when the record is left out; false when it's imported with a change
 */
public record ImportProblem(String where, String message, boolean skipped) {
}
