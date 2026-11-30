package com.server.dto.purchase;

import java.math.BigDecimal;

/**
 * The Purchases page's figures over every purchase of the firm (cancelled ones left out):
 * what was bought this month, and what is still owed on them.
 */
public record PurchaseSummary(BigDecimal thisMonthSpend, BigDecimal outstandingPayables) {
}
