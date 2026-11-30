package com.server.exception;

/**
 * Online payment isn't set up (no Cashfree keys), or AutoPay isn't (CASHFREE_AUTOPAY=false): 503,
 * with what to do instead.
 */
public class PaymentsOffException extends RuntimeException {
    public PaymentsOffException(String message) {
        super(message);
    }
}
