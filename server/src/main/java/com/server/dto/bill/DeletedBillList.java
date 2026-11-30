package com.server.dto.bill;

import java.math.BigDecimal;
import java.util.List;

/** One page of a firm's deleted bills, newest deletion first. */
public record DeletedBillList(List<Row> content, long totalElements, int page, int size) {

    /**
     * One deleted bill in the list. {@code id} is its activity entry's (what
     * {@code GET /bills/deleted/{id}} opens); {@code billId} is the id the bill had.
     */
    public record Row(Long id, Long billId, String billNumber, String customerName, BigDecimal totalAmount,
                      String createdByName, String createdAt, String deletedByName, String deletedByRole,
                      String deletedAt) {}
}
