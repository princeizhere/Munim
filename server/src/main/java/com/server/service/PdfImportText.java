package com.server.service;

import com.server.exception.BadRequestException;
import com.server.importing.ImportFileException;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.filter.DecodeOptions;
import org.apache.pdfbox.filter.DecodeResult;
import org.apache.pdfbox.filter.Filter;
import org.apache.pdfbox.filter.FilterFactory;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.rendering.PageDrawer;
import org.apache.pdfbox.rendering.PageDrawerParameters;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The text of an imported PDF (a Tally list or invoice), read with limits, and the end-of-line
 * reading the import parsers share. The text is read by position, each line left to right: Tally
 * writes an invoice row's cells after the name right to left (Amount, Disc. %, per, Rate,
 * Quantity), and read in the order written they came out glued onto the name ("PLASTO PVC ELBOW
 * 110MM 3,150.0050 %PC105.0060", 3 Nov 2026).
 * <p>
 * The file is anyone's upload, so the text is capped while it is extracted, a line too long to be
 * a row is never parsed (see MAX_LINE_CHARS), and amounts and words are read from the end of a
 * line by a scan, never by a regex searching from every position (whose time grows with the
 * square of the line).
 * <p>
 * PDFBox unpacks a PDF's streams (a page's text, a font, a list of objects) whole into memory,
 * with no limit: a few hundred KB of zeros can unpack to GBs. So while a PDF is read
 * here, what its streams unpack to is counted as it's written (see Capped), and the PDF is
 * refused past MAX_STREAM_BYTES for one stream, MAX_UNPACKED_BYTES for all of them, or
 * MAX_OBJECT_BYTES for its streams of objects; a picture is never unpacked (reading text never
 * needs one), and a PDF of more than MAX_PAGES pages is refused before its pages are read.
 */
@Slf4j
public final class PdfImportText {

    /** The most text read from one PDF: a Tally list of thousands of rows is far smaller. */
    static final int MAX_TEXT_CHARS = 2_000_000;
    /** The most text read from one page: a full page of a Tally list is about 10,000 characters. */
    static final int MAX_PAGE_CHARS = 100_000;
    /**
     * The longest line parsed. A Tally row (name, phone, city, balance) is under 200 characters;
     * a longer line is skipped, and reported when it starts like a row (see tooLongRow).
     */
    static final int MAX_LINE_CHARS = 500;
    /** The most pages read: a Tally list of thousands of rows has a few hundred. */
    static final int MAX_PAGES = 2_000;
    /** The most one stream may unpack to: a page of a list is some KB, an embedded font a few MB. */
    static final long MAX_STREAM_BYTES = 20L * 1024 * 1024;
    /** The most all the streams of one PDF may unpack to, counted each time one is unpacked. */
    static final long MAX_UNPACKED_BYTES = 50L * 1024 * 1024;
    /**
     * The most a PDF's streams of objects (object and cross-reference streams) may unpack to
     * together: every few bytes of them become an object in memory. A real one's are some KB.
     */
    static final long MAX_OBJECT_BYTES = 4L * 1024 * 1024;
    /** The longest row a predictor works on (PDFBox makes room for it first); a real one's is a few bytes. */
    private static final long MAX_ROW_BYTES = 1024 * 1024;

    private static final String TOO_LARGE = "This PDF is too large to read once unpacked. Export the list from"
            + " Tally again, or save it as Excel or CSV, and upload that.";
    /** A PDF that can't be read at all (damaged, a password on it, not a PDF): the details go to the log only. */
    static final String UNREADABLE = "This PDF couldn't be read. Check that it opens, or save the list as Excel or CSV"
            + " and upload that.";

    /** What the PDF being read on this thread has unpacked so far; none outside {@link #lines}. */
    private static final ThreadLocal<Unpacked> UNPACKED = new ThreadLocal<>();

    static {
        // PDFBox has no limit on what a stream unpacks to and no way to set one, so each of its
        // filters is wrapped, once, in one that counts what it writes (see Capped).
        try {
            Field field = FilterFactory.class.getDeclaredField("filters");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<COSName, Filter> filters = (Map<COSName, Filter>) field.get(FilterFactory.INSTANCE);
            Set<COSName> pictures = Set.of(COSName.DCT_DECODE, COSName.DCT_DECODE_ABBREVIATION, COSName.CCITTFAX_DECODE,
                    COSName.CCITTFAX_DECODE_ABBREVIATION, COSName.JPX_DECODE, COSName.JBIG2_DECODE);
            Map<Filter, Filter> capped = new IdentityHashMap<>();
            for (Map.Entry<COSName, Filter> e : filters.entrySet()) {
                e.setValue(capped.computeIfAbsent(e.getValue(), f -> new Capped(f, pictures.contains(e.getKey()))));
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("PDFBox's filters couldn't be capped, so no PDF is read", e);
        }
    }

    private PdfImportText() {
    }

    /** What stands between two cells of a row in {@link #columnLines}: a tab (words are a space apart). */
    static final char COLUMN_GAP = '\t';
    /** A gap between two words wider than this many spaces is a gap between columns. */
    private static final float COLUMN_GAP_SPACES = 2.5f;

    /** The PDF's text, line by line. Refused when it holds more text than a list would, or unpacks to far more. */
    static String[] lines(MultipartFile file) {
        return read(file, false);
    }

    /**
     * As {@link #lines}, with each gap wider than {@value #COLUMN_GAP_SPACES} spaces between two
     * words of a line written as a {@link #COLUMN_GAP}: "1 PLASTO PVC ELBOW 110MM\t60 PC\t105.00
     * PC 50 %\t3,150.00", so a row's cells can be told apart from the words of its name.
     */
    static String[] columnLines(MultipartFile file) {
        return read(file, true);
    }

    // ------------------------------------------------------------------ universal import: cells and positions

    /** One word of a cell: its text and its left and right edges. */
    public record Word(String text, float x, float right) {}

    /**
     * One cell of a line: its text and its left and right edges, in PDF points from the page's
     * left, and its words (so a cell that runs across columns can be split where they are).
     */
    public record Cell(String text, float x, float right, List<Word> words) {}

    /** One line of a page, top to bottom: its cells left to right, split where {@link #columnLines} puts a tab. */
    public record Line(float y, float height, List<Cell> cells) {}

    /**
     * One page.
     *
     * @param number     1-based
     * @param lines      its text lines, top to bottom
     * @param characters the characters on it that aren't spaces
     * @param pictures   the pictures it draws (image XObjects, in forms too), counted from its resources
     * @param drawn      whether its content is large (over {@value #DRAWN_BYTES} bytes packed): drawn shapes,
     *                   such as text turned into outlines, when it has no text
     * @param fonts      its fonts' names, without a subset's prefix ("KrutiDev010", "Helvetica")
     */
    public record Page(int number, List<Line> lines, int characters, int pictures, boolean drawn, List<String> fonts) {}

    /** A text PDF as the universal import reads it. */
    public record Text(int pageCount, List<Page> pages) {}

    /** Packed content bytes past which a page with no text is taken as drawn (outlines, a vector scan). */
    static final int DRAWN_BYTES = 4096;
    /** Fonts named per page, at most. */
    private static final int MAX_FONTS = 50;
    /** Resource dictionaries walked per page (forms inside forms), at most. */
    private static final int MAX_RESOURCES = 200;

    public static final String PASSWORD = "This PDF is password-protected. Open it, save or print a copy without the"
            + " password, and upload that.";

    /**
     * The PDF's text for the universal import: each page's lines as cells (split as in {@link
     * #columnLines}) with their x-positions, and what each page holds besides (pictures, fonts), to
     * tell a scan or junk text from a good text layer. Within the same limits as {@link #lines}.
     *
     * @throws ImportFileException a PDF that can't be read, is password-protected or is over a limit
     */
    public static Text text(byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw new ImportFileException("This file is empty.");
        Unpacked unpacked = new Unpacked();
        UNPACKED.set(unpacked);
        Text text = null;
        try (PDDocument document = Loader.loadPDF(bytes)) {
            checkPages(document);
            if (!unpacked.over) {
                Collector collector = new Collector();
                CappedStripper stripper = new CappedStripper(true, collector);
                stripper.getText(document);
                List<Page> pages = new ArrayList<>();
                int n = 0;
                for (PDPage page : document.getPages()) {
                    n++;
                    List<Line> lines = collector.pages.getOrDefault(n, List.of());
                    int chars = collector.characters.getOrDefault(n, 0);
                    Resources found = resources(page);
                    pages.add(new Page(n, lines, chars, found.pictures, contentBytes(page) > DRAWN_BYTES, List.copyOf(found.fonts)));
                }
                text = new Text(document.getNumberOfPages(), pages);
            }
        } catch (InvalidPasswordException e) {
            throw new ImportFileException(PASSWORD);
        } catch (TooMuchText e) {
            throw new ImportFileException("This PDF has more text than an import reads. Split the list into smaller files.");
        } catch (TooManyPages e) {
            throw new ImportFileException("This PDF has more than " + MAX_PAGES + " pages, more than an import reads."
                    + " Split the list into smaller files.");
        } catch (IOException | RuntimeException e) {
            log.warn("[Import] A PDF couldn't be read: {}", e.toString());
        } finally {
            UNPACKED.remove();
        }
        if (unpacked.over) throw new ImportFileException(TOO_LARGE);
        if (text == null) throw new ImportFileException(UNREADABLE);
        return text;
    }

    /** A page's pictures and fonts, from its resources (and its forms'), never unpacking a stream. */
    private record Resources(int pictures, Set<String> fonts) {}

    private static Resources resources(PDPage page) {
        int pictures = 0;
        Set<String> fonts = new LinkedHashSet<>();
        Deque<COSDictionary> todo = new ArrayDeque<>();
        Set<COSBase> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (page.getResources() != null) todo.push(page.getResources().getCOSObject());
        int walked = 0;
        while (!todo.isEmpty() && walked++ < MAX_RESOURCES) {
            COSDictionary res = todo.pop();
            if (!seen.add(res)) continue;
            COSDictionary xobjects = res.getCOSDictionary(COSName.XOBJECT);
            if (xobjects != null) {
                for (COSName name : xobjects.keySet()) {
                    if (!(xobjects.getDictionaryObject(name) instanceof COSStream x) || !seen.add(x)) continue;
                    if (COSName.IMAGE.equals(x.getCOSName(COSName.SUBTYPE))) pictures++;
                    else if (COSName.FORM.equals(x.getCOSName(COSName.SUBTYPE))) {
                        COSDictionary inner = x.getCOSDictionary(COSName.RESOURCES);
                        if (inner != null) todo.push(inner);
                    }
                }
            }
            COSDictionary fontDict = res.getCOSDictionary(COSName.FONT);
            if (fontDict != null) {
                for (COSName name : fontDict.keySet()) {
                    if (fonts.size() >= MAX_FONTS) break;
                    if (!(fontDict.getDictionaryObject(name) instanceof COSDictionary font)) continue;
                    addFont(fonts, font.getCOSName(COSName.BASE_FONT));
                    COSArray descendants = font.getCOSArray(COSName.DESCENDANT_FONTS);
                    if (descendants != null && descendants.size() > 0 && descendants.getObject(0) instanceof COSDictionary d) {
                        addFont(fonts, d.getCOSName(COSName.BASE_FONT));
                    }
                }
            }
        }
        return new Resources(pictures, fonts);
    }

    private static void addFont(Set<String> fonts, COSName base) {
        if (base == null) return;
        String name = base.getName();
        if (name.length() > 7 && name.charAt(6) == '+') name = name.substring(7); // a subset: "ABCDEF+Name"
        if (name.length() > 80) name = name.substring(0, 80);
        fonts.add(name);
    }

    /** The page's content, packed, in bytes (as the file holds it; nothing is unpacked). */
    private static long contentBytes(PDPage page) {
        COSBase contents = page.getCOSObject().getDictionaryObject(COSName.CONTENTS);
        long total = 0;
        if (contents instanceof COSStream stream) total = stream.getLength();
        else if (contents instanceof COSArray array) {
            for (int i = 0; i < Math.min(array.size(), 1000); i++) {
                if (array.getObject(i) instanceof COSStream stream) total += stream.getLength();
            }
        }
        return total;
    }

    /**
     * Collects each page's lines as cells, as the stripper writes them: a cell ends at a column gap
     * or at the line's end.
     */
    private static final class Collector {
        final Map<Integer, List<Line>> pages = new java.util.HashMap<>();
        final Map<Integer, Integer> characters = new java.util.HashMap<>();
        private int page;
        private List<Line> lines;
        private List<Cell> cells;
        private StringBuilder cell;
        private List<Word> words;
        private float x, right, top, bottom;

        void startPage(int number) {
            page = number;
            lines = new ArrayList<>();
            cells = new ArrayList<>();
            cell = null;
        }

        void character(TextPosition p) {
            String u = p.getUnicode();
            if (u != null && !u.isBlank()) characters.merge(page, 1, Integer::sum);
        }

        void word(String text, List<TextPosition> positions, boolean newCell) {
            if (positions.isEmpty()) return;
            TextPosition first = positions.get(0);
            TextPosition last = positions.get(positions.size() - 1);
            if (newCell) endCell();
            if (cell == null) {
                cell = new StringBuilder();
                words = new ArrayList<>();
                x = first.getXDirAdj();
                if (cells.isEmpty()) {
                    top = first.getYDirAdj() - first.getHeightDir();
                    bottom = first.getYDirAdj();
                }
            } else {
                cell.append(' ');
            }
            cell.append(text);
            right = last.getXDirAdj() + last.getWidthDirAdj();
            // A string drawn with spaces in it comes as one "word": split it at its space glyphs.
            StringBuilder w = new StringBuilder();
            float wx = 0, wr = 0;
            for (TextPosition p : positions) {
                String u = p.getUnicode();
                if (u == null || u.isBlank()) {
                    if (!w.isEmpty()) words.add(new Word(w.toString(), wx, wr));
                    w.setLength(0);
                    continue;
                }
                if (w.isEmpty()) wx = p.getXDirAdj();
                w.append(u);
                wr = p.getXDirAdj() + p.getWidthDirAdj();
            }
            if (!w.isEmpty()) words.add(new Word(w.toString(), wx, wr));
            bottom = Math.max(bottom, first.getYDirAdj());
        }

        void endCell() {
            if (cell != null) {
                String t = cell.toString().strip();
                if (!t.isEmpty()) cells.add(new Cell(t, x, right, List.copyOf(words)));
            }
            cell = null;
        }

        void endLine() {
            endCell();
            if (!cells.isEmpty() && lines != null) lines.add(new Line(bottom, Math.max(0, bottom - top), List.copyOf(cells)));
            cells = new ArrayList<>();
        }

        void endPage() {
            endLine();
            if (lines != null && !lines.isEmpty()) pages.put(page, List.copyOf(lines));
            lines = null;
        }
    }

    // ------------------------------------------------------------------ universal import: page pictures

    /** A page drawn for the vision model: a JPEG, at most {@code maxPx} on its longest side. */
    public record Rendered(int page, byte[] jpeg, int width, int height) {}

    /** The pages drawn, and how many the PDF has. */
    public record Pictures(int pageCount, List<Rendered> pages) {}

    /** A picture inside a page larger than this many dots (a 600 DPI A4 scan is 35 million) isn't drawn. */
    static final long MAX_PICTURE_PIXELS = 50_000_000L;
    /** The most one picture's stream may unpack to while pages are drawn (50 million dots of colour fit). */
    static final long MAX_PICTURE_BYTES = 160L * 1024 * 1024;
    /** The most all the streams unpacked while drawing one PDF's pages may come to (they go to temp files). */
    static final long MAX_DRAWN_BYTES = 400L * 1024 * 1024;

    public static final String SAVE_AS_JPG = "This scanned PDF can't be read here. Save its pages as JPG photos"
            + " and upload those.";
    public static final String TOO_SLOW = "This PDF's pages took too long to read. Save its pages as JPG photos and"
            + " upload those.";

    /**
     * Draws the first {@code maxPages} pages for the vision model: each at {@code dpi} dots per
     * inch at most and {@code maxPx} on its longest side at most, as a JPEG. Outside the text
     * reader's limits, which refuse every picture: here pictures are unpacked, to temp files only,
     * each checked first against MAX_PICTURE_PIXELS from what the file says of it (its size, a JPEG's
     * own header, a fax picture's rows and columns), and counted as unpacked (MAX_PICTURE_BYTES,
     * MAX_DRAWN_BYTES). A picture format no reader is installed for (JBIG2, JPEG 2000) is refused with
     * {@link #SAVE_AS_JPG}. Every step checks the clock: past {@code timeoutMillis}, {@link #TOO_SLOW}.
     *
     * @throws ImportFileException a PDF that can't be drawn, with what to do instead
     */
    public static Pictures render(byte[] bytes, int maxPages, float dpi, int maxPx, long timeoutMillis) {
        Unpacked unpacked = new Unpacked();
        unpacked.drawing = true;
        unpacked.deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        UNPACKED.set(unpacked);
        String refusal = null;
        Pictures pictures = null;
        try (PDDocument document = Loader.loadPDF(bytes, "", null, null, IOUtils.createTempFileOnlyStreamCache())) {
            checkPages(document);
            int count = document.getNumberOfPages();
            int pages = Math.min(count, Math.max(0, maxPages));
            for (int i = 0; i < pages; i++) refusal = refusal != null ? refusal : checkPictures(document.getPage(i));
            if (refusal == null) {
                PDFRenderer renderer = new DeadlineRenderer(document, unpacked);
                renderer.setSubsamplingAllowed(true);
                List<Rendered> drawn = new ArrayList<>();
                for (int i = 0; i < pages && !unpacked.over; i++) {
                    unpacked.checkClock();
                    PDRectangle box = document.getPage(i).getCropBox();
                    float longest = Math.max(box.getWidth(), box.getHeight());
                    if (!(longest > 1) || Float.isInfinite(longest)) continue; // a page with no size
                    float scale = Math.min(dpi / 72f, maxPx / longest);
                    BufferedImage image = renderer.renderImage(i, scale, ImageType.RGB);
                    unpacked.checkClock();
                    drawn.add(new Rendered(i + 1, jpeg(image), image.getWidth(), image.getHeight()));
                }
                pictures = new Pictures(count, drawn);
            }
        } catch (InvalidPasswordException e) {
            refusal = PASSWORD;
        } catch (TooManyPages e) {
            refusal = "This PDF has more than " + MAX_PAGES + " pages, more than an import reads. Split it into smaller files.";
        } catch (TimedOut e) {
            refusal = TOO_SLOW;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            log.warn("[Import] A PDF's pages couldn't be drawn: {}", e.toString());
        } finally {
            UNPACKED.remove();
        }
        if (unpacked.timedOut) throw new ImportFileException(TOO_SLOW);
        if (refusal != null) throw new ImportFileException(refusal);
        if (unpacked.over) throw new ImportFileException(SAVE_AS_JPG);
        if (pictures == null) throw new ImportFileException(UNREADABLE);
        return pictures;
    }

    /**
     * Why a page's pictures can't be drawn, or null: one larger than MAX_PICTURE_PIXELS (by its
     * size in the file), or one in a format no reader is installed for. Nothing is unpacked.
     */
    private static String checkPictures(PDPage page) {
        Deque<COSDictionary> todo = new ArrayDeque<>();
        Set<COSBase> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (page.getResources() != null) todo.push(page.getResources().getCOSObject());
        int walked = 0;
        while (!todo.isEmpty() && walked++ < MAX_RESOURCES) {
            COSDictionary res = todo.pop();
            if (!seen.add(res)) continue;
            COSDictionary xobjects = res.getCOSDictionary(COSName.XOBJECT);
            if (xobjects == null) continue;
            for (COSName name : xobjects.keySet()) {
                if (!(xobjects.getDictionaryObject(name) instanceof COSStream x) || !seen.add(x)) continue;
                if (COSName.FORM.equals(x.getCOSName(COSName.SUBTYPE))) {
                    COSDictionary inner = x.getCOSDictionary(COSName.RESOURCES);
                    if (inner != null) todo.push(inner);
                    continue;
                }
                if (!COSName.IMAGE.equals(x.getCOSName(COSName.SUBTYPE))) continue;
                long w = x.getInt(COSName.WIDTH, COSName.W, 0);
                long h = x.getInt(COSName.HEIGHT, COSName.H, 0);
                if (w < 0 || h < 0 || w * h > MAX_PICTURE_PIXELS) return SAVE_AS_JPG;
                COSBase filters = x.getFilters();
                for (COSName f : filterNames(filters)) {
                    if ((COSName.JPX_DECODE.equals(f) && !ImageIO.getImageReadersByFormatName("jpeg2000").hasNext())
                            || (COSName.JBIG2_DECODE.equals(f) && !ImageIO.getImageReadersByFormatName("JBIG2").hasNext())) {
                        return SAVE_AS_JPG;
                    }
                }
                COSDictionary mask = x.getCOSDictionary(COSName.SMASK);
                if (mask != null && (long) mask.getInt(COSName.WIDTH, 0) * mask.getInt(COSName.HEIGHT, 0) > MAX_PICTURE_PIXELS) {
                    return SAVE_AS_JPG;
                }
            }
        }
        return null;
    }

    private static List<COSName> filterNames(COSBase filters) {
        List<COSName> names = new ArrayList<>();
        if (filters instanceof COSName n) names.add(n);
        else if (filters instanceof COSArray a) {
            for (int i = 0; i < Math.min(a.size(), 10); i++) if (a.getObject(i) instanceof COSName n) names.add(n);
        }
        return names;
    }

    /** A page drawn as a JPEG (quality 0.85). */
    private static byte[] jpeg(BufferedImage image) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(out)) {
            writer.setOutput(stream);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(0.85f);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    /** A renderer whose page drawer checks the clock before each drawing operator. */
    private static final class DeadlineRenderer extends PDFRenderer {
        private final Unpacked unpacked;

        DeadlineRenderer(PDDocument document, Unpacked unpacked) {
            super(document);
            this.unpacked = unpacked;
        }

        @Override
        protected PageDrawer createPageDrawer(PageDrawerParameters parameters) throws IOException {
            return new PageDrawer(parameters) {
                @Override
                protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
                    unpacked.checkClock();
                    super.processOperator(operator, operands);
                }
            };
        }
    }

    /** The time for drawing a PDF's pages ran out. */
    private static final class TimedOut extends RuntimeException {
        TimedOut() {
            super(null, null, false, false);
        }
    }

    /** The width and height a JPEG's header gives (its first frame), or null when there is none. */
    static int[] jpegSize(byte[] b) {
        int i = 2;
        while (i + 9 < b.length) {
            if ((b[i] & 0xFF) != 0xFF) { i++; continue; }
            int marker = b[i + 1] & 0xFF;
            if (marker == 0xFF) { i++; continue; }
            if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) { i += 2; continue; }
            if (marker == 0xD9 || marker == 0xDA) return null;
            int length = ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
            if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                int h = ((b[i + 5] & 0xFF) << 8) | (b[i + 6] & 0xFF);
                int w = ((b[i + 7] & 0xFF) << 8) | (b[i + 8] & 0xFF);
                return new int[]{w, h};
            }
            if (length < 2) return null;
            i += 2 + length;
        }
        return null;
    }

    private static String[] read(MultipartFile file, boolean columnGaps) {
        if (file.isEmpty()) {
            throw new BadRequestException("PDF file is empty");
        }
        Unpacked unpacked = new Unpacked();
        UNPACKED.set(unpacked);
        String text = null;
        try (PDDocument document = Loader.loadPDF(file.getBytes())) {
            checkPages(document);
            if (!unpacked.over) text = new CappedStripper(columnGaps).getText(document);
        } catch (TooMuchText e) {
            throw new BadRequestException("This PDF has more text than an import reads. Split the list into smaller files.");
        } catch (TooManyPages e) {
            throw new BadRequestException("This PDF has more than " + MAX_PAGES + " pages, more than an import reads."
                    + " Split the list into smaller files.");
        } catch (IOException | RuntimeException e) {
            // PDFBox's own words stay in the log: they can name the file's insides and the library's.
            log.warn("[Import] A PDF couldn't be read: {}", e.toString());
        } finally {
            UNPACKED.remove();
        }
        // PDFBox carries on past some parts it couldn't unpack (a font, say): the PDF is refused all the same.
        if (unpacked.over) throw new BadRequestException(TOO_LARGE);
        if (text == null) throw new BadRequestException(UNREADABLE);
        return text.split("\\r?\\n");
    }

    /**
     * Refuses a PDF of more than MAX_PAGES pages, counted in its page tree before any page is
     * read: PDFBox lists all the pages before it reads the first. A page the tree names twice
     * counts twice, and the tree may name at most twice MAX_PAGES pages and parts in all.
     * <p>
     * A page whose text is one FlateDecode stream PDFBox reads as it unpacks it, past its filters
     * (so with no limit on the time it takes): that stream is unpacked here first, through them,
     * kept nowhere, so it's counted too.
     */
    private static void checkPages(PDDocument document) throws IOException {
        Deque<COSDictionary> todo = new ArrayDeque<>();
        todo.push(document.getPages().getCOSObject());
        Set<COSDictionary> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        int pages = 0;
        int named = 0;
        while (!todo.isEmpty()) {
            COSDictionary node = todo.pop();
            COSArray kids = node.getCOSArray(COSName.KIDS);
            if (kids == null) {
                if (++pages > MAX_PAGES) throw new TooManyPages();
                COSStream contents = node.getCOSStream(COSName.CONTENTS);
                if (contents != null && COSName.FLATE_DECODE.equals(contents.getFilters())) {
                    try (InputStream raw = contents.createRawInputStream()) {
                        FilterFactory.INSTANCE.getFilter(COSName.FLATE_DECODE).decode(raw, OutputStream.nullOutputStream(), contents, 0);
                    }
                }
            } else if (seen.add(node)) {
                for (int i = 0; i < kids.size(); i++) {
                    if (++named > 2 * MAX_PAGES) throw new TooManyPages();
                    if (kids.getObject(i) instanceof COSDictionary kid) todo.push(kid);
                }
            }
        }
    }

    /**
     * The report for a line too long to parse that starts like a row ("12  Sharma ..."), e.g.
     * "Row 12: too long to read (10002 characters, at most 500)"; null for any other line.
     */
    static String tooLongRow(String line) {
        int digits = 0;
        while (digits < line.length() && digits <= 4 && digit(line.charAt(digits))) digits++;
        if (digits == 0 || digits > 4 || digits == line.length() || !Character.isWhitespace(line.charAt(digits))) {
            return null;
        }
        return "Row " + line.substring(0, digits) + ": too long to read (" + line.length()
                + " characters, at most " + MAX_LINE_CHARS + ")";
    }

    /**
     * The text without a closing balance at its end ("Sharma Traders 15,000.00 Dr" becomes
     * "Sharma Traders"), trimmed: what the pattern {@code [\d,]+\.\d{2}\s*(?:Dr|Cr)\s*$} removes.
     */
    static String withoutTrailingBalance(String text) {
        int end = endOfText(text, text.length());
        if (end >= 2 && (text.startsWith("Dr", end - 2) || text.startsWith("Cr", end - 2))) {
            int start = amountStart(text, endOfText(text, end - 2));
            if (start >= 0) return text.substring(0, start).trim();
        }
        return text.trim();
    }

    /**
     * Where the amount ending at {@code end} starts: digits and commas, a point, two digits
     * ("4,500.00"), as the pattern {@code [\d,]+\.\d{2}} finds it. -1 when there is none.
     */
    static int amountStart(String text, int end) {
        if (end < 4 || !digit(text.charAt(end - 1)) || !digit(text.charAt(end - 2)) || text.charAt(end - 3) != '.') {
            return -1;
        }
        int start = end - 3;
        while (start > 0 && (digit(text.charAt(start - 1)) || text.charAt(start - 1) == ',')) start--;
        return start < end - 3 ? start : -1;
    }

    /** Where the last word of the text starts, as the pattern {@code (\S+)\s*$} finds it; -1 when there's none. */
    static int lastWordStart(String text) {
        int end = endOfText(text, text.length());
        if (end == 0) return -1;
        int start = end;
        while (start > 0 && !space(text.charAt(start - 1))) start--;
        return start;
    }

    /** Where the text before {@code end} stops once the spaces ({@code \s}) at its end are left out. */
    static int endOfText(String text, int end) {
        while (end > 0 && space(text.charAt(end - 1))) end--;
        return end;
    }

    /** A regex {@code \d}: an ASCII digit. */
    private static boolean digit(char c) {
        return c >= '0' && c <= '9';
    }

    /** A regex {@code \s}: space, tab, line feed, vertical tab, form feed or carriage return. */
    private static boolean space(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
    }

    /**
     * Reads a page's text by position, top to bottom and each line left to right (never in the
     * order it is written), and stops once the document, or one page, has more characters than
     * the limits. With {@code columnGaps}, a wide gap between two words is written as a
     * {@link #COLUMN_GAP} instead of a space.
     */
    private static final class CappedStripper extends PDFTextStripper {
        private final boolean columnGaps;
        private int total;
        private int page;
        /** A space is due before the next word of the line (PDFBox asked for it; see writeWordSeparator). */
        private boolean spaceDue;
        /** The last character written on this line; null at a line's start. */
        private TextPosition last;

        /** The universal import's cells, collected as the text is written; null for {@link #lines}. */
        private final Collector cells;

        CappedStripper(boolean columnGaps) {
            this(columnGaps, null);
        }

        CappedStripper(boolean columnGaps, Collector cells) {
            this.columnGaps = columnGaps;
            this.cells = cells;
            setSortByPosition(true);
        }

        @Override
        protected void startPage(PDPage pdPage) throws IOException {
            page = 0;
            spaceDue = false;
            last = null;
            if (cells != null) cells.startPage(getCurrentPageNo());
            super.startPage(pdPage);
        }

        @Override
        protected void endPage(PDPage pdPage) throws IOException {
            if (cells != null) cells.endPage();
            super.endPage(pdPage);
        }

        /** Written with the next word, once it is known how far that word is from the last. */
        @Override
        protected void writeWordSeparator() {
            spaceDue = true;
        }

        @Override
        protected void writeString(String text, List<TextPosition> positions) throws IOException {
            boolean column = false;
            if (spaceDue) {
                spaceDue = false;
                column = columnGaps && last != null && !positions.isEmpty() && columnGap(last, positions.get(0));
                if (column) output.write(COLUMN_GAP); else output.write(getWordSeparator());
            }
            super.writeString(text, positions);
            if (cells != null) cells.word(text, positions, column);
            if (!positions.isEmpty()) last = positions.get(positions.size() - 1);
        }

        @Override
        protected void writeLineSeparator() throws IOException {
            spaceDue = false;
            last = null;
            if (cells != null) cells.endLine();
            super.writeLineSeparator();
        }

        /**
         * Whether the gap from the end of {@code before} to the start of {@code next} is wider than
         * a few spaces, and than half the font's size (should a font give a space next to no width).
         */
        private static boolean columnGap(TextPosition before, TextPosition next) {
            float gap = next.getXDirAdj() - (before.getXDirAdj() + before.getWidthDirAdj());
            float space = Math.max(before.getWidthOfSpace(), next.getWidthOfSpace());
            if (!(space > 0) || Float.isInfinite(space)) space = Math.max(before.getWidthDirAdj(), next.getWidthDirAdj());
            float size = Math.max(before.getFontSizeInPt(), next.getFontSizeInPt());
            float least = Math.max(COLUMN_GAP_SPACES * space, Float.isFinite(size) ? size / 2 : 0);
            return least > 0 && gap > least;
        }

        @Override
        protected void processTextPosition(TextPosition text) {
            int n = text.getUnicode() == null ? 1 : Math.max(1, text.getUnicode().length());
            page += n;
            total += n;
            if (page > MAX_PAGE_CHARS || total > MAX_TEXT_CHARS) throw new TooMuchText();
            if (cells != null) cells.character(text);
            super.processTextPosition(text);
        }
    }

    /** The PDF holds more text than an import reads. */
    private static final class TooMuchText extends RuntimeException {
        TooMuchText() {
            super(null, null, false, false);
        }
    }

    /** The PDF has more pages than an import reads. */
    private static final class TooManyPages extends RuntimeException {
        TooManyPages() {
            super(null, null, false, false);
        }
    }

    /** One of the PDF's streams unpacks to more than the limits, or is a picture. */
    private static final class TooLarge extends IOException {
        TooLarge() {
            super("it unpacks to more than an import reads");
        }
    }

    /** What one PDF has unpacked so far, counted as its filters write it; {@code over} once past a limit. */
    private static final class Unpacked {
        private long total;
        private long objects;
        private boolean over;
        /** Drawing pages ({@link #render}): pictures are unpacked, within their own limits, until the deadline. */
        private boolean drawing;
        private long deadline;
        private boolean timedOut;

        /** Past the deadline (drawing only): stops the drawing. */
        void checkClock() {
            if (drawing && System.nanoTime() - deadline > 0) {
                timedOut = true;
                throw new TimedOut();
            }
        }

        /**
         * {@code out}, counted. A picture's filters, and a predictor with rows too long, are
         * refused before they start: they size what they make from the file, not from what
         * they've read. While pages are drawn, a picture is unpacked once what the file says of
         * its size is checked (see {@link #picture}).
         */
        OutputStream counted(OutputStream out, COSDictionary stream, COSDictionary params, boolean picture) throws IOException {
            if (picture && !drawing || params != null && longRows(params)) throw refused();
            checkClock();
            // Object streams have /N and /First, cross-reference streams /W.
            boolean ofObjects = stream.containsKey(COSName.N) || stream.containsKey(COSName.W);
            boolean image = drawing && COSName.IMAGE.equals(stream.getCOSName(COSName.SUBTYPE));
            long streamCap = image ? MAX_PICTURE_BYTES : MAX_STREAM_BYTES;
            long totalCap = drawing ? MAX_DRAWN_BYTES : MAX_UNPACKED_BYTES;
            return new FilterOutputStream(out) {
                private long written;

                @Override
                public void write(int b) throws IOException {
                    count(1);
                    out.write(b);
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    count(len);
                    out.write(b, off, len);
                }

                private void count(int n) throws IOException {
                    written += n;
                    total += n;
                    if (ofObjects) objects += n;
                    if (written > streamCap || total > totalCap || objects > MAX_OBJECT_BYTES) throw refused();
                    if (drawing && (written & 0xFFFFF) < n) checkClock(); // about once a MB
                }
            };
        }

        /**
         * A picture's packed bytes, checked before they're unpacked while pages are drawn: a JPEG
         * whose own header says it is larger than MAX_PICTURE_PIXELS, or a fax picture whose rows
         * and columns do, is refused (their filters size what they make from those). The packed
         * bytes are at most the file's size.
         */
        InputStream picture(InputStream encoded, COSDictionary stream, COSDictionary params, COSName filter) throws IOException {
            if (COSName.DCT_DECODE.equals(filter) || COSName.DCT_DECODE_ABBREVIATION.equals(filter)) {
                byte[] packed = encoded.readAllBytes();
                int[] size = jpegSize(packed);
                if (size != null && (long) size[0] * size[1] > MAX_PICTURE_PIXELS) throw refused();
                return new ByteArrayInputStream(packed);
            }
            if (COSName.CCITTFAX_DECODE.equals(filter) || COSName.CCITTFAX_DECODE_ABBREVIATION.equals(filter)) {
                long columns = params == null ? 1728 : params.getInt(COSName.COLUMNS, 1728);
                long rows = Math.max(params == null ? 0 : params.getInt(COSName.ROWS, 0), stream.getInt(COSName.HEIGHT, COSName.H, 0));
                if (columns < 0 || rows < 0 || columns * rows > MAX_PICTURE_PIXELS) throw refused();
            }
            return encoded;
        }

        private IOException refused() {
            over = true;
            return new TooLarge();
        }

        /** Whether a predictor in {@code params} works on rows longer than MAX_ROW_BYTES, as PDFBox works them out. */
        private static boolean longRows(COSDictionary params) {
            if (params.getInt(COSName.PREDICTOR) <= 1) return false;
            double bits = (double) params.getInt(COSName.COLUMNS, 1) * Math.min(params.getInt(COSName.COLORS, 1), 32)
                    * params.getInt(COSName.BITS_PER_COMPONENT, 8);
            return bits < 0 || bits / 8 > MAX_ROW_BYTES;
        }
    }

    /**
     * One of PDFBox's filters, counting what it unpacks while {@link #lines} reads a PDF on this
     * thread (see Unpacked); anywhere else it is the filter itself.
     */
    private static final class Capped extends Filter {
        private final Filter filter;
        private final boolean picture;

        Capped(Filter filter, boolean picture) {
            this.filter = filter;
            this.picture = picture;
        }

        @Override
        public DecodeResult decode(InputStream encoded, OutputStream decoded, COSDictionary parameters, int index)
                throws IOException {
            Unpacked unpacked = UNPACKED.get();
            if (unpacked == null) return filter.decode(encoded, decoded, parameters, index);
            COSDictionary params = getDecodeParams(parameters, index);
            OutputStream out = unpacked.counted(decoded, parameters, params, picture);
            InputStream in = picture ? unpacked.picture(encoded, parameters, params, name(parameters, index)) : encoded;
            return filter.decode(in, out, parameters, index);
        }

        @Override
        public DecodeResult decode(InputStream encoded, OutputStream decoded, COSDictionary parameters, int index,
                                   DecodeOptions options) throws IOException {
            Unpacked unpacked = UNPACKED.get();
            if (unpacked == null) return filter.decode(encoded, decoded, parameters, index, options);
            COSDictionary params = getDecodeParams(parameters, index);
            OutputStream out = unpacked.counted(decoded, parameters, params, picture);
            InputStream in = picture ? unpacked.picture(encoded, parameters, params, name(parameters, index)) : encoded;
            return filter.decode(in, out, parameters, index, options);
        }

        /** The name of the {@code index}th filter of the stream. */
        private static COSName name(COSDictionary stream, int index) {
            COSBase f = stream.getDictionaryObject(COSName.FILTER, COSName.F);
            if (f instanceof COSName n) return n;
            if (f instanceof COSArray a && index >= 0 && index < a.size() && a.getObject(index) instanceof COSName n) return n;
            return null;
        }

        @Override
        protected void encode(InputStream input, OutputStream encoded, COSDictionary parameters) throws IOException {
            filter.encode(input, encoded, parameters, 0);
        }
    }
}
