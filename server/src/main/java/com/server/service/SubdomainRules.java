package com.server.service;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Naming rules for a firm's web address: the {@code giriraj-agency} in
 * {@code giriraj-agency.xyz.com}. The one source of truth; data.sql repeats only
 * the length and pattern as a CHECK, so a name written outside the app can't break hosts.
 * Only the Munim team types a firm's address (see {@link SubdomainService}).
 */
public final class SubdomainRules {

    public static final int MIN = 3;
    public static final int MAX = 40;

    /** Small letters and digits with single hyphens between them: no leading, trailing or double hyphens (so no "xn--"). */
    public static final Pattern PATTERN = Pattern.compile("^[a-z0-9]+(-[a-z0-9]+)*$");

    /** Our own hosts, and names that could pass for the platform or a role. */
    public static final Set<String> RESERVED = Set.of(
            "www", "app", "api", "admin", "mail", "email", "smtp", "ftp", "static", "assets", "cdn", "media",
            "img", "images", "help", "support", "status", "blog", "docs", "login", "signup", "register",
            "dashboard", "billing", "account", "accounts", "shop", "shops", "store", "catalogue", "catalog",
            "vyapaar", "munim", "test", "dev", "staging", "demo", "localhost", "m", "auth", "sso", "oauth", "id", "my",
            "secure", "pay", "payments", "sandbox", "internal", "ns1", "ns2", "mx", "webmail", "imap", "pop",
            "owner", "cashier", "manager", "staff", "web", "mobile", "beta", "preview", "prod", "production",
            "public", "portal");

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern NOT_LETTER_OR_DIGIT = Pattern.compile("[^a-z0-9]+");

    private SubdomainRules() {}

    /** How a typed name is compared and stored: trimmed, small letters. Null becomes "". */
    public static String normalize(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    /** What's wrong with a normalized name's format, or null when it's fine (whether it's free is checked elsewhere). */
    public static String formatProblem(String name) {
        if (name == null || name.length() < MIN) return "Use at least 3 characters";
        if (name.length() > MAX) return "Use at most 40 characters";
        if (!PATTERN.matcher(name).matches()) {
            return "Use only small letters (a–z), numbers and single hyphens, e.g. giriraj-agency";
        }
        if (isReserved(name)) return "\"" + name + "\" is reserved. Try another.";
        return null;
    }

    public static boolean isReserved(String name) {
        return name != null && RESERVED.contains(name);
    }

    /**
     * A name made from a firm's name: "Shrī Gaṇesh & Sons" gives "shri-ganesh-sons".
     * Accents are dropped; anything else that isn't a-z or 0-9 becomes a hyphen.
     * "" when fewer than 3 characters are left (a name in another script, say).
     * The app never names a firm this way (30 Oct 2026: the Munim team types each address);
     * the server tests use it to give their own firms addresses.
     */
    public static String fromName(String firmName) {
        if (firmName == null) return "";
        String s = MARKS.matcher(Normalizer.normalize(firmName, Normalizer.Form.NFKD)).replaceAll("");
        s = trimHyphens(NOT_LETTER_OR_DIGIT.matcher(s.toLowerCase(Locale.ROOT)).replaceAll("-"));
        if (s.length() > MAX) s = trimHyphens(s.substring(0, MAX));
        return s.length() < MIN ? "" : s;
    }

    private static String trimHyphens(String s) {
        int start = 0, end = s.length();
        while (start < end && s.charAt(start) == '-') start++;
        while (end > start && s.charAt(end - 1) == '-') end--;
        return s.substring(start, end);
    }
}
