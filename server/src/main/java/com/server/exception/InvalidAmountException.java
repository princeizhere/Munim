package com.server.exception;

import tools.jackson.core.JsonParser;
import tools.jackson.databind.DatabindException;

/**
 * A number in a request body outside the amounts the app accepts (see Amounts, and
 * JacksonConfig). Reported as 400 "Enter a valid amount"; the number is never repeated back.
 */
public class InvalidAmountException extends DatabindException {

    public static final String MESSAGE = "Enter a valid amount";

    public InvalidAmountException(JsonParser parser) {
        super(parser, MESSAGE);
    }
}
