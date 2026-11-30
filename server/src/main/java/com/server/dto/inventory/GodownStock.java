package com.server.dto.inventory;

import java.math.BigDecimal;

/** One warehouse's (godown's) stock list, a page at a time, and its stock page cards. */
public final class GodownStock {

    private GodownStock() {
    }

    /** A product the warehouse holds (or is short of): {@code id} is the product's. */
    public record Row(Long id, String name, String unit, BigDecimal quantity) {}

    /**
     * Over every product not deleted, as the stock page's cards show for this warehouse: how many are
     * at or under their low-stock level here (one it doesn't hold counts as 0), and the value at cost.
     */
    public record Summary(long lowStockCount, BigDecimal valuation) {}
}
