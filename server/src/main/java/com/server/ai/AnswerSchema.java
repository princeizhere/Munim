package com.server.ai;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The exact JSON a model must answer with, for OpenAI's structured outputs ({@code response_format}
 * {@code json_schema}, {@code strict}): a list of objects, wrapped in an object under one key, as a
 * strict schema's root must be an object ({@code {"items": [...]}}). Each lives beside its prompt
 * (prompts/*-schema.json). OpenAI is sent the schema and its answer is unwrapped to the bare list;
 * Sarvam isn't sent it (its prompt asks for the bare list, and its request stays as it was).
 */
public final class AnswerSchema {

    /**
     * Declared first: the schemas below are read with it as the class loads. Words after a model's
     * JSON are passed over ("[...] Prices are in [Rs]."), not a failure.
     */
    private static final ObjectMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    /** A spoken order's items (prompts/voice-parser-prompt.txt). */
    public static final AnswerSchema VOICE_ORDER = load("prompts/voice-parser-schema.json");
    /** A bill photo's product lines (prompts/bill-image-prompt.txt). */
    public static final AnswerSchema BILL_PHOTO = load("prompts/bill-image-schema.json");
    /** A dues register's lines (prompts/dues-photo-prompt.txt). */
    public static final AnswerSchema DUES_PHOTO = load("prompts/dues-photo-schema.json");
    /**
     * Universal import: a price or stock list's photo (prompts/import-products-photo-prompt.txt), the
     * whole object ({@code {rows, doc_kind, headings_seen}}). Task C fills in the prompt.
     */
    public static final AnswerSchema IMPORT_PRODUCTS_PHOTO = load("prompts/import-products-photo-schema.json");
    /**
     * Universal import: a party list's or ledger's photo (prompts/import-parties-photo-prompt.txt),
     * the whole object ({@code {rows, doc_kind, headings_seen}}). Task C fills in the prompt.
     */
    public static final AnswerSchema IMPORT_PARTIES_PHOTO = load("prompts/import-parties-photo-schema.json");
    /**
     * Universal import: a bill photo's lines read whole for PURCHASE_LINES and SALE_LINES ({@code
     * {rows, doc_kind, headings_seen, header}}): the {@link #BILL_PHOTO} lines (one schema, so the two
     * can't drift), each with the line's text as seen, beside what the import schemas all give, and
     * the bill's header (supplier, number, date, total). Task C.
     */
    public static final AnswerSchema IMPORT_BILL_PHOTO = BILL_PHOTO.asDocument("import_bill_photo", true);
    /** Universal import: a dues page read whole for DUES ({@code {rows, doc_kind, headings_seen}}): the {@link #DUES_PHOTO} lines. Task C. */
    public static final AnswerSchema IMPORT_DUES_PHOTO = DUES_PHOTO.asDocument("import_dues_photo", false);

    private final String name;
    private final String key;
    private final JsonNode schema;
    private final boolean keepObject;

    private AnswerSchema(String name, String key, JsonNode schema, boolean keepObject) {
        this.name = name;
        this.key = key;
        this.schema = schema;
        this.keepObject = keepObject;
    }

    /**
     * A schema file: {"name": ..., "schema": {root object with one required array property}}. The
     * root may hold more properties beside the list when the file says {@code "keep_object": true}
     * (the import schemas: {@code doc_kind}, {@code header_row}); then the answer is kept whole, not
     * unwrapped to the list ({@link #keepsObject()}).
     */
    static AnswerSchema load(String path) {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            JsonNode file = JSON.readTree(in);
            JsonNode schema = file.path("schema");
            String key = schema.path("required").path(0).asString("");
            if (key.isEmpty() || !schema.path("properties").path(key).path("type").asString().equals("array")) {
                throw new IllegalStateException(path + ": the root must be an object with one required array");
            }
            return new AnswerSchema(file.path("name").asString(), key, schema, file.path("keep_object").asBoolean(false));
        } catch (IOException e) {
            throw new UncheckedIOException("Can't read " + path, e);
        }
    }

    /**
     * This list's lines read as a whole document for the universal import, as {@link
     * #IMPORT_PRODUCTS_PHOTO} is: {@code {rows: [the same lines, each with its "text"], doc_kind,
     * headings_seen}}, plus a {@code header} (the bill's supplier, number, date and total) when
     * {@code withHeader}. Kept whole ({@link #keepsObject()}).
     */
    AnswerSchema asDocument(String name, boolean withHeader) {
        ObjectNode list = ((ObjectNode) schema.path("properties").path(key)).deepCopy();
        ObjectNode line = (ObjectNode) list.path("items");
        ObjectNode lineProps = (ObjectNode) line.path("properties");
        if (!lineProps.has("text")) {
            // Null on a clean line: a line's text was about 40% of a printed bill's answer, and the
            // answer's length is most of the wait (3 Nov 2026, 13-line Tally invoice: 1055 → 661
            // tokens out, 21 s → 11 s). Kept for a line not read with confidence (Stage 4's UNREAD).
            ObjectNode text = lineProps.putObject("text");
            text.putArray("type").add("string").add("null");
            text.put("description", "null when the line's name and every number on it were read with confidence; "
                    + "otherwise the whole line as seen, with ? for unreadable characters.");
            ((ArrayNode) line.path("required")).add("text");
        }
        ObjectNode root = JSON.createObjectNode();
        root.put("type", "object");
        ObjectNode props = root.putObject("properties");
        props.set("rows", list);
        // doc_kind and headings_seen exactly as the products photo's schema has them.
        JsonNode shared = IMPORT_PRODUCTS_PHOTO.schema.path("properties");
        props.set("doc_kind", shared.path("doc_kind").deepCopy());
        props.set("headings_seen", shared.path("headings_seen").deepCopy());
        ArrayNode required = root.putArray("required");
        required.add("rows").add("doc_kind").add("headings_seen");
        if (withHeader) {
            ObjectNode header = props.putObject("header");
            header.put("type", "object");
            header.put("description", "The bill's header as printed.");
            ObjectNode hp = header.putObject("properties");
            nullable(hp, "party", "string", "The seller's (supplier's) firm name printed at the top; never the buyer's; null if none.");
            nullable(hp, "invoice_number", "string", "The invoice or bill number as printed; null if none.");
            nullable(hp, "date", "string", "The bill date as YYYY-MM-DD (written day first in India); null if none or unclear.");
            nullable(hp, "sub_total", "number", "The total of the item lines before taxes and charges, as printed (Sub Total, or the Total above the GST lines); null if none.");
            nullable(hp, "total", "number", "The bill's final total (grand total) in rupees as printed; null if none.");
            nullable(hp, "gstin", "string", "The seller's GSTIN as printed (15 characters); never the buyer's; null if none.");
            nullable(hp, "mobile", "string", "The seller's mobile or phone number as printed; never the buyer's; null if none.");
            header.putArray("required").add("party").add("invoice_number").add("date").add("sub_total").add("total")
                    .add("gstin").add("mobile");
            header.put("additionalProperties", false);
            required.add("header");
        }
        root.put("additionalProperties", false);
        return new AnswerSchema(name, "rows", root, true);
    }

    /** {@link #withOwn()}, made once. */
    private volatile AnswerSchema withOwn;

    /**
     * This schema with each line's {@code own} list: the firm's own columns' values printed for that line,
     * {@code [{column, value}]} (owner, 22 Nov 2026). Only for a read that names the firm's own columns
     * (VisionDocuments#ownColumnsNote): every other read keeps the schema as it was, so a firm without own
     * columns, and the bill-from-photo on Billing, send and are answered exactly as before. Found reading
     * real bills: with "own" in every bill's schema, Sarvam's answer for a firm without own columns was
     * cut off and the read failed. Same name, so the answer reads the same ({@link #read}).
     */
    public AnswerSchema withOwn() {
        AnswerSchema made = withOwn;
        if (made != null) return made;
        ObjectNode root = (ObjectNode) schema.deepCopy();
        ObjectNode line = (ObjectNode) root.path("properties").path(key).path("items");
        ObjectNode own = ((ObjectNode) line.path("properties")).putObject("own");
        own.put("type", "array");
        own.put("description", "The firm's own columns the message names: one entry for each of them printed or written"
                + " for this line (its column, or on the line itself), its value exactly as there. A column not there"
                + " for this line is left out, never guessed; an empty cell is never filled from another column.");
        ObjectNode item = own.putObject("items");
        item.put("type", "object");
        ObjectNode ip = item.putObject("properties");
        ip.putObject("column").put("type", "string").put("description", "The firm's column's name, exactly as the message gives it.");
        ip.putObject("value").put("type", "string").put("description", "The value as printed or written for this line.");
        item.putArray("required").add("column").add("value");
        item.put("additionalProperties", false);
        ((ArrayNode) line.path("required")).add("own");
        made = new AnswerSchema(name, key, root, keepObject);
        withOwn = made;
        return made;
    }

    private static void nullable(ObjectNode props, String key, String type, String description) {
        ObjectNode p = props.putObject(key);
        p.putArray("type").add(type).add("null");
        p.put("description", description);
    }

    /**
     * What a call with this schema is, for the usage log ({@code [AI] kind=...}): "import-vision"
     * for the import's reads, else the schema's name ("bill-photo", "dues-photo", "voice-order").
     */
    public String kind() {
        if (name.startsWith("import_")) return "import-vision";
        return name.replace('_', '-');
    }

    /** The key the list is under ("items", "lines"). */
    public String key() {
        return key;
    }

    /** Whether the answer is the whole object (read by its caller), not unwrapped to the list. */
    public boolean keepsObject() {
        return keepObject;
    }

    /** The chat completion's {@code response_format}. */
    public Map<String, Object> responseFormat() {
        Map<String, Object> jsonSchema = new LinkedHashMap<>();
        jsonSchema.put("name", name);
        jsonSchema.put("strict", true);
        jsonSchema.put("schema", schema);
        return Map.of("type", "json_schema", "json_schema", jsonSchema);
    }

    /**
     * Said after the shared prompt (which asks for the bare list) on OpenAI, so the words agree
     * with the schema the answer is held to.
     */
    public String wrapping() {
        if (keepObject) return "\n\nANSWER FORMAT: one JSON object, with exactly the keys the schema gives. Nothing else.";
        return "\n\nANSWER FORMAT: the JSON array above goes inside an object, under \"" + key + "\": {\""
                + key + "\": [ ... ]}. Nothing else.";
    }

    /** An answer in this shape, as the bare list's JSON text; anything else as it came (and the whole object for {@link #keepsObject()}). */
    public String unwrap(String answer) {
        if (keepObject) return answer;
        try {
            JsonNode root = JSON.readTree(answer == null ? "" : answer);
            JsonNode list = root != null && root.isObject() ? root.get(key) : null;
            return list instanceof ArrayNode ? list.toString() : answer;
        } catch (JacksonException e) {
            return answer;
        }
    }

    /**
     * The list in a model's answer, whichever way it came: the bare array (Sarvam), the array
     * under this schema's key or "items" ({"items": [...]}), in a markdown code fence, or with words
     * around it. Empty for a blank answer; IllegalArgumentException when no list can be read in it.
     */
    public ArrayNode read(String answer) {
        String s = answer == null ? "" : answer.trim();
        Matcher fenced = FENCE.matcher(s);
        if (fenced.find()) s = fenced.group(1).trim();
        else if (s.startsWith("```")) s = s.replaceFirst("^```\\w*", "").trim(); // cut off before the closing fence
        if (s.isEmpty()) return JSON.createArrayNode();

        JsonNode root = parse(s);
        if (root == null) {
            // Words around it: the array from the first [ to the last ].
            int start = s.indexOf('['), end = s.lastIndexOf(']');
            if (start >= 0 && end > start) root = parse(s.substring(start, end + 1));
        }
        if (root instanceof ArrayNode list) return list;
        if (root != null && root.isObject()) {
            JsonNode list = root.has(key) ? root.get(key) : root.get("items");
            if (list instanceof ArrayNode a) return a;
        }
        throw new IllegalArgumentException(root == null ? "The answer isn't JSON" : "The answer has no list in it");
    }

    private static final Pattern FENCE = Pattern.compile("```[A-Za-z]*\\s*(.*?)\\s*```", Pattern.DOTALL);

    private static JsonNode parse(String s) {
        try {
            return JSON.readTree(s);
        } catch (JacksonException e) {
            return null;
        }
    }
}
