package com.server.importing.read;

import com.server.service.PdfImportText;

import java.util.regex.Pattern;

/**
 * Whether a PDF's text layer can be used (plan §4, Stage 1):
 * <ul>
 *   <li><b>A scan:</b> fewer than {@value #FEW_CHARACTERS} characters on at least 80% of its pages,
 *       one of which draws a picture (or so much else that it is text turned into shapes);</li>
 *   <li><b>Junk text:</b> written in an old Hindi font that puts Devanagari shapes on Latin letters
 *       (Kruti Dev, DevLys, Chanakya…): by the font's name, or by its tell-tale letters
 *       ("fgUnh", "dk;Z", "yM+dk"); or text of which under 60% is letters of a known script
 *       (glyphs with no Unicode, private-use characters).</li>
 * </ul>
 * Either way, the pages are drawn and read by the vision model instead.
 */
final class PdfKind {

    /** A page with fewer characters than this (not counting spaces) has no real text layer. */
    static final int FEW_CHARACTERS = 25;

    /** Why the text can't be used. */
    enum Verdict { TEXT, SCANNED, LEGACY_FONT, GARBLED, EMPTY }

    /** Old Devanagari fonts that put their shapes on Latin letters. */
    private static final Pattern LEGACY_FONT = Pattern.compile(
            "(?i).*(kruti|devlys|dev-?lys|chanakya|walkman|shusha|aps-?dv|dvb-?tt|dv-?tt|akruti|shivaji|kritidev|kruti_dev).*");
    /** A Latin token as an old Hindi font writes words: a capital after a small letter, or ; ' [ ] ~ + inside. */
    private static final Pattern GLYPH_RUN = Pattern.compile("[a-z][A-Z]|[a-zA-Z][;'\\[\\]~+=|][a-zA-Z]|[a-zA-Z][;'\\]~][A-Z]?$");

    private PdfKind() {
    }

    static Verdict of(PdfImportText.Text text) {
        int pages = text.pages().size();
        if (pages == 0) return Verdict.EMPTY;
        int few = 0;
        boolean pictured = false;
        int characters = 0;
        for (PdfImportText.Page p : text.pages()) {
            characters += p.characters();
            if (p.characters() < FEW_CHARACTERS) {
                few++;
                pictured |= p.pictures() > 0 || p.drawn();
            }
        }
        if (few * 10 >= pages * 8 && pictured) return Verdict.SCANNED;
        if (characters == 0) return Verdict.EMPTY;
        for (PdfImportText.Page p : text.pages()) {
            for (String font : p.fonts()) if (LEGACY_FONT.matcher(font).matches()) return Verdict.LEGACY_FONT;
        }
        StringBuilder all = new StringBuilder();
        for (PdfImportText.Page p : text.pages()) {
            for (PdfImportText.Line l : p.lines()) {
                if (all.length() > 200_000) break;
                all.append(PdfTables.join(l, " ")).append('\n');
            }
        }
        return junk(all.toString());
    }

    /** TEXT, or why the text is junk (see the class comment). */
    static Verdict junk(String text) {
        int known = 0, unknown = 0;
        int latin = 0, k = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp < 0x80) {
                if (cp >= 'a' && cp <= 'z' || cp >= 'A' && cp <= 'Z') {
                    known++;
                    latin++;
                    if (cp == 'k') k++;
                }
                continue; // digits, spaces and ASCII punctuation say nothing
            }
            if (Character.isWhitespace(cp) || cp == 0x00A0 || cp == 0x20B9 /* ₹ */ || cp == 0x2013 || cp == 0x2014
                    || cp >= 0x2018 && cp <= 0x201D || cp == 0x2022 || cp == 0x2026 || cp == 0x00B7) continue;
            if (cp >= 0x0900 && cp <= 0x0DFF || cp >= 0xA8E0 && cp <= 0xA8FF || cp >= 0x1CD0 && cp <= 0x1CFF
                    || Character.isLetter(cp) && Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN && cp < 0x0250) {
                known++;
            } else {
                unknown++;
            }
        }
        if (known + unknown >= 30 && known * 10 < (known + unknown) * 6) return Verdict.GARBLED;

        // Kruti Dev and its kin: Latin letters standing for Devanagari shapes.
        int tokens = 0, runs = 0;
        for (String token : text.split("\\s+")) {
            if (token.length() < 3 || letters(token) < 2) continue;
            tokens++;
            if (GLYPH_RUN.matcher(token).find()) runs++;
        }
        if (tokens >= 10 && latin >= 50) {
            double share = (double) runs / tokens;
            double kShare = (double) k / latin;
            if (share >= 0.45 || share >= 0.2 && kShare >= 0.08) return Verdict.LEGACY_FONT;
        }
        return Verdict.TEXT;
    }

    private static int letters(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (Character.isLetter(s.charAt(i))) n++;
        return n;
    }

    /** The note for the owner when the pages are read from their pictures. */
    static String note(Verdict verdict) {
        return switch (verdict) {
            case SCANNED -> "This PDF is a scan: its pages are read from their pictures.";
            case LEGACY_FONT -> "This PDF's text is in an old Hindi font (such as Kruti Dev): its pages are read from"
                    + " their pictures.";
            case GARBLED -> "This PDF's text can't be read as letters: its pages are read from their pictures.";
            default -> "";
        };
    }
}
