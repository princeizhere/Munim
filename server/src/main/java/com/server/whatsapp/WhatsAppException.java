package com.server.whatsapp;

/**
 * Meta refused a call, or didn't answer. {@link #code} is Meta's error code ({@code error.code},
 * e.g. 131047, 190), {@link #NO_ANSWER} when no usable answer came back, or {@link #NOT_SET_UP}.
 * The message is Meta's own words, safe to log: it never holds a token. People see
 * {@link WhatsAppErrors#plain} instead.
 */
public class WhatsAppException extends RuntimeException {

    /**
     * No usable answer from Meta: a timeout, a refused connection, or an answer without Meta's error
     * code (an HTML 502/503/504 page, an unreadable body). Tried again later; it never pauses a firm.
     */
    public static final int NO_ANSWER = -1;
    /** Munim's server is missing a key the call needs (never Meta's refusal). */
    public static final int NOT_SET_UP = -2;

    private final int code;
    private final int httpStatus;
    private final String details;
    private final boolean uncertain;

    public WhatsAppException(int code, int httpStatus, String message, String details) {
        this(code, httpStatus, message, details, false);
    }

    public WhatsAppException(int code, int httpStatus, String message, String details, boolean uncertain) {
        super(message);
        this.code = code;
        this.httpStatus = httpStatus;
        this.details = details;
        this.uncertain = uncertain;
    }

    /** No answer ({@link #NO_ANSWER}); {@code uncertain} when the request had already gone to Meta. */
    public WhatsAppException(String message, Throwable cause, boolean uncertain) {
        super(message, cause);
        this.code = NO_ANSWER;
        this.httpStatus = 0;
        this.details = null;
        this.uncertain = uncertain;
    }

    public int code() {
        return code;
    }

    public int httpStatus() {
        return httpStatus;
    }

    /** Meta's {@code error_data.details}, or null. */
    public String details() {
        return details;
    }

    /**
     * The request reached Meta but its answer was lost or unreadable, so Meta may have done it: a
     * message may have gone to the customer. Such a send is never made again automatically.
     */
    public boolean uncertain() {
        return uncertain;
    }
}
