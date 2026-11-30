package com.server.service;

import com.server.model.Bill;
import com.server.model.CustomerOpeningDue;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * What a customer still owes on, bill by bill: their open bills and opening dues in the order a
 * lump-sum payment clears them. Oldest first by date; an opening due with no date counts as older
 * than any dated one, and one dated the day a bill was made comes before that bill (the paper bill
 * is from that morning or earlier). The order is the same wherever it's used: lump-sum payments,
 * the bill-by-bill list and the amount match in the Record Payment dialog.
 */
final class OpenDues {

    private OpenDues() {
    }

    /** One bill or one opening due, never both. */
    record Item(Bill bill, CustomerOpeningDue openingDue) {

        static final String BILL = "BILL";
        static final String OPENING_DUE = "OPENING_DUE";

        String kind() {
            return bill != null ? BILL : OPENING_DUE;
        }

        Long id() {
            return bill != null ? bill.getId() : openingDue.getId();
        }

        BigDecimal due() {
            return bill != null ? bill.getDueAmount() : openingDue.getDueAmount();
        }

        BigDecimal amount() {
            return bill != null ? bill.getTotalAmount() : openingDue.getAmount();
        }

        /**
         * The bill number, or the opening due's number (OD-02-09-26-0001; one saved before 28 Oct
         * 2026 keeps the number written on the paper, null when it had none).
         */
        String reference() {
            return bill != null ? bill.getBillNumber() : openingDue.getReference();
        }

        /** The bill's day, or the opening due's date (null when it had none). */
        LocalDate date() {
            if (bill != null) return bill.getCreatedAt().atZone(zone()).toLocalDate();
            return openingDue.getBillDate();
        }

        /** When it counts from; null for an opening due with no date (the oldest of all). */
        Instant at() {
            if (bill != null) return bill.getCreatedAt();
            return openingDue.getBillDate() != null ? startOf(openingDue.getBillDate()) : null;
        }

        /**
         * "bill 27-10-26-0003", "opening due OD-02-09-26-0001" (or "opening due 112" from before 28 Oct
         * 2026), "the opening due of 2 Sep 2026" or "an opening due with no number".
         */
        String label() {
            if (bill != null) return "bill " + bill.getBillNumber();
            if (openingDue.getReference() != null) return "opening due " + openingDue.getReference();
            if (openingDue.getBillDate() != null) return "the opening due of " + ActivityChanges.day(openingDue.getBillDate());
            return "an opening due with no number";
        }

        void pay(BigDecimal part) {
            if (bill != null) {
                bill.setPaidAmount(bill.getPaidAmount().add(part));
                bill.setDueAmount(bill.getDueAmount().subtract(part));
            } else {
                openingDue.setDueAmount(openingDue.getDueAmount().subtract(part));
            }
        }
    }

    static final Comparator<Item> OLDEST_FIRST = Comparator
            .comparing(Item::at, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(i -> i.bill() != null) // an opening due before a bill of the same moment
            .thenComparing(Item::id);

    /** Open bills and opening dues together, oldest first (each list may come in any order). */
    static List<Item> queue(List<Bill> bills, List<CustomerOpeningDue> openingDues) {
        List<Item> all = new ArrayList<>();
        for (Bill b : bills) if (b.getDueAmount().signum() > 0) all.add(new Item(b, null));
        for (CustomerOpeningDue d : openingDues) if (d.getDueAmount().signum() > 0) all.add(new Item(null, d));
        all.sort(OLDEST_FIRST);
        return all;
    }

    static Instant startOf(LocalDate day) {
        return day.atStartOfDay(zone()).toInstant();
    }

    /** The shop's calendar (Asia/Kolkata by default), as the reports use. */
    static ZoneId zone() {
        return ZoneId.systemDefault();
    }
}
