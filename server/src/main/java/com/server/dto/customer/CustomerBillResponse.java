package com.server.dto.customer;

import java.math.BigDecimal;

/**
 * One bill in a customer's Bill History: its number, when it was made and by whom, its total and
 * what's paid and still due on it, and its status (ACTIVE or CANCELLED). The full bill is on its page.
 */
public record CustomerBillResponse(Long id, String billNumber, String createdAt, String createdByName,
                                   BigDecimal totalAmount, BigDecimal paidAmount, BigDecimal dueAmount,
                                   BigDecimal returnedAmount, String status) {}
