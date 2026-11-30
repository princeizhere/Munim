package com.server.importing;

import java.util.List;

/**
 * A file as Stage 1 ({@link FileReader}) read it: its tables and text, or its page pictures when the
 * words have to be read by a vision model ({@link DocumentVision}). Nothing in it is interpreted yet.
 *
 * @param fileName the name it was uploaded as (for messages only; never trusted for the type)
 * @param sha256   the hex SHA-256 of the uploaded bytes (the {@code ai_reads} cache key)
 * @param format   what the bytes are, decided by the bytes first, then the extension
 * @param kind     whether the words are in the file ({@code TEXT}) or must be read from pictures
 * @param pages    a PDF's page count; a workbook's sheet count; 1 for anything else
 * @param tables   the grids found ({@code TEXT}); empty for {@code SCANNED} and {@code IMAGE}, and
 *                 for {@code TALLY_XML} (masters are read by the Tally path as today)
 * @param text     all the text, in reading order, for header hunting (supplier, invoice number,
 *                 total); "" when none
 * @param images   the pictures to read ({@code SCANNED}: at most {@link #MAX_VISION_PAGES} rendered
 *                 pages; {@code IMAGE}: the photo); empty for {@code TEXT}
 * @param notes    what the reader wants the owner to know ("Only the first 5 of 12 pages are read",
 *                 "Read Sheet 2: Sheet 1 is empty"); never cell text
 */
public record RawDocument(String fileName, String sha256, Format format, Kind kind, int pages,
                          List<RawTable> tables, String text, List<PageImage> images, List<String> notes) {

    /** Owner, 3 Nov 2026: at most 5 pages of a scanned PDF are read by vision. */
    public static final int MAX_VISION_PAGES = 5;

    /** Owner, 3 Nov 2026: up to 10 photos picked together are read as one file, a page each. */
    public static final int MAX_PHOTOS = 10;

    /** An upload's limit, as the multipart limit (application.properties). */
    public static final int MAX_BYTES = 10 * 1024 * 1024;

    public RawDocument {
        tables = tables == null ? List.of() : List.copyOf(tables);
        text = text == null ? "" : text;
        images = images == null ? List.of() : List.copyOf(images);
        notes = notes == null ? List.of() : List.copyOf(notes);
    }

    /** What the bytes are. A ZIP is opened by the reader: the document is the entry it read. */
    public enum Format { XLSX, XLS, CSV, TALLY_XML, PDF, JPEG, PNG, WEBP }

    /** Where the words are. */
    public enum Kind {
        /** In the file: a spreadsheet, CSV, Tally XML or a PDF with a good text layer. */
        TEXT,
        /** A PDF without a usable text layer (a scan, or junk text such as Kruti Dev): pages rendered to {@link #images}. */
        SCANNED,
        /** A photo. */
        IMAGE
    }

    /**
     * One picture for vision: a photo as uploaded, or a rendered PDF page (JPEG, ≤ 2400 px on the
     * longest side, ≤ 150 DPI).
     *
     * @param page        1-based page (1 for a photo)
     * @param bytes       the picture
     * @param contentType image/jpeg, image/png or image/webp
     */
    public record PageImage(int page, byte[] bytes, String contentType, int width, int height) {}
}
