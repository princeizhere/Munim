package com.server.importing.vision;

import com.server.ai.AiUsage;
import com.server.ai.TextModel;
import com.server.ai.VisionModel;
import com.server.importing.ImportTarget;
import com.server.importing.RawDocument;
import com.server.importing.RawTable;
import com.server.importing.VisionRead;
import com.server.repository.AiReadRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The AI's text read in every Spring test: no model is called. Found by the component scan and
 * preferred over the real VisionDocuments, so photos still go through the real code (tests swap its
 * model), while a text file (CSV, Excel, text PDF) is "read" here: the first row whose cells look
 * like headings names the columns, each later row becomes one answer line in the target's JSON,
 * and the real {@link VisionDocuments#lines} turns that answer into the read, as for the AI's.
 * It stands in for the AI; it is not a parser for production.
 * <p>
 * A file the first-row rule can't read as the AI does (no heading row, two-row headings, a
 * fixed-width report, a Tally invoice PDF) has the AI's answer written down under
 * {@code imports/stub-text/*.json}: {@code match} is text the file holds (all of it), and
 * {@code answers} the answer for each target. A file with no heading row and no written answer
 * gives no lines, as the AI finds no list in "hello".
 */
@Primary
@Component
public class StubTextVision extends VisionDocuments {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Hindi, Hinglish and misspelt heading words, and the English word they stand for here. */
    private static final String[][] HINDI = {
            {"नाम", "name"}, {"मोबाइल", "mobile"}, {"फोन", "phone"}, {"शहर", "city"}, {"बकाया", "balance"},
            {"मात्रा", "qty"}, {"इकाई", "unit"}, {"एमआरपी", "mrp"}, {"दर", "rate"}, {"राशि", "amount"},
            {"रकम", "amount"}, {"पता", "address"}, {"तारीख", "date"}, {"दिनांक", "date"}, {"बिल", "bill"},
            {"naam", "name"}, {"maal", "name"}, {"sheher", "city"}, {"shahar", "city"}, {"pata", "address"},
            {"bakaya", "balance"}, {"kharid daam", "cost"}, {"daam", "rate"}, {"nag", "qty"},
            {"discription", "description"}, {"quntity", "quantity"}, {"ammount", "amount"},
            {"particulars", "name"}, {"debit", "balance"}};

    public StubTextVision(VisionModel vision, AiReadRepository reads, AiUsage usage, TextModel text,
                          @Value("${app.import.vision.max-tokens:12000}") int maxTokens,
                          @Value("${app.import.vision.pages-at-once:5}") int pagesAtOnce) {
        super(vision, reads, usage, maxTokens, pagesAtOnce, text, 40, 8, 8000, 5000);
    }

    @Override
    public boolean textConfigured() {
        return true;
    }

    /** The written-down answers: each file's {@code match} texts and its answer per target. */
    private static final List<JsonNode> CANNED = canned();

    private static List<JsonNode> canned() {
        try {
            List<JsonNode> out = new ArrayList<>();
            for (Resource r : new PathMatchingResourcePatternResolver().getResources("classpath*:imports/stub-text/*.json")) {
                try (var in = r.getInputStream()) {
                    out.add(JSON.readTree(in));
                }
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The written-down answer for this file and target; null when there's none. */
    static JsonNode cannedAnswer(RawDocument doc, ImportTarget target) {
        StringBuilder all = new StringBuilder(doc.text()).append('\n');
        for (RawTable t : doc.tables()) {
            for (List<String> row : t.cells()) all.append(String.join(" ", row.stream().map(c -> c == null ? "" : c).toList())).append('\n');
        }
        String text = all.toString().replaceAll("\\s+", " ");
        for (JsonNode c : CANNED) {
            JsonNode answer = c.path("answers").path(target.name());
            if (!answer.isObject()) continue;
            boolean found = true;
            for (JsonNode m : c.path("match")) found &= text.contains(m.asString().replaceAll("\\s+", " "));
            if (found && !c.path("match").isEmpty()) return answer;
        }
        return null;
    }

    /**
     * The read the import service asks for since "Read again" (15 Nov 2026): fresh or kept, the stub
     * reads the file the same way, never calling a model.
     */
    @Override
    public VisionRead readText(RawDocument doc, ImportTarget target, long shopId, boolean fresh) {
        return readText(doc, target, shopId);
    }

    @Override
    public VisionRead readText(RawDocument doc, ImportTarget target, long shopId) {
        // One answer per 250 rows, as the real read's chunks (a page holds at most 300 lines).
        List<Page> pages = new ArrayList<>();
        JsonNode written = cannedAnswer(doc, target);
        if (written != null) pages.add(new Page(1, written));
        List<String> lastHead = null;
        for (RawTable t : written != null ? List.<RawTable>of() : doc.tables()) {
            List<List<String>> cells = t.cells();
            int head = headerRow(cells, target);
            // A page with no heading that goes on from the last one (same columns) is read under its heading.
            if (head < 0 && lastHead != null && !cells.isEmpty() && cells.get(0).size() == lastHead.size()) {
                cells = new ArrayList<>(cells);
                cells.add(0, lastHead);
                head = 0;
            }
            if (head >= 0) lastHead = cells.get(head);
            List<List<String>> top = head < 0 ? List.of() : cells.subList(head, head + 1);
            for (int from = head + 1; from < cells.size() || from == head + 1; from += 250) {
                List<List<String>> part = new ArrayList<>(top);
                part.addAll(cells.subList(Math.min(from, cells.size()), Math.min(from + 250, cells.size())));
                pages.add(new Page(pages.size() + 1, answer(part, target)));
            }
        }
        VisionRead read = lines(target, doc.fileName(), pages, new ArrayList<>());
        // A text file's rows are all on its first page; a PDF's on the page its table is on.
        List<Integer> first = doc.format() == RawDocument.Format.PDF ? read.pages() : read.pages().stream().map(p -> 1).toList();
        // The answer's short names kept, as the real read keeps them (22 Nov 2026: OwnNamesPurchaseReadTest).
        return new VisionRead(read.table(), first, read.mapping(), read.docKind(), read.headingsSeen(), read.header(),
                read.notes(), java.util.Map.of(), read.shortNames(), read.own());
    }

    /** One table as the AI would answer it: the headings seen and one line a data row. */
    static JsonNode answer(List<List<String>> cells, ImportTarget target) {
        ObjectNode root = JSON.createObjectNode();
        ArrayNode headings = root.putArray("headings_seen");
        ArrayNode rows = root.putArray("rows");
        int head = headerRow(cells, target);
        List<String> keys = new ArrayList<>();
        if (head >= 0) {
            for (String h : cells.get(head)) {
                String k = key(h, target);
                // One value a field, as the AI gives: the first column named for it (costPrice, not lastPurchase).
                keys.add(keys.contains(k) ? null : k);
                if (h != null && !h.isBlank()) headings.add(h.trim());
            }
        }
        // No heading row: no field is known, so nothing is read (the AI finds no list in "hello").
        for (int i = head < 0 ? cells.size() : head + 1; i < cells.size(); i++) {
            List<String> row = cells.get(i);
            if (row.stream().allMatch(c -> c == null || c.isBlank())) continue;
            ObjectNode line = rows.addObject();
            for (int c = 0; c < row.size() && c < keys.size(); c++) {
                String v = row.get(c) == null ? "" : row.get(c).trim();
                if (keys.get(c) != null && !v.isEmpty()) line.put(keys.get(c), v);
            }
            line.put("text", String.join(" ", row).trim());
            // A column no field is named for, under its heading, as the AI answers the firm's own columns
            // (owner, 22 Nov 2026): the import keeps only those named as one of them.
            ArrayNode own = line.putArray("own");
            for (int c = 0; head >= 0 && c < row.size() && c < keys.size(); c++) {
                String h = cells.get(head).get(c);
                String v = row.get(c) == null ? "" : row.get(c).trim();
                if (keys.get(c) == null && h != null && !h.isBlank() && !v.isEmpty()) {
                    own.addObject().put("column", h.trim()).put("value", v);
                }
            }
        }
        // A bill's lines (an Amount column beside a Qty one) are an invoice whatever the target, as the AI says.
        boolean amount = false, qty = false, allLine = head >= 0;
        if (head >= 0) {
            for (String h : cells.get(head)) {
                if (h == null || h.isBlank()) continue;
                String w = h.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
                amount |= w.equals("amount") || w.equals("amt");
                qty |= w.equals("qty") || w.equals("quantity");
                allLine &= key(h, ImportTarget.PURCHASE_LINES) != null || w.matches("srno|slno|sno|sl|hsn|hsnsac");
            }
        }
        boolean lines = target == ImportTarget.PURCHASE_LINES || target == ImportTarget.SALE_LINES;
        boolean parties = target == ImportTarget.CUSTOMERS || target == ImportTarget.SUPPLIERS;
        root.put("doc_kind", lines || (amount && qty && allLine) ? "invoice" : parties ? "party_list" : "other");
        return root;
    }

    /** The first row (of the first ten) with two cells that name a field (one in a one-column file); -1 when none. */
    private static int headerRow(List<List<String>> cells, ImportTarget target) {
        // A one-cell row is the heading only in a one-column file; elsewhere it's a title ("Stock Status").
        boolean oneColumn = cells.stream().allMatch(r -> r.stream().filter(c -> c != null && !c.isBlank()).distinct().count() <= 1);
        for (int i = 0; i < Math.min(10, cells.size()); i++) {
            int named = 0, filled = 0;
            // A merged title ("Price List" across the sheet) is one cell, however many columns it spans.
            for (String c : new java.util.LinkedHashSet<>(cells.get(i))) {
                if (key(c, target) != null) named++;
                if (c != null && !c.isBlank()) filled++;
            }
            if (named >= 2 || (named == 1 && filled == 1 && oneColumn)) return i;
        }
        return -1;
    }

    /** The answer key a heading stands for, by its words; null when none. */
    static String key(String heading, ImportTarget target) {
        if (heading == null) return null;
        String h = heading.toLowerCase(Locale.ROOT);
        for (String[] w : HINDI) h = h.replace(w[0], w[1]);
        boolean lines = target == ImportTarget.PURCHASE_LINES || target == ImportTarget.SALE_LINES;
        if (h.contains("wholesale") || h.contains("barcode") || h.contains("gst %") || h.contains("hsn")) return null;
        switch (target) {
            case PRODUCTS -> {
                if (h.contains("mrp")) return "mrp";
                if (h.contains("cost") || h.contains("purchase")) return "cost_price";
                if (h.contains("sale") || h.contains("selling") || h.contains("price") || h.contains("rate")) return "sale_price";
                if (h.contains("qty") || h.contains("quantity") || h.contains("stock") || h.contains("opening")) return "qty";
                if (h.contains("unit") || h.contains("uom")) return "unit";
                if (h.contains("category") || h.contains("group")) return "category";
                if (h.contains("company") || h.contains("brand")) return "company";
                if (h.contains("godown") || h.contains("location") || h.contains("material centre") || h.contains("warehouse")) return "godown";
                if (h.contains("name") || h.contains("item") || h.contains("product") || h.contains("particular")
                        || h.contains("description")) return "name";
            }
            case CUSTOMERS, SUPPLIERS -> {
                if (h.contains("mob") || h.contains("phone") || h.contains("contact")) return "mobile";
                if (h.contains("gstin")) return "gstin";
                if (h.contains("dr/cr") || h.equals("dr") || h.equals("cr") || h.contains("type")) return "dr_cr";
                if (h.contains("balance") || h.contains("bal.") || h.contains("due") || h.contains("outstanding") || h.contains("opening")) return "balance";
                if (h.contains("city") || h.contains("town")) return "city";
                if (h.contains("state")) return "state";
                if (h.contains("pin")) return "pin";
                if (h.contains("address 2") || h.contains("address2") || h.contains("address line 2")) return "address2";
                if (h.equals("group") || h.equals("under") || h.contains("group name")) return "group";
                if (h.contains("address")) return "address";
                if (h.contains("name") || h.contains("party") || h.contains("customer") || h.contains("supplier")) return "name";
            }
            case DUES -> {
                if (h.contains("mobile") || h.contains("phone")) return "mobile";
                if (h.contains("date")) return "date";
                if (h.contains("bill") || h.contains("invoice") || h.contains("ref") || h.contains("voucher")) return "reference";
                if (h.contains("amount") || h.contains("due") || h.contains("balance") || h.contains("pending")) return "amount";
                if (h.contains("name") || h.contains("customer") || h.contains("party")) return "name";
            }
            default -> {
                if (!lines) return null;
                if (h.contains("mrp")) return "mrp";
                if (h.contains("disc")) return "discount_percent";
                if (h.contains("amount") || h.contains("total") || h.contains("value")) return "amount";
                if (h.contains("rate") || h.contains("price") || h.contains("cost")) return "price";
                if (h.contains("qty") || h.contains("quantity")) return "quantity";
                if (h.contains("unit") || h.contains("uom") || h.contains("per")) return "unit";
                if (h.contains("name") || h.contains("item") || h.contains("product") || h.contains("particular")
                        || h.contains("description")) return "product";
            }
        }
        return null;
    }
}
