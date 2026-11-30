package com.server.exception;

import org.springframework.http.HttpStatus;

/**
 * Two-step sign-in wants the authenticator's code (TwoStepService): at sign-in (400,
 * {@code TWO_STEP_REQUIRED}: the sign-in page asks for it), or again for an action that needs a
 * recent one (403, {@code TWO_STEP_AGAIN}: the console asks for it and tries again). The answer
 * carries the code, so the app knows which.
 */
public class TwoStepException extends RuntimeException {

    public static final String REQUIRED = "TWO_STEP_REQUIRED";
    public static final String AGAIN = "TWO_STEP_AGAIN";

    private final HttpStatus status;
    private final String code;

    private TwoStepException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    /** Signing in needs the code (none was given, or it was wrong). */
    public static TwoStepException required(String message) {
        return new TwoStepException(HttpStatus.BAD_REQUEST, REQUIRED, message);
    }

    /** This action needs the code again: the session's last one is too old. */
    public static TwoStepException again(String message) {
        return new TwoStepException(HttpStatus.FORBIDDEN, AGAIN, message);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}
