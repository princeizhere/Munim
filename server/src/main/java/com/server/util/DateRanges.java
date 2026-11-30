package com.server.util;

import com.server.exception.BadRequestException;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * The from–to days a report or chart is asked for. Charts build one entry per day, so the
 * span is capped, and a day no firm can have sales on (year 1, year 200000) is refused
 * rather than sent to the database.
 */
public final class DateRanges {

    public static final LocalDate EARLIEST = LocalDate.of(2000, 1, 1);
    public static final LocalDate LATEST = LocalDate.of(2099, 12, 31);

    private DateRanges() {
    }

    /** Refuses (400) a missing, out-of-range or reversed range, or one longer than {@code maxDays}. */
    public static void check(LocalDate from, LocalDate to, int maxDays, String tooLong) {
        if (from == null || to == null) throw new BadRequestException("Choose a start and end date");
        if (from.isBefore(EARLIEST) || to.isAfter(LATEST)) {
            throw new BadRequestException("Choose dates between " + EARLIEST.getYear() + " and " + LATEST.getYear());
        }
        if (from.isAfter(to)) throw new BadRequestException("The start date is after the end date");
        if (ChronoUnit.DAYS.between(from, to) + 1 > maxDays) throw new BadRequestException(tooLong);
    }
}
