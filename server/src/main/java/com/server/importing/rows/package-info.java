/**
 * Stage 4, rows per target (Task C): the shared row filters (totals, round off, freight, taxes,
 * repeated headings), interpreters per target (the invoice-line check, Dr/Cr balances), cleaning and
 * unread rows. Implements {@link com.server.importing.RowInterpreter} as {@code @Component}s covering
 * every {@link com.server.importing.ImportTarget}.
 */
package com.server.importing.rows;
