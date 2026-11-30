package com.server.util;

import java.math.BigDecimal;

/**
 * The amounts the app accepts from outside (request bodies, imported files): at most
 * {@link #MAX_SCALE} decimals and {@link #MAX_INTEGER_DIGITS} digits before the point
 * (up to Rs 99,999,999,999.9999). A number like {@code 1e-100000000} is tiny to read, but
 * exact arithmetic with it (a due, a total) works on 100 million decimal places, so it is
 * refused before anything uses it.
 */
public final class Amounts {

    public static final int MAX_SCALE = 4;
    public static final int MAX_INTEGER_DIGITS = 11;
    /**
     * The most one price, bill or purchase line, discount or payment can be: Rs 9,99,99,999.99.
     * Their columns are numeric(10,2); a larger value fails at the database.
     */
    public static final BigDecimal MAX_LINE = new BigDecimal("99999999.99");
    /** The most one bill's or purchase's total can be: Rs 9,99,99,99,999.99 (numeric(12,2)). */
    public static final BigDecimal MAX_TOTAL = new BigDecimal("9999999999.99");

    private Amounts() {
    }

    /** Decimals a model's number may have (see {@link #withinModelBounds}). */
    public static final int MAX_MODEL_SCALE = 20;

    /** Only the scale and precision are read: nothing is computed with the number itself. */
    public static boolean withinBounds(BigDecimal value) {
        return value.scale() <= MAX_SCALE && (long) value.precision() - value.scale() <= MAX_INTEGER_DIGITS;
    }

    /**
     * The same check for a number a model wrote (a spoken order's quantity or price, a photo's
     * amount): as many digits before the point as {@link #withinBounds}, and up to
     * {@link #MAX_MODEL_SCALE} decimals, as those are rounded rather than refused (a model's
     * 1.23456 kg is taken as 1.235). "1e-600000000" or "1e600000000" is short to write, but
     * rounding or printing it takes minutes and hundreds of MB, so it isn't used.
     */
    public static boolean withinModelBounds(BigDecimal value) {
        return value.scale() <= MAX_MODEL_SCALE && (long) value.precision() - value.scale() <= MAX_INTEGER_DIGITS;
    }
}
