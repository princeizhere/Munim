package com.server.service;

import com.server.model.ActivityAction;
import com.server.model.Bill;
import com.server.model.Customer;
import com.server.model.CustomerPayment;
import com.server.model.OpeningDuePayment;
import com.server.model.Payment;
import com.server.repository.BillRepository;
import com.server.repository.CustomerOpeningDueRepository;
import com.server.repository.CustomerPaymentRepository;
import com.server.repository.CustomerRepository;
import com.server.repository.OpeningDuePaymentRepository;
import com.server.repository.PaymentRepository;
import com.server.util.BusinessZone;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * A customer's money on one of their bills, when that bill goes to another customer (an edit, walk-in
 * included), is deleted or is cancelled. The owner, 1 Nov 2026: "In both cases the 2000 must stay, but it
 * should no longer be tied to that bill. It should become a lump sum amount, not a bill-specific amount,
 * and it must remain in Sharma's name"; and of a cancelled bill: "the amount is added to Sharma's name:
 * clear old dues, or if no due is present add it as paid advance".
 * <ul>
 *   <li>Every payment on the bill is its customer's: paid at billing, taken on the bill, collected with
 *       an edit, and their Customers-page payments (lump sum or bill by bill). Each comes off the bill and
 *       becomes a lump sum of theirs, with its amount, day, mode and who took it: one taken on the bill
 *       becomes a Customers-page payment of its own, a Customers-page payment stays the one it was (now a
 *       lump sum). Both say which bill the money came from and why.</li>
 *   <li>It then pays the customer's other unpaid bills and opening dues oldest first, then the balance none
 *       of them carries, as a lump sum does. What's still left is kept as their advance
 *       ({@link CustomerPayment#getUnapplied()}): their balance goes below zero, and their next dues take
 *       it ({@link #useAdvance}). Nothing is refused and no money is lost.</li>
 *   <li>A deleted or cancelled bill's refunds for returns were paid out of that money, so they come off
 *       it first, newest payment first. A cancelled bill keeps its returns, and so the part of a payment
 *       they were paid from: that money came in and went back out on the bill, as the Day book shows.</li>
 * </ul>
 * A walk-in bill has nobody to keep money for: its payments go with it to the customer it's given to, or
 * with it when it's deleted, or stay on it when it's cancelled, as before.
 * <p>
 * Callers hold the customer's lock and then the bill's ({@code BillService.lockBill}); the customer's
 * other open bills and opening dues are locked here, before any product.
 */
@Component
@RequiredArgsConstructor
class CustomerPaymentShares {

    private final BillRepository billRepository;
    private final PaymentRepository paymentRepository;
    private final CustomerPaymentRepository customerPaymentRepository;
    private final CustomerRepository customerRepository;
    private final CustomerOpeningDueRepository openingDueRepository;
    private final OpeningDuePaymentRepository openingDuePaymentRepository;
    private final ActivityService activity;

    /**
     * The id a bill payment's retry id is kept under once its money moved to the customer's lump sum:
     * scoped to that bill (a payment's id is per bill), apart from the ids of payments taken on the
     * Customers page, and short enough for the column whatever the bill or the id.
     */
    static String movedId(Long billId, String requestId) {
        return requestId == null ? null
                : "moved:" + UUID.nameUUIDFromBytes((billId + ":" + requestId).getBytes(StandardCharsets.UTF_8));
    }

    /** Whether the bill's payment with this retry id was recorded, then moved off it (see {@link #movedId}). */
    boolean movedOff(Long shopId, Long billId, String requestId) {
        return requestId != null
                && customerPaymentRepository.existsByCustomerShopIdAndClientRequestId(shopId, movedId(billId, requestId));
    }

    /**
     * The retry id a payment moved off {@code bill} is kept under, or null when it has none or the customer
     * has one under it already: {@code used} holds those (read once for all the bill's payments) and takes
     * each one given out.
     */
    private static String retryId(Bill bill, Payment p, Set<String> used) {
        String id = movedId(bill.getId(), p.getClientRequestId());
        return id == null || !used.add(id) ? null : id;
    }

    /** The moved ids (see {@link #movedId}) of these payments the customer already has a payment under, in one query. */
    private Set<String> usedRetryIds(Customer customer, Bill bill, List<Payment> payments) {
        List<String> ids = payments.stream().map(p -> movedId(bill.getId(), p.getClientRequestId()))
                .filter(java.util.Objects::nonNull).distinct().toList();
        return ids.isEmpty() ? new HashSet<>()
                : new HashSet<>(customerPaymentRepository.findClientRequestIds(customer.getId(), customer.getShop().getId(), ids));
    }

    /** Why a bill's payments come off it: an edit gives it to another customer, or it's deleted or cancelled. */
    enum Off { MOVED, DELETED, CANCELLED }

    /**
     * Moves the customer's payments off {@code bill} (see the class notes), for an edit that gives it to
     * {@code to} (null: walk-in), a delete or a cancel ({@code reason}; both before the bill's due comes off).
     * The customer's balance goes down by the money kept (written at once: callers re-read it under its
     * lock); the bill's paid amount goes down by all of it (a cancel: by what's kept, its refunds' part
     * stays), and its due is the caller's (an edit works it out again, a delete or cancel takes it off).
     * Logged on the customer, and on {@code to}. Returns what moved where, for the bill's log ("Rs 2,000 to
     * Sharma's lump sum: Rs 1,000 on bill 30-10-26-0002, Rs 1,000 kept as advance"), or null for none.
     */
    String moveOff(Bill bill, Customer to, Off reason) {
        Customer customer = bill.getCustomer();
        if (customer == null) return null;
        // Oldest first; a Customers-page payment of another customer is never on their bill.
        List<Payment> theirs = bill.getPayments().stream()
                .filter(p -> p.getCustomerPayment() == null
                        || customer.getId().equals(p.getCustomerPayment().getCustomer().getId()))
                .sorted(Comparator.comparing(Payment::getPaidAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(Payment::getId))
                .toList();
        if (theirs.isEmpty()) return null;
        String why = switch (reason) {
            case DELETED -> "bill deleted";
            case CANCELLED -> "bill cancelled";
            case MOVED -> "bill moved to " + (to != null ? to.getName() : "walk-in");
        };
        String from = "bill " + bill.getBillNumber() + " (" + why + ")";

        // What's still theirs of each: the bill's refunds for returns came out of the newest first.
        BigDecimal[] kept = new BigDecimal[theirs.size()];
        BigDecimal refunded = bill.getRefundedAmount() != null ? bill.getRefundedAmount() : BigDecimal.ZERO;
        for (int i = theirs.size() - 1; i >= 0; i--) {
            BigDecimal off = refunded.min(theirs.get(i).getAmount()).max(BigDecimal.ZERO);
            kept[i] = theirs.get(i).getAmount().subtract(off);
            refunded = refunded.subtract(off);
        }
        BigDecimal paid = theirs.stream().map(Payment::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal total = java.util.Arrays.stream(kept).reduce(BigDecimal.ZERO, BigDecimal::add);

        // Where it can go: the customer's other unpaid bills and opening dues, oldest first (locked: the
        // customer is already), then the balance none of them carries (an old lump opening balance). An
        // active bill's due is still in their balance; a cancelled one's came off when it was cancelled.
        List<Bill> others = billRepository.findOpenByCustomerForUpdate(customer.getId()).stream()
                .filter(b -> !b.getId().equals(bill.getId())).toList();
        List<OpenDues.Item> open = OpenDues.queue(others, openingDueRepository.findOpenByCustomerForUpdate(customer.getId()));
        BigDecimal onOpen = open.stream().map(OpenDues.Item::due).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal billDue = bill.getStatus() == Bill.BillStatus.ACTIVE && bill.getDueAmount() != null
                ? bill.getDueAmount().max(BigDecimal.ZERO) : BigDecimal.ZERO;
        BigDecimal older = customer.getTotalDue().subtract(onOpen).subtract(billDue).max(BigDecimal.ZERO);

        // A cancelled bill keeps its returns, so a payment's part their refunds were paid from stays on it
        // (its row, cut to that part below); a deleted one's go with it, and so does that part.
        boolean refundsStay = reason == Off.CANCELLED;
        for (int i = 0; i < theirs.size(); i++) {
            Payment p = theirs.get(i);
            if (refundsStay && kept[i].compareTo(p.getAmount()) < 0) continue;
            bill.getPayments().remove(p);
            paymentRepository.delete(p);
        }
        bill.setPaidAmount(bill.getPaidAmount().subtract(refundsStay ? total : paid));

        // Each becomes a lump sum of theirs and goes where a lump sum would, the oldest money first.
        List<String> where = new ArrayList<>();
        BigDecimal onOlder = BigDecimal.ZERO;
        BigDecimal advance = BigDecimal.ZERO;
        Set<String> usedIds = usedRetryIds(customer, bill, theirs);
        for (int i = 0; i < theirs.size(); i++) {
            Payment p = theirs.get(i);
            BigDecimal refund = p.getAmount().subtract(kept[i]);
            if (refundsStay && refund.signum() > 0) {
                p.setAmount(refund); // what stays on the cancelled bill; a payment refunded whole moves nothing
                if (kept[i].signum() == 0) continue;
            }
            String note = (refund.signum() > 0 ? ActivityChanges.rupees(kept[i]) + " moved from " + from + ", "
                    + ActivityChanges.rupees(refund) + " of it refunded for returns" : "Moved from " + from);
            CustomerPayment payment = p.getCustomerPayment();
            if (payment == null) {
                if (kept[i].signum() == 0) continue;
                payment = customerPaymentRepository.save(CustomerPayment.builder()
                        .customer(customer)
                        .amount(kept[i])
                        .paymentMode(p.getPaymentMode())
                        .receivedBy(p.getReceivedBy())
                        .notes(p.getNotes() != null ? note + " · " + p.getNotes() : note)
                        .allocation(CustomerPayment.Allocation.LUMP_SUM)
                        .paidAt(p.getPaidAt())
                        // A retry of the bill payment (its reply lost) still finds it here (PaymentService.addPayment,
                        // BillService.update); kept once per customer, so moving a bill again never trips over it.
                        .clientRequestId(retryId(bill, p, usedIds))
                        .build());
            } else {
                // What was refunded isn't theirs any more; one left with nothing goes (none of its rows is
                // left). A cancelled bill keeps that part, as the payment's row there.
                if (!refundsStay) {
                    payment.setAmount(payment.getAmount().subtract(refund));
                    if (payment.getAmount().signum() == 0) {
                        customerPaymentRepository.delete(payment);
                        continue;
                    }
                }
                payment.setAllocation(CustomerPayment.Allocation.LUMP_SUM);
                String part = kept[i].compareTo(payment.getAmount()) == 0 || refund.signum() > 0 ? note
                        : ActivityChanges.rupees(kept[i]) + " moved from " + from;
                payment.setNotes(payment.getNotes() != null ? payment.getNotes() + " · " + part : part);
            }
            BigDecimal left = place(payment, kept[i], open, "Moved from " + from, where);
            BigDecimal toOlder = left.min(older);
            older = older.subtract(toOlder);
            onOlder = onOlder.add(toOlder);
            left = left.subtract(toOlder);
            payment.setUnapplied(payment.getUnapplied().add(left));
            advance = advance.add(left);
        }
        if (total.signum() == 0) return "All " + ActivityChanges.rupees(paid) + " paid on it was refunded for returns";
        customer.setTotalDue(customer.getTotalDue().subtract(total));
        customerRepository.saveAndFlush(customer);

        if (onOlder.signum() > 0) where.add(ActivityChanges.rupees(onOlder) + " on the older balance");
        if (advance.signum() > 0) where.add(ActivityChanges.rupees(advance) + " kept as advance");
        String placed = String.join(", ", where);
        Long shopId = bill.getShop().getId();
        List<ActivityChanges.Change> changes = new ArrayList<>();
        changes.add(new ActivityChanges.Change("Moved", null, ActivityChanges.rupees(total) + " from " + from));
        if (paid.compareTo(total) > 0) {
            changes.add(new ActivityChanges.Change("Refunded for returns", null, ActivityChanges.rupees(paid.subtract(total))));
        }
        if (!placed.isEmpty()) changes.add(new ActivityChanges.Change("Paid", null, ActivityChanges.cut(placed)));
        activity.record(shopId, ActivityAction.CUSTOMER_PAYMENT_MOVED, "CUSTOMER", customer.getId(),
                ActivityChanges.rupees(total) + " from bill " + bill.getBillNumber() + " moved to " + customer.getName()
                        + "'s lump sum: " + why, changes);
        if (to != null) {
            activity.record(shopId, ActivityAction.CUSTOMER_PAYMENT_MOVED, "CUSTOMER", to.getId(),
                    "Bill " + bill.getBillNumber() + " moved to " + to.getName() + " from " + customer.getName() + ": the "
                            + ActivityChanges.rupees(total) + " paid on it stays with " + customer.getName(),
                    List.of(new ActivityChanges.Change("Bill", null, bill.getBillNumber() + " moved here from " + customer.getName()),
                            new ActivityChanges.Change("Payments", null, ActivityChanges.rupees(total) + " paid on it stays with "
                                    + customer.getName() + " (their lump sum)")));
        }
        return ActivityChanges.cut(ActivityChanges.rupees(total) + " to " + customer.getName() + "'s lump sum"
                + (placed.isEmpty() ? "" : ": " + placed));
    }

    /**
     * The customer's advance put on their unpaid bills and opening dues, oldest first, as a lump sum would
     * be: called once a change gives them something to pay (a bill saved or edited, opening dues added or
     * raised). The oldest payment's advance goes first. Each part is a row of that payment ("Paid from
     * advance …"), so the bill shows it, the Day book doesn't count the money twice, and the customer's
     * balance stays as it was (their dues and their advance go down together). A customer holds an advance
     * only while their balance is below zero (their next dues take it at once), so callers ask only then.
     * Returns what it paid ("Rs 2,000 on bill 01-11-26-0005"), or null for nothing. The caller holds the
     * customer's lock; while they had an advance nothing else of theirs was open, so no other bill waits.
     */
    String useAdvance(Customer customer) {
        List<CustomerPayment> advances = customerPaymentRepository.findAdvances(customer.getId());
        if (advances.isEmpty()) return null;
        List<OpenDues.Item> open = OpenDues.queue(billRepository.findOpenByCustomerForUpdate(customer.getId()),
                openingDueRepository.findOpenByCustomerForUpdate(customer.getId()));
        List<String> where = new ArrayList<>();
        for (CustomerPayment payment : advances) {
            String note = "Paid from advance (" + ActivityChanges.rupees(payment.getAmount()) + " received on "
                    + ActivityChanges.day(LocalDate.ofInstant(payment.getPaidAt(), BusinessZone.ZONE)) + ")";
            payment.setUnapplied(place(payment, payment.getUnapplied(), open, note, where));
        }
        return where.isEmpty() ? null : ActivityChanges.cut(String.join(", ", where));
    }

    /**
     * Puts {@code amount} of {@code payment} on {@code open} oldest first, as a lump sum does: a row of the
     * payment on each bill or opening due it reaches, dated as the payment dates one ({@link PaymentDate#onto}),
     * and "Rs 600 on bill 27-10-26-0003" in {@code where}. Returns what's left.
     */
    private BigDecimal place(CustomerPayment payment, BigDecimal amount, List<OpenDues.Item> open, String note,
                             List<String> where) {
        Instant paidAt = payment.getPaidAt();
        PaymentDate date = new PaymentDate(LocalDate.ofInstant(paidAt, BusinessZone.ZONE), Instant.now());
        BigDecimal left = amount;
        for (OpenDues.Item item : open) {
            if (left.signum() <= 0) break;
            if (item.due().signum() <= 0) continue;
            BigDecimal part = left.min(item.due());
            Instant at = date.onto(paidAt, item);
            if (item.bill() != null) {
                Payment row = paymentRepository.save(Payment.builder()
                        .bill(item.bill())
                        .amount(part)
                        .paymentMode(payment.getPaymentMode())
                        .receivedBy(payment.getReceivedBy())
                        .paidAt(at)
                        .customerPayment(payment)
                        .notes(note)
                        .build());
                // A bill read here lists it when it's read later; one already read (the bill just saved) gets it now.
                if (Hibernate.isInitialized(item.bill().getPayments())) item.bill().getPayments().add(row);
            } else {
                openingDuePaymentRepository.save(OpeningDuePayment.builder()
                        .openingDue(item.openingDue())
                        .customerPayment(payment)
                        .amount(part)
                        .paidAt(at)
                        .build());
            }
            item.pay(part);
            left = left.subtract(part);
            where.add(ActivityChanges.rupees(part) + " on " + item.label());
        }
        return left;
    }
}
