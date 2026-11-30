package com.server.service;

import com.server.dto.importer.ImportProblem;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.openxml4j.opc.PackagePart;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.poifs.filesystem.DirectoryNode;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.eventusermodel.XSSFSheetXMLHandler;
import org.apache.poi.xssf.model.SharedStrings;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.usermodel.XSSFComment;
import org.apache.poi.xssf.usermodel.XSSFRelation;
import org.apache.poi.xssf.usermodel.XSSFRichTextString;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The rows of an uploaded spreadsheet as text: an Excel file (.xlsx, or the older .xls a Busy or
 * Tally export may still produce) or a CSV. One bad cell reads as empty; it never stops the
 * file. Limits keep a hostile file from using up the server: a compressed .xlsx may expand at
 * most 100 times (POI's zip-bomb guard), each part of it to {@value #MAX_ENTRY_MB} MB and all of
 * them together to {@value #MAX_UNPACKED_MB} MB, of which at most {@value #MAX_WHOLE_MB} MB in parts
 * POI reads whole (see Types); it is read from a file on disk, so a part is only unpacked when it's
 * read, and at most {@value #MAX_SHEETS} sheets are looked at. Its sheet is read as a stream, so
 * only its rows are kept: at most {@value #MAX_ROWS} rows of {@value #MAX_COLUMNS} cells,
 * {@value #MAX_CELLS} cells and {@value #MAX_TEXT} characters in all, counted as they're kept (the
 * row and column numbers the file gives are never trusted as counts). An .xls or a CSV is held to
 * the same limits. An .xls can only be read whole, so it may be at most {@value #MAX_XLS_BYTES}
 * bytes, and a password-protected or wrapped one is refused (see {@link #xls}).
 */
public final class SpreadsheetRows {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(SpreadsheetRows.class);

    static final int MAX_ROWS = 50_000;
    static final int MAX_COLUMNS = 60;
    /** The most text kept of one cell; the rest of it is left out. */
    static final int MAX_CELL = 2_000;
    /** Cells kept from a sheet in all, empty ones between them included (50,000 rows of 20). */
    static final int MAX_CELLS = 1_000_000;
    /**
     * Characters kept from a sheet in all, each cell counted: a long shared string used by many
     * cells counts each time, as whatever reads the rows may copy it each time.
     */
    static final int MAX_TEXT = 10_000_000;
    /** Each part of an .xlsx unpacked (a sheet's XML, its shared strings), at most. */
    static final int MAX_ENTRY_MB = 16;
    /**
     * All the parts of an .xlsx unpacked together, read or not, at most; and, separately, all the
     * sheet XML read (a sheet the workbook lists many times is read each time).
     */
    static final int MAX_UNPACKED_MB = 100;
    /**
     * The parts POI reads whole into an object model, some 10 times their size in heap (the
     * workbook, styles, relationships), unpacked together, at most. An export's are a few KB.
     */
    static final int MAX_WHOLE_MB = 4;
    /** Sheets looked at, at most (a workbook can list one sheet any number of times). */
    static final int MAX_SHEETS = 100;
    /**
     * An .xls is loaded whole (POI has no streaming reader for it), and its object model takes far
     * more heap than the file: about 2 MB keeps one upload well within the server's memory.
     */
    static final int MAX_XLS_BYTES = 2 * 1024 * 1024;

    static {
        ZipSecureFile.setMinInflateRatio(0.01);
        ZipSecureFile.setMaxEntrySize(MAX_ENTRY_MB * 1024L * 1024);
    }

    /** What was read: the rows, and anything worth telling about the file itself. */
    record Sheet(List<List<String>> rows, List<ImportProblem> problems) {}

    // ------------------------------------------------------------------ universal import (every sheet)

    /** Sheets read whole by {@link #workbook}, at most; the rest are named in a note. */
    public static final int MAX_SHEETS_READ = 20;
    /** Merged ranges kept from one workbook, at most (a real export has a few dozen). */
    public static final int MAX_MERGED = 20_000;

    /**
     * One sheet as the universal import reads it: every row as {@link #excel} reads it (a row the
     * file skips is an empty row, a cell it skips is ""), dates as yyyy-MM-dd, percentages as
     * shown, and the sheet's merged ranges as {@code {firstRow, lastRow, firstCol, lastCol}} (0-based,
     * inclusive), not yet filled in.
     */
    public record Grid(String name, List<List<String>> rows, List<int[]> merged) {}

    /**
     * A workbook as the universal import reads it.
     *
     * @param sheets how many sheets the workbook lists
     * @param grids  the sheets with a row on them, in workbook order, at most {@link #MAX_SHEETS_READ}
     * @param notes  what the owner should know (sheets or rows left out); never cell text
     */
    public record Book(int sheets, List<Grid> grids, List<String> notes) {}

    /**
     * Thrown by {@link #workbook} for a file that can't be read at all (damaged, password-protected,
     * over a limit), with the reason in words for the owner.
     */
    public static final class Unreadable extends RuntimeException {
        Unreadable(String message) {
            super(message, null, false, false);
        }
    }

    /**
     * Every sheet of an Excel file (.xlsx streamed, .xls loaded whole), within the same limits as
     * {@link #excel}: MAX_CELLS cells and MAX_TEXT characters across all its sheets together, at
     * most MAX_SHEETS_READ sheets with rows. Merged ranges are listed for the caller to fill in.
     *
     * @throws Unreadable a file that can't be read at all
     */
    public static Book workbook(byte[] bytes) {
        boolean zip = bytes.length > 4 && bytes[0] == 'P' && bytes[1] == 'K' && bytes[2] == 3 && bytes[3] == 4;
        return zip ? xlsxBook(bytes) : xlsBook(bytes);
    }

    /** Cells and characters kept so far, shared by every sheet of one workbook. */
    private static final class Budget {
        long cells;
        long chars;

        boolean over() {
            return cells > MAX_CELLS || chars > MAX_TEXT;
        }
    }

    private static Book xlsxBook(byte[] bytes) {
        List<Grid> grids = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        Path file = null;
        int listed = 0;
        try {
            file = Files.createTempFile("munim-import-", ".xlsx");
            Files.write(file, bytes);
            checkParts(bytes, file.toFile());
            try (OPCPackage pkg = OPCPackage.open(file.toFile(), PackageAccess.READ)) {
                XSSFReader reader = new XSSFReader(pkg);
                Strings strings = Strings.read(pkg);
                StylesTable styles = reader.getStylesTable();
                XSSFReader.SheetIterator sheets = reader.getSheetIterator();
                long[] read = {0};
                Budget budget = new Budget();
                int[] mergedLeft = {MAX_MERGED};
                List<String> left = new ArrayList<>();
                while (sheets.hasNext()) {
                    if (listed >= MAX_SHEETS) {
                        notes.add("Only the first " + MAX_SHEETS + " sheets are looked at.");
                        break;
                    }
                    listed++;
                    try (InputStream sheet = new Counted(sheets.next(), read)) {
                        String name = sheets.getSheetName();
                        if (grids.size() >= MAX_SHEETS_READ || budget.over()) {
                            left.add(name);
                            continue;
                        }
                        List<List<String>> rows = new ArrayList<>();
                        List<ImportProblem> problems = new ArrayList<>();
                        List<int[]> merged = new ArrayList<>();
                        Rows out = new Rows(rows, problems, budget);
                        readSheet(sheet, strings, styles, out, new Formatter(true), merged, mergedLeft);
                        for (ImportProblem p : problems) notes.add(sheetNote(name, p.message()));
                        if (out.any && !rows.isEmpty()) grids.add(new Grid(name, rows, merged));
                    }
                }
                if (!left.isEmpty()) notes.add(leftOut(left));
            }
        } catch (Unreadable e) {
            throw e;
        } catch (Exception e) {
            Refused refused = refusedIn(e);
            if (refused != null) throw new Unreadable(refused.getMessage());
            if (e instanceof org.apache.poi.openxml4j.exceptions.OLE2NotOfficeXmlFileException
                    || e instanceof EncryptedDocumentException) throw new Unreadable(PASSWORD);
            String message = String.valueOf(e.getMessage());
            // POI's own guard against a part unpacking to far more than it is packed: its words name its settings.
            if (message.contains("Zip bomb")) throw new Unreadable(TOO_LARGE);
            String reason = message.contains("max size") ? "a part of it is over " + MAX_ENTRY_MB + " MB unpacked" : reason(e);
            throw new Unreadable("The Excel file couldn't be opened (" + reason
                    + "). Save it again from Excel as .xlsx, or export it as CSV.");
        } finally {
            if (file != null) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ignored) {
                    // the temp folder is cleared anyway
                }
            }
        }
        return new Book(listed, grids, notes);
    }

    private static Book xlsBook(byte[] bytes) {
        if (bytes.length > MAX_XLS_BYTES) {
            throw new Unreadable("This .xls file is too large to read (over " + (MAX_XLS_BYTES / (1024 * 1024))
                    + " MB). Save it from Excel as .xlsx, or export it as CSV, and upload that.");
        }
        List<Grid> grids = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        int count;
        try (POIFSFileSystem fs = new POIFSFileSystem(new ByteArrayInputStream(bytes))) {
            boolean book = false;
            for (String entry : fs.getRoot().getEntryNames()) {
                String name = entry.toLowerCase(Locale.ROOT);
                book |= name.equals("workbook") || name.equals("book") || name.equals("encryptedpackage")
                        || name.equals("encryptioninfo") || name.equals("package");
            }
            if (!book) {
                throw new Unreadable("This file isn't an Excel workbook (it may be a Word or other Office file)."
                        + " Save the list as Excel (.xlsx) or CSV, and upload that.");
            }
            try (Workbook wb = oldWorkbook(fs.getRoot())) {
                DataFormatter formatter = new DataFormatter(java.util.Locale.ENGLISH);
                count = wb.getNumberOfSheets();
                Budget budget = new Budget();
                int mergedLeft = MAX_MERGED;
                List<String> left = new ArrayList<>();
                Map<String, String> cut = new IdentityHashMap<>();
                for (int s = 0; s < Math.min(count, MAX_SHEETS); s++) {
                    org.apache.poi.ss.usermodel.Sheet sheet = wb.getSheetAt(s);
                    String name = wb.getSheetName(s);
                    if (sheet.getPhysicalNumberOfRows() == 0) continue;
                    if (grids.size() >= MAX_SHEETS_READ || budget.over()) {
                        left.add(name);
                        continue;
                    }
                    List<List<String>> rows = new ArrayList<>();
                    int last = Math.min(sheet.getLastRowNum(), MAX_ROWS - 1);
                    if (sheet.getLastRowNum() >= MAX_ROWS) notes.add(sheetNote(name, "Only the first " + MAX_ROWS + " rows are read."));
                    for (int r = 0; r <= last; r++) {
                        Row row = sheet.getRow(r);
                        List<String> cells = new ArrayList<>();
                        if (row != null) {
                            int lastCell = Math.min(Math.max(row.getLastCellNum(), 0), MAX_COLUMNS);
                            for (int c = 0; c < lastCell; c++) {
                                String text = cellText(row.getCell(c), formatter, cut, true);
                                budget.chars += text.length();
                                cells.add(text);
                            }
                        }
                        budget.cells += cells.size();
                        if (budget.over()) {
                            notes.add(sheetNote(name, tooMuch(rows.size()).message()));
                            break;
                        }
                        rows.add(cells);
                    }
                    List<int[]> merged = new ArrayList<>();
                    int regions = sheet.getNumMergedRegions();
                    for (int i = 0; i < regions && mergedLeft > 0; i++, mergedLeft--) {
                        org.apache.poi.ss.util.CellRangeAddress a = sheet.getMergedRegion(i);
                        if (a != null) merged.add(new int[]{a.getFirstRow(), a.getLastRow(), a.getFirstColumn(), a.getLastColumn()});
                    }
                    grids.add(new Grid(name, rows, merged));
                }
                if (count > MAX_SHEETS) notes.add("Only the first " + MAX_SHEETS + " sheets are looked at.");
                if (!left.isEmpty()) notes.add(leftOut(left));
            }
        } catch (Unreadable e) {
            throw e;
        } catch (Exception e) {
            Refused refused = refusedIn(e);
            throw new Unreadable(refused != null ? refused.getMessage()
                    : e instanceof EncryptedDocumentException ? PASSWORD
                    : "The Excel file couldn't be opened (" + reason(e) + "). Save it again from Excel as .xlsx, or export it as CSV.");
        }
        return new Book(count, grids, notes);
    }

    private static String sheetNote(String sheet, String message) {
        return "Sheet '" + shortName(sheet) + "': " + message;
    }

    private static String leftOut(List<String> sheets) {
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < Math.min(sheets.size(), 5); i++) names.append(i == 0 ? "'" : ", '").append(shortName(sheets.get(i))).append("'");
        if (sheets.size() > 5) names.append(" and ").append(sheets.size() - 5).append(" more");
        return "Only the first " + MAX_SHEETS_READ + " sheets with rows are read; left out: " + names + ".";
    }

    private static String shortName(String sheet) {
        String s = sheet == null ? "" : sheet;
        return s.length() > 40 ? s.substring(0, 40) + "…" : s;
    }

    /** A date as yyyy-MM-dd (with HH:mm when it has a time); a time of day alone as {@code shown}. */
    private static String isoDate(java.time.LocalDateTime when, double value, String shown) {
        if (when == null || value < 1) return shown;
        String date = when.toLocalDate().toString();
        return when.toLocalTime().equals(java.time.LocalTime.MIDNIGHT) ? date
                : date + " " + when.toLocalTime().withSecond(0).withNano(0);
    }

    /** Whether a number format shows a percentage (a % outside quotes). */
    private static boolean percent(String format) {
        if (format == null) return false;
        boolean quoted = false;
        for (int i = 0; i < format.length(); i++) {
            char c = format.charAt(i);
            if (c == '"') quoted = !quoted;
            else if (c == '\\') i++;
            else if (c == '%' && !quoted) return true;
        }
        return false;
    }

    private SpreadsheetRows() {
    }

    /** Whether the bytes are an Excel file (.xlsx is a zip; .xls is an OLE2 document). */
    static boolean isExcel(byte[] b) {
        boolean zip = b.length > 4 && b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4;
        boolean ole2 = b.length > 8 && (b[0] & 0xFF) == 0xD0 && (b[1] & 0xFF) == 0xCF && (b[2] & 0xFF) == 0x11 && (b[3] & 0xFF) == 0xE0;
        return zip || ole2;
    }

    /** The first sheet with anything on it. */
    static Sheet excel(byte[] bytes) {
        boolean zip = bytes.length > 4 && bytes[0] == 'P' && bytes[1] == 'K' && bytes[2] == 3 && bytes[3] == 4;
        return zip ? xlsx(bytes) : xls(bytes);
    }

    private static final String PASSWORD = "This Excel file is password-protected. Open it in Excel, remove the"
            + " password, save it, and upload it again.";

    /**
     * An .xls (an OLE2 document), loaded whole: POI has no streaming reader for it. The document
     * is opened here, never by WorkbookFactory, so only an old Excel workbook in it is read. A
     * password-protected one (an encrypted .xlsx in OLE2) is refused before POI tries its default
     * password, which costs as many hashing rounds as the file asks for (minutes of a core); an
     * .xlsx wrapped in OLE2, which WorkbookFactory would load whole past every limit of
     * {@link #xlsx}, is refused too. The rows kept count against the same MAX_CELLS and MAX_TEXT as
     * an .xlsx's, and a text many cells share is cut to MAX_CELL once, the same copy for each.
     */
    private static Sheet xls(byte[] bytes) {
        List<ImportProblem> problems = new ArrayList<>();
        List<List<String>> rows = new ArrayList<>();
        if (bytes.length > MAX_XLS_BYTES) {
            problems.add(new ImportProblem("File", "This .xls file is too large to read (over "
                    + (MAX_XLS_BYTES / (1024 * 1024)) + " MB). Save it from Excel as .xlsx, or export it as CSV, and upload that.", true));
            return new Sheet(rows, problems);
        }
        try (POIFSFileSystem fs = new POIFSFileSystem(new ByteArrayInputStream(bytes));
             Workbook book = oldWorkbook(fs.getRoot())) {
            DataFormatter formatter = new DataFormatter(java.util.Locale.ENGLISH);
            int used = -1;
            int sheetsWithData = 0;
            for (int s = 0; s < book.getNumberOfSheets(); s++) {
                org.apache.poi.ss.usermodel.Sheet sheet = book.getSheetAt(s);
                if (sheet.getPhysicalNumberOfRows() == 0) continue;
                sheetsWithData++;
                if (used < 0) used = s;
            }
            if (used < 0) {
                problems.add(new ImportProblem("File", "The workbook has no rows.", true));
                return new Sheet(rows, problems);
            }
            if (sheetsWithData > 1) {
                problems.add(new ImportProblem("File", "Only the first sheet ('" + book.getSheetName(used)
                        + "') is read. Upload each list as its own file.", false));
            }
            org.apache.poi.ss.usermodel.Sheet sheet = book.getSheetAt(used);
            int last = Math.min(sheet.getLastRowNum(), MAX_ROWS - 1);
            if (sheet.getLastRowNum() >= MAX_ROWS) {
                problems.add(new ImportProblem("File", "Only the first " + MAX_ROWS + " rows are read.", false));
            }
            // A shared string comes back as the same text for every cell that uses it: cut once.
            Map<String, String> cut = new IdentityHashMap<>();
            long kept = 0;
            long chars = 0;
            for (int r = 0; r <= last; r++) {
                Row row = sheet.getRow(r);
                List<String> cells = new ArrayList<>();
                if (row != null) {
                    int lastCell = Math.min(Math.max(row.getLastCellNum(), 0), MAX_COLUMNS);
                    for (int c = 0; c < lastCell; c++) {
                        String text = cellText(row.getCell(c), formatter, cut);
                        chars += text.length();
                        cells.add(text);
                    }
                }
                kept += cells.size();
                if (kept > MAX_CELLS || chars > MAX_TEXT) {
                    problems.add(tooMuch(rows.size()));
                    break;
                }
                rows.add(cells);
            }
        } catch (Exception e) {
            rows.clear();
            problems.clear();
            Refused refused = refusedIn(e);
            problems.add(new ImportProblem("File", refused != null ? refused.getMessage()
                    : e instanceof EncryptedDocumentException ? PASSWORD
                    : "The Excel file couldn't be opened (" + reason(e) + "). Save it again from Excel as .xlsx, or export it as CSV.", true));
        }
        return new Sheet(rows, problems);
    }

    /**
     * The old Excel workbook in an OLE2 document. Refused (in any case of the names, as Office
     * writes them) when the document holds an encrypted package or a whole .xlsx package.
     */
    private static Workbook oldWorkbook(DirectoryNode root) throws IOException {
        for (String entry : root.getEntryNames()) {
            String name = entry.toLowerCase(Locale.ROOT);
            if (name.equals("encryptioninfo") || name.equals("encryptedpackage")) throw new Refused(PASSWORD);
            if (name.equals("package")) {
                throw new Refused("This Excel file is saved inside another document. Open it in Excel, save it as"
                        + " .xlsx, and upload that.");
            }
        }
        return new HSSFWorkbook(root, false);
    }

    /** The note when a sheet holds more than MAX_CELLS cells or MAX_TEXT characters: the rows before are read. */
    private static ImportProblem tooMuch(int rowsRead) {
        return new ImportProblem("File", "Only the first " + rowsRead + " rows are read: the sheet holds more than one"
                + " import can take (" + MAX_CELLS + " cells, or " + MAX_TEXT / 1_000_000 + " million characters).", false);
    }

    /** Stops reading a sheet: enough rows are read, or (looking) it has one. */
    private static final class Enough extends RuntimeException {
        Enough() {
            super(null, null, false, false);
        }
    }

    /** The file is refused, for the reason given (in words for the person importing it). */
    private static final class Refused extends RuntimeException {
        Refused(String message) {
            super(message, null, false, false);
        }
    }

    /**
     * An .xlsx, read as a stream (XSSFReader): only the rows kept are held, never the workbook's
     * object model, which takes some 160 times the upload in heap. The first sheet with a row is
     * read, up to MAX_ROWS rows; any later sheet is read only as far as its first row, to say it
     * is left out.
     * <p>
     * It is opened from a file, read-only: POI then unpacks a part only when it's read. Opened
     * from a stream, POI unpacks every part into memory first and keeps them all until it's
     * closed (a 10 MB upload of parts nothing reads could hold 1 GB). Before that, every part
     * is unpacked once and counted (see {@link #checkParts}), and the sheet XML read is counted
     * as it's read.
     */
    private static Sheet xlsx(byte[] bytes) {
        List<ImportProblem> problems = new ArrayList<>();
        List<List<String>> rows = new ArrayList<>();
        Path file = null;
        try {
            file = Files.createTempFile("munim-import-", ".xlsx");
            Files.write(file, bytes);
            checkParts(bytes, file.toFile());
            try (OPCPackage pkg = OPCPackage.open(file.toFile(), PackageAccess.READ)) {
                XSSFReader reader = new XSSFReader(pkg);
                Strings strings = Strings.read(pkg);
                StylesTable styles = reader.getStylesTable();
                XSSFReader.SheetIterator sheets = reader.getSheetIterator();
                long[] read = {0};
                int looked = 0;
                String used = null;
                while (sheets.hasNext() && looked++ < MAX_SHEETS) {
                    try (InputStream sheet = new Counted(sheets.next(), read)) {
                        if (used == null) {
                            if (readSheet(sheet, strings, styles, new Rows(rows, problems))) used = sheets.getSheetName();
                        } else if (readSheet(sheet, strings, styles, new Rows(new ArrayList<>(), null))) {
                            problems.add(new ImportProblem("File", "Only the first sheet ('" + used
                                    + "') is read. Upload each list as its own file.", false));
                            break;
                        }
                    }
                }
                if (used == null) problems.add(new ImportProblem("File", "The workbook has no rows.", true));
            }
        } catch (Exception e) {
            rows.clear();
            problems.clear();
            Refused refused = refusedIn(e);
            if (refused != null) {
                problems.add(new ImportProblem("File", refused.getMessage(), true));
            } else {
                String reason = String.valueOf(e.getMessage()).contains("max size") ? "a part of it is over " + MAX_ENTRY_MB
                        + " MB unpacked" : reason(e);
                problems.add(new ImportProblem("File", "The Excel file couldn't be opened (" + reason
                        + "). Save it again from Excel as .xlsx, or export it as CSV.", true));
            }
        } finally {
            if (file != null) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ignored) {
                    // the temp folder is cleared anyway
                }
            }
        }
        return new Sheet(rows, problems);
    }

    /** The Refused behind an exception (a SAX parser may wrap it), or null. */
    private static Refused refusedIn(Throwable e) {
        Throwable t = e;
        for (int depth = 0; t != null && depth < 10; depth++) {
            if (t instanceof Refused refused) return refused;
            t = t instanceof SAXException sax && sax.getException() != null ? sax.getException() : t.getCause();
        }
        return null;
    }

    private static final String TOO_LARGE = "The Excel file is too large once unpacked (over " + MAX_UNPACKED_MB
            + " MB). Save just the list in its own file, or export it as CSV.";

    /**
     * Refuses an .xlsx whose parts unpack past MAX_UNPACKED_MB together, whether it was uploaded
     * or taken out of an uploaded .zip (whose own cap counts it packed), or whose parts POI reads
     * whole unpack past MAX_WHOLE_MB. Every part is unpacked once, streamed and counted, nothing
     * kept, through POI's own zip-bomb guards; a part no one reads counts too. First, the parts the
     * zip lists are counted by the mark each listing starts with (PK 1 2): opening the zip reads
     * every listing into memory, so more than POI's
     * {@link ZipSecureFile#getMaxFileCount() part limit} is refused before that.
     */
    private static void checkParts(byte[] bytes, File file) throws Exception {
        long parts = 0;
        for (int i = 0; i + 3 < bytes.length; i++) {
            if (bytes[i] == 'P' && bytes[i + 1] == 'K' && bytes[i + 2] == 1 && bytes[i + 3] == 2
                    && ++parts > ZipSecureFile.getMaxFileCount()) {
                throw new Refused("The Excel file has more than " + ZipSecureFile.getMaxFileCount()
                        + " parts in it. Save it again from Excel as .xlsx, or export it as CSV.");
            }
        }
        long total = 0;
        long whole = 0;
        byte[] buf = new byte[64 * 1024];
        try (ZipSecureFile zip = new ZipSecureFile(file)) {
            Types types = Types.read(zip);
            Enumeration<ZipArchiveEntry> entries = zip.getEntries();
            while (entries.hasMoreElements()) {
                ZipArchiveEntry entry = entries.nextElement();
                long size = 0;
                try (InputStream in = zip.getInputStream(entry)) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        size += n;
                        if (total + size > MAX_UNPACKED_MB * 1024L * 1024) throw new Refused(TOO_LARGE);
                    }
                }
                total += size;
                if (types.readWhole(entry.getName()) && (whole += size) > MAX_WHOLE_MB * 1024L * 1024) {
                    throw new Refused("The Excel file has too much besides its rows (formatting and the like, over "
                            + MAX_WHOLE_MB + " MB). Copy the list into a new workbook and save that, or export it as CSV.");
                }
            }
        }
    }

    /**
     * An .xlsx's content types ([Content_Types].xml), to tell which parts POI reads whole into an
     * object model, which takes some 10 times the part in heap: [Content_Types].xml and every
     * relationship part as it opens the package, the document properties, and the workbook,
     * styles and theme for XSSFReader. Every part is taken as read whole except the sheets and
     * shared strings (streamed, and limited as they're read) and parts whose type isn't XML
     * (pictures, printer settings: never parsed). A part's type is worked out as POI does: the
     * Override for its name, else the Default for its extension, in any case. Both are read as POI
     * reads them (ContentTypeManager): every Default and Override element inside the root element,
     * at any depth, never the root itself, the last one for a name or extension counting. A part
     * whose name isn't plain (letters, digits, . _ - /) counts as read whole: POI may encode its
     * name, and match it to another Override.
     */
    private static final class Types extends DefaultHandler {
        private static final String NAME = "[Content_Types].xml";
        private static final String NS = "http://schemas.openxmlformats.org/package/2006/content-types";
        private static final Pattern PLAIN = Pattern.compile("[A-Za-z0-9._/-]+");
        private static final Set<String> STREAMED = Set.of(
                XSSFRelation.WORKSHEET.getContentType(), XSSFRelation.SHARED_STRINGS.getContentType());

        private final Map<String, String> defaults = new HashMap<>();
        private final Map<String, String> overrides = new HashMap<>();
        private int depth;

        /** Read from the zip (none: every part counts as read whole); refused past MAX_WHOLE_MB. */
        static Types read(ZipSecureFile zip) throws Exception {
            Types types = new Types();
            ZipArchiveEntry entry = zip.getEntry(NAME);
            for (Enumeration<ZipArchiveEntry> e = zip.getEntries(); entry == null && e.hasMoreElements(); ) {
                ZipArchiveEntry next = e.nextElement();
                if (next.getName().equalsIgnoreCase(NAME)) entry = next;
            }
            if (entry == null) return types;
            ByteArrayOutputStream xml = new ByteArrayOutputStream();
            try (InputStream in = zip.getInputStream(entry)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    xml.write(buf, 0, n);
                    if (xml.size() > MAX_WHOLE_MB * 1024L * 1024) throw new Refused("The Excel file's list of parts is too"
                            + " large (over " + MAX_WHOLE_MB + " MB). Save it again from Excel as .xlsx, or export it as CSV.");
                }
            }
            XMLReader parser = XMLHelper.newXMLReader();
            parser.setContentHandler(types);
            parser.parse(new InputSource(new ByteArrayInputStream(xml.toByteArray())));
            return types;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            if (depth++ == 0 || !NS.equals(uri)) return; // the root element is never one of them
            String type = attributes.getValue("ContentType");
            if ("Default".equals(localName)) {
                String extension = attributes.getValue("Extension");
                defaults.put((extension == null ? "" : extension).toLowerCase(Locale.ROOT), type == null ? "" : type);
            } else if ("Override".equals(localName)) {
                String part = attributes.getValue("PartName");
                if (part != null && part.startsWith("/")) overrides.put(part.substring(1).toLowerCase(Locale.ROOT), type == null ? "" : type);
            }
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            depth--;
        }

        /** Whether POI may read the part named so whole, into an object model. */
        boolean readWhole(String name) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.equals(NAME.toLowerCase(Locale.ROOT)) || lower.endsWith(".rels")) return true;
            if (lower.endsWith("/")) return false; // a folder
            if (!PLAIN.matcher(name).matches()) return true;
            String type = overrides.get(lower);
            if (type == null) type = defaults.get(lower.contains(".") ? lower.substring(lower.lastIndexOf('.') + 1) : "");
            if (type == null) return true;
            return !STREAMED.contains(type) && type.toLowerCase(Locale.ROOT).endsWith("xml");
        }
    }

    /** A sheet's XML as it's read, counted towards MAX_UNPACKED_MB with every other sheet read from the file. */
    private static final class Counted extends FilterInputStream {
        private final long[] total;

        Counted(InputStream in, long[] total) {
            super(in);
            this.total = total;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) add(1);
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) add(n);
            return n;
        }

        private void add(int n) {
            total[0] += n;
            if (total[0] > MAX_UNPACKED_MB * 1024L * 1024) throw new Refused(TOO_LARGE);
        }
    }

    /**
     * The workbook's shared strings (the text cells point to by number), each cut to MAX_CELL
     * once as it's read, so every cell that uses one gets that same text: POI's own table makes a
     * new copy for each use. A table of more than MAX_CELLS strings or MAX_TEXT characters can't
     * be read within the limits, so the file is refused. Phonetic runs are left out, as before.
     */
    private static final class Strings extends DefaultHandler implements SharedStrings {
        /** Raw text kept of one string: Excel writes some characters as "_x000D_" (7 for 1). */
        private static final int RAW_MAX = MAX_CELL * 7;
        private static final Text EMPTY = new Text("");

        private final List<Text> items = new ArrayList<>();
        private final StringBuilder text = new StringBuilder();
        private boolean inText;
        private boolean inPhonetic;
        private long chars;

        static Strings read(OPCPackage pkg) throws Exception {
            Strings strings = new Strings();
            List<PackagePart> parts = pkg.getPartsByContentType(XSSFRelation.SHARED_STRINGS.getContentType());
            if (parts.isEmpty()) return strings; // some workbooks have none
            try (InputStream in = parts.get(0).getInputStream()) {
                XMLReader parser = XMLHelper.newXMLReader();
                parser.setContentHandler(strings);
                parser.parse(new InputSource(in));
            }
            return strings;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            if (uri != null && !uri.equals(XSSFRelation.NS_SPREADSHEETML)) return;
            switch (localName) {
                case "si" -> text.setLength(0);
                case "t" -> inText = true;
                case "rPh" -> inPhonetic = true;
                default -> { /* formatting runs: only their text is read */ }
            }
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            if (uri != null && !uri.equals(XSSFRelation.NS_SPREADSHEETML)) return;
            switch (localName) {
                case "si" -> add();
                case "t" -> inText = false;
                case "rPh" -> inPhonetic = false;
                default -> { /* nothing to do */ }
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            int room = RAW_MAX - text.length();
            if (inText && !inPhonetic && room > 0) text.append(ch, start, Math.min(length, room));
        }

        private void add() {
            if (items.size() >= MAX_CELLS || chars > MAX_TEXT) {
                throw new Refused("The Excel file holds more text than one import can take (over " + MAX_CELLS
                        + " different texts or " + MAX_TEXT / 1_000_000 + " million characters). Upload a smaller list.");
            }
            String s = text.toString();
            if (s.contains("_x")) s = new XSSFRichTextString(s).getString(); // "_x000D_" read as POI reads it
            if (s.length() > MAX_CELL) s = s.substring(0, MAX_CELL);
            chars += s.length();
            items.add(s.isEmpty() ? EMPTY : new Text(s));
        }

        /** The string a cell points to; an unknown number reads as empty, like any bad cell. */
        @Override
        public RichTextString getItemAt(int idx) {
            return idx >= 0 && idx < items.size() ? items.get(idx) : EMPTY;
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public int getUniqueCount() {
            return items.size();
        }
    }

    /** A shared string as the sheet reader takes it: only its text is ever read. */
    private record Text(String text) implements RichTextString {
        @Override
        public String getString() {
            return text;
        }

        @Override
        public String toString() {
            return text;
        }

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public int numFormattingRuns() {
            return 0;
        }

        @Override
        public int getIndexOfFormattingRun(int index) {
            return -1;
        }

        @Override
        public void applyFont(int startIndex, int endIndex, short fontIndex) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void applyFont(int startIndex, int endIndex, Font font) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void applyFont(Font font) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void clearFormatting() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void applyFont(short fontIndex) {
            throw new UnsupportedOperationException();
        }
    }

    /** Reads one sheet's rows into {@code out}; whether it had any. */
    private static boolean readSheet(InputStream sheet, SharedStrings strings, StylesTable styles, Rows out)
            throws Exception {
        return readSheet(sheet, strings, styles, out, new Formatter(false), null, null);
    }

    /**
     * As above, with {@code formatter}; with {@code merged}, the sheet's merged ranges (its
     * {@code <mergeCell ref="A1:D1"/>} list, after its rows) are added to it, as long as
     * {@code mergedLeft[0]} (shared by the workbook's sheets) allows.
     */
    private static boolean readSheet(InputStream sheet, SharedStrings strings, StylesTable styles, Rows out,
                                     DataFormatter formatter, List<int[]> merged, int[] mergedLeft) throws Exception {
        XMLReader parser = XMLHelper.newXMLReader();
        parser.setContentHandler(new XSSFSheetXMLHandler(styles, strings, out, formatter, false) {
            @Override
            public void startElement(String uri, String localName, String qName, Attributes attributes) throws SAXException {
                if (merged != null && "mergeCell".equals(localName) && mergedLeft[0] > 0) {
                    String ref = attributes.getValue("ref");
                    try {
                        if (ref != null && ref.indexOf(':') > 0) {
                            org.apache.poi.ss.util.CellRangeAddress a = org.apache.poi.ss.util.CellRangeAddress.valueOf(ref);
                            if (a.getFirstRow() >= 0 && a.getFirstColumn() >= 0 && a.getLastRow() >= a.getFirstRow()
                                    && a.getLastColumn() >= a.getFirstColumn()) {
                                merged.add(new int[]{a.getFirstRow(), a.getLastRow(), a.getFirstColumn(), a.getLastColumn()});
                                mergedLeft[0]--;
                            }
                        }
                    } catch (RuntimeException ignored) {
                        // a range that can't be read is left out
                    }
                }
                super.startElement(uri, localName, qName, attributes);
            }
        });
        try {
            parser.parse(new InputSource(sheet));
        } catch (Enough enough) {
            // stopped early on purpose
        } catch (SAXException e) {
            if (!(e.getException() instanceof Enough)) throw e;
        }
        return out.any;
    }

    /**
     * Collects a sheet's rows as cellText would read them: a row the file skips is an empty row,
     * a cell it skips is "". With no problems list it only looks for a first row.
     * <p>
     * The row and column numbers come from the file, which may repeat them or go back, so they're
     * never taken as counts: a row numbered at or before the last one read is left out, as is a
     * cell at or before the last one in its row, and the rows, cells and characters actually kept
     * are counted against MAX_ROWS, MAX_COLUMNS, MAX_CELLS and MAX_TEXT.
     */
    private static final class Rows implements XSSFSheetXMLHandler.SheetContentsHandler {
        private final List<List<String>> rows;
        private final List<ImportProblem> problems;
        private final Budget budget;
        private List<String> row;
        private int lastRow = -1;
        private boolean outOfOrder;
        boolean any;

        Rows(List<List<String>> rows, List<ImportProblem> problems) {
            this(rows, problems, new Budget());
        }

        /** As above, counting against {@code budget}, which other sheets of the workbook share. */
        Rows(List<List<String>> rows, List<ImportProblem> problems, Budget budget) {
            this.rows = rows;
            this.problems = problems;
            this.budget = budget;
        }

        @Override
        public void startRow(int rowNum) {
            any = true;
            if (problems == null) throw new Enough();
            row = null;
            if (rowNum <= lastRow) {
                if (!outOfOrder) {
                    problems.add(new ImportProblem("File", "Some rows repeat a row number already read, or go back to"
                            + " an earlier one; only the first row of each number is read.", false));
                }
                outOfOrder = true;
                return;
            }
            if (rowNum >= MAX_ROWS) {
                problems.add(new ImportProblem("File", "Only the first " + MAX_ROWS + " rows are read.", false));
                throw new Enough();
            }
            while (rows.size() < rowNum) rows.add(new ArrayList<>());
            lastRow = rowNum;
            row = new ArrayList<>();
        }

        @Override
        public void endRow(int rowNum) {
            if (row != null) rows.add(row);
            row = null;
        }

        @Override
        public void cell(String ref, String value, XSSFComment comment) {
            if (row == null) return;
            int col = ref != null ? new CellReference(ref).getCol() : row.size();
            if (col < row.size() || col >= MAX_COLUMNS) return; // a repeated or earlier cell, or past the last column read
            // A shared string comes already cut (Strings), the same text for every cell that uses it.
            String text = value == null ? "" : value.length() > MAX_CELL ? value.substring(0, MAX_CELL) : value;
            budget.cells += col + 1 - row.size();
            budget.chars += text.length();
            if (budget.over()) {
                problems.add(tooMuch(rows.size()));
                row = null;
                throw new Enough();
            }
            while (row.size() < col) row.add("");
            row.add(text);
        }
    }

    /**
     * How the stream reader writes a number, as cellText does: every digit, plus "Dr"/"Cr" when
     * the cell's format shows it; a date as shown.
     */
    private static final class Formatter extends DataFormatter {
        /** The universal import's way: a date as yyyy-MM-dd, a percentage as shown. */
        private final boolean universal;

        Formatter(boolean universal) {
            super(java.util.Locale.ENGLISH);
            this.universal = universal;
        }

        @Override
        public String formatRawCellContents(double value, int formatIndex, String formatString, boolean use1904Windowing) {
            String shown = super.formatRawCellContents(value, formatIndex, formatString, use1904Windowing);
            if (DateUtil.isADateFormat(formatIndex, formatString) && DateUtil.isValidExcelDate(value)) {
                return universal ? isoDate(DateUtil.getLocalDateTime(value, use1904Windowing), value, shown) : shown;
            }
            if (universal && percent(formatString)) return shown;
            return numberText(value, shown);
        }
    }

    /** A number with every digit, and "Dr" or "Cr" when what the cell shows ends with it. */
    private static String numberText(double value, String shown) {
        String plain = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
        String lower = shown.toLowerCase(java.util.Locale.ROOT);
        return lower.matches(".*\\bdr\\.?\\s*$") ? plain + " Dr" : lower.matches(".*\\bcr\\.?\\s*$") ? plain + " Cr" : plain;
    }

    /**
     * A cell's value as text. Numbers keep every digit, plus "Dr"/"Cr" when the cell's format
     * shows it. A text over MAX_CELL is cut once, kept in {@code cut} for every cell that has it.
     */
    private static String cellText(Cell cell, DataFormatter formatter, Map<String, String> cut) {
        return cellText(cell, formatter, cut, false);
    }

    /** As above; {@code universal}: a date as yyyy-MM-dd and a percentage as shown (see {@link #workbook}). */
    private static String cellText(Cell cell, DataFormatter formatter, Map<String, String> cut, boolean universal) {
        if (cell == null) return "";
        try {
            CellType type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
            String text = switch (type) {
                case STRING -> cell.getStringCellValue();
                case NUMERIC -> {
                    if (universal) {
                        // Shown from the value and its format: a formula cell's formatCellValue is its formula.
                        double value = cell.getNumericCellValue();
                        CellStyle style = cell.getCellStyle();
                        String shown = style == null ? "" : formatter.formatRawCellContents(value, style.getDataFormat(), style.getDataFormatString());
                        if (DateUtil.isCellDateFormatted(cell)) yield isoDate(cell.getLocalDateTimeCellValue(), value, shown);
                        if (style != null && percent(style.getDataFormatString())) yield shown;
                    }
                    if (DateUtil.isCellDateFormatted(cell)) yield formatter.formatCellValue(cell);
                    yield numberText(cell.getNumericCellValue(), cell.getCellType() == CellType.FORMULA ? "" : formatter.formatCellValue(cell));
                }
                case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
                default -> "";
            };
            return text.length() > MAX_CELL ? cut.computeIfAbsent(text, t -> t.substring(0, MAX_CELL)) : text;
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * A CSV: UTF-8 or UTF-16 (by its byte-order mark), else Windows-1252; comma, semicolon or tab
     * separated. Within the same limits as an .xlsx: MAX_ROWS rows of MAX_COLUMNS cells of MAX_CELL
     * characters, and MAX_CELLS cells (empty ones included) and MAX_TEXT characters in all.
     */
    static Sheet csv(byte[] bytes) {
        List<ImportProblem> problems = new ArrayList<>();
        String text = csvText(bytes);
        char sep = separator(text);
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        long cells = 0;
        long chars = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cell.append('"'); i++; }
                    else quoted = false;
                } else if (cell.length() < MAX_CELL) {
                    cell.append(ch);
                }
            } else if (ch == '"' && cell.isEmpty()) {
                quoted = true;
            } else if (ch == sep) {
                if (row.size() < MAX_COLUMNS) row.add(cell.isEmpty() ? "" : cell.toString());
                cell.setLength(0);
            } else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                if (row.size() < MAX_COLUMNS) row.add(cell.isEmpty() ? "" : cell.toString());
                cell.setLength(0);
                cells += row.size();
                for (String c : row) chars += c.length();
                if (cells > MAX_CELLS || chars > MAX_TEXT) {
                    problems.add(tooMuch(rows.size()));
                    return new Sheet(rows, problems);
                }
                rows.add(row);
                row = new ArrayList<>();
                if (rows.size() >= MAX_ROWS) {
                    problems.add(new ImportProblem("File", "Only the first " + MAX_ROWS + " rows are read.", false));
                    return new Sheet(rows, problems);
                }
            } else if (cell.length() < MAX_CELL) {
                cell.append(ch);
            }
        }
        if (!cell.isEmpty() || !row.isEmpty()) {
            if (row.size() < MAX_COLUMNS) row.add(cell.toString());
            rows.add(row);
        }
        return new Sheet(rows, problems);
    }

    private static String csvText(byte[] b) {
        if (b.length >= 2 && ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE || (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF)) {
            return TallyXmlReader.decode(b);
        }
        int offset = b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b, offset, b.length - offset)).toString();
        } catch (CharacterCodingException e) {
            // Not UTF-8: Excel on Windows saves CSV in the Windows code page.
            return new String(b, offset, b.length - offset, Charset.forName("windows-1252"));
        }
    }

    /** The separator used most outside quotes in the first lines. */
    private static char separator(String text) {
        int comma = 0, semi = 0, tab = 0;
        boolean quoted = false;
        int lines = 0;
        for (int i = 0; i < text.length() && lines < 30; i++) {
            char ch = text.charAt(i);
            if (ch == '"') quoted = !quoted;
            else if (!quoted) {
                if (ch == ',') comma++;
                else if (ch == ';') semi++;
                else if (ch == '\t') tab++;
                else if (ch == '\n') lines++;
            }
        }
        if (tab > comma && tab > semi) return '\t';
        if (semi > comma) return ';';
        return ',';
    }

    /**
     * Why the file couldn't be opened, as the page says it: plain words only. The library's own words
     * (its classes, settings, the file's insides) go to the log (owner, 4 Nov 2026).
     */
    private static String reason(Throwable e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        m = m.replaceAll("\\s+", " ");
        LOG.warn("[Import] A spreadsheet couldn't be opened: {}", m.length() > 300 ? m.substring(0, 300) + "…" : m);
        return "it may be damaged, or saved in a form Munim can't read";
    }
}
