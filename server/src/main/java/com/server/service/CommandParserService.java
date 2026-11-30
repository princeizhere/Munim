package com.server.service;

import com.server.dto.voice.VoiceCommandResponse;
import com.server.model.Product;
import com.server.repository.ProductRepository;
import com.server.util.Amounts;
import com.server.util.HindiNumberMap;
import com.server.util.Hinglish;
import com.server.util.Quantities;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class CommandParserService {

    /**
     * The longest command parsed: a few items said in one go is well under this. Longer text
     * (typed into the API, or a socket that never pauses) is refused, never parsed: each step
     * below scans the text, some of them more than once.
     */
    public static final int MAX_COMMAND_CHARS = 500;

    private static final String TOO_LONG = "That's too long. Say a few items at a time.";

    /**
     * Catalogue lookups one command may make, with its alternatives, or one interim match (each
     * runs over the firm's whole catalogue). An item is mostly found in one or two; one found
     * nowhere takes up to 4 + 4 x MAX_NAME_WORDS. Past this, the items not found yet stay
     * unmatched (and add nothing to the bill). A model's answer gets 4 per item if that's more.
     */
    static final int MAX_LOOKUPS = 100;
    /** A name's words tried one by one: its longest different words of 3 letters or more, at most this many. */
    static final int MAX_NAME_WORDS = 6;

    private final ProductRepository productRepository;

    // Action keywords mapping
    private static final Set<String> ADD_KEYWORDS = Set.of(
            "add", "daal", "dal", "daalo", "rakh", "rakho", "lagao", "laga", "put"
    );

    /** Take a product off the bill: "remove", "maggi hatao", "hata do", "nikal do", "kaat do", "cancel". */
    private static final Set<String> REMOVE_KEYWORDS = Set.of(
            "remove", "hata", "hatao", "nikal", "nikalo", "delete",
            "hatado", "hataiye", "hatana", "nikaal", "nikaalo", "nikaldo", "nikaliye", "kaat", "kaato", "cancel"
    );

    private static final Set<String> REMOVE_LAST_KEYWORDS = Set.of(
            "undo", "wapas", "last hatao", "pichla hatao"
    );

    /** "the last one": with a remove word ("pichla wala hatao", "remove last") it's an undo. */
    private static final Set<String> LAST_WORDS = Set.of(
            "last", "pichla", "pichhla", "pichli", "aakhri", "akhri", "aakhiri"
    );

    /** "maggi ki quantity paanch karo": the line's quantity is set to the number, not added to. */
    private static final Set<String> QUANTITY_NOUNS = Set.of("quantity", "qty", "matra", "maatra");

    /** With a CHANGE_VERB ("maggi ka rate das karo", "change price"): the line's price is changed. */
    private static final Set<String> PRICE_NOUNS = Set.of(
            "rate", "price", "daam", "bhav", "bhaav", "keemat", "kimat"
    );

    private static final Set<String> CHANGE_VERBS = Set.of(
            "karo", "kar", "kardo", "kariye", "karna", "change", "badlo", "badal", "badaldo", "set", "update", "make"
    );

    private static final Set<String> PRICE_KEYWORDS = Set.of(
            "rupaye", "rupee", "rupees", "rs", "rupaiye", "price", "rate",
            "daam", "bhav", "bhaav", "keemat", "kimat"
    );

    private static final Set<String> PRICE_SUFFIXES = Set.of(
            "wala", "wali", "wale"
    );

    private static final Set<String> QUANTITY_UNITS = Set.of(
            "kilo", "kg", "packet", "piece", "pieces", "pc", "pcs",
            "bottle", "box", "bag", "litre", "liter", "ml", "gram", "gm"
    );

    private static final Set<String> NOISE_WORDS = Set.of(
            "please", "bhai", "bhaiya", "dena", "de", "kar", "mein",
            "ka", "ki", "ke", "aur", "and", "the", "a", "me", "mujhe",
            "ek", "one", "bill", "billing", "to", "toh", "hai", "hain", "ko"
    );

    /**
     * Pack sizes ("250 gram", "500 ml", "Fortune tel 1 litre"): the number before one is never
     * the quantity, except litres said before the product ("dedh litre tel" is 1.5 litres).
     */
    private static final Set<String> SIZE_UNITS = Set.of(
            "gram", "gm", "ml", "litre", "liter"
    );

    /** Loose goods are sold by these: "paav kilo" is 0.25, a "litre" said before the product a quantity. */
    private static final Set<String> LOOSE_UNITS = Set.of("kilo", "kg", "litre", "liter");

    /** Fractions said as words: "aadha kilo" 0.5, "dedh" 1.5, "dhai kilo" 2.5. */
    private static final Map<String, BigDecimal> FRACTION_WORDS = Map.ofEntries(
            Map.entry("aadha", new BigDecimal("0.5")), Map.entry("aadhi", new BigDecimal("0.5")),
            Map.entry("aadhe", new BigDecimal("0.5")), Map.entry("adha", new BigDecimal("0.5")),
            Map.entry("adhi", new BigDecimal("0.5")),
            Map.entry("dedh", new BigDecimal("1.5")), Map.entry("derh", new BigDecimal("1.5")),
            Map.entry("dhai", new BigDecimal("2.5")), Map.entry("dhaai", new BigDecimal("2.5")),
            Map.entry("adhai", new BigDecimal("2.5")), Map.entry("adhaai", new BigDecimal("2.5")));

    /** "saade teen" 3.5: half more than the number after it. */
    private static final Set<String> SAADE = Set.of("saade", "sade", "saadhe", "sadhe");
    /** "sawa do" 2.25, a quarter more; "sawa kilo" on its own is 1.25. */
    private static final Set<String> SAWA = Set.of("sawa", "sava", "swa");
    /** "paune do" 1.75, a quarter less; "paune kilo" on its own is 0.75. */
    private static final Set<String> PAUNE = Set.of("paune", "pone", "paun");
    /** "paav kilo" 0.25 (only before kilo or litre: "pav" alone is bread). */
    private static final Set<String> PAAV = Set.of("paav", "pav", "pao", "paao");
    /** "dedh sau" 150, "dhai hazaar" 2500. */
    private static final Map<String, Integer> MULTIPLIERS = Map.of(
            "sau", 100, "hazaar", 1000, "hazar", 1000, "hajaar", 1000);

    /**
     * The "do" that ends a request ("daal do", "de do", "kar do": put it in, give it, do it)
     * is the imperative, not the number 2. The verb stays (it may say add or remove).
     */
    private static final Pattern IMPERATIVE_DO = Pattern.compile(
            "\\b(daal|dal|de|kar|rakh|laga|hata|nikal|nikaal|kaat|badal|jod|likh)\\s+do\\b");

    /** "teen sau" (3 x 100), "do hazaar" (2 x 1000): a number word or digits before sau/hazaar. */
    private static final Pattern HUNDREDS = Pattern.compile(
            "\\b([a-z]+|\\d{1,2})\\s+(sau|hazaar|hazar|hajaar)\\b");

    /** Number words longest first, so "do sau" becomes 200 before "do" and "sau" are read alone. */
    private static final List<Map.Entry<String, Integer>> NUMBER_WORDS = HindiNumberMap.getAll().entrySet().stream()
            .filter(e -> e.getValue() > 0)
            .sorted(Comparator.comparingInt((Map.Entry<String, Integer> e) -> e.getKey().length()).reversed())
            .toList();

    /**
     * A wholesale order can be hundreds of units; above this, a number on its own is more
     * likely a misheard price or code than a quantity, and isn't taken as one.
     */
    private static final BigDecimal MAX_QUANTITY = BigDecimal.valueOf(10_000);

    // All words that should be stripped when extracting product name
    private static final Set<String> ALL_STRIP_WORDS;
    static {
        Set<String> s = new HashSet<>();
        s.addAll(ADD_KEYWORDS);
        s.addAll(REMOVE_KEYWORDS);
        s.addAll(NOISE_WORDS);
        s.addAll(PRICE_KEYWORDS);
        s.addAll(PRICE_SUFFIXES);
        s.addAll(QUANTITY_UNITS);
        s.addAll(QUANTITY_NOUNS);
        // Verbs that never name a product ("set" and "make" can: "Set Wet").
        s.addAll(Set.of("karo", "kardo", "kariye", "karna", "change", "badlo", "badal", "badaldo", "update"));
        ALL_STRIP_WORDS = Collections.unmodifiableSet(s);
    }

    // Separators that split multi-product commands: "aur", "and", "phir", "then", "also", "uske baad"
    private static final Pattern MULTI_SPLIT = Pattern.compile(
            "\\b(?:aur|and|phir|then|also|uske\\s+baad|plus|saath\\s+mein)\\b",
            Pattern.CASE_INSENSITIVE
    );

    /** A comma or a full stop between words ("do kilo aata, ek maggi", as OpenAI writes): see {@link #segments}. */
    private static final Pattern CLAUSE_SPLIT = Pattern.compile("(?:,|(?<!\\d)\\.)\\s+");

    // Detects variant pattern: "kitkat 5 wala 2 10 wala 2" — multiple <price> wala <qty> groups.
    // A match only starts where a number does (not inside a run of digits), and the possessive
    // quantifiers never give digits back: a long run of digits with no "wala" after it is
    // scanned once, not once per digit (which took time growing with the square of its length).
    private static final Pattern VARIANT_PATTERN = Pattern.compile(
            "(?<!\\d)(\\d++(?:\\.\\d++)?)\\s*+(?:wala|wali|wale)(?:\\s++(\\d++(?:\\.\\d++)?))?");

    // Fuzzy-match thresholds for pg_trgm word_similarity (0..1). Lower = guess harder.
    // We deliberately favour recall: a close guess the shopkeeper can fix beats
    // silently dropping a spoken item off the bill. Price still disambiguates variants.
    private static final double SIMILARITY_THRESHOLD = 0.2;     // normal similarity cascade
    private static final double LAST_RESORT_SIMILARITY = 0.12;  // final catch-all before giving up

    /**
     * Splits "kitkat 5 wala 2 10 wala 2" into ["kitkat 5 wala 2", "kitkat 10 wala 2"]
     * by detecting repeated price-wala-qty patterns and carrying the product name forward.
     * Returns null if no variant pattern detected (falls through to normal splitting).
     */
    private List<String> splitVariants(String text) {
        String normalized = text.toLowerCase().trim();
        List<int[]> matches = new ArrayList<>(); // [start, end] of each variant group

        Matcher m = VARIANT_PATTERN.matcher(normalized);
        while (m.find()) {
            matches.add(new int[]{m.start(), m.end()});
        }

        // Need at least 2 variant groups for this to apply
        if (matches.size() < 2) return null;

        // Product name = everything before the first price pattern
        String productPrefix = normalized.substring(0, matches.get(0)[0]).trim();
        if (productPrefix.isEmpty()) return null;

        // Extract each variant segment
        List<String> variants = new ArrayList<>();
        for (int i = 0; i < matches.size(); i++) {
            int start = matches.get(i)[0];
            int end = (i + 1 < matches.size()) ? matches.get(i + 1)[0] : normalized.length();
            String variantPart = normalized.substring(start, end).trim();
            variants.add(productPrefix + " " + variantPart);
        }

        return variants;
    }

    public List<VoiceCommandResponse> parseCommandWithAlternatives(String text, List<String> alternatives, Long shopId) {
        if (text == null || text.isBlank()) {
            return List.of(VoiceCommandResponse.builder()
                    .action("UNKNOWN").originalText(text).matched(false).message("Empty command").build());
        }
        if (text.length() > MAX_COMMAND_CHARS) return List.of(tooLong());
        // Hindi in Devanagari (an OpenAI transcript can be) in English letters, as Sarvam writes it.
        text = Hinglish.toRoman(text);
        // Alternatives are other hearings of the same words: as long, and only a few (none missing).
        if (alternatives != null) {
            alternatives = alternatives.stream()
                    .filter(a -> a != null && a.length() <= MAX_COMMAND_CHARS)
                    .limit(10)
                    .map(Hinglish::toRoman)
                    .toList();
        }
        Lookups lookups = new Lookups(MAX_LOOKUPS);

        // Pre-normalize Hindi number words to digits in text and alternatives
        String normalizedText = normalizeHindiNumbers(editVerbHeardAsCrore(text.toLowerCase().trim()));
        if (alternatives != null) {
            alternatives = alternatives.stream()
                    .map(a -> normalizeHindiNumbers(a.toLowerCase().trim()))
                    .toList();
        }

        // First: check for variant shorthand pattern (e.g., "kitkat 5 wala 2 10 wala 2")
        List<String> variants = splitVariants(normalizedText);
        if (variants != null) {
            String implied = impliedAction(variants);
            List<VoiceCommandResponse> results = new ArrayList<>();
            for (String variant : variants) {
                VoiceCommandResponse response = parseCommand(variant, shopId, implied, lookups);
                // If not matched, try alternatives with same variant split
                if (!response.isMatched() && alternatives != null) {
                    for (String alt : alternatives) {
                        List<String> altVariants = splitVariants(alt);
                        if (altVariants != null) {
                            for (String altV : altVariants) {
                                VoiceCommandResponse altR = parseCommand(altV, shopId, implied, lookups);
                                if (altR.isMatched()) {
                                    altR.setOriginalText(variant);
                                    response = altR;
                                    break;
                                }
                            }
                        }
                        if (response.isMatched()) break;
                    }
                }
                results.add(response);
            }
            return results;
        }

        // Normal flow: split into segments on "aur", "and", "phir", etc. (and commas between items)
        String[] segments = segments(normalizedText);
        // A segment that names no action does what the others ask: "maggi aur parle hatao" removes both.
        String implied = impliedAction(Arrays.asList(segments));

        // Also split alternatives the same way
        List<String[]> altSegmentsList = new ArrayList<>();
        if (alternatives != null) {
            for (String alt : alternatives) {
                if (alt != null && !alt.isBlank()) {
                    altSegmentsList.add(segments(alt));
                }
            }
        }

        List<VoiceCommandResponse> results = new ArrayList<>();

        for (int idx = 0; idx < segments.length; idx++) {
            String segment = segments[idx].trim();
            if (segment.isEmpty()) continue;

            // Try this segment
            VoiceCommandResponse response = parseCommand(segment, shopId, implied, lookups);

            // If not matched, try the same-index segment from each alternative
            if (!response.isMatched()) {
                for (String[] altSegments : altSegmentsList) {
                    if (idx < altSegments.length) {
                        String altSegment = altSegments[idx].trim();
                        if (!altSegment.isEmpty() && !altSegment.equalsIgnoreCase(segment)) {
                            VoiceCommandResponse altResponse = parseCommand(altSegment, shopId, implied, lookups);
                            if (altResponse.isMatched()) {
                                altResponse.setOriginalText(segment);
                                response = altResponse;
                                break;
                            }
                        }
                    }
                }
            }

            results.add(response);
        }

        return results.isEmpty()
                ? List.of(VoiceCommandResponse.builder()
                    .action("UNKNOWN").originalText(text).matched(false).message("Empty command").build())
                : results;
    }

    /**
     * A command's items: split on "aur", "and", "phir"..., and at a comma or full stop when each
     * part names a product ("do kilo aata, ek maggi" is two items; "maggi, 10 wala" and "maggi rs.
     * 10" stay one).
     */
    private String[] segments(String text) {
        List<String> out = new ArrayList<>();
        for (String part : MULTI_SPLIT.split(text)) {
            String[] clauses = CLAUSE_SPLIT.split(part.trim());
            boolean items = clauses.length > 1
                    && Arrays.stream(clauses).noneMatch(c -> extractProductName(normalize(c)).isEmpty());
            if (items) out.addAll(Arrays.asList(clauses));
            else out.add(part);
        }
        return out.toArray(String[]::new);
    }

    public VoiceCommandResponse parseCommand(String text, Long shopId) {
        if (text != null && text.length() > MAX_COMMAND_CHARS) return tooLong();
        return parseCommand(Hinglish.toRoman(text), shopId, "ADD", new Lookups(MAX_LOOKUPS));
    }

    /** The answer to a command over MAX_COMMAND_CHARS: nothing is parsed from it. */
    private static VoiceCommandResponse tooLong() {
        return VoiceCommandResponse.builder()
                .action("UNKNOWN")
                .matched(false)
                .message(TOO_LONG)
                .build();
    }

    /**
     * One segment of a command; {@code implied} is its action when it names none (see impliedAction).
     * Its product is looked up within what the command has left of its {@code lookups}.
     */
    private VoiceCommandResponse parseCommand(String text, Long shopId, String implied, Lookups lookups) {
        if (text == null || text.isBlank()) {
            return VoiceCommandResponse.builder()
                    .action("UNKNOWN")
                    .originalText(text)
                    .matched(false)
                    .message("Empty command")
                    .build();
        }

        // Lower case, no punctuation, Hindi number words as digits
        String normalized = normalize(text);

        // Detect action; remove last / undo needs no product
        String named = detectAction(normalized);
        if ("REMOVE_LAST".equals(named)) {
            return VoiceCommandResponse.builder()
                    .action("REMOVE_LAST")
                    .originalText(text)
                    .matched(true)
                    .message("Remove last item from bill")
                    .build();
        }
        String action = named != null ? named : implied;

        // Extract product name (remove action words, numbers, price indicators, noise)
        String productName = extractProductName(normalized);

        // Fuzzy match product against DB (every active product, price-aware; a new price
        // being set says nothing about which product it is). Matched first, so that a number
        // said as part of its name ("five star" is 5 Star) is left out of what is read next.
        Product matchedProduct = fuzzyMatchProduct(productName, shopId,
                "EDIT_PRICE".equals(action) ? null : extractPrice(normalized), lookups, true);
        String numbers = matchedProduct == null ? normalized : withoutNameNumber(normalized, matchedProduct.getName());

        // Extract numeric price (near "rupaye", "rs", number patterns)
        BigDecimal price = extractPrice(numbers);

        // Extract quantity
        BigDecimal quantity = extractQuantity(numbers);

        // A price change: the new price is the number by the price word ("rate 12"), never a quantity.
        if ("EDIT_PRICE".equals(action) && price == null) {
            String said = changedPrice(numbers);
            if (said != null) {
                price = priceOf(said);
                quantity = extractQuantity(numbers.replaceFirst("(?<![\\d.])" + Pattern.quote(said) + "(?![\\d.])", " "));
            }
        }

        // A change with no number said ("maggi ka rate badlo") can't be made: nothing is guessed.
        boolean noNumber = ("EDIT_PRICE".equals(action) && price == null)
                || ("EDIT_QTY".equals(action) && !numbers.matches(".*\\d.*"));
        if (noNumber) {
            return VoiceCommandResponse.builder()
                    .action("UNKNOWN")
                    .productName(productName)
                    .originalText(text)
                    .matched(false)
                    .message("Say the new " + ("EDIT_PRICE".equals(action) ? "rate" : "quantity"))
                    .build();
        }

        boolean matched = matchedProduct != null;
        if (!"EDIT_PRICE".equals(action)) price = spokenPrice(price, matchedProduct);

        String message = buildMessage(action, matched ? matchedProduct.getName() : productName,
                quantity, price, matched);

        return VoiceCommandResponse.builder()
                .action(action)
                .productName(productName)
                .productId(matched ? matchedProduct.getId() : null)
                .matchedName(matched ? matchedProduct.getName() : null)
                .quantity(quantity)
                .price(price)
                .originalText(text)
                .matched(matched)
                .message(message)
                .build();
    }

    /**
     * The action a segment's words name (normalized text), or null when they name none: a bare
     * "paanch maggi" is an add. REMOVE_LAST: an undo ("undo", "wapas", "pichla hatao", "remove last").
     * EDIT_QTY: "maggi ki quantity paanch karo". EDIT_PRICE: "maggi ka rate das karo".
     * A remove word wins over the rest; an add word over a change.
     */
    private static String detectAction(String normalized) {
        for (String keyword : REMOVE_LAST_KEYWORDS) {
            if (normalized.contains(keyword)) return "REMOVE_LAST";
        }
        List<String> words = Arrays.asList(normalized.split("\\s+"));
        if (words.stream().anyMatch(REMOVE_KEYWORDS::contains)) {
            return words.stream().anyMatch(LAST_WORDS::contains) ? "REMOVE_LAST" : "REMOVE";
        }
        if (words.stream().anyMatch(ADD_KEYWORDS::contains)) return "ADD";
        if (words.stream().anyMatch(QUANTITY_NOUNS::contains)) return "EDIT_QTY";
        if (words.stream().anyMatch(PRICE_NOUNS::contains) && words.stream().anyMatch(CHANGE_VERBS::contains)) {
            return "EDIT_PRICE";
        }
        return null;
    }

    /** The actions a command's segments name (null for one that names none). */
    private List<String> segmentActions(List<String> segments) {
        List<String> actions = new ArrayList<>();
        for (String segment : segments) {
            if (segment == null || segment.isBlank()) continue;
            actions.add(detectAction(normalize(segment)));
        }
        return actions;
    }

    /**
     * The action of a command's segments that name none: when the ones that do all ask for the
     * same remove or change ("maggi aur parle hatao" removes both), that; otherwise an add.
     */
    private String impliedAction(List<String> segments) {
        Set<String> named = new HashSet<>(segmentActions(segments));
        named.remove(null);
        if (named.size() == 1) {
            String only = named.iterator().next();
            if (only.equals("REMOVE") || only.equals("EDIT_QTY") || only.equals("EDIT_PRICE")) return only;
        }
        return "ADD";
    }

    /**
     * What the LLM path does with the items it reads from this spoken text: the LLM reads products,
     * quantities and prices, never the action, so the action comes from the words said, as the
     * regex parser reads them. "ADD" when they ask for nothing else; "REMOVE" when all they ask is
     * to take products off ("remove maggi", "maggi aur parle hatao"). Null when they ask for
     * anything else (an undo, a quantity or price change, or different things in one breath):
     * {@link #parseCommandWithAlternatives} reads those, segment by segment, instead.
     */
    public String llmAction(String text) {
        if (text == null || text.isBlank()) return "ADD";
        if (text.length() > MAX_COMMAND_CHARS) return null; // never sent to the LLM; the regex parser refuses it
        text = Hinglish.toRoman(text);
        Set<String> named = new HashSet<>(segmentActions(Arrays.asList(MULTI_SPLIT.split(normalize(text)))));
        named.remove(null);
        if (named.isEmpty() || named.equals(Set.of("ADD"))) return "ADD";
        if (named.equals(Set.of("REMOVE"))) return "REMOVE";
        return null;
    }

    /** The new price in a price change: the number next to a price word ("rate 12"), else the only number said. */
    private static String changedPrice(String text) {
        String[] words = text.split("\\s+");
        List<String> numbers = new ArrayList<>();
        for (int i = 0; i < words.length; i++) {
            if (!words[i].matches("\\d+(?:\\.\\d+)?")) continue;
            numbers.add(words[i]);
            if ((i > 0 && PRICE_KEYWORDS.contains(words[i - 1]))
                    || (i + 1 < words.length && PRICE_KEYWORDS.contains(words[i + 1]))) {
                return words[i];
            }
        }
        return numbers.size() == 1 ? numbers.get(0) : null;
    }

    private BigDecimal extractPrice(String text) {
        // Pattern: number followed by rupaye/rs/rupees
        Pattern pricePattern = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(?:rupaye|rupee|rupees|rs|rupaiye)");
        Matcher m = pricePattern.matcher(text);
        if (m.find()) {
            return priceOf(m.group(1));
        }

        // Pattern: rupaye/rs followed by number
        Pattern pricePattern2 = Pattern.compile("(?:rupaye|rupee|rupees|rs|rupaiye)\\s*(\\d+(?:\\.\\d+)?)");
        m = pricePattern2.matcher(text);
        if (m.find()) {
            return priceOf(m.group(1));
        }

        // Pattern: "X wala/wali"
        Pattern walaPattern = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(?:wala|wali|wale)");
        m = walaPattern.matcher(text);
        if (m.find()) {
            return priceOf(m.group(1));
        }

        return null;
    }

    /**
     * A price said, as a bill line takes it: to the paisa, and none above Amounts.MAX_LINE (a
     * misheard number, which the bill couldn't be saved with), as a model's price is (ParsedItem#tidyPrice).
     */
    private static BigDecimal priceOf(String digits) {
        BigDecimal price = new BigDecimal(digits);
        if (price.compareTo(Amounts.MAX_LINE) > 0) return null;
        return price.scale() > 2 ? price.setScale(2, RoundingMode.HALF_UP) : price;
    }

    private BigDecimal extractQuantity(String text) {
        String[] words = text.split("\\s+");

        // Check for Hindi number words (skip "ek"/"one" as they're noise — default is 1 anyway)
        for (String word : words) {
            if (PRICE_KEYWORDS.contains(word) || PRICE_SUFFIXES.contains(word)) continue;
            if (HindiNumberMap.isNumber(word)) {
                Integer num = HindiNumberMap.getNumber(word);
                if (num != null && num > 1 && BigDecimal.valueOf(num).compareTo(MAX_QUANTITY) <= 0) {
                    return BigDecimal.valueOf(num);
                }
            }
        }

        // A price said with its number ("10.50 rupaye", "rs 100", "5 wala") is never the
        // quantity; the quantity is told from it by these words, not by how big it is.
        String rest = withoutPrices(text);

        // Check for number + unit pattern: "2 kg", "2.5 kg", "5 packet"
        Pattern unitQtyPattern = Pattern.compile("(?<![\\d.])(\\d{1,9}(?:\\.\\d+)?)\\s*(?:kilo|kg|packet|piece|pieces|pc|pcs|bottle|box|bag)");
        Matcher m = unitQtyPattern.matcher(rest);
        if (m.find()) {
            BigDecimal num = quantityOf(m.group(1));
            if (num != null) return num;
        }

        // The first number standing on its own ("60 maggi", "maggi 120", "haldi 2.5"), unless a
        // price word or a pack size is next to it ("rate 50", "50 rate", "250 gram"). Litres said
        // before the product are its quantity ("1.5 litre tel"), after it its pack size.
        String[] restWords = rest.trim().split("\\s+");
        boolean productSaid = false;
        for (int i = 0; i < restWords.length; i++) {
            if (!restWords[i].matches("\\d{1,9}(?:\\.\\d+)?")) {
                if (!restWords[i].isEmpty() && !ALL_STRIP_WORDS.contains(restWords[i])) productSaid = true;
                continue;
            }
            BigDecimal num = quantityOf(restWords[i]);
            if (num == null) continue;
            String before = i > 0 ? restWords[i - 1] : "";
            String after = i + 1 < restWords.length ? restWords[i + 1] : "";
            boolean looseLitres = !productSaid && LOOSE_UNITS.contains(after);
            if (PRICE_KEYWORDS.contains(before) || PRICE_KEYWORDS.contains(after)
                    || PRICE_SUFFIXES.contains(after) || (SIZE_UNITS.contains(after) && !looseLitres)) continue;
            return num;
        }

        return BigDecimal.ONE;
    }

    /** A number said as a quantity: above 0, at most {@link #MAX_QUANTITY} and 3 decimals; else null. */
    private static BigDecimal quantityOf(String digits) {
        BigDecimal num = new BigDecimal(digits);
        if (num.signum() <= 0 || num.compareTo(MAX_QUANTITY) > 0 || Quantities.decimals(num) > Quantities.MAX_SCALE) return null;
        return num;
    }

    /**
     * The text without a number said as part of the product's name, so it is read as neither the
     * quantity nor the price: in "5 star 5 wala 10" for 5 Star, the first 5. That is a number said
     * just before a word that comes just after the same number in the product's name, both spelt
     * loosely ("5 staar" too). The text as it is when there is none.
     */
    private static String withoutNameNumber(String text, String productName) {
        String[] name = Hinglish.loose(productName).split(" ");
        String[] words = text.split("\\s+");
        for (int i = 0; i + 1 < words.length; i++) {
            if (!words[i].matches("\\d+(?:\\.\\d+)?")) continue;
            String next = Hinglish.loose(words[i + 1]);
            for (int j = 0; j + 1 < name.length; j++) {
                if (name[j].equals(words[i]) && name[j + 1].equals(next)) {
                    List<String> rest = new ArrayList<>(Arrays.asList(words));
                    rest.remove(i);
                    return String.join(" ", rest);
                }
            }
        }
        return text;
    }

    /** The text without its prices: "10.50 rupaye", "rs 100", "5 wala". */
    private static String withoutPrices(String text) {
        return text
                .replaceAll("\\d+(?:\\.\\d+)?\\s*(?:rupaye|rupee|rupees|rs|rupaiye)", "")
                .replaceAll("(?:rupaye|rupee|rupees|rs|rupaiye)\\s*\\d+(?:\\.\\d+)?", "")
                .replaceAll("\\d+(?:\\.\\d+)?\\s*(?:wala|wali|wale)", "");
    }

    /** A command as the parser reads it: see stripPunctuation and normalizeHindiNumbers. */
    private String normalize(String text) {
        return normalizeHindiNumbers(stripPunctuation(text));
    }

    /**
     * Lower case, one space between words, and no punctuation, except a decimal point
     * inside a number: "Maggi 10.50 rupaye, 2." is "maggi 10.50 rupaye 2".
     */
    private static String stripPunctuation(String text) {
        return text.toLowerCase().trim()
                .replaceAll("(?<!\\d)\\.|\\.(?!\\d)", "")
                .replaceAll("[,!?]", "")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private String extractProductName(String text) {
        // Remove price patterns first
        String cleaned = withoutPrices(text).trim();

        String[] words = cleaned.split("\\s+");
        List<String> productWords = new ArrayList<>();

        for (String word : words) {
            if (word.isEmpty()) continue;

            // Skip action/noise/indicator words
            if (ALL_STRIP_WORDS.contains(word)) continue;

            // Skip pure numbers
            if (word.matches("\\d+(\\.\\d+)?")) continue;

            // Skip Hindi number words
            if (HindiNumberMap.isNumber(word)) continue;

            productWords.add(word);
        }

        return String.join(" ", productWords).trim();
    }

    /**
     * The catalogue lookups a command has left (MAX_LOOKUPS). Never shared between requests or
     * threads: one command, interim match or model answer has its own.
     */
    private static final class Lookups {
        private int left;

        Lookups(int left) {
            this.left = left;
        }

        /** Whether one more lookup may run (it is then counted). */
        boolean take() {
            if (left <= 0) return false;
            left--;
            return true;
        }
    }

    /**
     * The product a name says, trying one way after another, each a lookup over the catalogue,
     * until one finds something; null when none does, or when {@code lookups} run out first.
     * A {@code spoken} name (voice) keeps only a product it really says ({@link #namesProduct}).
     */
    private Product fuzzyMatchProduct(String name, Long shopId, BigDecimal price, Lookups lookups, boolean spoken) {
        if (name == null || name.isBlank()) return null;

        // Each word on its own, longest first for better matches: its different words of 3+
        // letters, at most MAX_NAME_WORDS of them.
        List<String> words = Arrays.stream(name.split("\\s+"))
                .filter(w -> w.length() >= 3)
                .distinct()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .limit(MAX_NAME_WORDS)
                .toList();
        List<Supplier<List<Product>>> ways = new ArrayList<>();
        // Every active product, one still needing its selling price too (owner, 10 Nov 2026): it's
        // billed like any other, its price typed on the bill, and a bill's line finds it rather than
        // making it again.
        java.util.function.Function<String, List<Product>> containing =
                n -> productRepository.findActiveByShopIdAndNameContaining(shopId, n);

        // The name, then each word.
        ways.add(() -> containing.apply(name));
        for (String word : words) {
            ways.add(() -> containing.apply(word));
        }

        // Spelt loosely, the name, then each word, at the start of a word of a product's name:
        // "aata" is Aashirvaad Atta (not Tata Salt), "cheeni" Chini (Sugar) (not Cheese Slices,
        // which both the prefix and the similarity steps below would pick).
        ways.add(() -> findByLooseName(shopId, name));
        for (String word : words) ways.add(() -> findByLooseName(shopId, word));

        // Try first 3 characters of each word as prefix
        for (String prefix : words.stream().map(w -> w.substring(0, 3)).distinct().toList()) {
            ways.add(() -> containing.apply(prefix));
        }

        // Fallback: pg_trgm similarity search on full name, then on individual words
        ways.add(() -> similar(shopId, name, SIMILARITY_THRESHOLD));
        for (String word : words) {
            ways.add(() -> similar(shopId, word, SIMILARITY_THRESHOLD));
        }

        // Last resort: accept the single closest product even below the normal threshold.
        // Better to add a near guess (shopkeeper can correct on the bill) than to drop the
        // item entirely. The low floor still rejects totally unrelated names.
        ways.add(() -> similar(shopId, name, LAST_RESORT_SIMILARITY));

        for (Supplier<List<Product>> way : ways) {
            if (!lookups.take()) return null;
            List<Product> results = way.get();
            if (spoken) {
                // Each way finds what is near; only a product the name really says is kept.
                results = results.stream().filter(p -> namesProduct(name, p.getName())).toList();
            }
            if (!results.isEmpty()) {
                return pickBestMatch(results, price, spoken);
            }
        }
        return null;
    }

    /** Words said around an order that never name a product on their own: chatter, units, mic checks. */
    private static final Set<String> FILLER_WORDS = Set.of(
            "the", "and", "aur", "hai", "hain", "haan", "han", "nahi", "nahin", "bhai", "bhaiya", "theek",
            "thik", "chalo", "acha", "accha", "achha", "kya", "kal", "aaj", "abhi", "hello", "hallo", "mic",
            "test", "testing", "okay", "yes", "wala", "wali", "wale", "rupaye", "rupay", "rupees", "kilo",
            "packet", "piece", "pieces", "bottle", "box", "bag", "litre", "liter", "gram", "case", "carton",
            "bundle", "jar", "pack");

    /** Words of a product's name that say nothing of which product it is: packing and price words. */
    private static final Set<String> PACKING_WORDS = Set.of(
            "rs", "bag", "box", "case", "carton", "bundle", "jar", "of", "pack", "pg");

    /**
     * Whether a spoken name ({@code said}: what voice or the model read) really names a product:
     * a word of it of 3+ letters, not filler, is close to a word of the product's name, both spelt
     * loosely (Hinglish#loose): the same, one starting the other (4+ letters: "maggie" is Maggi),
     * a letter or two off ("manch" is Munch) or most of its three-letter pieces the same. So a
     * song or chatter ("Sarva", "chalo theek hai") is no product, though a catalogue lookup finds
     * something near it.
     */
    static boolean namesProduct(String said, String product) {
        if (said == null || product == null) return false;
        List<String> mine = new ArrayList<>();
        for (String w : Hinglish.loose(said).split(" ")) {
            if (w.length() >= 3 && !w.matches(".*\\d.*") && !FILLER_WORDS.contains(w)) mine.add(w);
        }
        // A word as said, before the loose spelling, may be filler too ("theek" is "thek").
        for (String w : said.toLowerCase(Locale.ROOT).split("[^\\p{L}]+")) {
            if (FILLER_WORDS.contains(w)) mine.remove(Hinglish.loose(w));
        }
        if (mine.isEmpty()) return false;
        String loose = Hinglish.loose(product);
        List<String> theirs = new ArrayList<>();
        for (String w : loose.split(" ")) {
            if (!w.isEmpty() && !w.matches(".*\\d.*") && !PACKING_WORDS.contains(w)) theirs.add(w);
        }
        theirs.add(loose.replace(" ", "")); // a name said joined: "parleg", "dairymilk"
        for (String x : mine) {
            for (String y : theirs) {
                if (closeWords(x, y)) return true;
            }
        }
        return false;
    }

    /** Two loosely spelt words that are the same word, said or heard a little differently. */
    private static boolean closeWords(String x, String y) {
        if (x.equals(y)) return true;
        int shorter = Math.min(x.length(), y.length());
        if (shorter < 4) return false;
        if (x.startsWith(y) || y.startsWith(x)) return true;
        if (editDistance(x, y) <= (shorter >= 6 ? 2 : 1)) return true;
        if (sameSound(x, y)) return true;
        return trigramShare(x, y) >= 0.7 && trigramShare(y, x) >= 0.7;
    }

    /**
     * The same consonants in the same order, from the same first letter, with only the vowels heard
     * differently (30 Nov 2026): a speech service writes "maggi" as "meggy" or "megi", the vowels of
     * a Hindi speaker's English names drifting while the consonants stay. Loosely spelt words of 4+
     * letters only, and at least two consonants, so a short word never stands for another.
     */
    static boolean sameSound(String x, String y) {
        if (x.length() < 4 || y.length() < 4 || x.charAt(0) != y.charAt(0)) return false;
        String a = consonants(x), b = consonants(y);
        return a.length() >= 2 && a.equals(b);
    }

    /** A loosely spelt word's consonants: vowels and a final "y" (said "i") left out. */
    private static String consonants(String word) {
        String w = word.endsWith("y") ? word.substring(0, word.length() - 1) + "i" : word;
        return w.replaceAll("[aeiou]", "");
    }

    /** A quantity change's last word heard as "crore" (or "karore") is "karo". */
    private static final java.util.regex.Pattern CRORE_AT_END =
            java.util.regex.Pattern.compile("\\b(?:crore|karore|krore)\\b(?=[\\s.!?,]*$)");

    /**
     * "Maggi ki quantity teen karo" comes back from the speech service as "... teen crore" (30 Nov
     * 2026, a trader's own recording): "karo" and "crore" sound alike. In a quantity change (it names
     * the quantity) the last word "crore" is the verb, never a number: no line is set to 3 crore.
     */
    static String editVerbHeardAsCrore(String text) {
        if (text == null) return null;
        boolean quantityChange = Arrays.stream(text.split("[^\\p{L}]+")).anyMatch(QUANTITY_NOUNS::contains);
        return quantityChange ? CRORE_AT_END.matcher(text).replaceAll("karo") : text;
    }

    /** Products with a word that starts with {@code said}, both spelt loosely; none for under 3 letters. */
    private List<Product> findByLooseName(Long shopId, String said) {
        String loose = Hinglish.loose(said);
        if (loose.length() < 3) return List.of();
        return productRepository.findActiveByLooseName(shopId, loose);
    }

    /** Active products whose name is like {@code name} (pg_trgm). */
    private List<Product> similar(Long shopId, String name, double threshold) {
        return productRepository.findActiveBySimilarName(shopId, name, threshold);
    }

    /**
     * Which of several products a price points at. Said aloud ("5 star 5 wala"), it names the pack
     * by its MRP (owner, 7 Nov 2026): a product with that MRP first, then one sold at that price,
     * then the nearest (by its MRP where it has one). A photo's or a file's rate is a selling or a
     * cost rate: matched to the selling price.
     */
    private Product pickBestMatch(List<Product> results, BigDecimal price, boolean spoken) {
        if (results.size() == 1 || price == null) return results.get(0);

        if (spoken) {
            for (Product p : results) {
                if (p.getMrp() != null && p.getMrp().compareTo(price) == 0) return p;
            }
        }

        // Exact price match
        for (Product p : results) {
            if (p.getSellingPrice() != null && p.getSellingPrice().compareTo(price) == 0) return p;
        }

        // Closest price match (a product with no price yet counts as Rs 0)
        return results.stream()
                .min(Comparator.comparing(p -> (spoken && p.getMrp() != null ? p.getMrp()
                        : p.getSellingPrice() != null ? p.getSellingPrice() : BigDecimal.ZERO)
                        .subtract(price).abs()))
                .orElse(results.get(0));
    }

    /**
     * The price a spoken line keeps: none when it is the matched product's MRP ("5 star 5 wala" said
     * which pack, not the rate), so the bill takes the product's selling price; else as said.
     */
    private static BigDecimal spokenPrice(BigDecimal price, Product matched) {
        return price != null && matched != null && matched.getMrp() != null && matched.getMrp().compareTo(price) == 0
                ? null : price;
    }

    /**
     * Replaces Hindi number words with their digit equivalents.
     * "manch panch wale do" → "manch 5 wale 2"; "teen sau maggi" → "300 maggi".
     * The imperative "do" ending a request ("dairy milk daal do") is dropped first: it isn't 2.
     */
    private String normalizeHindiNumbers(String text) {
        text = IMPERATIVE_DO.matcher(text).replaceAll("$1");
        text = normalizeFractions(text);

        Matcher m = HUNDREDS.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String n = m.group(1);
            Integer count = n.matches("\\d+") ? Integer.valueOf(n) : HindiNumberMap.getNumber(n);
            String replacement = m.group();
            if (count != null && count > 0 && count < 100) {
                replacement = String.valueOf(count * (m.group(2).equals("sau") ? 100 : 1000));
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        text = sb.toString();

        for (Map.Entry<String, Integer> entry : NUMBER_WORDS) {
            text = text.replaceAll("\\b" + Pattern.quote(entry.getKey()) + "\\b", String.valueOf(entry.getValue()));
        }
        return text;
    }

    /**
     * Fractions said as words, as digits: "dhai kilo" 2.5 kilo, "dedh" 1.5, "sawa" 1.25, "paune do"
     * 1.75, "saade teen" 3.5, "aadha" 0.5, "paav kilo" 0.25; with sau or hazaar after them,
     * hundreds or thousands ("dedh sau" 150, "dhai hazaar" 2500).
     */
    private static String normalizeFractions(String text) {
        String[] words = text.split("\\s+");
        List<String> out = new ArrayList<>(words.length);
        for (int i = 0; i < words.length; i++) {
            String word = words[i];
            BigDecimal next = i + 1 < words.length ? wholeNumber(words[i + 1]) : null;
            BigDecimal value = null;
            int used = 1;
            if (FRACTION_WORDS.containsKey(word)) {
                value = FRACTION_WORDS.get(word);
            } else if (SAADE.contains(word) && next != null) {
                value = next.add(new BigDecimal("0.5"));
                used = 2;
            } else if (SAWA.contains(word)) {
                value = next != null ? next.add(new BigDecimal("0.25")) : new BigDecimal("1.25");
                used = next != null ? 2 : 1;
            } else if (PAUNE.contains(word)) {
                value = next != null ? next.subtract(new BigDecimal("0.25")) : new BigDecimal("0.75");
                used = next != null ? 2 : 1;
            } else if (PAAV.contains(word) && i + 1 < words.length && LOOSE_UNITS.contains(words[i + 1])) {
                value = new BigDecimal("0.25");
            }
            if (value == null || value.signum() <= 0) {
                out.add(word);
                continue;
            }
            Integer times = i + used < words.length ? MULTIPLIERS.get(words[i + used]) : null;
            if (times != null) {
                value = value.multiply(BigDecimal.valueOf(times));
                used++;
            }
            out.add(Quantities.format(value));
            i += used - 1;
        }
        return String.join(" ", out);
    }

    /** A whole number said as a word or digits ("do", "3"), not sau or hazaar; else null. */
    private static BigDecimal wholeNumber(String word) {
        if (word.matches("\\d{1,4}")) return new BigDecimal(word);
        if (MULTIPLIERS.containsKey(word)) return null;
        Integer n = HindiNumberMap.getNumber(word);
        return n != null && n > 0 ? BigDecimal.valueOf(n) : null;
    }

    /**
     * Fast interim match — only extracts product name and matches in DB.
     * No quantity/price parsing. Used for instant preview while user is still speaking.
     * Sarvam LLM will fill in quantity and price in the final result.
     */
    public List<VoiceCommandResponse> interimMatch(String text, Long shopId) {
        if (text == null || text.isBlank() || text.length() > MAX_COMMAND_CHARS) {
            return List.of();
        }
        text = Hinglish.toRoman(text);
        // Only an add is shown (and pre-added to the bill) while it is spoken; a removal, an undo
        // or a change waits for the final result.
        if (!"ADD".equals(llmAction(text))) {
            return List.of();
        }

        String normalized = stripPunctuation(text);

        String productName = extractProductName(normalized);
        if (productName.isBlank()) {
            return List.of();
        }

        Product matchedProduct = fuzzyMatchProduct(productName, shopId, null, new Lookups(MAX_LOOKUPS), true);
        if (matchedProduct == null) {
            return List.of();
        }

        return List.of(VoiceCommandResponse.builder()
                .action("ADD")
                .productName(productName)
                .productId(matchedProduct.getId())
                .matchedName(matchedProduct.getName())
                .quantity(BigDecimal.ZERO)
                .price(null)
                .originalText(text)
                .matched(true)
                .message(matchedProduct.getName())
                .build());
    }

    /**
     * Matches LLM-parsed items against the product database, as items to add (a bill photo's lines
     * go through {@link #matchPhotoLines}, which keeps only close matches).
     */
    public List<VoiceCommandResponse> matchProducts(List<SarvamLlmParserService.ParsedItem> items, Long shopId) {
        return matchProducts(items, shopId, "ADD");
    }

    /**
     * Matches LLM-parsed items against the product database; each gets {@code action} (ADD or
     * REMOVE, see {@link #llmAction}: the LLM itself never says what to do with an item).
     */
    public List<VoiceCommandResponse> matchProducts(List<SarvamLlmParserService.ParsedItem> items, Long shopId,
                                                    String action) {
        return matchProducts(items, shopId, action, true);
    }

    /** As above; a {@code spoken} item keeps only a product its name really says (photo lines have their own check). */
    private List<VoiceCommandResponse> matchProducts(List<SarvamLlmParserService.ParsedItem> items, Long shopId,
                                                     String action, boolean spoken) {
        if (!"REMOVE".equals(action)) action = "ADD";
        List<VoiceCommandResponse> results = new ArrayList<>();
        Lookups lookups = new Lookups(Math.max(MAX_LOOKUPS, 4 * items.size()));

        for (SarvamLlmParserService.ParsedItem item : items) {
            item.tidyQuantity(); // whichever model read it: at most 3 decimals, 1 when missing
            item.tidyPrice();    // and the price to the paisa
            item.setProduct(Hinglish.toRoman(item.getProduct())); // a name read in Devanagari, in English letters
            String productName = item.getProduct();
            BigDecimal quantity = item.getQuantity();
            BigDecimal price = item.getPrice();

            Product matchedProduct = fuzzyMatchProduct(productName, shopId, price, lookups, spoken);
            boolean matched = matchedProduct != null;
            if (spoken) price = spokenPrice(price, matchedProduct);
            // "Xpert 1 carton": its big unit's pieces (1 CART = 180), billed as 180 pieces (owner, 15 Nov 2026).
            if (spoken && matched && bigUnitSaid(item.getUnit(), matchedProduct)) {
                quantity = quantity.multiply(matchedProduct.getPackSize());
            }

            String message = buildMessage(action,
                    matched ? matchedProduct.getName() : productName,
                    quantity, price, matched);

            results.add(VoiceCommandResponse.builder()
                    .action(action)
                    .productName(productName)
                    .productId(matched ? matchedProduct.getId() : null)
                    .matchedName(matched ? matchedProduct.getName() : null)
                    .quantity(quantity)
                    .price(price)
                    .originalText(productName)
                    .matched(matched)
                    .message(message)
                    .build());
        }

        return results.isEmpty()
                ? List.of(VoiceCommandResponse.builder()
                    .action(action).originalText("").matched(false).message("No items parsed").build())
                : results;
    }

    /** Big units as said, by kind: a carton ("peti", "cartoon", "CS"), a box ("dabba"), a bag ("bori"), a bundle. */
    private static final Map<String, String> BIG_UNITS = Map.ofEntries(
            Map.entry("carton", "carton"), Map.entry("cartons", "carton"), Map.entry("cartoon", "carton"),
            Map.entry("cartoons", "carton"), Map.entry("ctn", "carton"), Map.entry("cart", "carton"), Map.entry("case", "carton"),
            Map.entry("cases", "carton"), Map.entry("cs", "carton"), Map.entry("peti", "carton"), Map.entry("petti", "carton"),
            Map.entry("pethi", "carton"), Map.entry("box", "box"), Map.entry("boxes", "box"), Map.entry("dabba", "box"),
            Map.entry("bag", "bag"), Map.entry("bags", "bag"), Map.entry("bori", "bag"), Map.entry("katta", "bag"),
            Map.entry("bundle", "bundle"), Map.entry("bundles", "bundle"));

    /**
     * Whether the unit said is the product's big unit: its own name ("CART"), or a word of the same
     * kind ("peti" for a CS, "dabba" for a BOX): Munch's BOX of 24 is "2 box", never "2 carton"
     * (owner, 15 Nov 2026). Never the product's piece unit (a product sold by the BOX).
     */
    static boolean bigUnitSaid(String said, Product product) {
        if (said == null || said.isBlank() || product.getPackUnit() == null || product.getPackSize() == null
                || product.getPackSize().signum() <= 0) return false;
        String u = said.strip().toLowerCase(Locale.ROOT);
        if (product.getUnit() != null && u.equalsIgnoreCase(product.getUnit())) return false;
        if (u.equalsIgnoreCase(product.getPackUnit())) return true;
        String kind = BIG_UNITS.get(u);
        return kind != null && kind.equals(BIG_UNITS.get(product.getPackUnit().strip().toLowerCase(Locale.ROOT)));
    }

    /**
     * A bill photo's lines matched as {@link #matchProducts(List, Long)} does, keeping a match only when
     * the product's name has enough of the name the photo shows ({@link #photoMatchScore}, at least
     * {@link #PHOTO_MATCH_MIN}). A photo names its goods in full ("Moong Dal Chilka"), so a product
     * found by one common word of it (Toor Dal) is another product: that line comes back unmatched,
     * and whoever checks the photo's lines picks its product. Voice keeps its looser matching: a
     * spoken name is short, and the bill shows at once what it matched.
     */
    public List<VoiceCommandResponse> matchPhotoLines(List<SarvamLlmParserService.ParsedItem> items, Long shopId) {
        List<VoiceCommandResponse> results = matchProducts(items, shopId, "ADD", false);
        for (VoiceCommandResponse r : results) {
            if (!r.isMatched() || photoMatchKept(r.getProductName(), r.getMatchedName())) continue;
            r.setMatched(false);
            r.setProductId(null);
            r.setMatchedName(null);
            r.setMessage(buildMessage(r.getAction(), r.getProductName(), r.getQuantity(), r.getPrice(), false));
        }
        return results;
    }

    /**
     * How much of a photo line's name {@code read} a product's name has (pg_trgm's measure: the
     * share of the name's three-letter pieces found in the product's), also with both spelt
     * loosely (Hinglish#loose: "cheeni" is Chini): 1 when all of it, 0 when none. A product that
     * is the line's goods scores about 0.6 and up ("Toor Dal 30 kg bag" in "Toor Dal 30kg"); one
     * sharing a word or two with it under 0.4 ("Moong Dal Chilka" in "Toor Dal 30kg": 0.25).
     */
    static double photoMatchScore(String read, String product) {
        if (read == null || product == null) return 0;
        return Math.max(trigramShare(read, product), trigramShare(Hinglish.loose(read), Hinglish.loose(product)));
    }

    /** The least {@link #photoMatchScore} a photo line keeps its match with. */
    static final double PHOTO_MATCH_MIN = 0.5;

    /**
     * Whether a photo's or a file's line ({@code read}) keeps its match with a product: close enough
     * by {@link #photoMatchScore}, and the same item (live, 3 Nov 2026: six Plasto fittings were
     * all matched to "PLASTO PVC ELBOW 110MM" and saved into its stock):
     * <ul>
     *   <li>size and spec tokens (110MM, 75MM, 4KG, 110X75MM, 30 kg, ISI) are the same on both,
     *       when both have any (a line with no size may still be the product);</li>
     *   <li>no word of one is replaced by a different word in the other (TEE for ELBOW, SWR COUPLER
     *       for PVC ELBOW). Words only one side has are fine (a brand, "bag", "Gold"), and so is a
     *       misspelling or a name written joined ("Slat" for Salt, "Shakti Bhog" for Shaktibhog).</li>
     * </ul>
     * Otherwise no match: the line is a new product, never a near one.
     */
    static boolean photoMatchKept(String read, String product) {
        if (photoMatchScore(read, product) < PHOTO_MATCH_MIN) return false;
        Name a = Name.of(read), b = Name.of(product);
        if (!a.specs.isEmpty() && !b.specs.isEmpty() && !a.specs.equals(b.specs)) return false;
        return !replacedWord(a.words, b.words);
    }

    private static final Set<String> SPEC_WORDS = Set.of("isi");
    /** A size written letters first: M10, A4. */
    private static final Pattern SIZE_CODE = Pattern.compile("[a-z]{1,2}\\d{1,3}");
    private static final Map<String, String> UNITS = Map.ofEntries(
            Map.entry("kg", "kg"), Map.entry("kgs", "kg"), Map.entry("g", "g"), Map.entry("gm", "g"), Map.entry("gms", "g"),
            Map.entry("gram", "g"), Map.entry("grams", "g"), Map.entry("l", "l"), Map.entry("lt", "l"), Map.entry("ltr", "l"),
            Map.entry("litre", "l"), Map.entry("liter", "l"), Map.entry("ml", "ml"), Map.entry("mm", "mm"), Map.entry("cm", "cm"),
            Map.entry("m", "m"), Map.entry("mtr", "m"), Map.entry("meter", "m"), Map.entry("metre", "m"), Map.entry("inch", "in"),
            Map.entry("in", "in"), Map.entry("ft", "ft"), Map.entry("w", "w"), Map.entry("v", "v"));
    private static final Pattern SPEC = Pattern.compile("(\\d+(?:\\.\\d+)?)([a-z]+)?((?:x\\d+(?:\\.\\d+)?[a-z]*)*)");

    /** A name's item words (in order, spelt loosely) and its size and spec tokens (normalised: "30 kg" = "30kg"). */
    private record Name(List<String> words, Set<String> specs) {
        static Name of(String name) {
            List<String> words = new ArrayList<>();
            Set<String> specs = new HashSet<>();
            List<String> tokens = new ArrayList<>();
            Matcher m = WORD.matcher(name == null ? "" : name.toLowerCase(Locale.ROOT));
            while (m.find()) tokens.add(m.group());
            for (int i = 0; i < tokens.size(); i++) {
                String t = tokens.get(i);
                if (SPEC_WORDS.contains(t) || SIZE_CODE.matcher(t).matches()) {
                    specs.add(t);
                } else if (Character.isDigit(t.charAt(0))) {
                    Matcher sm = SPEC.matcher(t);
                    if (!sm.matches()) continue; // a code (2340A, a batch or a catalogue number): neither a size nor a word
                    String unit = sm.group(2);
                    if (unit == null && sm.group(3).isEmpty() && i + 1 < tokens.size() && UNITS.containsKey(tokens.get(i + 1))) {
                        unit = tokens.get(++i);
                    }
                    if (unit == null && sm.group(3).isEmpty()) continue; // a bare number (a pack of 6, x 10) isn't a size
                    // Digits then letters that aren't a unit ("2340A", "1234abcd") are a code, not a size (CI, 22 Nov 2026).
                    if (unit != null && sm.group(3).isEmpty() && !UNITS.containsKey(unit)) continue;
                    String u = unit == null ? "" : UNITS.getOrDefault(unit, unit);
                    specs.add(new java.math.BigDecimal(sm.group(1)).stripTrailingZeros().toPlainString() + u + sm.group(3));
                } else if (!t.matches(".*\\d.*")) {
                    words.add(Hinglish.loose(t).replace(" ", ""));
                }
            }
            return new Name(words, specs);
        }
    }

    /**
     * Whether, lined up word by word (their longest common run), one name has a span of words
     * where the other has a different span, and the two aren't the same word misspelt or joined.
     */
    private static boolean replacedWord(List<String> a, List<String> b) {
        int[][] lcs = new int[a.size() + 1][b.size() + 1];
        for (int i = a.size() - 1; i >= 0; i--) {
            for (int j = b.size() - 1; j >= 0; j--) {
                lcs[i][j] = a.get(i).equals(b.get(j)) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        int i = 0, j = 0;
        List<String> gapA = new ArrayList<>(), gapB = new ArrayList<>();
        while (i < a.size() || j < b.size()) {
            if (i < a.size() && j < b.size() && a.get(i).equals(b.get(j))) {
                if (differ(gapA, gapB)) return true;
                gapA.clear();
                gapB.clear();
                i++;
                j++;
            } else if (j >= b.size() || (i < a.size() && lcs[i + 1][j] >= lcs[i][j + 1])) {
                gapA.add(a.get(i++));
            } else {
                gapB.add(b.get(j++));
            }
        }
        return differ(gapA, gapB);
    }

    /** Two spans in the same place that are different words: not one misspelt (1 letter off, 2 in a long word) nor joined or split. */
    private static boolean differ(List<String> a, List<String> b) {
        if (a.isEmpty() || b.isEmpty()) return false;
        String ja = String.join("", a), jb = String.join("", b);
        if (ja.contains(jb) || jb.contains(ja)) return false;
        for (String x : a) {
            for (String y : b) {
                int shorter = Math.min(x.length(), y.length());
                if (shorter >= 4 && editDistance(x, y) <= (shorter >= 6 ? 2 : 1)) return false;
            }
        }
        return true;
    }

    /** Levenshtein distance, with a swap of two letters side by side counted as one. */
    private static int editDistance(String x, String y) {
        int[][] d = new int[x.length() + 1][y.length() + 1];
        for (int i = 0; i <= x.length(); i++) d[i][0] = i;
        for (int j = 0; j <= y.length(); j++) d[0][j] = j;
        for (int i = 1; i <= x.length(); i++) {
            for (int j = 1; j <= y.length(); j++) {
                int cost = x.charAt(i - 1) == y.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && x.charAt(i - 1) == y.charAt(j - 2) && x.charAt(i - 2) == y.charAt(j - 1)) {
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                }
            }
        }
        return d[x.length()][y.length()];
    }

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");

    /** The share of {@code text}'s trigrams found in {@code in}'s; 0 when it has none. */
    private static double trigramShare(String text, String in) {
        Set<String> mine = trigrams(text);
        if (mine.isEmpty()) return 0;
        Set<String> theirs = trigrams(in);
        return (double) mine.stream().filter(theirs::contains).count() / mine.size();
    }

    /** pg_trgm's trigrams: each word, lower case, with two spaces before it and one after, in threes. */
    private static Set<String> trigrams(String text) {
        Set<String> out = new HashSet<>();
        Matcher m = WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            String w = "  " + m.group() + " ";
            for (int i = 0; i + 3 <= w.length(); i++) out.add(w.substring(i, i + 3));
        }
        return out;
    }

    private String buildMessage(String action, String productName, BigDecimal quantity, BigDecimal price, boolean matched) {
        StringBuilder sb = new StringBuilder();
        sb.append(action).append(": ");
        if (quantity != null && quantity.signum() > 0 && quantity.compareTo(BigDecimal.ONE) != 0) {
            sb.append(Quantities.format(quantity)).append("x ");
        }
        sb.append(productName != null ? productName : "unknown");
        if (price != null) {
            sb.append(" @ Rs ").append(price);
        }
        if (!matched) {
            sb.append(" (product not found)");
        }
        return sb.toString();
    }
}
