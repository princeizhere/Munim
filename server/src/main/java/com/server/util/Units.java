package com.server.util;

import java.math.BigDecimal;

/**
 * Units goods are sold in: piece, box, bag, kg, litre, dozen, or anything typed. A product is
 * billed in its own unit, with no conversion between units (29 Oct 2026); each bill, purchase
 * and order line keeps the unit it was made in. Columns hold at most {@link #MAX} characters.
 */
public final class Units {

    public static final int MAX = 20;
    /** A product's unit when none is given. */
    public static final String DEFAULT = "PC";

    private Units() {
    }

    /** A product's unit as typed: trimmed, blank as {@link #DEFAULT}; null when longer than {@link #MAX}. */
    public static String ofProduct(String typed) {
        String s = typed == null ? "" : typed.strip();
        if (s.isEmpty()) return DEFAULT;
        return s.length() > MAX ? null : s;
    }

    /** As {@link #ofProduct}, for an import: a unit longer than {@link #MAX} is cut to fit. */
    public static String fitProduct(String typed) {
        String s = typed == null ? "" : typed.strip();
        if (s.isEmpty()) return DEFAULT;
        return s.length() > MAX ? s.substring(0, MAX).strip() : s;
    }

    /** A typed-in (custom) line's unit: trimmed, at most {@link #MAX} characters (cut), blank as none. */
    public static String ofLine(String typed) {
        if (typed == null) return null;
        String s = typed.strip();
        if (s.isEmpty()) return null;
        return s.length() > MAX ? s.substring(0, MAX).strip() : s;
    }

    /** "2.5 kg", "3 bag"; just "2.5" without a unit. */
    public static String withQuantity(BigDecimal quantity, String unit) {
        String q = Quantities.format(quantity);
        return unit == null || unit.isBlank() ? q : q + " " + unit;
    }
}
