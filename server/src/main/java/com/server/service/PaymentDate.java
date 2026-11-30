package com.server.service;

import com.server.exception.BadRequestException;
import com.server.util.BusinessZone;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

/**
 * The day a payment was made, as Record Payment takes it (29 Oct 2026): today unless an earlier
 * day is picked ({@code paidOn}). It becomes the payment's paid-at moment, which the Day book,
 * the Dues report, Payment History and "last paid" all read:
 * <ul>
 *   <li>today, or no day sent (as before): now;</li>
 *   <li>an earlier day: noon of it, India time. Noon is that day in any time zone a browser is
 *       in, and sorts the payment inside the day. When a bill it pays was made later that same
 *       day, a minute after that bill instead: a payment is never listed before its bill, nor
 *       taken for money paid at billing.</li>
 * </ul>
 * A day after today or before 1 Jan 2000 is refused. Paying one bill (bill by bill, or on the
 * bill) can't be dated before that bill either. A lump sum is never refused for its date (30 Oct
 * 2026, the owner: "it would first clear the old dues; if some amount is left, then clear it from
 * newer dues"): it clears oldest first, and what's left goes on newer bills and opening dues,
 * also ones made after its day. The payment keeps its day; its part on such a newer one is stored
 * just after that one was made ({@link #onto}), so a bill never lists a payment from before it.
 *
 * @param day the payment's day (the shop's calendar)
 * @param now when the request was read: the moment stored for a payment made today
 */
record PaymentDate(LocalDate day, Instant now) {

    /** No payment is dated before this. */
    static final LocalDate EARLIEST = LocalDate.of(2000, 1, 1);

    /** The day sent, checked: not after today, not before {@link #EARLIEST}. Null: today. */
    static PaymentDate of(LocalDate paidOn) {
        Instant now = Instant.now();
        LocalDate today = LocalDate.ofInstant(now, BusinessZone.ZONE);
        if (paidOn == null) return new PaymentDate(today, now);
        if (paidOn.isAfter(today)) throw new BadRequestException("The payment date can't be in the future.");
        if (paidOn.isBefore(EARLIEST)) {
            throw new BadRequestException("The payment date can't be before " + ActivityChanges.day(EARLIEST) + ".");
        }
        return new PaymentDate(paidOn, now);
    }

    boolean today() {
        return day.equals(LocalDate.ofInstant(now, BusinessZone.ZONE));
    }

    /**
     * Refuses a payment on one bill (bill by bill, or on the bill) dated before it: the bill's day,
     * or an opening due's date (none: nothing to check). A lump sum isn't checked.
     */
    void notBefore(LocalDate billDay) {
        if (billDay == null || !day.isBefore(billDay)) return;
        throw new BadRequestException("The payment date can't be before the bill's date (" + ActivityChanges.day(billDay) + ").");
    }

    /** Whether something of {@code date} (a bill's day, an opening due's date) is on or before the payment's day. */
    boolean covers(LocalDate date) {
        return date == null || !date.isAfter(day);
    }

    /** The moment stored, after {@code latestBill} (when the newest bill it pays was made; null: none). */
    Instant at(Instant latestBill) {
        if (today()) return now;
        Instant noon = day.atTime(LocalTime.NOON).atZone(BusinessZone.ZONE).toInstant();
        if (latestBill == null || latestBill.plusSeconds(60).isBefore(noon)) return noon;
        Instant lastSecond = day.plusDays(1).atStartOfDay(BusinessZone.ZONE).toInstant().minusSeconds(1);
        Instant afterBill = latestBill.plusSeconds(60);
        return afterBill.isBefore(lastSecond) ? afterBill : lastSecond;
    }

    /**
     * When a payment's part on one bill or opening due is stored ({@code paidAt}: the payment's
     * moment, from {@link #at}). The same moment, unless that one came later, which only a lump sum
     * dated before a newer bill or opening due reaches:
     * <ul>
     *   <li>a bill made at or after {@code paidAt}: a minute after it was made, as a payment on the
     *       bill's own day is (not taken for money paid at billing);</li>
     *   <li>an opening due dated after the payment's day: noon of its date, as a payment for a day is.</li>
     * </ul>
     * Never later than now. So the bill lists it after it was made, while the payment itself (Payment
     * History, the Day book, the customer's last payment) keeps the day picked.
     */
    Instant onto(Instant paidAt, OpenDues.Item item) {
        Instant after;
        if (item.bill() != null) {
            if (item.bill().getCreatedAt().isBefore(paidAt)) return paidAt;
            after = item.bill().getCreatedAt().plusSeconds(60);
        } else {
            if (covers(item.date())) return paidAt;
            after = item.date().atTime(LocalTime.NOON).atZone(BusinessZone.ZONE).toInstant();
        }
        if (!after.isAfter(paidAt)) return paidAt;
        return after.isBefore(now) ? after : (now.isAfter(paidAt) ? now : paidAt);
    }

    /** For the activity entry: " · paid on 26 Oct 2026", nothing for today. */
    String note() {
        return today() ? "" : " · paid on " + ActivityChanges.day(day);
    }
}
