package com.server.service;

import com.server.dto.bill.PaymentRequest;
import com.server.exception.BadRequestException;
import com.server.model.*;
import com.server.repository.*;
import com.server.util.BusinessZone;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class PaymentService {

    private final BillRepository billRepository;
    private final PaymentRepository paymentRepository;
    private final UserRepository userRepository;
    private final CustomerRepository customerRepository;
    private final BillService billService;
    private final AdvisoryLocks advisoryLocks;
    private final CustomerPaymentShares customerPaymentShares;
    private final ActivityService activity;

    private static Payment.PaymentMode parseMode(String mode) {
        try {
            return Payment.PaymentMode.valueOf(mode.trim().toUpperCase());
        } catch (RuntimeException e) {
            throw new BadRequestException("Unknown payment mode: " + mode);
        }
    }

    /** Record a payment on a bill; the caller reads the bill after (BillService.getById). */
    @Transactional
    public void addPayment(Long shopId, Long billId, Long userId, PaymentRequest request) {
        // Retried save (timeout, dropped reply, double tap): the payment already recorded stands,
        // before any check on the due (the first one may have paid it off). The lock
        // makes a retry sent while the first is still saving wait for it, then find it.
        String requestId = request.getClientRequestId();
        if (requestId != null) {
            advisoryLocks.lock("bill-payment:" + shopId + ":" + requestId);
            Optional<Payment> existing = paymentRepository.findByBillIdAndBillShopIdAndClientRequestId(billId, shopId, requestId);
            if (existing.isPresent()) {
                return;
            }
            // Recorded, then moved off the bill (it went to another customer): the money stayed with
            // the first one as a lump sum, which keeps this id scoped to the bill (CustomerPaymentShares).
            if (customerPaymentShares.movedOff(shopId, billId, requestId)) {
                return;
            }
        }

        // Lock the bill's customer, then the bill, so two payments at once can't both pass the
        // due check (the order every change to a customer's money uses).
        Bill bill = billService.lockBill(shopId, billId);
        User user = userRepository.findById(userId).orElseThrow();

        if (bill.getStatus() == Bill.BillStatus.CANCELLED) {
            throw new BadRequestException("Cannot add payment to cancelled bill");
        }

        if (bill.getDueAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BadRequestException("Bill is already fully paid");
        }

        BigDecimal paymentAmount = request.getAmount();
        if (paymentAmount.compareTo(bill.getDueAmount()) > 0) {
            throw new BadRequestException("Payment amount exceeds due amount of " + bill.getDueAmount());
        }
        // The day it was paid: today, or an earlier day, but not before the bill's (see PaymentDate).
        PaymentDate date = PaymentDate.of(request.getPaidOn());
        date.notBefore(bill.getCreatedAt().atZone(BusinessZone.ZONE).toLocalDate());

        Payment payment = Payment.builder()
                .bill(bill)
                .amount(paymentAmount)
                .paymentMode(parseMode(request.getPaymentMode()))
                .receivedBy(user)
                .notes(request.getNotes())
                .clientRequestId(requestId)
                .paidAt(date.at(bill.getCreatedAt()))
                .build();
        payment = paymentRepository.save(payment);

        // Update bill amounts
        String paidBefore = ActivityChanges.rupees(bill.getPaidAmount());
        String dueBefore = ActivityChanges.rupees(bill.getDueAmount());
        bill.setPaidAmount(bill.getPaidAmount().add(paymentAmount));
        bill.setDueAmount(bill.getDueAmount().subtract(paymentAmount));
        billRepository.save(bill);
        activity.record(shopId, ActivityAction.BILL_PAYMENT, "BILL", bill.getId(),
                ActivityChanges.rupees(paymentAmount) + " " + ActivityChanges.label(payment.getPaymentMode().name())
                        + date.note() + " · " + BillService.line(bill),
                List.of(new ActivityChanges.Change("Paid", paidBefore, ActivityChanges.rupees(bill.getPaidAmount())),
                        new ActivityChanges.Change("Due", dueBefore, ActivityChanges.rupees(bill.getDueAmount()))));

        // Update customer due (locked with the bill above)
        if (bill.getCustomer() != null) {
            Customer customer = bill.getCustomer();
            customer.setTotalDue(customer.getTotalDue().subtract(paymentAmount));
            customerRepository.save(customer);
        }
    }
}
