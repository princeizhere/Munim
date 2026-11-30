package com.server.importing.read;

import com.server.importing.ImportFileException;

/**
 * A photo's width and height from its header alone (never decoded), so a decompression bomb is
 * refused before anything opens it (plan §4, Security and limits: above 40 MP).
 */
final class ImageHeader {

    /** The largest photo taken: 40 million dots (a phone's photo is 12 to 50). */
    static final long MAX_PIXELS = 40_000_000L;

    static final String UNREADABLE = "This photo couldn't be read. Take it again, or save it as JPG, and upload that.";
    static final String TOO_LARGE = "This photo is too large to read (over 40 megapixels). Send a smaller photo or a"
            + " screenshot of it.";

    private ImageHeader() {
    }

    /**
     * {width, height} of a JPEG, PNG or WebP.
     *
     * @throws ImportFileException a header that can't be read, or a photo over MAX_PIXELS
     */
    static int[] size(byte[] b, FileTypes.Type type) {
        int[] size = switch (type) {
            case PNG -> png(b);
            case JPEG -> jpeg(b);
            case WEBP -> webp(b);
            default -> null;
        };
        if (size == null || size[0] <= 0 || size[1] <= 0) throw new ImportFileException(UNREADABLE);
        if ((long) size[0] * size[1] > MAX_PIXELS) throw new ImportFileException(TOO_LARGE);
        return size;
    }

    /** The IHDR chunk, always first. */
    private static int[] png(byte[] b) {
        if (b.length < 24 || b[12] != 'I' || b[13] != 'H' || b[14] != 'D' || b[15] != 'R') return null;
        long w = u32be(b, 16);
        long h = u32be(b, 20);
        return w > Integer.MAX_VALUE || h > Integer.MAX_VALUE ? new int[]{Integer.MAX_VALUE, Integer.MAX_VALUE}
                : new int[]{(int) w, (int) h};
    }

    /** The first frame header (SOF0-SOF15 but DHT, JPG and DAC), segments skipped by their lengths. */
    static int[] jpeg(byte[] b) {
        int i = 2;
        while (i + 3 < b.length) {
            if ((b[i] & 0xFF) != 0xFF) {
                i++;
                continue;
            }
            int marker = b[i + 1] & 0xFF;
            if (marker == 0xFF) {
                i++;
                continue;
            }
            if (marker == 0xD8 || marker == 0x01 || marker >= 0xD0 && marker <= 0xD7) {
                i += 2;
                continue;
            }
            if (marker == 0xD9 || marker == 0xDA) return null; // the end, or the picture data, before any frame
            int length = (b[i + 2] & 0xFF) << 8 | b[i + 3] & 0xFF;
            if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                if (i + 8 >= b.length) return null;
                int h = (b[i + 5] & 0xFF) << 8 | b[i + 6] & 0xFF;
                int w = (b[i + 7] & 0xFF) << 8 | b[i + 8] & 0xFF;
                return new int[]{w, h};
            }
            if (length < 2) return null;
            i += 2 + length;
        }
        return null;
    }

    /** A WebP's first chunk: lossy (VP8), lossless (VP8L) or extended (VP8X). */
    private static int[] webp(byte[] b) {
        if (b.length < 30) return null;
        String chunk = new String(b, 12, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
        return switch (chunk) {
            case "VP8 " -> new int[]{u16le(b, 26) & 0x3FFF, u16le(b, 28) & 0x3FFF};
            case "VP8L" -> {
                long bits = (b[21] & 0xFFL) | (b[22] & 0xFFL) << 8 | (b[23] & 0xFFL) << 16 | (b[24] & 0xFFL) << 24;
                yield new int[]{(int) (bits & 0x3FFF) + 1, (int) (bits >> 14 & 0x3FFF) + 1};
            }
            case "VP8X" -> new int[]{u24le(b, 24) + 1, u24le(b, 27) + 1};
            default -> null;
        };
    }

    private static long u32be(byte[] b, int at) {
        return (b[at] & 0xFFL) << 24 | (b[at + 1] & 0xFFL) << 16 | (b[at + 2] & 0xFFL) << 8 | b[at + 3] & 0xFFL;
    }

    private static int u16le(byte[] b, int at) {
        return b[at] & 0xFF | (b[at + 1] & 0xFF) << 8;
    }

    private static int u24le(byte[] b, int at) {
        return b[at] & 0xFF | (b[at + 1] & 0xFF) << 8 | (b[at + 2] & 0xFF) << 16;
    }
}
