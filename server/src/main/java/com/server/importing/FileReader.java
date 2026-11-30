package com.server.importing;

/**
 * Stage 1 (Task A, {@code importing/read}): any uploaded file to tables and text, or to pictures for
 * vision. Deterministic; no model is called here.
 * <p>
 * Not {@code java.io.FileReader}: import it by its full name where both could be meant.
 */
public interface FileReader {

    /**
     * Reads a file.
     *
     * @param bytes       the upload (at most {@link RawDocument#MAX_BYTES}; the caller refuses more)
     * @param fileName    the name it was uploaded as; a hint only, after the bytes
     * @param contentType the type the browser declared, or null; a hint only
     * @return the document: never null. Kind TEXT with its tables for a spreadsheet, CSV or text
     *         PDF; TEXT with no tables for Tally XML; SCANNED with up to {@link
     *         RawDocument#MAX_VISION_PAGES} rendered pages for a PDF without a usable text layer;
     *         IMAGE with the photo for a JPEG, PNG or WebP. A file with nothing in it gives a TEXT
     *         document with no rows, not an error.
     * @throws ImportFileException a type that isn't taken (with what is), a file that is damaged,
     *                             encrypted or over a limit (size, pages, sheets, zip entries, image
     *                             megapixels), with a message for the owner. Never any other exception
     *                             for the file's content.
     */
    RawDocument read(byte[] bytes, String fileName, String contentType);
}
