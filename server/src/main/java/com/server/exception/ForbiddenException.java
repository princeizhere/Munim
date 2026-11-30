package com.server.exception;

/** Signed in and in the firm, but this person's role may not do this particular thing (403). */
public class ForbiddenException extends RuntimeException {
    public ForbiddenException(String message) {
        super(message);
    }
}
