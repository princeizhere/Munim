package com.server.dto.customer;

import java.math.BigDecimal;

/**
 * One opening due of a customer, as the Customers page shows it (cleared ones too): Munim's number
 * for it ({@code reference}) and the bill number written on the paper ({@code writtenRef}, a note).
 */
public record OpeningDueResponse(Long id, String reference, String writtenRef, String billDate, BigDecimal amount,
                                 BigDecimal due, String source, String addedBy, String addedAt) {}
