package com.server.importing.read;

import com.server.importing.FileReader;
import com.server.importing.ImportFileException;
import com.server.importing.RawDocument;
import com.server.importing.RawTable;
import com.server.service.PdfImportText;
import com.server.service.SpreadsheetRows;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * Stage 1 of the universal import (plan §4): any uploaded file to tables and text, or to pictures
 * for the vision model. What the file is comes from its bytes, then its name ({@link FileTypes}):
 * <ul>
 *   <li><b>Excel</b> (.xlsx streamed, .xls): every sheet with rows, as a table each (the best is
 *       picked downstream), merged cells filled in, dates as yyyy-MM-dd, formulas as their saved
 *       values ({@link SpreadsheetRows#workbook});</li>
 *   <li><b>CSV, TSV, TXT</b>: encoding and separator worked out, quoted cells with line breaks
 *       ({@link TextTables}); a web page saved as .xls read as its tables;</li>
 *   <li><b>Tally XML</b>: no tables (the Tally path reads it, as today);</li>
 *   <li><b>PDF</b>: a table per page with each cell's x-position ({@link PdfTables}); a scan or junk
 *       text ({@link PdfKind}) is drawn instead, at most {@link RawDocument#MAX_VISION_PAGES} pages;</li>
 *   <li><b>Photos</b> (JPEG, PNG, WebP): passed on as they are, once their header says they're at
 *       most 40 MP ({@link ImageHeader});</li>
 *   <li><b>ZIP</b>: one file in it ({@link ZipPick}), read as above.</li>
 * </ul>
 * Every cell is trimmed, and each grid tidied ({@link Grids}). Throws only {@link ImportFileException}.
 */
@Slf4j
@Component
public class UniversalFileReader implements FileReader {

    /** Pages of a scanned PDF drawn at most this many dots per inch… */
    static final float DPI = 150;
    /** …and at most this many dots on their longest side. */
    static final int MAX_PX = 2400;
    /** The most time drawing a scanned PDF's pages may take. */
    static final long RENDER_MILLIS = 30_000;
    /** The most of a document's text kept in {@link RawDocument#text()} (for finding the supplier, invoice number, total). */
    static final int MAX_DOC_TEXT = 200_000;

    static final String EMPTY = "This file is empty.";
    static final String TOO_LARGE = "Files up to 10 MB can be imported.";
    static final String UNREADABLE = "This file couldn't be read. Check that it opens, or save it as Excel, CSV or PDF"
            + " and upload that.";

    @Override
    public RawDocument read(byte[] bytes, String fileName, String contentType) {
        if (bytes == null || bytes.length == 0) throw new ImportFileException(EMPTY);
        if (bytes.length > RawDocument.MAX_BYTES) throw new ImportFileException(TOO_LARGE);
        String name = fileName == null || fileName.isBlank() ? "upload" : fileName.strip();
        String sha = sha256(bytes);
        List<String> notes = new ArrayList<>();
        try {
            FileTypes.Type type = FileTypes.of(bytes, name);
            byte[] content = bytes;
            String inner = name;
            if (type == FileTypes.Type.ZIP) {
                // Several photos picked together: one file, a page a photo.
                List<ZipPick.Picked> photos = ZipPick.photos(bytes);
                if (photos != null) return photos(name, sha, photos, notes);
                ZipPick.Picked picked = ZipPick.pick(bytes);
                if (picked.bytes().length == 0) throw new ImportFileException("The file '" + shortName(picked.name()) + "' in the zip is empty.");
                content = picked.bytes();
                inner = picked.name();
                notes.add(picked.importable() > 1
                        ? "Read '" + shortName(inner) + "' from the zip; its other files are left out. Zip one file at a time."
                        : "Read '" + shortName(inner) + "' from the zip.");
                type = FileTypes.of(content, inner);
                if (type == FileTypes.Type.ZIP) throw new ImportFileException("The zip holds another zip. Zip the file itself.");
            }
            return switch (type) {
                case XLSX, XLS -> excel(name, sha, type, content, notes);
                case CSV -> delimited(name, sha, inner, content, notes);
                case HTML -> html(name, sha, inner, content, notes);
                case TALLY_XML -> new RawDocument(name, sha, RawDocument.Format.TALLY_XML, RawDocument.Kind.TEXT, 1,
                        List.of(), "", List.of(), notes);
                case PDF -> pdf(name, sha, content, notes);
                case JPEG, PNG, WEBP -> photo(name, sha, type, content, notes);
                case ZIP -> throw new ImportFileException(FileTypes.NOT_TAKEN);
            };
        } catch (ImportFileException e) {
            throw e;
        } catch (SpreadsheetRows.Unreadable e) {
            throw new ImportFileException(e.getMessage());
        } catch (RuntimeException | StackOverflowError e) {
            // The library's words stay in the log: they can name the file's insides.
            log.warn("[Import] A file couldn't be read ({} bytes): {}", bytes.length, e.toString());
            throw new ImportFileException(UNREADABLE);
        }
    }

    // ------------------------------------------------------------------ spreadsheets

    private static RawDocument excel(String name, String sha, FileTypes.Type type, byte[] bytes, List<String> notes) {
        SpreadsheetRows.Book book = SpreadsheetRows.workbook(bytes);
        notes.addAll(book.notes());
        Grids.Budget budget = new Grids.Budget();
        List<RawTable> tables = new ArrayList<>();
        for (SpreadsheetRows.Grid grid : book.grids()) {
            RawTable table = Grids.table(grid.name(), grid.rows(), grid.merged(), budget);
            if (table != null) tables.add(table);
        }
        if (budget.ranOut) notes.add("Some merged cells are too large to fill in; only their first cell has the value.");
        if (tables.isEmpty()) notes.add("The workbook has no rows.");
        RawDocument.Format format = type == FileTypes.Type.XLSX ? RawDocument.Format.XLSX : RawDocument.Format.XLS;
        return new RawDocument(name, sha, format, RawDocument.Kind.TEXT, Math.max(1, book.sheets()), tables,
                text(tables), List.of(), notes);
    }

    private static RawDocument delimited(String name, String sha, String inner, byte[] bytes, List<String> notes) {
        TextTables.Read read = TextTables.delimited(bytes);
        notes.addAll(read.notes());
        RawTable table = Grids.table(inner, read.rows(), List.of(), new Grids.Budget());
        List<RawTable> tables = table == null ? List.of() : List.of(table);
        if (table == null) notes.add("The file has no rows.");
        return new RawDocument(name, sha, RawDocument.Format.CSV, RawDocument.Kind.TEXT, 1, tables, text(tables),
                List.of(), notes);
    }

    /** A web page (an "Excel" export saved as HTML): its tables. Reported as XLS when named so, else as CSV. */
    private static RawDocument html(String name, String sha, String inner, byte[] bytes, List<String> notes) {
        String page = TextTables.decode(bytes);
        List<TextTables.Html> found = TextTables.html(page, notes);
        Grids.Budget budget = new Grids.Budget();
        List<RawTable> tables = new ArrayList<>();
        for (TextTables.Html h : found) {
            RawTable t = Grids.table("Table " + (tables.size() + 1), h.rows(), h.merged(), budget);
            if (t != null) tables.add(t);
            if (tables.size() >= SpreadsheetRows.MAX_SHEETS_READ) break;
        }
        notes.add("This file is a web page; its tables are read.");
        if (tables.isEmpty()) notes.add("The file has no rows.");
        String lower = inner.toLowerCase(Locale.ROOT);
        RawDocument.Format format = lower.endsWith(".xls") || lower.endsWith(".xlsx") ? RawDocument.Format.XLS : RawDocument.Format.CSV;
        return new RawDocument(name, sha, format, RawDocument.Kind.TEXT, Math.max(1, tables.size()), tables, text(tables),
                List.of(), notes);
    }

    // ------------------------------------------------------------------ PDF

    private static RawDocument pdf(String name, String sha, byte[] bytes, List<String> notes) {
        PdfImportText.Text text = PdfImportText.text(bytes);
        PdfKind.Verdict verdict = PdfKind.of(text);
        if (verdict == PdfKind.Verdict.SCANNED || verdict == PdfKind.Verdict.LEGACY_FONT || verdict == PdfKind.Verdict.GARBLED) {
            PdfImportText.Pictures pictures = PdfImportText.render(bytes, RawDocument.MAX_VISION_PAGES, DPI, MAX_PX, RENDER_MILLIS);
            List<RawDocument.PageImage> images = new ArrayList<>();
            for (PdfImportText.Rendered r : pictures.pages()) {
                images.add(new RawDocument.PageImage(r.page(), r.jpeg(), "image/jpeg", r.width(), r.height()));
            }
            if (images.isEmpty()) throw new ImportFileException("This PDF's pages couldn't be drawn. Save its pages as JPG"
                    + " photos and upload those.");
            notes.add(PdfKind.note(verdict));
            if (pictures.pageCount() > images.size()) {
                notes.add("Only the first " + images.size() + " of " + pictures.pageCount() + " pages are read.");
            }
            String layer = verdict == PdfKind.Verdict.SCANNED ? PdfTables.text(text, MAX_DOC_TEXT) : "";
            return new RawDocument(name, sha, RawDocument.Format.PDF, RawDocument.Kind.SCANNED, text.pageCount(),
                    List.of(), layer, images, notes);
        }
        List<RawTable> tables = PdfTables.tables(text);
        if (tables.isEmpty()) notes.add("This PDF has no text in it.");
        int few = 0;
        StringBuilder blank = new StringBuilder();
        for (PdfImportText.Page p : text.pages()) {
            if (p.characters() < PdfKind.FEW_CHARACTERS && p.pictures() > 0) {
                if (few++ < 5) blank.append(blank.isEmpty() ? "" : ", ").append(p.number());
            }
        }
        if (few > 0 && !tables.isEmpty()) {
            notes.add((few == 1 ? "Page " : "Pages ") + blank + (few > 5 ? " and " + (few - 5) + " more" : "")
                    + (few == 1 ? " is a picture with no text; it is" : " are pictures with no text; they are") + " left out.");
        }
        return new RawDocument(name, sha, RawDocument.Format.PDF, RawDocument.Kind.TEXT, text.pageCount(), tables,
                PdfTables.text(text, MAX_DOC_TEXT), List.of(), notes);
    }

    // ------------------------------------------------------------------ photos

    /** Photos picked together (a zip of them, {@link ZipPick#photos}): one IMAGE file, a page each in order. */
    private static RawDocument photos(String name, String sha, List<ZipPick.Picked> photos, List<String> notes) {
        List<RawDocument.PageImage> images = new ArrayList<>();
        for (ZipPick.Picked p : photos) {
            if (p.bytes().length == 0) throw new ImportFileException("The photo '" + shortName(p.name()) + "' is empty.");
            FileTypes.Type type = FileTypes.of(p.bytes(), p.name());
            if (type != FileTypes.Type.JPEG && type != FileTypes.Type.PNG && type != FileTypes.Type.WEBP) {
                throw new ImportFileException("'" + shortName(p.name()) + "' isn't a photo that can be read. Choose JPG, PNG or WEBP photos.");
            }
            RawDocument.PageImage one = photo(p.name(), sha, type, p.bytes(), List.of()).images().get(0);
            images.add(new RawDocument.PageImage(images.size() + 1, one.bytes(), one.contentType(), one.width(), one.height()));
        }
        return new RawDocument(name, sha, RawDocument.Format.JPEG, RawDocument.Kind.IMAGE, images.size(), List.of(), "",
                images, notes);
    }

    private static RawDocument photo(String name, String sha, FileTypes.Type type, byte[] bytes, List<String> notes) {
        int[] size = ImageHeader.size(bytes, type);
        RawDocument.Format format = switch (type) {
            case PNG -> RawDocument.Format.PNG;
            case WEBP -> RawDocument.Format.WEBP;
            default -> RawDocument.Format.JPEG;
        };
        String contentType = switch (type) {
            case PNG -> "image/png";
            case WEBP -> "image/webp";
            default -> "image/jpeg";
        };
        return new RawDocument(name, sha, format, RawDocument.Kind.IMAGE, 1, List.of(), "",
                List.of(new RawDocument.PageImage(1, bytes, contentType, size[0], size[1])), notes);
    }

    // ------------------------------------------------------------------ helpers

    /** The tables' text, each row's cells a tab apart, a blank line between tables, cut at MAX_DOC_TEXT. */
    private static String text(List<RawTable> tables) {
        StringBuilder out = new StringBuilder();
        for (RawTable t : tables) {
            for (List<String> row : t.cells()) {
                if (out.length() >= MAX_DOC_TEXT) return out.substring(0, MAX_DOC_TEXT);
                out.append(String.join("\t", row)).append('\n');
            }
            out.append('\n');
        }
        return out.toString().stripTrailing();
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String shortName(String s) {
        return s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }
}
