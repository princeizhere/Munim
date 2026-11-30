package com.server.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Comparing names and bill numbers read from a photo with what's in Munim. Case, spaces and
 * punctuation never count ("M/s Sharma  Kirana." is "m s sharma kirana"); Hindi letters are kept.
 */
final class Names {

    private Names() {
    }

    /** "and" as a word, as "&" is punctuation: "Khandelwal and Sons" and "खंडेलवाल एंड संस" read as "Khandelwal & Sons". */
    private static final Set<String> AND = Set.of("and", "एंड", "और");

    /**
     * Lower case, every run of punctuation or spaces one space, the word "and" left out (as "&"
     * is), trimmed; "" for none.
     */
    static String key(String name) {
        String k = words(name);
        if (k.indexOf(' ') < 0) return k;
        StringBuilder out = new StringBuilder();
        for (String w : k.split(" ")) {
            if (AND.contains(Normalizer.normalize(w, Normalizer.Form.NFC))) continue;
            if (!out.isEmpty()) out.append(' ');
            out.append(w);
        }
        return out.isEmpty() ? k : out.toString();
    }

    /** The honorific "ji", as a word ("Sharma ji", "शर्मा जी") or on the end of one ("जीवनलालजी", "Kesulalji"). */
    private static final List<String> JI = List.of("जी", "jee", "ji");

    /**
     * A key ({@link #key}) without the honorific "ji": "जीवनलालजी पीपलकोठी" is "जीवनलाल पीपलकोठी",
     * "Kesulalji Bijaura" "kesulal bijaura", "Verma ji" "verma". Real registers write most names so
     * (30 Oct 2026). For close spellings only, never for picking a customer: "Balaji Traders" would
     * be "Bala Traders".
     */
    static String plain(String key) {
        if (key.isEmpty()) return key;
        StringBuilder out = new StringBuilder();
        for (String w : key.split(" ")) {
            String n = Normalizer.normalize(w, Normalizer.Form.NFC);
            for (String ji : JI) {
                if (n.equals(ji)) {
                    n = "";
                    break;
                }
                if (n.endsWith(ji) && n.codePointCount(0, n.length() - ji.length()) >= 3) {
                    n = n.substring(0, n.length() - ji.length());
                    break;
                }
            }
            if (n.isEmpty()) continue;
            if (!out.isEmpty()) out.append(' ');
            out.append(n);
        }
        return out.isEmpty() ? key : out.toString();
    }

    private static String words(String name) {
        if (name == null) return "";
        StringBuilder out = new StringBuilder();
        boolean space = false;
        for (int i = 0; i < name.length(); ) {
            int cp = name.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp) || Character.getType(cp) == Character.NON_SPACING_MARK
                    || Character.getType(cp) == Character.COMBINING_SPACING_MARK) {
                if (space && !out.isEmpty()) out.append(' ');
                space = false;
                out.appendCodePoint(Character.toLowerCase(cp));
            } else {
                space = true;
            }
        }
        return out.toString().toLowerCase(Locale.ROOT);
    }

    /**
     * Words written in front of a bill number that aren't part of it: "Bill 88", "no. 233",
     * "Inv-7", "बिल नं. 142" are bills 88, 233, 7 and 142. A series letter ("B-12") is kept.
     */
    private static final Set<String> REF_WORDS = Set.of(
            "bill", "bills", "no", "nos", "number", "num", "nr", "invoice", "inv", "receipt", "rcpt", "challan",
            "chalan", "memo", "voucher", "vch", "ref",
            "बिल", "नं", "नंबर", "नम्बर", "क्रमांक", "क्र", "सं", "संख्या", "रसीद", "चालान");

    /**
     * A bill number for comparing: letters and digits only, upper case, Hindi digits as 0-9, and
     * the words in front of the number left out. "#B-12", "b 12" and "B१२" are "B12"; "Bill 88",
     * "no. 88" and "८८" are "88".
     */
    static String refKey(String reference) {
        if (reference == null) return "";
        // Runs of letters (with their vowel signs) and of digits; anything else only separates them.
        List<String> runs = new ArrayList<>();
        List<Boolean> digits = new ArrayList<>();
        StringBuilder run = new StringBuilder();
        Boolean inDigits = null;
        for (int i = 0; i < reference.length(); ) {
            int cp = reference.codePointAt(i);
            i += Character.charCount(cp);
            Boolean kind = Character.isDigit(cp) ? Boolean.TRUE
                    : Character.isLetter(cp) || isMark(cp) ? Boolean.FALSE : null;
            if (kind != inDigits && !run.isEmpty()) {
                runs.add(run.toString());
                digits.add(inDigits);
                run.setLength(0);
            }
            inDigits = kind;
            if (kind == Boolean.TRUE) run.append(Character.digit(cp, 10));
            else if (kind == Boolean.FALSE) run.appendCodePoint(cp);
        }
        if (!run.isEmpty()) {
            runs.add(run.toString());
            digits.add(inDigits);
        }
        int first = 0;
        while (first < runs.size() && !digits.get(first) && digits.subList(first + 1, digits.size()).contains(true)
                && REF_WORDS.contains(Normalizer.normalize(runs.get(first), Normalizer.Form.NFC).toLowerCase(Locale.ROOT))) {
            first++;
        }
        StringBuilder out = new StringBuilder();
        for (int i = first; i < runs.size(); i++) out.append(runs.get(i).toUpperCase(Locale.ROOT));
        return out.toString();
    }

    /** A bill number as it is kept: its digits as 0-9 ("१४२" is "142"), the rest as written. */
    static String asciiDigits(String reference) {
        if (reference == null) return null;
        StringBuilder out = new StringBuilder(reference.length());
        for (int i = 0; i < reference.length(); ) {
            int cp = reference.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isDigit(cp)) out.append(Character.digit(cp, 10));
            else out.appendCodePoint(cp);
        }
        return out.toString();
    }

    private static boolean isMark(int cp) {
        int type = Character.getType(cp);
        return type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK;
    }

    /**
     * How alike two keys are, 0 to 1: the same is 1; one inside the other, word for word, 0.85;
     * otherwise the better of the spelling distance and the share of words in common, with a floor
     * of 0.65 when the first word (3+ letters) is the same ("Ramesh K." and "Ramesh Provision Store").
     */
    static double similarity(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        if (a.equals(b)) return 1;
        if ((" " + b + " ").contains(" " + a + " ") || (" " + a + " ").contains(" " + b + " ")) return 0.85;
        int longer = Math.max(a.length(), b.length());
        // Lengths this far apart can't spell alike (and long names aren't worth the distance's cost).
        double spelling = Math.abs(a.length() - b.length()) > longer * 0.4 || longer > 80 ? 0
                : 1.0 - (double) distance(a, b) / longer;
        Set<String> wa = new HashSet<>(Arrays.asList(a.split(" "))), wb = new HashSet<>(Arrays.asList(b.split(" ")));
        Set<String> both = new HashSet<>(wa);
        both.retainAll(wb);
        Set<String> any = new HashSet<>(wa);
        any.addAll(wb);
        double words = (double) both.size() / any.size();
        double score = Math.max(spelling, words);
        String fa = a.split(" ")[0], fb = b.split(" ")[0];
        if (fa.length() >= 3 && fa.equals(fb)) score = Math.max(score, 0.65);
        return score;
    }

    /** Letters are counted in this many buckets for {@link Sketch} (several letters can share one). */
    private static final int BUCKETS = 64;

    /**
     * A key ({@link #key}) with what {@link #mayBeClose} reads: its words, and how often its
     * letters come. Made once for a name, then compared with many.
     */
    record Sketch(String key, Set<String> words, int[] letters) {
        static Sketch of(String key) {
            int[] letters = new int[BUCKETS];
            for (int i = 0; i < key.length(); i++) letters[key.charAt(i) % BUCKETS]++;
            return new Sketch(key, new HashSet<>(Arrays.asList(key.split(" "))), letters);
        }
    }

    /**
     * Whether {@link #similarity} of two keys can be {@code floor} or more (0.6: a close spelling):
     * a quick test, never wrong when it says no, so most names are never compared letter by letter.
     * Without a word in common only the spelling distance can get there, and that is at least the
     * difference in length, and half the letters one has and the other hasn't.
     */
    static boolean mayBeClose(Sketch a, Sketch b, double floor) {
        for (String w : a.words()) if (b.words().contains(w)) return true;
        int longer = Math.max(a.key().length(), b.key().length());
        if (longer > 80) return false; // similarity doesn't spell names this long
        double edits = (1 - floor) * longer + 1e-9; // the most a spelling that close can be apart
        if (Math.abs(a.key().length() - b.key().length()) > edits) return false;
        int apart = 0;
        for (int i = 0; i < BUCKETS; i++) apart += Math.abs(a.letters()[i] - b.letters()[i]);
        return apart / 2.0 <= edits;
    }

    /** Levenshtein distance. */
    private static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }
}
