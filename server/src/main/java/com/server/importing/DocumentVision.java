package com.server.importing;

/**
 * Reads a photo or a scanned PDF's pages with the vision model, straight into a target's fields
 * (Task C, {@code importing/vision}, plan §4 "Vision returns rows in the target's schema directly"):
 * {@code bill-image} for PURCHASE_LINES and SALE_LINES, {@code dues-photo} for DUES,
 * {@code import-products-photo} for PRODUCTS, {@code import-parties-photo} for CUSTOMERS and SUPPLIERS.
 */
public interface DocumentVision {

    /**
     * The import's message when the AI read isn't set up: it reads PDFs, Excel and CSV files as
     * well as photos, so it says "files" (the photo-only flows keep {@code VisionModel.NOT_SET_UP}).
     */
    String NOT_SET_UP = "Reading files isn't working right now. Please try again later.";

    /** Whether pictures can be read now (a vision model is set up). */
    boolean configured();

    /**
     * Reads the document's pictures.
     * <p>
     * At most {@link RawDocument#MAX_VISION_PAGES} pages are read (a note says when more were left);
     * answers are cached for 7 days by firm, {@link RawDocument#sha256()}, target and prompt version
     * ({@code ai_reads}), so a re-preview or a retry never pays twice. Values are bounded as the
     * photo readers bound them today; the owner confirms them in the preview.
     *
     * @param doc    a SCANNED or IMAGE document (with {@link RawDocument#images()})
     * @param target what it's imported into
     * @param shopId the signed-in firm (the cache's scope; nothing of one firm's is read for another)
     * @return the lines read, shaped for {@link RowInterpreter}: never null; no lines when the page
     *         has none
     * @throws ImportFileException {@link #NOT_SET_UP} when no model is set up; a message
     *                             to try again when the model fails or times out, or answers
     *                             something unusable
     */
    VisionRead read(RawDocument doc, ImportTarget target, long shopId);

    /**
     * Reads a TEXT document (text PDF, Excel, CSV) with the AI into the same fields, prompts and
     * schemas as a photo (owner, 8 Nov 2026: every file is read by the AI, one review table).
     */
    default VisionRead readText(RawDocument doc, ImportTarget target, long shopId) {
        throw new ImportFileException("This file can't be read just now. Please try again later.");
    }

    /**
     * As {@link #read(RawDocument, ImportTarget, long)}; {@code fresh} (the review's Read again)
     * reads the pictures anew instead of using a kept read, and keeps the new one.
     */
    default VisionRead read(RawDocument doc, ImportTarget target, long shopId, boolean fresh) {
        return read(doc, target, shopId);
    }

    /** As {@link #readText(RawDocument, ImportTarget, long)}; {@code fresh}: read anew (Read again). */
    default VisionRead readText(RawDocument doc, ImportTarget target, long shopId, boolean fresh) {
        return readText(doc, target, shopId);
    }
}
