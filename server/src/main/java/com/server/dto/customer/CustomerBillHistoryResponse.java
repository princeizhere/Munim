package com.server.dto.customer;

import java.math.BigDecimal;
import java.util.List;

/**
 * A customer's Bill History panel on the Customers page: how many bills they have (cancelled ones
 * too, also counted on their own), what they were billed in all (cancelled bills left out), what's
 * still due on their opening dues (paper bills from Import Dues, never listed as bills), and the
 * same per month (the shop's calendar), newest first. A month's bills are read when it's opened.
 */
public record CustomerBillHistoryResponse(long count, long cancelled, BigDecimal totalBilled, BigDecimal openingDue,
                                          List<Month> months) {

    /** {@code month} as 2026-10; {@code total} leaves out its cancelled bills. */
    public record Month(String month, long count, long cancelled, BigDecimal total) {}
}
