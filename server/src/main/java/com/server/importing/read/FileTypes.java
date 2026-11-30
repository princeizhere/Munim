package com.server.importing.read;

import com.server.importing.ImportFileException;
import com.server.service.TallyXmlReader;
import com.server.util.FileBytes;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * What an uploaded file is, from its bytes first and its name only where the bytes can't tell
 * (plan §4, Stage 1): a renamed file is what its bytes say. A type that isn't taken is refused
 * with what is.
 */
final class FileTypes {

    /** What the bytes are, as the reader goes on with them. */
    enum Type { XLSX, XLS, CSV, HTML, TALLY_XML, PDF, JPEG, PNG, WEBP, ZIP }

    static final String NOT_TAKEN = "This kind of file can't be imported. Use Excel (.xlsx or .xls), CSV, PDF, a Tally"
            + " .xml (or a .zip of it), or a photo (JPG, PNG or WebP).";
    /** Names looked at in a zip's listing, at most. */
    private static final int MAX_NAMES = 2000;

    private FileTypes() {
    }

    /**
     * The file's type.
     *
     * @throws ImportFileException a type that isn't taken, with what to do instead
     */
    static Type of(byte[] b, String fileName) {
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (pdf(b)) return Type.PDF;
        FileBytes.Photo photo = FileBytes.photo(b);
        if (photo != null) {
            return switch (photo) {
                case PNG -> Type.PNG;
                case WEBP -> Type.WEBP;
                case JPEG -> Type.JPEG;
            };
        }
        if (FileBytes.HEIC_PHOTO.equals(FileBytes.photoRefusal(b))) throw new ImportFileException(FileBytes.HEIC_PHOTO);
        if (starts(b, 0x50, 0x4B, 0x03, 0x04) || starts(b, 0x50, 0x4B, 0x05, 0x06)) return zipKind(b);
        if (starts(b, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)) return Type.XLS;
        if (starts(b, 'G', 'I', 'F', '8') || starts(b, 'B', 'M') && b.length > 14 && name.endsWith(".bmp")
                || starts(b, 'I', 'I', 0x2A, 0x00) || starts(b, 'M', 'M', 0x00, 0x2A)) {
            throw new ImportFileException("This picture type can't be read. Save it as JPG or PNG (or the scan as PDF),"
                    + " and upload that.");
        }
        if (starts(b, 'R', 'a', 'r', '!') || starts(b, '7', 'z', 0xBC, 0xAF) || starts(b, 0x1F, 0x8B)) {
            throw new ImportFileException("This compressed file can't be opened. Put the file in a .zip, or upload it"
                    + " as it is.");
        }
        if (!text(b)) throw new ImportFileException(NOT_TAKEN);
        String head = TallyXmlReader.decode(Arrays.copyOf(b, Math.min(b.length, 4096))).replace("﻿", "").stripLeading();
        if (head.startsWith("<")) {
            String lower = head.toLowerCase(Locale.ROOT);
            if (lower.contains("<html") || lower.contains("<table") || lower.contains("<!doctype html")) return Type.HTML;
            if (lower.contains("urn:schemas-microsoft-com:office:spreadsheet")) {
                throw new ImportFileException("This is an Excel 2003 XML file. Open it in Excel, save it as .xlsx, and"
                        + " upload that.");
            }
            return Type.TALLY_XML;
        }
        return Type.CSV;
    }

    static boolean pdf(byte[] b) {
        int n = Math.min(b.length - 4, 1024);
        for (int i = 0; i < n; i++) {
            if (b[i] == '%' && b[i + 1] == 'P' && b[i + 2] == 'D' && b[i + 3] == 'F' && b[i + 4] == '-') return true;
        }
        return false;
    }

    /** An .xlsx, another Office file (refused with what to do), or a zip of files to choose from. */
    private static Type zipKind(byte[] b) {
        List<String> names = zipNames(b);
        boolean types = false, workbook = false, binary = false, word = false, slides = false, mimetype = false, content = false;
        for (String n : names) {
            String lower = n.toLowerCase(Locale.ROOT);
            types |= lower.equals("[content_types].xml");
            workbook |= lower.equals("xl/workbook.xml") || lower.startsWith("xl/worksheets/");
            binary |= lower.equals("xl/workbook.bin");
            word |= lower.startsWith("word/");
            slides |= lower.startsWith("ppt/");
            mimetype |= lower.equals("mimetype");
            content |= lower.equals("content.xml");
        }
        if (types && binary) {
            throw new ImportFileException("This is an Excel binary workbook (.xlsb). Open it in Excel, save it as .xlsx,"
                    + " and upload that.");
        }
        if (types && workbook) return Type.XLSX;
        if (types && (word || slides)) {
            throw new ImportFileException("Word and PowerPoint files can't be imported. Save the list as PDF or Excel,"
                    + " and upload that.");
        }
        if (mimetype && content) {
            throw new ImportFileException("This is an OpenDocument file. Save it as Excel (.xlsx) or PDF, and upload that.");
        }
        return Type.ZIP;
    }

    /**
     * The names a zip lists: from its central directory (PK 1 2), or, when it has none (cut short),
     * from its entries' own headers (PK 3 4). At most MAX_NAMES; nothing is unpacked.
     */
    static List<String> zipNames(byte[] b) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i + 46 <= b.length && names.size() < MAX_NAMES; i++) {
            if (b[i] == 'P' && b[i + 1] == 'K' && b[i + 2] == 1 && b[i + 3] == 2) {
                int len = u16(b, i + 28);
                if (i + 46 + len <= b.length) names.add(new String(b, i + 46, len, StandardCharsets.UTF_8));
                i += 45 + len;
            }
        }
        if (!names.isEmpty()) return names;
        for (int i = 0; i + 30 <= b.length && names.size() < MAX_NAMES; i++) {
            if (b[i] == 'P' && b[i + 1] == 'K' && b[i + 2] == 3 && b[i + 3] == 4) {
                int len = u16(b, i + 26);
                if (i + 30 + len <= b.length) names.add(new String(b, i + 30, len, StandardCharsets.UTF_8));
                i += 29 + len;
            }
        }
        return names;
    }

    /**
     * Whether the bytes read as text: in the first 8 KB (as UTF-16 when they are), few control
     * characters other than tab, line breaks and form feed, and no NUL in 8-bit text.
     */
    static boolean text(byte[] b) {
        String head = TallyXmlReader.decode(Arrays.copyOf(b, Math.min(b.length, 8192)));
        if (head.isEmpty()) return false;
        int controls = 0;
        for (int i = 0; i < head.length(); i++) {
            char c = head.charAt(i);
            if (c == 0) return false;
            if (c < 0x20 && c != '\t' && c != '\n' && c != '\r' && c != '\f') controls++;
        }
        return controls * 50 < head.length();
    }

    private static int u16(byte[] b, int at) {
        return (b[at] & 0xFF) | (b[at + 1] & 0xFF) << 8;
    }

    private static boolean starts(byte[] b, int... magic) {
        if (b.length < magic.length) return false;
        for (int i = 0; i < magic.length; i++) {
            if ((b[i] & 0xFF) != (magic[i] & 0xFF)) return false;
        }
        return true;
    }
}
