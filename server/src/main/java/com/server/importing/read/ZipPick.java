package com.server.importing.read;

import com.server.importing.ImportFileException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

/**
 * The file to import from an uploaded zip, within the limits the Tally path has always had
 * ({@code ImportService}): {@value #MAX_UNZIPPED_MB} MB unpacked in all, every file counted, read or
 * not, and {@value #MAX_ENTRIES} files. Taken, in this order:
 * <ol>
 *   <li>the first Tally .xml, Excel or CSV file, as the Tally path takes it (so both read the same file);</li>
 *   <li>else the first PDF;</li>
 *   <li>else the first .tsv or .txt;</li>
 *   <li>else the first photo (JPG, PNG, WebP).</li>
 * </ol>
 * A zip in the zip, a folder, macOS's {@code __MACOSX} copies and Office's {@code ~$} lock files are passed over.
 */
final class ZipPick {

    static final int MAX_UNZIPPED_MB = 25;
    static final int MAX_ENTRIES = 1000;

    /** The file taken, and how many importable files the zip had (up to and with it). */
    record Picked(String name, byte[] bytes, int importable) {}

    private ZipPick() {
    }

    /**
     * @throws ImportFileException a zip with nothing to import, password-protected, damaged or over a limit
     */
    static Picked pick(byte[] zip) {
        long[] total = {0};
        int entries = 0;
        int importable = 0;
        Picked[] later = new Picked[4]; // the first of each tier after the first
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (++entries > MAX_ENTRIES) {
                    throw new ImportFileException("The zip has more than " + MAX_ENTRIES + " files in it. Zip only the"
                            + " file to import.");
                }
                String path = entry.getName();
                String name = path.substring(path.lastIndexOf('/') + 1);
                String lower = path.toLowerCase(Locale.ROOT);
                int tier = entry.isDirectory() || lower.contains("__macosx") || name.startsWith("~$") || name.startsWith(".")
                        ? -1 : tier(lower);
                boolean keep = tier == 0 || tier > 0 && later[tier] == null;
                ByteArrayOutputStream out = keep ? new ByteArrayOutputStream() : null;
                read(in, total, out);
                if (tier >= 0) importable++;
                if (tier == 0) return new Picked(name, out.toByteArray(), importable);
                if (keep) later[tier] = new Picked(name, out.toByteArray(), 0);
            }
        } catch (ImportFileException e) {
            throw e;
        } catch (ZipException e) {
            String m = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
            throw new ImportFileException(m.contains("encrypt") ? "This zip is password-protected. Zip the file again"
                    + " without a password, and upload that." : "The zip couldn't be opened. Check that it opens, or upload"
                    + " the file in it as it is.");
        } catch (IOException | RuntimeException e) {
            throw new ImportFileException("The zip couldn't be opened. Check that it opens, or upload the file in it as it is.");
        }
        for (int t = 1; t < later.length; t++) {
            if (later[t] != null) return new Picked(later[t].name(), later[t].bytes(), importable);
        }
        throw new ImportFileException("The zip has no file to import in it. Zip an Excel, CSV, PDF or Tally .xml file,"
                + " or a photo.");
    }

    /**
     * A zip of photos only, two or more (as Munim packs the photos picked together, owner 3 Nov
     * 2026): each, in the zip's order, to be read as the pages of one file. Null for any other zip,
     * which {@link #pick} then reads as before.
     */
    static List<Picked> photos(byte[] zip) {
        List<Picked> out = new ArrayList<>();
        long[] total = {0};
        int entries = 0;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (++entries > MAX_ENTRIES) return null;
                String path = entry.getName();
                String name = path.substring(path.lastIndexOf('/') + 1);
                String lower = path.toLowerCase(Locale.ROOT);
                if (entry.isDirectory() || lower.contains("__macosx") || name.startsWith(".")) {
                    read(in, total, null);
                    continue;
                }
                if (tier(lower) != 3) return null;
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                read(in, total, bytes);
                out.add(new Picked(name, bytes.toByteArray(), 0));
            }
        } catch (ImportFileException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return out.size() >= 2 ? out : null;
    }

    /** 0 to 3 as in the class comment; -1 for a file not taken. */
    private static int tier(String lower) {
        if (lower.endsWith(".xml") || lower.endsWith(".xlsx") || lower.endsWith(".xls") || lower.endsWith(".csv")) return 0;
        if (lower.endsWith(".pdf")) return 1;
        if (lower.endsWith(".tsv") || lower.endsWith(".txt")) return 2;
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp")) return 3;
        return -1;
    }

    /** The current entry to its end into {@code out} (null: dropped), counted in {@code total}. */
    private static void read(InputStream in, long[] total, ByteArrayOutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            total[0] += n;
            if (total[0] > MAX_UNZIPPED_MB * 1024L * 1024) {
                throw new ImportFileException("The zip is too large once unpacked (over " + MAX_UNZIPPED_MB + " MB). Zip"
                        + " only the file to import.");
            }
            if (out != null) out.write(buf, 0, n);
        }
    }
}
