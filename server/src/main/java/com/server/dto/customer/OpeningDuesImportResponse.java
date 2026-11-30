package com.server.dto.customer;

import java.math.BigDecimal;
import java.util.List;

/**
 * What saving Import Dues did: the customers whose dues went up (with how many bills, how much
 * and the numbers Munim gave them), and the lines already there from an earlier import, which
 * added nothing.
 */
public record OpeningDuesImportResponse(int added, BigDecimal amount, List<Updated> customers,
                                        List<AlreadyThere> alreadyThere) {

    public record Updated(Long id, String name, int bills, BigDecimal amount, List<String> numbers) {}

    /** {@code reference}: the number of the opening due already in Munim; {@code writtenRef}: the line's number on the paper. */
    public record AlreadyThere(Long customerId, String customerName, String reference, String writtenRef, String billDate,
                               BigDecimal amount) {}
}
