package com.server.dto.customer;

import java.math.BigDecimal;

/**
 * A bill ({@code BILL}) or opening due ({@code OPENING_DUE}) the customer still owes on, in the
 * order a lump sum clears them (oldest first; an opening due with no date before any dated one).
 * The Record Payment dialog lists these to pick from, bill by bill.
 */
public record OpenDueResponse(String kind, Long id, String reference, String date, BigDecimal amount, BigDecimal due) {}
