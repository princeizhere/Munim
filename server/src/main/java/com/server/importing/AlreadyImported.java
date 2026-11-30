package com.server.importing;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A file read for import that was imported before, or a bill already in Munim (ImportHistoryService,
 * owner 3 Nov 2026): the review asks "Already imported, continue or go back?" before anything else.
 *
 * @param how            FILE (the same file), BILL_NUMBER (the same bill number) or SAME_TOTAL (the
 *                       same supplier and total within 7 days)
 * @param sure           false for SAME_TOTAL: the same amount can come twice
 * @param where          IMPORT (an import of a file) or PURCHASE (a purchase saved in Munim)
 * @param when           when that import ran, or the purchase's date
 * @param by             who did it; null when not known
 * @param fileName       the file imported then (IMPORT); null for a purchase
 * @param purchaseNumber the purchase's number in Munim (PURCHASE); null for an import
 */
public record AlreadyImported(String how, boolean sure, String where, Instant when, String by, String fileName,
                              String supplier, String invoiceNumber, BigDecimal total, String purchaseNumber) {}
