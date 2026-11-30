package com.server.util;

import java.util.Locale;

/**
 * One form for every email the app stores or looks up: trimmed and lowercase, so
 * {@code Rahul.Shah@gmail.com} and {@code rahul.shah@gmail.com } are the same account.
 * Lookups also match case-insensitively (UserRepository), so rows saved before this
 * keep working whatever their capitals.
 */
public final class Emails {

    private Emails() {
    }

    /** Trimmed and lowercase; null stays null. */
    public static String normalize(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }
}
