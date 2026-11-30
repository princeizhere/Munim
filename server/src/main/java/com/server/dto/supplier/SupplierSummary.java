package com.server.dto.supplier;

import java.math.BigDecimal;

/**
 * The Suppliers page's figures over every supplier of the firm, worked out in SQL so the page
 * never loads the whole list: how many, how many are owed something, and what's owed to them together.
 */
public record SupplierSummary(long suppliers, long withDues, BigDecimal totalDue) {}
