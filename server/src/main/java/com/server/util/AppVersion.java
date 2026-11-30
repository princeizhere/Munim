package com.server.util;

import com.server.exception.BadRequestException;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A version of Munim's desktop or phone app: {@code MAJOR.MINOR.PATCH}, three whole numbers (semver
 * without a pre-release or build part), compared number by number, so 1.10.0 is newer than 1.9.0.
 * <ul>
 *   <li>A leading {@code v} or {@code V} is accepted and dropped everywhere (the version check, the
 *       app's User-Agent token, recording a release): {@code v1.2.0} is {@code 1.2.0}.</li>
 *   <li>Leading zeros ({@code 1.02.0}) are refused, so each version has one spelling: the unique rule
 *       on (platform, version) relies on it.</li>
 *   <li>Each number has at most 9 digits; spaces around the whole are ignored.</li>
 * </ul>
 */
public record AppVersion(int major, int minor, int patch) implements Comparable<AppVersion> {

    public static final String FORMAT_MESSAGE = "Version must be three numbers with dots, like 1.2.0.";
    public static final String MISSING_MESSAGE = "Say which version, like 1.2.0.";
    /** The longest text worth reading: "v" and three 9-digit numbers with their dots is 30. */
    private static final int MAX_TEXT = 40;
    private static final Pattern FORMAT = Pattern.compile(
            "[vV]?(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})");

    public AppVersion {
        if (major < 0 || minor < 0 || patch < 0) throw new IllegalArgumentException("A version number can't be negative");
    }

    /** The version written in {@code text}, or null when it isn't one (or is empty). */
    public static AppVersion tryParse(String text) {
        if (text == null) return null;
        String t = text.strip();
        if (t.isEmpty() || t.length() > MAX_TEXT) return null;
        Matcher m = FORMAT.matcher(t);
        if (!m.matches()) return null;
        return new AppVersion(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
    }

    /** As {@link #tryParse}, refusing anything else with a 400 that says what a version looks like. */
    public static AppVersion parse(String text) {
        AppVersion version = tryParse(text);
        if (version == null) {
            throw new BadRequestException(text == null || text.isBlank() ? MISSING_MESSAGE : FORMAT_MESSAGE);
        }
        return version;
    }

    public boolean isNewerThan(AppVersion other) {
        return compareTo(other) > 0;
    }

    @Override
    public int compareTo(AppVersion other) {
        int c = Integer.compare(major, other.major);
        if (c == 0) c = Integer.compare(minor, other.minor);
        if (c == 0) c = Integer.compare(patch, other.patch);
        return c;
    }

    /** The one spelling kept and shown: {@code 1.2.0}. */
    @Override
    public String toString() {
        return major + "." + minor + "." + patch;
    }
}
