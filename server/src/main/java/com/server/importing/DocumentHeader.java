package com.server.importing;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * A purchase or sale document's header (the {@link TargetField.Role#HEADER} fields of
 * PURCHASE_LINES), found in its titles, text or a vision read. Any part may be null.
 *
 * @param party         the supplier (or customer) as written
 * @param invoiceNumber the invoice or bill number as written
 * @param date          the invoice date
 * @param total         the document's total as written (Stage 4 checks the lines' sum against it)
 * @param linesTotal    the sum of the lines read
 * @param gstin         the seller's GSTIN as read (checksum right), when the read gives one
 * @param mobile        the seller's mobile as read (10 digits), when the read gives one
 * @param supplier      the firm's supplier this bill is from (GSTIN, then mobile, then name; 12 Nov 2026),
 *                      set on a purchase's preview only; null when none or more than one matches
 */
public record DocumentHeader(String party, String invoiceNumber, LocalDate date, BigDecimal total,
                             BigDecimal linesTotal, String gstin, String mobile, SupplierMatch supplier) {

    public DocumentHeader(String party, String invoiceNumber, LocalDate date, BigDecimal total, BigDecimal linesTotal) {
        this(party, invoiceNumber, date, total, linesTotal, null, null, null);
    }

    /**
     * The firm's supplier a bill is from, and what matched: GSTIN, MOBILE or NAME.
     */
    public record SupplierMatch(Long id, String name, String matchedBy) {}

    public DocumentHeader withSupplier(SupplierMatch match) {
        return new DocumentHeader(party, invoiceNumber, date, total, linesTotal, gstin, mobile, match);
    }
}
