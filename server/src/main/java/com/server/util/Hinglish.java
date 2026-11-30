package com.server.util;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Hindi as the parsers and the catalogue read it: in English letters, spelt loosely.
 * <ul>
 *   <li>{@link #toRoman}: Devanagari written in English letters, the way Sarvam's translit mode and
 *       people typing Hinglish write it. "दो किलो आटा, एक मैगी और ढाई किलो चीनी।" is "do kilo aata,
 *       ek maggi aur dhaai kilo cheeni." OpenAI can transcribe Hindi in Devanagari; every transcript
 *       and every text the voice parsers read goes through this first, so the number, fraction and
 *       action words and a catalogue in English letters work whoever transcribed it. Deterministic,
 *       no model, microseconds; text with no Devanagari comes back as it is.</li>
 *   <li>{@link #loose}: a spelling for matching, so "aata" finds "Atta" and "cheeni" finds "Chini".
 *       products.loose_name (data.sql) is the same in SQL.</li>
 * </ul>
 */
public final class Hinglish {

    private Hinglish() {
    }

    // ═══════════════════════════════════════════════════════════════ Devanagari to English letters

    private static final char NUKTA = '़';
    private static final char HALANT = '्';
    private static final char ANUSVARA = 'ं';
    private static final char CHANDRABINDU = 'ँ';
    private static final char VISARGA = 'ः';
    private static final char VA = 'व';

    /** A vowel, as written at the end of a word (or before another vowel) and inside one: आटा is "aata". */
    private enum Vowel {
        A("a", "a"), AA("a", "aa"), I("i", "i"), II("i", "ee"), U("u", "u"), UU("u", "oo"),
        E("e", "e"), AI("ai", "ai"), O("o", "o"), AU("au", "au"), RI("ri", "ri"), LI("li", "li");

        final String end;
        final String inside;

        Vowel(String end, String inside) {
            this.end = end;
            this.inside = inside;
        }
    }

    private static final Map<Character, String> CONSONANTS = new HashMap<>();
    /** A consonant with a nukta: क़ q, ज़ z, फ़ f, ड़ d, ढ़ dh. */
    private static final Map<Character, String> WITH_NUKTA = new HashMap<>();
    private static final Map<Character, Vowel> VOWELS = new HashMap<>();
    private static final Map<Character, Vowel> SIGNS = new HashMap<>();

    static {
        String[] consonants = {
                "क", "k", "ख", "kh", "ग", "g", "घ", "gh", "ङ", "n", "च", "ch", "छ", "chh", "ज", "j", "झ", "jh", "ञ", "n",
                "ट", "t", "ठ", "th", "ड", "d", "ढ", "dh", "ण", "n", "त", "t", "थ", "th", "द", "d", "ध", "dh", "न", "n",
                "ऩ", "n", "प", "p", "फ", "ph", "ब", "b", "भ", "bh", "म", "m", "य", "y", "र", "r", "ऱ", "r", "ल", "l",
                "ळ", "l", "ऴ", "l", "व", "v", "श", "sh", "ष", "sh", "स", "s", "ह", "h"};
        for (int i = 0; i < consonants.length; i += 2) CONSONANTS.put(consonants[i].charAt(0), consonants[i + 1]);
        String[] nukta = {"क", "q", "ख", "kh", "ग", "g", "ज", "z", "ड", "d", "ढ", "dh", "फ", "f", "य", "y"};
        for (int i = 0; i < nukta.length; i += 2) WITH_NUKTA.put(nukta[i].charAt(0), nukta[i + 1]);

        Object[] vowels = {'अ', Vowel.A, 'आ', Vowel.AA, 'इ', Vowel.I, 'ई', Vowel.II, 'उ', Vowel.U, 'ऊ', Vowel.UU,
                'ऋ', Vowel.RI, 'ॠ', Vowel.RI, 'ऌ', Vowel.LI, 'ॡ', Vowel.LI, 'ऍ', Vowel.E, 'ऎ', Vowel.E, 'ए', Vowel.E,
                'ऐ', Vowel.AI, 'ऑ', Vowel.O, 'ऒ', Vowel.O, 'ओ', Vowel.O, 'औ', Vowel.AU, 'ॲ', Vowel.A, 'ऄ', Vowel.E};
        for (int i = 0; i < vowels.length; i += 2) VOWELS.put((Character) vowels[i], (Vowel) vowels[i + 1]);
        Object[] signs = {'ा', Vowel.AA, 'ि', Vowel.I, 'ी', Vowel.II, 'ु', Vowel.U, 'ू', Vowel.UU, 'ृ', Vowel.RI,
                'ॄ', Vowel.RI, 'ॢ', Vowel.LI, 'ॣ', Vowel.LI, 'ॅ', Vowel.E, 'ॆ', Vowel.E, 'े', Vowel.E, 'ै', Vowel.AI,
                'ॉ', Vowel.O, 'ॊ', Vowel.O, 'ो', Vowel.O, 'ौ', Vowel.AU};
        for (int i = 0; i < signs.length; i += 2) SIGNS.put((Character) signs[i], (Vowel) signs[i + 1]);
    }

    /**
     * Words spelt as Sarvam writes them, which the parsers know: numbers, fractions, units, price,
     * action and filler words, and a few staples and brands the letter-by-letter spelling gets
     * wrong (मैगी would be "maigi", वाला "waala", में "men").
     */
    private static final Map<String, String> WORDS = new HashMap<>();

    static {
        String[] words = {
                // Numbers (util/HindiNumberMap)
                "एक", "ek", "दो", "do", "तीन", "teen", "चार", "chaar", "पांच", "paanch", "पाँच", "paanch",
                "छह", "chhe", "छः", "chhe", "छे", "chhe", "सात", "saat", "आठ", "aath", "नौ", "nau", "दस", "das",
                "ग्यारह", "gyarah", "बारह", "barah", "तेरह", "terah", "चौदह", "chaudah", "पंद्रह", "pandrah",
                "पन्द्रह", "pandrah", "सोलह", "solah", "सत्रह", "satrah", "अठारह", "athrah", "उन्नीस", "unnis",
                "बीस", "bees", "इक्कीस", "ikkis", "बाईस", "bais", "तेईस", "teis", "चौबीस", "chaubis",
                "पच्चीस", "pachis", "छब्बीस", "chhabbis", "सत्ताईस", "sattais", "अट्ठाईस", "attais",
                "उनतीस", "untees", "तीस", "tees", "चालीस", "chalis", "पचास", "pachas", "साठ", "saath",
                "सत्तर", "sattar", "अस्सी", "assi", "नब्बे", "nabbe", "सौ", "sau", "हज़ार", "hazaar", "हजार", "hazaar",
                // Fractions (CommandParserService#normalizeFractions)
                "ढाई", "dhaai", "डेढ़", "dedh", "डेढ", "dedh", "सवा", "sawa", "पाव", "paav", "पौने", "paune",
                "साढ़े", "saade", "साढे", "saade", "आधा", "aadha", "आधी", "aadhi", "आधे", "aadhe",
                // Units
                "किलो", "kilo", "किग्रा", "kg", "केजी", "kg", "किलोग्राम", "kg", "ग्राम", "gram", "लीटर", "litre",
                "लिटर", "litre", "मिली", "ml", "एमएल", "ml", "पैकेट", "packet", "पैकेट्स", "packet", "पीस", "piece",
                "बोतल", "bottle", "बॉक्स", "box", "बैग", "bag",
                // Prices
                "रुपये", "rupaye", "रुपए", "rupaye", "रुपया", "rupaye", "रूपये", "rupaye", "रुपयों", "rupaye",
                "रु", "rs", "वाला", "wala", "वाली", "wali", "वाले", "wale", "रेट", "rate", "दाम", "daam", "भाव", "bhav",
                // Actions and fillers
                "डाल", "daal", "डालो", "daalo", "दे", "de", "दीजिए", "dijiye", "दीजिये", "dijiye", "रख", "rakh",
                "रखो", "rakho", "लगा", "laga", "लगाओ", "lagao", "हटा", "hata", "हटाओ", "hatao", "निकाल", "nikaal",
                "निकालो", "nikaalo", "काट", "kaat", "कैंसिल", "cancel", "वापस", "wapas", "क्वांटिटी", "quantity",
                "मात्रा", "maatra", "और", "aur", "भी", "bhi", "फिर", "phir", "भाई", "bhai", "भैया", "bhaiya",
                "में", "mein", "मे", "mein", "है", "hai", "हैं", "hain", "नहीं", "nahi", "बिल", "bill",
                "प्लीज़", "please", "प्लीज", "please", "ज़रा", "zara", "जरा", "zara", "ॐ", "om",
                // Staples and brands
                "आटा", "aata", "चीनी", "cheeni", "मैगी", "maggi", "चाय", "chai", "घी", "ghee", "चावल", "chawal",
                "दाल", "daal", "मंच", "munch", "किटकैट", "kitkat", "पारले", "parle", "बिस्कुट", "biscuit",
                "बिस्किट", "biscuit", "साबुन", "sabun", "डेयरी", "dairy", "मिल्क", "milk", "कोक", "coke",
                "चिप्स", "chips", "नूडल्स", "noodles", "आशीर्वाद", "aashirvaad", "टाटा", "tata", "अमूल", "amul",
                "नमक", "namak", "सॉल्ट", "salt", "शुगर", "sugar", "राइस", "rice", "ऑयल", "oil", "तेल", "tel"};
        for (int i = 0; i < words.length; i += 2) {
            WORDS.put(Normalizer.normalize(words[i], Normalizer.Form.NFC), words[i + 1]);
        }
    }

    /** Whether {@code text} has any Devanagari in it. */
    public static boolean hasDevanagari(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            if (devanagari(text.charAt(i))) return true;
        }
        return false;
    }

    /**
     * {@code text} with its Devanagari in English letters (lower case), its Devanagari digits as
     * 0-9 and a danda (।) as a full stop; the rest as it is. Null stays null.
     */
    public static String toRoman(String text) {
        if (!hasDevanagari(text)) return text;
        // NFC writes क़ as क + nukta, the one form read below.
        String s = Normalizer.normalize(text, Normalizer.Form.NFC);
        StringBuilder out = new StringBuilder(s.length() + 16);
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (letter(c)) {
                int start = i;
                while (i < s.length() && (letter(s.charAt(i)) || joiner(s.charAt(i)))) i++;
                out.append(word(s.substring(start, i).replace("‌", "").replace("‍", "")));
                continue;
            }
            if (c >= '०' && c <= '९') {
                out.append((char) ('0' + (c - '०')));
            } else if (c == '।' || c == '॥' || c == '॰') {
                out.append('.');
                // "आटा।मैगी": the words stay apart.
                if (i + 1 < s.length() && Character.isLetterOrDigit(s.charAt(i + 1))) out.append(' ');
            } else {
                out.append(c);
            }
            i++;
        }
        return out.toString();
    }

    private static boolean devanagari(char c) {
        return c >= 'ऀ' && c <= 'ॿ';
    }

    /** Part of a word: anything Devanagari but its digits, dandas and abbreviation sign. */
    private static boolean letter(char c) {
        return devanagari(c) && !(c >= '।' && c <= '॰');
    }

    private static boolean joiner(char c) {
        return c == '‌' || c == '‍';
    }

    /** One consonant with its vowel, or a vowel on its own ({@code base} 0). */
    private static final class Unit {
        final char base;
        final String sound;
        /** Null after a halant: the consonant joins the next one. */
        Vowel vowel;
        /** The vowel is the consonant's own "a"... */
        boolean inherent;
        /** ... and isn't said (see silentA). */
        boolean silent;
        /** An anusvara or chandrabindu after it, else 0. */
        char nasal;
        boolean visarga;

        Unit(char base, String sound, Vowel vowel) {
            this.base = base;
            this.sound = sound;
            this.vowel = vowel;
        }

        boolean consonant() {
            return base != 0;
        }

        boolean voiced() {
            return vowel != null && !silent;
        }
    }

    private static String word(String w) {
        if (w.isEmpty()) return w;
        String known = WORDS.get(w);
        if (known != null) return known;
        List<Unit> units = units(w);
        silentA(units);
        return spell(units);
    }

    private static List<Unit> units(String w) {
        List<Unit> units = new ArrayList<>();
        int i = 0;
        while (i < w.length()) {
            char c = w.charAt(i++);
            Unit last = units.isEmpty() ? null : units.get(units.size() - 1);
            if (CONSONANTS.containsKey(c)) {
                String sound = CONSONANTS.get(c);
                if (i < w.length() && w.charAt(i) == NUKTA) {
                    sound = WITH_NUKTA.getOrDefault(c, sound);
                    i++;
                }
                Unit u = new Unit(c, sound, Vowel.A);
                if (i < w.length() && w.charAt(i) == HALANT) {
                    u.vowel = null;
                    i++;
                } else if (i < w.length() && SIGNS.containsKey(w.charAt(i))) {
                    u.vowel = SIGNS.get(w.charAt(i++));
                } else {
                    u.inherent = true;
                }
                units.add(u);
            } else if (VOWELS.containsKey(c)) {
                units.add(new Unit((char) 0, "", VOWELS.get(c)));
            } else if (SIGNS.containsKey(c)) {
                units.add(new Unit((char) 0, "", SIGNS.get(c))); // a vowel sign with no consonant before it
            } else if ((c == ANUSVARA || c == CHANDRABINDU) && last != null) {
                last.nasal = c;
            } else if (c == VISARGA && last != null) {
                last.visarga = true;
            }
            // anything else (a stray nukta or halant, an avagraha, an accent mark) isn't said
        }
        return units;
    }

    /**
     * The consonants' own "a" that Hindi doesn't say: at the end of a word ("एक" is "ek", not
     * "eka"), unless after a joined र, य or व ("मित्र" is "mitra"); and between a vowel and a
     * consonant with a vowel ("नमकीन" is "namkeen"), from the end of the word back. Never in the
     * first syllable, nor when nasal ("संतरा" is "santra").
     */
    private static void silentA(List<Unit> units) {
        int n = units.size();
        if (n < 2) return;
        Unit last = units.get(n - 1);
        boolean joinedEnd = units.get(n - 2).vowel == null && (last.base == 'र' || last.base == 'य' || last.base == VA);
        if (last.inherent && last.nasal == 0 && !last.visarga && !joinedEnd) last.silent = true;
        for (int i = n - 2; i >= 1; i--) {
            Unit u = units.get(i);
            if (!u.inherent || u.nasal != 0 || u.visarga) continue;
            Unit before = units.get(i - 1);
            Unit after = units.get(i + 1);
            if (before.voiced() && after.consonant() && after.voiced()) u.silent = true;
        }
    }

    private static String spell(List<Unit> units) {
        StringBuilder out = new StringBuilder();
        int n = units.size();
        for (int k = 0; k < n; k++) {
            Unit u = units.get(k);
            Unit next = k + 1 < n ? units.get(k + 1) : null;
            if (u.base == VA) {
                // व: "w" inside a word ("sawa", "chawal") and after a joined consonant ("sweet"),
                // "v" with nothing after it ("paav") and before i or e ("devi").
                Unit before = k > 0 ? units.get(k - 1) : null;
                boolean joined = before != null && before.vowel == null;
                boolean v = !joined && (!u.voiced() || u.vowel == Vowel.I || u.vowel == Vowel.II || u.vowel == Vowel.E);
                out.append(v ? "v" : "w");
            } else {
                out.append(u.sound);
            }
            if (u.voiced()) {
                boolean inside = next != null && next.consonant();
                if (n == 1 && !u.consonant()) inside = true; // "आ" on its own is "aa"
                if (u.nasal != 0 && next == null && u.vowel == Vowel.AA) inside = true; // "हाँ" is "haan"
                out.append(inside ? u.vowel.inside : u.vowel.end);
            }
            if (u.nasal != 0) {
                boolean lips = u.nasal == ANUSVARA && next != null && next.base >= 'प' && next.base <= 'म';
                out.append(lips ? 'm' : 'n');
            }
            if (u.visarga) out.append('h');
        }
        return out.toString();
    }

    // ═══════════════════════════════════════════════════════════════ Loose spelling

    private static final Pattern DOUBLED = Pattern.compile("([a-z])\\1+");
    private static final Pattern NOT_LETTER_OR_DIGIT = Pattern.compile("[^a-z0-9]+");

    /**
     * A name spelt loosely, so Hinglish and English spellings meet: lower case, "ee" as i, "oo" as
     * u, w as v, ph as f, a doubled letter once, anything but a-z and 0-9 a space. "aata" and
     * "Atta" are both "ata", "cheeni" and "Chini (Sugar)" "chini" and "chini sugar", "Maggi" is
     * "magi". The same steps as products.loose_name (data.sql), in the same order.
     */
    public static String loose(String text) {
        if (text == null) return "";
        String s = text.toLowerCase(Locale.ROOT)
                .replace("ee", "i").replace("oo", "u").replace("w", "v").replace("ph", "f");
        s = DOUBLED.matcher(s).replaceAll("$1");
        return NOT_LETTER_OR_DIGIT.matcher(s).replaceAll(" ").trim();
    }
}
