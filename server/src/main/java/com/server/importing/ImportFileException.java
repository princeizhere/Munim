package com.server.importing;

import com.server.exception.BadRequestException;

/**
 * A file that can't be imported, with a message the owner can act on (400): "This file is empty",
 * "Reading files isn't working right now" ({@code DocumentVision.NOT_SET_UP}), "Save the PDF
 * as JPG and try again". Never holds cell text.
 */
public class ImportFileException extends BadRequestException {

    public ImportFileException(String message) {
        super(message);
    }
}
