package com.server.util;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * The business's time zone: the shops' calendar days and the platform's paid periods.
 * Asia/Kolkata, unless APP_TIMEZONE names another. The server also makes it the JVM's
 * default at startup (ServerApplication), so code that reads the default agrees with it.
 */
public final class BusinessZone {

    public static final ZoneId ZONE = ZoneId.of(System.getenv().getOrDefault("APP_TIMEZONE", "Asia/Kolkata"));

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH).withZone(ZONE);

    private BusinessZone() {
    }

    /** The day an instant falls on here, for messages: "25 Dec 2026". */
    public static String day(Instant instant) {
        return DAY.format(instant);
    }
}
