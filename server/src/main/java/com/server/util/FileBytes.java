package com.server.util;

import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * What an uploaded file is, from its first bytes (its magic number), never from the name or type the
 * browser sent: a renamed or relabelled file is what its bytes say it is. Used for logos and profile
 * photos (MediaService), for bill and dues photos (BillPhotoReader, OpeningDueService) and for voice
 * clips (VoiceController), so a file that isn't one never reaches storage or a paid AI call.
 */
public final class FileBytes {

    /** The photos Munim takes. Never SVG (it can carry scripts), and not GIF or HEIC. */
    public enum Photo {
        PNG("image/png", ".png"), JPEG("image/jpeg", ".jpg"), WEBP("image/webp", ".webp");

        /** The content type to store or send it with: from the bytes, never the browser's. */
        public final String type;
        public final String extension;

        Photo(String type, String extension) {
            this.type = type;
            this.extension = extension;
        }
    }

    /** The recordings speech-to-text takes (Sarvam's and OpenAI's alike). */
    public enum Audio {
        WEBM("webm"), OGG("ogg"), WAV("wav"), MP4("m4a"), MP3("mp3");

        /** The file name's extension the provider is sent: from the bytes, never the browser's name. */
        public final String extension;

        Audio(String extension) {
            this.extension = extension;
        }
    }

    /** What a photo for the AI that isn't one is told. */
    public static final String NOT_A_PHOTO = "Use a JPG, PNG or WebP photo.";
    /** An iPhone photo the app couldn't turn into a JPG (the app does where the browser can open it). */
    public static final String HEIC_PHOTO = "This HEIC photo can't be read. Save it as JPG and choose it again.";
    public static final String NOT_A_RECORDING = "Use a WebM, Ogg, WAV, MP4 or MP3 recording.";

    /** The brands of an ISO media file ({@code ftyp}) that are HEIF images (HEIC, AVIF), not sound. */
    private static final Set<String> IMAGE_BRANDS = Set.of("heic", "heix", "hevc", "hevx", "heim", "heis",
            "mif1", "msf1", "avif", "avis");

    private FileBytes() {
    }

    /** The photo these bytes are, or null for anything else (a text file, a PDF, SVG, GIF, HEIC). */
    public static Photo photo(byte[] b) {
        if (b == null) return null;
        if (b.length >= 8 && u(b, 0) == 0x89 && is(b, 1, "PNG") && u(b, 4) == 0x0D && u(b, 5) == 0x0A
                && u(b, 6) == 0x1A && u(b, 7) == 0x0A) return Photo.PNG;
        if (b.length >= 3 && u(b, 0) == 0xFF && u(b, 1) == 0xD8 && u(b, 2) == 0xFF) return Photo.JPEG;
        if (b.length >= 12 && is(b, 0, "RIFF") && is(b, 8, "WEBP")) return Photo.WEBP;
        return null;
    }

    /** Why a photo for the AI is refused: an iPhone's HEIC is named, as the app's own message does. */
    public static String photoRefusal(byte[] b) {
        return heic(b) ? HEIC_PHOTO : NOT_A_PHOTO;
    }

    /** The recording these bytes are, or null for anything else (a photo, a text file, a HEIC image). */
    public static Audio audio(byte[] b) {
        if (b == null) return null;
        if (b.length >= 4 && u(b, 0) == 0x1A && u(b, 1) == 0x45 && u(b, 2) == 0xDF && u(b, 3) == 0xA3) return Audio.WEBM;
        if (b.length >= 4 && is(b, 0, "OggS")) return Audio.OGG;
        if (b.length >= 12 && is(b, 0, "RIFF") && is(b, 8, "WAVE")) return Audio.WAV;
        if (b.length >= 12 && is(b, 4, "ftyp") && !IMAGE_BRANDS.contains(brand(b))) return Audio.MP4;
        if (b.length >= 3 && is(b, 0, "ID3")) return Audio.MP3;
        // An MPEG audio frame: 11 sync bits, then a version and a layer that aren't reserved (AAC's ADTS has none).
        if (b.length >= 2 && u(b, 0) == 0xFF && (u(b, 1) & 0xE0) == 0xE0 && (u(b, 1) & 0x18) != 0x08
                && (u(b, 1) & 0x06) != 0) return Audio.MP3;
        return null;
    }

    /** An HEIF image (an iPhone's HEIC, or AVIF). */
    static boolean heic(byte[] b) {
        return b != null && b.length >= 12 && is(b, 4, "ftyp") && IMAGE_BRANDS.contains(brand(b));
    }

    private static String brand(byte[] b) {
        return new String(b, 8, 4, StandardCharsets.ISO_8859_1);
    }

    private static int u(byte[] b, int i) {
        return b[i] & 0xFF;
    }

    /** Whether {@code b} holds the ASCII {@code text} at {@code at}. */
    private static boolean is(byte[] b, int at, String text) {
        if (b.length < at + text.length()) return false;
        for (int i = 0; i < text.length(); i++) {
            if (b[at + i] != (byte) text.charAt(i)) return false;
        }
        return true;
    }
}
