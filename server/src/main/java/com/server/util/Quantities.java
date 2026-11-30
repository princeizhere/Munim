package com.server.util;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Quantities of goods. Any unit may be sold in parts (2.5 kg haldi, 1.5 litres oil), so a
 * quantity is a decimal with at most {@link #MAX_SCALE} places, stored as numeric(12,3). One
 * line, move or adjustment is at most {@link #MAX} (1 crore).
 */
public final class Quantities {

    public static final int MAX_SCALE = 3;
    public static final BigDecimal MAX = new BigDecimal("10000000");
    /** The most one product's stock can be (the numeric(12,3) columns' largest value). */
    public static final BigDecimal MAX_STOCK = new BigDecimal("999999999.999");

    private Quantities() {
    }

    /** What is wrong with a quantity given from outside, in plain words; null when it's fine. */
    public static String problem(BigDecimal quantity) {
        if (quantity == null) return "Quantity is required";
        if (quantity.signum() <= 0) return "Quantity must be more than 0";
        return sizeProblem(quantity);
    }

    /** As {@link #problem}, for a change that may also be negative (an adjustment): only its size is checked. */
    public static String sizeProblem(BigDecimal quantity) {
        if (quantity == null) return "Quantity is required";
        if (decimals(quantity) > MAX_SCALE) return "Quantity can have at most 3 decimals";
        if (quantity.abs().compareTo(MAX) > 0) return "Quantity is too large";
        return null;
    }

    /**
     * A quantity written in a file ("12", "12.5", "12.00", "1,200"): null when it isn't a number,
     * has more than 3 decimals or is too large for stock. Spaces and grouping commas are ignored.
     */
    public static BigDecimal read(String text) {
        if (text == null || text.length() > 40) return null;
        try {
            BigDecimal value = new BigDecimal(text.replaceAll("[,_\\s]", ""));
            if (decimals(value) > MAX_SCALE || value.abs().compareTo(MAX_STOCK) > 0) return null;
            return value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Places after the point, not counting trailing zeros: 2.500 has 1, 30 has 0. */
    public static int decimals(BigDecimal quantity) {
        return Math.max(0, quantity.stripTrailingZeros().scale());
    }

    /** quantity × unit price to the paisa (half up): every line total in the app is made this way. */
    public static BigDecimal lineTotal(BigDecimal unitPrice, BigDecimal quantity) {
        return unitPrice.multiply(quantity).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * A bill line's total: its printed {@code amount} when the cost was worked out from it to the
     * paisa (amount ÷ qty, rounded), i.e. qty × cost is within half a paisa a unit (and half a paisa
     * for rounding) of it; otherwise, or with no amount, {@link #lineTotal}. So a purchase read from
     * a bill comes to the bill's lines' total exactly (DDS 2289: 13 paise less as qty × cost).
     */
    public static BigDecimal billedTotal(BigDecimal unitPrice, BigDecimal quantity, BigDecimal amount) {
        BigDecimal total = lineTotal(unitPrice, quantity);
        if (amount == null || amount.signum() <= 0) return total;
        BigDecimal leeway = quantity.abs().multiply(HALF_PAISA).add(HALF_PAISA);
        return unitPrice.multiply(quantity).subtract(amount).abs().compareTo(leeway) <= 0
                ? amount.setScale(2, RoundingMode.HALF_UP) : total;
    }

    private static final BigDecimal HALF_PAISA = new BigDecimal("0.005");

    /** The same value written plainly: 50.500 is 50.5, 1000.00 is 1000 (never 1E+3). */
    public static BigDecimal plain(BigDecimal quantity) {
        BigDecimal s = quantity.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    /** Null as 0. */
    public static BigDecimal orZero(BigDecimal quantity) {
        return quantity != null ? quantity : BigDecimal.ZERO;
    }

    /** For people: 2.5, 3, 0.75 (no trailing zeros, never 1E+1). */
    public static String format(BigDecimal quantity) {
        if (quantity == null || quantity.signum() == 0) return "0";
        return quantity.stripTrailingZeros().toPlainString();
    }
}
