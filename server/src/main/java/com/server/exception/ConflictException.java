package com.server.exception;

/** The request was based on data that has changed since it was read (409): reload and try again. */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
