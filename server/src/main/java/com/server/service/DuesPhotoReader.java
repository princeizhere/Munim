package com.server.service;

import tools.jackson.databind.JsonNode;
import com.server.ai.AnswerSchema;
import com.server.ai.VisionModel;
import com.server.util.Amounts;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Reads one photo of a dues register, a customer's khata page or paper bills with the vision
 * model that reads bills from photos ({@link VisionModel}: AI_PROVIDER's), with
 * its own prompt (prompts/dues-photo-prompt.txt) and answer shape (prompts/dues-photo-schema.json).
 * Each line comes back as written: the customer's name (and in
 * English letters), mobile, bill number, date and amount. A line the model couldn't make out, or
 * that lacks a name or an amount, comes back unreadable with the text it saw; one its reading shows
 * as paid (a tick, "जमा") comes back marked paid, for the owner to check ({@link #PAID}). Nothing
 * is matched or saved here.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DuesPhotoReader {

    /** A register page rarely has more; anything past this is dropped (and logged). */
    static final int MAX_LINES = 300;
    /** A single paper bill above Rs 10 crore is a misread. */
    static final BigDecimal MAX_AMOUNT = new BigDecimal("100000000");
    private static final LocalDate EARLIEST = LocalDate.of(1990, 1, 1);
    private static final List<DateTimeFormatter> WRITTEN_DATES = List.of(
            pattern("d/M/uuuu"), pattern("d-M-uuuu"), pattern("d.M.uuuu"),
            pattern("d/M/uu"), pattern("d-M-uu"), pattern("d.M.uu"));

    /**
     * A line the model's own reading shows as paid: a tick (✓ ✔ ☑ √) or a paid word (paid,
     * received, जमा, प्राप्त, वसूल, चुकता). It may be paid in full ("7,140/- ✓": the prompt asks the
     * model to leave those out, but on handwritten pages it sometimes returns one anyway) or in part
     * ("5,000 − 2,000 जमा = 3,000", still owing 3,000). Which it is is never guessed: unless what it
     * owes is 0 or less, the line is kept, marked paid, and the owner decides (owner, 30 Oct 2026:
     * the AI must be careful).
     */
    static final Pattern PAID = Pattern.compile(
            "[✓✔☑√]|(?<![\\p{L}\\p{M}])(?:paid|received|जमा|प्राप्त|वसूल|चुकता)(?![\\p{L}\\p{M}])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private final VisionModel vision;

    @Value("${sarvam.vision.dues.prompt.path:classpath:prompts/dues-photo-prompt.txt}")
    private Resource promptResource;

    @Value("${sarvam.vision.dues.max.tokens:4096}")
    private int maxTokens;

    private String prompt;

    /**
     * One line as read. {@code writtenRef} is the bill number written on it (the model's
     * "reference"). {@code date} is null when there was none or it couldn't be a real one;
     * {@code dateText} keeps what was written. {@code markedPaid}: a tick or a paid word on it
     * ({@link #PAID}), so it may owe less, or nothing.
     */
    public record Line(String name, String nameInEnglish, String mobile, String writtenRef, LocalDate date,
                       String dateText, BigDecimal amount, boolean readable, String text, boolean markedPaid,
                       java.util.Map<String, String> own) {

        public Line {
            own = own == null ? java.util.Map.of() : java.util.Map.copyOf(own);
        }

        /** A line with no values for the firm's own Customers columns. */
        public Line(String name, String nameInEnglish, String mobile, String writtenRef, LocalDate date,
                    String dateText, BigDecimal amount, boolean readable, String text, boolean markedPaid) {
            this(name, nameInEnglish, mobile, writtenRef, date, dateText, amount, readable, text, markedPaid, null);
        }
    }

    @PostConstruct
    void init() {
        try {
            prompt = promptResource.getContentAsString(StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.error("[DuesPhotoReader] Failed to load prompt file: {}", e.getMessage());
            prompt = "";
        }
    }

    /** Whether photos can be read at all (VisionModel#configured: AI_PROVIDER's key). */
    public boolean available() {
        return vision.configured();
    }

    /** The lines of one photo, in the order they're written. Throws when the model can't be reached or answers nonsense. */
    public List<Line> read(byte[] image, String contentType) throws Exception {
        return read(image, contentType, "");
    }

    /**
     * As {@link #read(byte[], String)}, with {@code ownNote} said after the instruction: the firm's own
     * Customers columns by name and kind (VisionDocuments#ownColumnsNote, owner, 22 Nov 2026), so each
     * line's {@code own} holds those written for it. Empty: none asked for.
     */
    public List<Line> read(byte[] image, String contentType, String ownNote) throws Exception {
        String content = vision.read(image, contentType, prompt,
                "Read every bill or entry a customer still owes on. Return only the JSON array."
                        + (ownNote == null ? "" : ownNote), maxTokens,
                // Each line's "own" list only when the firm's columns are asked for: otherwise as before.
                ownNote == null || ownNote.isEmpty() ? AnswerSchema.DUES_PHOTO : AnswerSchema.DUES_PHOTO.withOwn());
        return parse(content);
    }

    /**
     * The model's answer as lines: the bare array, or {"lines": [...]}, in a code fence or with
     * words around it. Public for the tests that feed it answers.
     */
    public List<Line> parse(String content) {
        JsonNode root;
        try {
            root = AnswerSchema.DUES_PHOTO.read(content);
        } catch (IllegalArgumentException e) {
            log.warn("[DuesPhotoReader] Unreadable answer: {}", e.getMessage());
            throw new IllegalArgumentException("The photo couldn't be read: the answer wasn't in the expected form.");
        }
        List<Line> lines = new ArrayList<>();
        for (JsonNode n : root) {
            if (!n.isObject()) continue;
            if (lines.size() == MAX_LINES) {
                log.warn("[DuesPhotoReader] More than {} lines on one photo; the rest are left out", MAX_LINES);
                break;
            }
            String name = text(n, "name", 150);
            String english = text(n, "name_english", 150);
            String mobile = digits(text(n, "mobile", 30));
            String writtenRef = Names.asciiDigits(text(n, "reference", 60)); // "१४२" is kept as "142"
            String dateText = text(n, "date_text", 40);
            LocalDate date = date(text(n, "date", 40));
            if (date == null && dateText != null) date = date(dateText);
            BigDecimal owed = number(n.get("amount"));
            BigDecimal amount = amount(owed);
            String seen = text(n, "text", 300);
            // Marked paid: kept for the owner to check, unless it owes nothing.
            boolean markedPaid = seen != null && PAID.matcher(seen).find();
            if (markedPaid && owed != null && owed.signum() <= 0) continue;
            boolean readable = !n.path("readable").isBoolean() || n.path("readable").asBoolean();
            readable = readable && name != null && amount != null;
            if (seen == null) seen = String.join(" · ", nonNull(name, writtenRef, dateText,
                    amount != null ? amount.toPlainString() : null));
            if (name == null && amount == null && (seen == null || seen.isEmpty())) continue; // nothing at all
            // The firm's own Customers columns written on the line, by column name (owner, 22 Nov 2026).
            lines.add(new Line(name, english != null ? english : name, mobile, writtenRef, date, dateText, amount,
                    readable, seen.isEmpty() ? null : seen, markedPaid,
                    com.server.importing.vision.VisionDocuments.ownValues(n.get("own"))));
        }
        return lines;
    }

    private static String text(JsonNode n, String field, int max) {
        JsonNode v = n.get(field);
        if (v == null || v.isNull()) return null;
        String s = (v.isString() ? v.asString() : v.toString()).trim().replaceAll("\\s+", " ");
        if (s.isEmpty()) return null;
        return s.length() > max ? s.substring(0, max) : s;
    }

    /** Digits only, a +91 or 0 in front dropped; null unless 10 digits are left. */
    static String digits(String v) {
        if (v == null) return null;
        String d = v.replaceAll("\\D", "");
        if (d.length() == 12 && d.startsWith("91")) d = d.substring(2);
        else if (d.length() == 11 && d.startsWith("0")) d = d.substring(1);
        return d.length() == 10 ? d : null;
    }

    /**
     * The model's amount as a number; null when there's none or it isn't one, and for a number
     * outside {@link Amounts#withinModelBounds} (rounding "1e-600000000" takes minutes).
     */
    private static BigDecimal number(JsonNode v) {
        if (v == null || v.isNull()) return null;
        BigDecimal a;
        try {
            a = v.isNumber() ? v.decimalValue()
                    : new BigDecimal(v.asString("").replaceAll("(?i)rs\\.?|₹|,|/-|\\s", ""));
        } catch (NumberFormatException e) {
            return null;
        }
        return Amounts.withinModelBounds(a) ? a : null;
    }

    /** More than 0 and at most {@link #MAX_AMOUNT}, in rupees to the paisa; null otherwise. */
    private static BigDecimal amount(BigDecimal a) {
        if (a == null || a.signum() <= 0 || a.compareTo(MAX_AMOUNT) > 0) return null;
        return a.setScale(2, RoundingMode.HALF_UP);
    }

    /** ISO, or day first as written in India (12/10/26); null for none, a date that can't be, or one in the future. */
    static LocalDate date(String v) {
        if (v == null) return null;
        LocalDate d = null;
        try {
            d = LocalDate.parse(v);
        } catch (DateTimeParseException e) {
            for (DateTimeFormatter f : WRITTEN_DATES) {
                try {
                    d = LocalDate.parse(v, f);
                    break;
                } catch (DateTimeParseException ignored) {
                    // next pattern
                }
            }
        }
        if (d == null || d.isBefore(EARLIEST) || d.isAfter(LocalDate.now(OpenDues.zone()))) return null;
        return d;
    }

    private static DateTimeFormatter pattern(String p) {
        return DateTimeFormatter.ofPattern(p, Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    }

    private static List<String> nonNull(String... values) {
        List<String> out = new ArrayList<>();
        for (String s : values) if (s != null) out.add(s);
        return out;
    }
}
