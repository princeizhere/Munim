package com.server.util;

import java.util.Locale;

/**
 * One form for every subscription payment reference (UTR) the app stores or compares: no
 * spaces anywhere and upper case, so {@code 123 456}, {@code 123456} and {@code ab12} /
 * {@code AB12} are each one transfer. Used for payments recorded by hand, renewal and
 * new-firm requests, and every "already recorded?" check. Rows saved before this keep
 * what was typed; checks (and data.sql's unique index) compare them in this form too
 * (the SQL is {@link #SQL_FORM}).
 */
public final class PaymentReferences {

    /** The same form in SQL, for a column named {@code reference}. */
    public static final String SQL_FORM = "upper(regexp_replace(reference, '[[:space:]]', '', 'g'))";

    private PaymentReferences() {
    }

    /** Without spaces and in upper case; null when blank or null. */
    public static String normalize(String reference) {
        if (reference == null) return null;
        String ref = reference.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        return ref.isEmpty() ? null : ref;
    }
}
