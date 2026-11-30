package com.server.exception;

import java.io.IOException;

/**
 * A request body went past its limit while it was being read (RequestBodyLimitFilter): 413.
 * An IOException, because it's thrown from the body's stream.
 */
public class RequestTooLargeException extends IOException {

    public static final String MESSAGE = "The request is too large.";

    public RequestTooLargeException() {
        super(MESSAGE);
    }
}
