package com.server.multifirm;

import com.server.importing.ColumnMapping;
import com.server.importing.DocKind;
import com.server.importing.DocumentVision;
import com.server.importing.ImportTarget;
import com.server.importing.RawDocument;
import com.server.importing.RawTable;
import com.server.importing.TargetField;
import com.server.importing.VisionRead;
import com.server.model.Customer;
import com.server.model.Shop;
import com.server.model.User;
import com.server.service.UniversalImportService;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The universal import (3 Nov 2026, plan §4 Stage 5) end to end: read a file into a preview,
 * change the columns, start it, and what's saved is what the preview showed. Unread rows go in only
 * once fixed, excluded rows never, importing the same file again adds nothing, a customer list's
 * balances can go in as opening dues, and an invoice on the Purchases import is sent to Update
 * Inventory. Uploads are the firm's own, kept 30 minutes, 10 MB at most and 2 a firm; who may import
 * is who may add to that list; the old import URLs answer as before, and now take any file.
 * <p>
 * The vision model is a fake (no model calls in tests), swapped into the shared test context. A
 * multi-page PDF is read on every page.
 */
class UniversalImportTest extends VerifyFixtures {

    @Autowired private UniversalImportService universal;
    private final FakeVision vision = new FakeVision();
    private Object realVision;

    @BeforeEach
    void fakeVision() {
        realVision = ReflectionTestUtils.getField(universal, "vision");
        // Text files are read by the tests' stub AI (StubTextVision) unless a test stubs lines.
        vision.text = (DocumentVision) realVision;
        ReflectionTestUtils.setField(universal, "vision", vision);
    }

    @AfterEach
    void realVision() {
        ReflectionTestUtils.setField(universal, "vision", realVision);
    }

    // ───────────────────────────────────────────────────────────────── helpers

    private MvcResult read(User u, Shop firm, ImportTarget target, String name, byte[] bytes) throws Exception {
        MvcResult r = mvc.perform(multipart("/api/v1/imports/read")
                .file(new MockMultipartFile("file", name, "application/octet-stream", bytes))
                .param("target", target.name())
                .cookie(cookie(u)).header("X-Shop-Id", firm.getId())).andReturn();
        if (r.getResponse().getStatus() == 200) {
            JsonNode b = body(r);
            if (b.hasNonNull("uploadId")) previews.put(b.path("uploadId").asString(), b.path("preview"));
        }
        return r;
    }

    /** Each upload's last preview, so its start can type the MRPs its review would ask for. */
    private final Map<String, JsonNode> previews = new HashMap<>();

    /**
     * The request with an MRP typed for each product row the file gave none (new, or already in Munim),
     * as the review asks: since 13 Nov 2026 every product a products import brings in needs one.
     * MrpRequiredTest checks the refusal itself.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> typedMrps(String id, Map<String, Object> request) {
        JsonNode p = previews.get(id);
        if (p == null || !"PRODUCTS".equals(p.path("target").asString())) return request;
        Map<Integer, Map<String, Object>> fixed = new LinkedHashMap<>();
        Object given = request.get("fixedRows");
        if (given instanceof List<?> list) {
            for (Object o : list) {
                Map<String, Object> f = new LinkedHashMap<>((Map<String, Object>) o);
                f.put("values", new LinkedHashMap<>((Map<String, Object>) f.getOrDefault("values", Map.of())));
                fixed.put(((Number) f.get("row")).intValue(), f);
            }
        }
        boolean typed = false;
        for (JsonNode row : p.path("rows")) {
            String status = row.path("status").asString();
            if (!List.of("OK", "CHECK", "DUPLICATE").contains(status)) continue;
            JsonNode mrp = row.path("values").path("mrp");
            boolean hasMrp = !mrp.isMissingNode() && !mrp.isNull() && !mrp.asString().isBlank();
            // And a sale price (at or under any MRP) for a new product's row with none: since 14 Nov 2026.
            JsonNode sale = row.path("values").path("sale_price");
            boolean hasSale = "DUPLICATE".equals(status) || (!sale.isMissingNode() && !sale.isNull() && !sale.asString().isBlank());
            if (hasMrp && hasSale) continue;
            int at = row.path("row").asInt();
            Map<String, Object> f = fixed.computeIfAbsent(at, k -> new LinkedHashMap<>(Map.of("row", k, "values", new LinkedHashMap<String, Object>())));
            if (!hasMrp) ((Map<String, Object>) f.get("values")).putIfAbsent("mrp", "99999");
            if (!hasSale) ((Map<String, Object>) f.get("values")).putIfAbsent("sale_price", "1");
            typed = true;
        }
        if (!typed) return request;
        Map<String, Object> out = new LinkedHashMap<>(request);
        out.put("fixedRows", new ArrayList<>(fixed.values()));
        return out;
    }

    private JsonNode readOk(Shop firm, ImportTarget target, String name, byte[] bytes) throws Exception {
        MvcResult r = read(owner, firm, target, name, bytes);
        assertStatus(r, 200);
        return body(r);
    }

    private MvcResult preview(User u, Shop firm, String id, Map<String, Object> choice) throws Exception {
        MvcResult r = call(u, firm, post("/api/v1/imports/" + id + "/preview"), choice);
        if (r.getResponse().getStatus() == 200) previews.put(id, body(r));
        return r;
    }

    private MvcResult start(User u, Shop firm, String id, Map<String, Object> request) throws Exception {
        return call(u, firm, post("/api/v1/imports/" + id + "/start"), typedMrps(id, request));
    }

    private JsonNode started(Shop firm, String id, Map<String, Object> request) throws Exception {
        MvcResult r = start(owner, firm, id, request);
        assertStatus(r, 201);
        return body(r);
    }

    private static Map<String, Object> pick(int index, String field) {
        Map<String, Object> m = new HashMap<>();
        m.put("index", index);
        m.put("field", field);
        return m;
    }

    private static Map<String, Object> request(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    /** A real JPEG (a few grey lines on white), as a phone sends one. */
    private static byte[] jpeg() throws Exception {
        BufferedImage img = new BufferedImage(200, 120, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 200, 120);
        g.setColor(Color.DARK_GRAY);
        for (int y = 20; y < 120; y += 20) g.drawLine(10, y, 190, y);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    private static byte[] tallyUtf16() throws Exception {
        try (InputStream in = UniversalImportTest.class.getResourceAsStream("/imports/tally-masters.xml")) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(0xFF);
            out.write(0xFE);
            out.writeBytes(text.getBytes(StandardCharsets.UTF_16LE));
            return out.toByteArray();
        }
    }

    /**
     * Stands in for the vision model: the lines it "reads" per target, shaped as DocumentVision's
     * contract says (the target's non-ignored fields, one-to-one, then the line's text).
     */
    static final class FakeVision implements DocumentVision {
        DocKind kind = DocKind.OTHER;
        final Map<ImportTarget, List<Map<String, String>>> lines = new EnumMap<>(ImportTarget.class);
        /** When set, text files of a target with no stubbed lines go to this reader (the tests' stub AI). */
        DocumentVision text;
        /** True: every text file goes to {@link #text}, even with lines stubbed (they are then for photos only). */
        boolean linesForPhotosOnly;

        @Override
        public boolean configured() {
            return true;
        }

        /** A text file reads as a photo does: the same stubbed lines (the AI reads every file, 9 Nov 2026). */
        @Override
        public VisionRead readText(RawDocument doc, ImportTarget target, long shopId) {
            // Lines stubbed for this target win; otherwise the tests' stub AI reads the file's text.
            return text != null && (linesForPhotosOnly || !lines.containsKey(target)) ? text.readText(doc, target, shopId) : read(doc, target, shopId);
        }

        @Override
        public VisionRead read(RawDocument doc, ImportTarget target, long shopId) {
            List<TargetField> fields = target.fields().stream().filter(f -> f.role() != TargetField.Role.IGNORED).toList();
            List<List<String>> cells = new ArrayList<>();
            List<Integer> pages = new ArrayList<>();
            for (Map<String, String> line : lines.getOrDefault(target, List.of())) {
                List<String> row = new ArrayList<>();
                for (TargetField f : fields) row.add(line.getOrDefault(f.key(), ""));
                row.add(String.join(" ", line.values()));
                cells.add(row);
                pages.add(1);
            }
            List<ColumnMapping.Column> columns = new ArrayList<>();
            for (int i = 0; i < fields.size(); i++) {
                columns.add(new ColumnMapping.Column(i, fields.get(i).label(), fields.get(i).key(), 1.0, "read from the photo", null));
            }
            columns.add(new ColumnMapping.Column(fields.size(), "Text", null, 0, "the line as seen", null));
            ColumnMapping mapping = new ColumnMapping(target, 0, -1, 0, 0, cells.size(), columns, 1.0, ColumnMapping.Level.OK,
                    ColumnMapping.Source.VISION, null, List.of(), List.of());
            return new VisionRead(RawTable.of("Photo", cells), pages, mapping, kind, List.of("Item", "Qty"), null, List.of());
        }
    }

    // ───────────────────────────────────────────────────── preview → start

    /** {@code POST /imports/read?wait=}: a read of minutes goes on as a job (13 Nov 2026, CloudFront's 60 s). */
    private MvcResult readAsJob(Shop firm, String name, byte[] bytes) throws Exception {
        return mvc.perform(multipart("/api/v1/imports/read")
                .file(new MockMultipartFile("file", name, "application/octet-stream", bytes))
                .param("target", ImportTarget.PRODUCTS.name()).param("wait", "0")
                .cookie(cookie(owner)).header("X-Shop-Id", firm.getId())).andReturn();
    }

    /** The job's answer: 202 while it's read, then the read's own answer (status and body). */
    private MvcResult followed(Shop firm, MvcResult first) throws Exception {
        MvcResult r = first;
        for (int i = 0; i < 100 && r.getResponse().getStatus() == 202; i++) {
            String readId = body(r).path("readId").asString();
            assertThat(readId).isNotBlank();
            Thread.sleep(50);
            r = call(owner, firm, GET("/api/v1/imports/reads/" + readId));
        }
        return r;
    }

    @Test
    void aReadWithWait_goesOnAsAJob_answeredOnce_toWhoReadItOnly() throws Exception {
        String csv = "Item name,Qty\nJob read " + run + ",5\n";
        MvcResult first = readAsJob(firmA, "items.csv", utf8(csv));
        assertThat(first.getResponse().getStatus()).isIn(200, 202);
        if (first.getResponse().getStatus() == 202) {
            String readId = body(first).path("readId").asString();
            // Another person, in another firm, never gets it.
            assertStatus(call(otherOwner, firmC, GET("/api/v1/imports/reads/" + readId)), 404);
        }
        MvcResult done = followed(firmA, first);
        assertStatus(done, 200);
        JsonNode read = body(done);
        assertThat(read.path("uploadId").asString()).isNotBlank();
        assertThat(read.path("preview").path("counts").path("ok").asInt()).isEqualTo(1);
        if (first.getResponse().getStatus() == 202) {
            // Answered once: asked again, it has ended.
            assertStatus(call(owner, firmA, GET("/api/v1/imports/reads/" + body(first).path("readId").asString())), 404);
        }
    }

    @Test
    void aReadAsAJob_thatFails_answersAsTheRequestWould() throws Exception {
        byte[] empty = new byte[0];
        MvcResult direct = read(owner, firmA, ImportTarget.PRODUCTS, "empty.csv", empty);
        MvcResult job = followed(firmA, readAsJob(firmA, "empty.csv", empty));
        assertThat(direct.getResponse().getStatus()).isGreaterThanOrEqualTo(400);
        assertStatus(job, direct.getResponse().getStatus());
        assertThat(body(job).path("error").asString()).isEqualTo(body(direct).path("error").asString());
    }

    @Test
    void aFile_isPreviewed_thenSavedAsThePreviewShowedIt_andAgainAddsNothing() throws Exception {
        String csv = "Item name,Category,Unit,Sale price,Cost price,Wholesale price,Barcode,Opening qty,MRP\n"
                + "Parle-G 100g,Biscuits,PC,10,8.50,9,8901719101038,120,12\n"
                + "Tata Salt 1kg,Grocery,PKT,28,24,26,,60,30\n";
        JsonNode read = readOk(firmA, ImportTarget.PRODUCTS, "items.csv", utf8(csv));
        String id = read.path("uploadId").asString();
        JsonNode preview = read.path("preview");
        assertThat(preview.path("target").asString()).isEqualTo("PRODUCTS");
        assertThat(preview.path("canImport").asBoolean()).isTrue();
        assertThat(preview.path("counts").path("rows").asInt()).isEqualTo(2);
        assertThat(preview.path("counts").path("ok").asInt()).isEqualTo(2);
        assertThat(preview.path("rows")).hasSize(2);
        assertThat(preview.path("fields").toString()).contains("sale_price").contains("mrp");
        assertThat(count("SELECT COUNT(*) FROM products WHERE shop_id = ?", firmA.getId())).as("a preview saves nothing").isZero();

        JsonNode done = started(firmA, id, request());
        assertThat(done.path("imported").asInt()).isEqualTo(2);
        assertThat(done.has("skippedNames")).isTrue();
        assertThat(done.has("errors")).isTrue();
        assertThat(done.has("notes")).isTrue();
        Map<String, Object> parle = jdbc.queryForMap("SELECT selling_price, cost_price, wholesale_price, barcode, stock_quantity, unit,"
                + " (SELECT name FROM categories c WHERE c.id = p.category_id) AS category FROM products p WHERE shop_id = ? AND name = ?",
                firmA.getId(), "Parle-G 100g");
        assertThat((BigDecimal) parle.get("selling_price")).isEqualByComparingTo("10");
        assertThat((BigDecimal) parle.get("cost_price")).as("MRP is never cost (owner, 3 Nov 2026)").isEqualByComparingTo("8.50");
        // The AI read has no wholesale price or barcode (the photo's fields, 9 Nov 2026).
        assertThat((BigDecimal) parle.get("stock_quantity")).isEqualByComparingTo("120");
        assertThat(parle.get("category")).isEqualTo("Biscuits");
        assertThat(jdbc.queryForObject("SELECT details FROM audit_log WHERE shop_id = ? AND action = 'PRODUCTS_IMPORTED' "
                + "ORDER BY id DESC LIMIT 1", String.class, firmA.getId())).isEqualTo("2 products · from CSV");
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE shop_id = ? AND action = 'PRODUCT_CREATED'", firmA.getId()))
                .as("each product added has its own entry").isEqualTo(2);

        assertThat(preview(owner, firmA, id, Map.of()).getResponse().getStatus())
                .as("an upload is forgotten once its import starts").isEqualTo(404);

        JsonNode again = readOk(firmA, ImportTarget.PRODUCTS, "items.csv", utf8(csv)).path("preview");
        assertThat(again.path("counts").path("duplicate").asInt()).as("already in Munim").isEqualTo(2);
        assertThat(again.path("rows").get(0).path("status").asString()).isEqualTo("DUPLICATE");
        assertThat(again.path("rows").get(0).path("match").path("name").asString()).isEqualTo("Parle-G 100g");
        String id2 = readOk(firmA, ImportTarget.PRODUCTS, "items.csv", utf8(csv)).path("uploadId").asString();
        JsonNode twice = started(firmA, id2, request("duplicates", "SKIP"));
        assertThat(twice.path("imported").asInt()).isZero();
        assertThat(twice.path("skipped").asInt()).isEqualTo(2);
        assertThat(twice.path("updated").asInt()).as("skipped, not updated").isZero();
        assertThat(count("SELECT COUNT(*) FROM products WHERE shop_id = ? AND stock_quantity = 120", firmA.getId())).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM products WHERE shop_id = ?", firmA.getId())).isEqualTo(2);
    }

    /** The preview row (its {@code row}) of the product named {@code name}. */
    private static int rowOf(JsonNode preview, String name) {
        for (JsonNode r : preview.path("rows")) if (name.equals(r.path("values").path("name").asString())) return r.path("row").asInt();
        throw new AssertionError("No row for " + name);
    }

    private Map<String, Object> productRow(String name) {
        return jdbc.queryForMap("SELECT id, stock_quantity, cost_price, selling_price, wholesale_price FROM products"
                + " WHERE shop_id = ? AND name = ?", firmA.getId(), name);
    }

    /**
     * Products already in Munim are updated, not skipped (owner, 3 Nov 2026): the file's qty added to
     * stock in the default godown, cost, sale and wholesale prices set, with stock history, price
     * history and activity entries; a row switched to Skip is left alone; the same upload never goes
     * in twice; a fresh upload of the same file adds its stock again.
     */
    @Test
    void productsAlreadyInMunim_areUpdated_unlessSkipped_andTheSameUploadNeverTwice() throws Exception {
        List<String> existing = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            long id = product(firmA, "Old item " + i, 100, 10, null);
            existing.add(jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, id));
        }
        StringBuilder csv = new StringBuilder("Item name,Sale price,Cost price,Wholesale price,Qty\n");
        for (String name : existing) csv.append(name).append(",70,52.50,65,60\n");
        for (int i = 0; i < 8; i++) csv.append("New item ").append(i).append(",20,15,18,30\n");

        JsonNode read = readOk(firmA, ImportTarget.PRODUCTS, "stock.csv", utf8(csv.toString()));
        String id = read.path("uploadId").asString();
        assertThat(read.path("preview").path("counts").path("duplicate").asInt()).isEqualTo(5);
        JsonNode done = started(firmA, id, request());
        assertThat(done.path("imported").asInt()).as("8 new").isEqualTo(8);
        assertThat(done.path("updated").asInt()).as("5 updated").isEqualTo(5);
        assertThat(done.path("skipped").asInt()).isZero();
        assertThat(done.path("updatedNames").toString()).contains(existing.get(0));
        assertThat(count("SELECT COUNT(*) FROM products WHERE shop_id = ?", firmA.getId())).isEqualTo(13);
        for (String name : existing) {
            Map<String, Object> p = productRow(name);
            assertThat((BigDecimal) p.get("stock_quantity")).as("10 + 60").isEqualByComparingTo("70");
            assertThat((BigDecimal) p.get("cost_price")).isEqualByComparingTo("52.50");
            assertThat((BigDecimal) p.get("selling_price")).isEqualByComparingTo("70");
            long pid = ((Number) p.get("id")).longValue();
            assertThat(warehouseStock(pid)).as("in the default godown").isEqualTo(70);
            assertThat(count("SELECT COUNT(*) FROM stock_history WHERE product_id = ? AND change_type = 'ADJUSTMENT'"
                    + " AND quantity_change = 60 AND reason = 'Import (CSV)'", pid)).isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM price_history WHERE product_id = ? AND old_price = 100 AND new_price = 70", pid))
                    .isEqualTo(1);
        }
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE shop_id = ? AND action = 'STOCK_ADJUSTED'", firmA.getId()))
                .isEqualTo(5);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE shop_id = ? AND action = 'PRODUCT_EDITED'", firmA.getId()))
                .isEqualTo(5);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE shop_id = ? AND action = 'PRODUCT_CREATED'"
                + " AND details LIKE 'New item%'", firmA.getId())).isEqualTo(8);

        // The same upload again (a double tap, a retry): refused, nothing added twice.
        assertThat(start(owner, firmA, id, request()).getResponse().getStatus()).isEqualTo(404);
        assertThat((BigDecimal) productRow(existing.get(0)).get("stock_quantity")).isEqualByComparingTo("70");

        // A fresh upload of the same file: all 13 are in Munim now; one row switched to Skip.
        JsonNode again = readOk(firmA, ImportTarget.PRODUCTS, "stock.csv", utf8(csv.toString()));
        assertThat(again.path("preview").path("counts").path("duplicate").asInt()).isEqualTo(13);
        int skipRow = rowOf(again.path("preview"), existing.get(1));
        JsonNode second = started(firmA, again.path("uploadId").asString(), request("rowActions", Map.of(String.valueOf(skipRow), "SKIP")));
        assertThat(second.path("imported").asInt()).isZero();
        assertThat(second.path("updated").asInt()).isEqualTo(12);
        assertThat(second.path("skipped").asInt()).isEqualTo(1);
        assertThat(second.path("skippedNames").toString()).contains(existing.get(1));
        assertThat((BigDecimal) productRow(existing.get(0)).get("stock_quantity")).as("70 + 60").isEqualByComparingTo("130");
        assertThat((BigDecimal) productRow(existing.get(1)).get("stock_quantity")).as("skipped").isEqualByComparingTo("70");
        assertThat((BigDecimal) productRow("New item 0").get("stock_quantity")).as("30 + 30").isEqualByComparingTo("60");
        assertThat(count("SELECT COUNT(*) FROM price_history WHERE product_id = ?",
                ((Number) productRow(existing.get(0)).get("id")).longValue())).as("same price: no new entry").isEqualTo(1);

        // Two starts of one upload at once: only one goes in.
        String id3 = readOk(firmA, ImportTarget.PRODUCTS, "stock.csv", utf8(csv.toString())).path("uploadId").asString();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<Integer> go = () -> start(owner, firmA, id3, request()).getResponse().getStatus();
            List<java.util.concurrent.Future<Integer>> both = pool.invokeAll(List.of(go, go));
            List<Integer> codes = new ArrayList<>();
            for (java.util.concurrent.Future<Integer> f : both) codes.add(f.get());
            assertThat(codes).as("one start goes in").contains(201);
        } finally {
            pool.shutdown();
        }
        assertThat((BigDecimal) productRow(existing.get(0)).get("stock_quantity")).as("130 + 60, once").isEqualByComparingTo("190");
    }

    /**
     * The Products page's import (owner, 8 Nov 2026): details and prices only. A file's qty and godown
     * are never saved, even when the request picks a godown: a new product starts at 0, one already in
     * Munim keeps its stock and gets its prices and MRP, and no godown is added. The same file without
     * the flag (the Inventory page) adds the stock as before.
     */
    @Test
    void theProductsPageImport_savesDetailsOnly_neverStock() throws Exception {
        long oldId = product(firmA, "Details old", 100, 10, null);
        String old = jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, oldId);
        String fresh = "Details new " + System.nanoTime();
        int godowns = count("SELECT COUNT(*) FROM warehouses WHERE shop_id = ?", firmA.getId());
        String csv = "Item name,Qty,Godown,MRP,Sale price,Cost price\n"
                + old + ",60,Back store,120,90,70\n"
                + fresh + ",30,Back store,50,40,30\n";

        JsonNode read = readOk(firmA, ImportTarget.PRODUCTS, "products.csv", utf8(csv));
        assertThat(read.path("preview").path("counts").path("duplicate").asInt()).isEqualTo(1);
        // Stock sent anyway (an old or changed app): ignored.
        JsonNode done = started(firmA, read.path("uploadId").asString(), request("detailsOnly", true,
                "godown", "Picked store", "rowGodowns", Map.of("0", "Picked store", "1", "Picked store"), "pickedGodowns", List.of(0, 1)));
        assertThat(done.path("imported").asInt()).as("1 new").isEqualTo(1);
        assertThat(done.path("updated").asInt()).as("1 updated").isEqualTo(1);

        Map<String, Object> o = jdbc.queryForMap("SELECT stock_quantity, mrp, selling_price, cost_price FROM products WHERE id = ?", oldId);
        assertThat((BigDecimal) o.get("stock_quantity")).as("stock left as it was").isEqualByComparingTo("10");
        assertThat((BigDecimal) o.get("mrp")).isEqualByComparingTo("120");
        assertThat((BigDecimal) o.get("selling_price")).isEqualByComparingTo("90");
        assertThat((BigDecimal) o.get("cost_price")).isEqualByComparingTo("70");
        assertThat(warehouseStock(oldId)).isEqualTo(10);
        long newId = jdbc.queryForObject("SELECT id FROM products WHERE shop_id = ? AND name = ?", Long.class, firmA.getId(), fresh);
        Map<String, Object> n = jdbc.queryForMap("SELECT stock_quantity, mrp, selling_price, cost_price FROM products WHERE id = ?", newId);
        assertThat((BigDecimal) n.get("stock_quantity")).as("a new product starts at 0").isEqualByComparingTo("0");
        assertThat((BigDecimal) n.get("mrp")).isEqualByComparingTo("50");
        assertThat((BigDecimal) n.get("selling_price")).isEqualByComparingTo("40");
        assertThat((BigDecimal) n.get("cost_price")).isEqualByComparingTo("30");
        assertThat(warehouseStock(newId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM stock_history WHERE product_id IN (?, ?) AND quantity_change <> 0 AND reason LIKE 'Import%'",
                oldId, newId)).as("no stock moved").isZero();
        assertThat(count("SELECT COUNT(*) FROM warehouses WHERE shop_id = ?", firmA.getId())).as("no godown added").isEqualTo(godowns);

        // The Inventory page: the same file adds its stock.
        JsonNode again = readOk(firmA, ImportTarget.PRODUCTS, "products.csv", utf8(csv));
        JsonNode inventory = started(firmA, again.path("uploadId").asString(), request());
        assertThat(inventory.path("updated").asInt()).isEqualTo(2);
        assertThat(BigDecimal.valueOf(stock(oldId))).as("10 + 60").isEqualByComparingTo("70");
        assertThat(BigDecimal.valueOf(stock(newId))).as("0 + 30").isEqualByComparingTo("30");
    }

    /** Someone who may not change prices: the stock is added, the prices are left as they are, and the answer says so. */
    @Test
    void anImportWithoutPricePermission_leavesPricesAsTheyAre() throws Exception {
        long pid = product(firmA, "Priced item", 100, 10, null);
        jdbc.update("UPDATE products SET mrp = 120 WHERE id = ?", pid); // its own MRP: an import's products need one (13 Nov 2026)
        String name = jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, pid);
        String csv = "Item name,Sale price,Cost price,Qty\n" + name + ",70,52.50,60\n";
        String id = readOk(firmA, ImportTarget.PRODUCTS, "stock.csv", utf8(csv)).path("uploadId").asString();
        com.server.security.UserPrincipal principal = new com.server.security.UserPrincipal(owner.getId(), firmA.getId(),
                "INVENTORY_MANAGER", false);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(principal, null,
                        List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("PRODUCTS_MANAGE"))));
        Object answer;
        try {
            assertThat(UniversalImportService.mayChangePrices(principal)).isFalse();
            answer = universal.start(principal, java.util.UUID.fromString(id),
                    new com.server.importing.StartRequest(null, null, null, null, null, false), 25, false).getBody();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        assertThat(answer).isInstanceOf(UniversalImportService.Started.class);
        UniversalImportService.Started done = (UniversalImportService.Started) answer;
        assertThat(done.updated()).isEqualTo(1);
        assertThat(done.notes()).anyMatch(n -> n.startsWith("Prices left unchanged"));
        Map<String, Object> p = productRow(name);
        assertThat((BigDecimal) p.get("stock_quantity")).isEqualByComparingTo("70");
        assertThat((BigDecimal) p.get("selling_price")).isEqualByComparingTo("100");
        assertThat(p.get("cost_price")).isNull();
        assertThat(count("SELECT COUNT(*) FROM price_history WHERE product_id = ?", pid)).isZero();
    }

    @Test
    void unreadRows_goInOnlyFixed_andExcludedRowsNever() throws Exception {
        String csv = "Name,Mobile,City\nRam Traders,9876500011,Indore\n,9876500012,Ujjain\nShyam Stores,,Dewas\nLeft Out,,Bhopal\n";
        JsonNode read = readOk(firmA, ImportTarget.CUSTOMERS, "parties.csv", utf8(csv));
        JsonNode preview = read.path("preview");
        assertThat(preview.path("counts").path("unread").asInt()).isEqualTo(1);
        JsonNode unread = null;
        for (JsonNode r : preview.path("rows")) if ("UNREAD".equals(r.path("status").asString())) unread = r;
        assertThat(unread).isNotNull();
        assertThat(unread.path("raw").toString()).contains("Ujjain");
        int unreadRow = unread.path("row").asInt();
        int leftOutRow = preview.path("rows").get(3).path("row").asInt();

        // Not fixed: listed among the errors, never imported.
        JsonNode plain = started(firmA, read.path("uploadId").asString(), request("excludedRows", List.of(leftOutRow)));
        assertThat(plain.path("imported").asInt()).isEqualTo(2);
        // The AI read's rows are named by page ("Page 1, row 2").
        assertThat(plain.path("errors").toString()).contains("row " + (unreadRow + 1));
        assertThat(count("SELECT COUNT(*) FROM customers WHERE shop_id = ? AND name = 'Left Out'", firmA.getId())).isZero();

        // Fixed: read again, and in.
        String id = readOk(firmA, ImportTarget.CUSTOMERS, "parties.csv", utf8(csv)).path("uploadId").asString();
        JsonNode fixed = started(firmA, id, request("excludedRows", List.of(leftOutRow),
                "fixedRows", List.of(Map.of("row", unreadRow, "values", Map.of("name", "Mohan Kirana")))));
        assertThat(fixed.path("imported").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT city FROM customers WHERE shop_id = ? AND name = 'Mohan Kirana'", String.class,
                firmA.getId())).isEqualTo("Ujjain");
        assertThat(count("SELECT COUNT(*) FROM customers WHERE shop_id = ? AND name = 'Left Out'", firmA.getId())).isZero();
    }

    @Test
    void customerBalances_canGoInAsOpeningDues_once() throws Exception {
        String csv = "Name,Mobile,Balance\nKumar Stores,9826011111,2500\nPatel Oils,,1200\nNo Dues Co,,0\n";
        String id = readOk(firmB, ImportTarget.CUSTOMERS, "accounts.csv", utf8(csv)).path("uploadId").asString();
        JsonNode done = started(firmB, id, request("alsoDues", true));
        assertThat(done.path("imported").asInt()).isEqualTo(3);
        assertThat(done.path("dues").path("added").asInt()).isEqualTo(2);
        assertThat(done.path("notes").get(0).asString()).contains("2 balances added as opening dues");
        assertThat(jdbc.queryForObject("SELECT total_due FROM customers WHERE shop_id = ? AND name = 'Kumar Stores'",
                BigDecimal.class, firmB.getId())).isEqualByComparingTo("2500");
        assertThat(count("SELECT COUNT(*) FROM customer_opening_dues WHERE shop_id = ?", firmB.getId())).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE shop_id = ? AND action = 'CUSTOMER_DUES_IMPORTED'", firmB.getId()))
                .isEqualTo(1);

        String again = readOk(firmB, ImportTarget.CUSTOMERS, "accounts.csv", utf8(csv)).path("uploadId").asString();
        JsonNode twice = started(firmB, again, request("alsoDues", true));
        assertThat(twice.path("imported").asInt()).isZero();
        assertThat(twice.path("dues").path("added").asInt()).as("the same balances add nothing twice").isZero();
        assertThat(count("SELECT COUNT(*) FROM customer_opening_dues WHERE shop_id = ?", firmB.getId())).isEqualTo(2);

        String suppliers = readOk(firmB, ImportTarget.SUPPLIERS, "accounts.csv", utf8(csv)).path("uploadId").asString();
        assertStatus(start(owner, firmB, suppliers, request("alsoDues", true)), 400);
    }

    @Test
    void anInvoiceOnThePurchasesImport_isSentToUpdateInventory() throws Exception {
        // With an MRP: rows without one would all be listed, for it to be typed (13 Nov 2026).
        StringBuilder invoice = new StringBuilder("Item name,Qty,Rate,Amount,MRP\n");
        for (int i = 1; i <= 30; i++) invoice.append("Item Number ").append((char) ('A' + i % 26)).append(i).append(",2,10,20,25\n");
        JsonNode read = readOk(firmA, ImportTarget.PRODUCTS, "Tax Invoice 123.csv", utf8(invoice.toString()));
        JsonNode p = read.path("preview");
        assertThat(p.path("suggestedTarget").asString()).isEqualTo("PURCHASE_LINES");
        assertThat(p.path("docKind").asString()).isEqualTo("INVOICE");
        // The review has every row (up to ReadResult.MAX_FIX_ROWS) since its pages came (16 Nov 2026).
        assertThat(p.path("rows").size()).as("a product list shows every row, a page at a time").isEqualTo(30);
        // The same upload read as purchase lines (no second upload): every line comes, for the Update Inventory review.
        MvcResult asLines = call(owner, firmA, post("/api/v1/imports/" + read.path("uploadId").asString() + "/preview")
                .param("target", "PURCHASE_LINES"), Map.of());
        assertStatus(asLines, 200);
        assertThat(body(asLines).path("target").asString()).isEqualTo("PURCHASE_LINES");
        assertThat(body(asLines).path("rows")).hasSize(30);
        assertThat(call(cashier, firmA, post("/api/v1/imports/" + read.path("uploadId").asString() + "/preview")
                .param("target", "PURCHASE_LINES"), Map.of()).getResponse().getStatus()).isEqualTo(403);

        String list = "Item name,Sale price\nParle-G 100g,10\n";
        JsonNode priceList = readOk(firmA, ImportTarget.PRODUCTS, "price list.csv", utf8(list)).path("preview");
        assertThat(priceList.path("suggestedTarget").isNull()).isTrue();

        vision.kind = DocKind.INVOICE;
        vision.lines.put(ImportTarget.PRODUCTS, List.of(Map.of("name", "Parle-G 100g", "qty", "60")));
        JsonNode photo = readOk(firmA, ImportTarget.PRODUCTS, "bill.jpg", jpeg()).path("preview");
        assertThat(photo.path("suggestedTarget").asString()).isEqualTo("PURCHASE_LINES");

        // Its lines, read as purchase lines, carry the catalogue product they match; they're saved by Update Inventory.
        MvcResult made = call(owner, firmA, post("/api/v1/products"), Map.of("name", "Parle-G Gold Biscuit", "sellingPrice", 10));
        assertStatus(made, 201);
        long parle = body(made).path("id").asLong();
        String name = "Parle-G Gold Biscuit";
        JsonNode lines = readOk(firmA, ImportTarget.PURCHASE_LINES, "Tax Invoice 123.csv",
                utf8("Item name,Qty,Rate,Amount\n" + name + ",60,10,600\n")).path("preview");
        assertThat(lines.path("rows").get(0).path("match").path("id").asLong()).isEqualTo(parle);
        MvcResult save = start(owner, firmA, readOk(firmA, ImportTarget.PURCHASE_LINES, "inv.csv",
                utf8("Item name,Qty\nX,1\n")).path("uploadId").asString(), request());
        assertStatus(save, 400);
        assertThat(body(save).path("error").asString()).contains("Update Inventory");
    }

    @Test
    void aBillOnTheSuppliersImport_givesOnlyItsSeller() throws Exception {
        List<List<String>> bill = new ArrayList<>();
        bill.add(List.of("VS"));
        bill.add(List.of("GSTIN 23ABCDE1234F1Z8", "Ph 9826012345"));
        bill.add(List.of("Tax Invoice"));
        bill.add(List.of("Bill To", "SANDEEP Traders Saucer"));
        bill.add(List.of("Item name", "Quantity", "Price/ Unit", "Amount"));
        bill.add(List.of("BLACK soap dish", "12", "43.00", "516.00"));
        bill.add(List.of("WHITE soap tray", "12", "91.00", "1092.00"));
        bill.add(List.of("CLEAR 4 in 1", "8", "160.00", "1280.00"));
        bill.add(List.of("Total", "32", "", "2888.00"));
        int before = count("SELECT COUNT(*) FROM suppliers WHERE shop_id = ?", firmA.getId());
        for (byte[] file : List.of(textPdf(bill), csv(bill))) {
            String name = file[0] == '%' ? "Sale.pdf" : "Sale.csv";
            JsonNode read = readOk(firmA, ImportTarget.SUPPLIERS, name, file);
            JsonNode p = read.path("preview");
            assertThat(p.path("rows")).as(name).hasSize(1);
            JsonNode v = p.path("rows").get(0).path("values");
            assertThat(v.path("name").asString()).as(name).isEqualTo("VS");
            assertThat(v.path("gstin").asString()).as(name).isEqualTo("23ABCDE1234F1Z8");
            assertThat(v.path("mobile").asString()).as(name).isEqualTo("9826012345");
            assertThat(v.path("balance").isMissingNode() || v.path("balance").isNull()).as(name).isTrue();
            if (name.endsWith(".pdf")) assertThat(started(firmA, read.path("uploadId").asString(), request()).path("imported").asInt()).isEqualTo(1);
        }
        assertThat(count("SELECT COUNT(*) FROM suppliers WHERE shop_id = ?", firmA.getId())).as("only the seller").isEqualTo(before + 1);
        assertThat(jdbc.queryForObject("SELECT total_due FROM suppliers WHERE shop_id = ? AND name = 'VS'", BigDecimal.class,
                firmA.getId())).isEqualByComparingTo("0");

        // The same bill read for Update Inventory (Inventory's import) names its supplier, the seller.
        JsonNode lines = readOk(firmA, ImportTarget.PURCHASE_LINES, "Sale.pdf", textPdf(bill)).path("preview");
        assertThat(lines.path("header").path("party").asString()).isEqualTo("VS");
        assertThat(lines.path("counts").path("ok").asInt()).isEqualTo(3);

        // A list of suppliers is imported as before, balances and all.
        String list = "Name,Mobile,Balance\nBharat Oil Mills,9826011111,2500\nPatel Traders,,1200\n";
        JsonNode parties = readOk(firmA, ImportTarget.SUPPLIERS, "suppliers.csv", utf8(list)).path("preview");
        assertThat(parties.path("rows")).hasSize(2);
        assertThat(parties.path("docKind").asString()).isEqualTo("PARTY_LIST");
        assertThat(parties.path("rows").get(0).path("values").path("balance").decimalValue()).isEqualByComparingTo("2500");
    }

    @Test
    void photos_areReadByTheVisionModel_onEveryTarget() throws Exception {
        Customer sharma = customers.save(Customer.builder().name("Sharma Kirana Store").phone("9876500001").shop(firmA).build());
        vision.lines.put(ImportTarget.PRODUCTS, List.of(Map.of("name", "Haldi 100g", "qty", "5", "sale_price", "20")));
        vision.lines.put(ImportTarget.CUSTOMERS, List.of(Map.of("name", "Gupta Stores", "mobile", "9876500002")));
        vision.lines.put(ImportTarget.SUPPLIERS, List.of(Map.of("name", "Bharat Oil Mills", "balance", "40000")));
        vision.lines.put(ImportTarget.DUES, List.of(Map.of("customer_name", "Sharma Kirana Store", "mobile", "9876500001",
                "amount", "1500", "reference", "B-12")));
        vision.lines.put(ImportTarget.PURCHASE_LINES, List.of(Map.of("name", "Haldi 100g", "qty", "5", "rate", "18")));
        vision.lines.put(ImportTarget.SALE_LINES, List.of(Map.of("name", "Haldi 100g", "qty", "2", "unit_price", "20")));
        for (ImportTarget target : ImportTarget.values()) {
            JsonNode p = readOk(firmA, target, "photo.jpg", jpeg()).path("preview");
            assertThat(p.path("kind").asString()).as(target.name()).isEqualTo("IMAGE");
            assertThat(p.path("mapping").path("source").asString()).as(target.name()).isEqualTo("VISION");
            assertThat(p.path("counts").path("rows").asInt()).as(target.name()).isEqualTo(1);
        }
        String products = readOk(firmA, ImportTarget.PRODUCTS, "photo.jpg", jpeg()).path("uploadId").asString();
        assertThat(started(firmA, products, request()).path("imported").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT details FROM audit_log WHERE shop_id = ? AND action = 'PRODUCTS_IMPORTED' "
                + "ORDER BY id DESC LIMIT 1", String.class, firmA.getId())).isEqualTo("1 products · from photo");
        String suppliers = readOk(firmA, ImportTarget.SUPPLIERS, "photo.jpg", jpeg()).path("uploadId").asString();
        assertThat(started(firmA, suppliers, request()).path("imported").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT total_due FROM suppliers WHERE shop_id = ? AND name = 'Bharat Oil Mills'",
                BigDecimal.class, firmA.getId())).isEqualByComparingTo("40000");

        JsonNode dues = readOk(firmA, ImportTarget.DUES, "khata.jpg", jpeg());
        assertThat(dues.path("preview").path("rows").get(0).path("match").path("id").asLong()).isEqualTo(sharma.getId());
        JsonNode saved = started(firmA, dues.path("uploadId").asString(), request());
        assertThat(saved.path("imported").asInt()).isEqualTo(1);
        assertThat(customerDue(sharma.getId())).isEqualByComparingTo("1500");
        assertThat(jdbc.queryForObject("SELECT source FROM customer_opening_dues WHERE customer_id = ?", String.class, sharma.getId()))
                .isEqualTo("PHOTO");
        JsonNode again = readOk(firmA, ImportTarget.DUES, "khata.jpg", jpeg());
        assertThat(again.path("preview").path("counts").path("duplicate").asInt()).isEqualTo(1);
        assertThat(started(firmA, again.path("uploadId").asString(), request()).path("imported").asInt()).isZero();
        assertThat(customerDue(sharma.getId())).isEqualByComparingTo("1500");
    }

    @Test
    void duesFromAFile_matchTheirCustomers() throws Exception {
        Customer ramesh = customers.save(Customer.builder().name("Ramesh Provision Store").phone("9876500003").shop(firmA).build());
        String csv = "Customer,Mobile,Bill no.,Amount due\nRamesh Provision Store,,R-7,2200\nNobody Known,,R-8,900\n";
        JsonNode read = readOk(firmA, ImportTarget.DUES, "dues.csv", utf8(csv));
        assertThat(read.path("preview").path("rows").get(0).path("match").path("id").asLong()).isEqualTo(ramesh.getId());
        JsonNode done = started(firmA, read.path("uploadId").asString(), request());
        assertThat(done.path("imported").asInt()).isEqualTo(1);
        assertThat(done.path("errors").toString()).contains("Nobody Known");
        assertThat(customerDue(ramesh.getId())).isEqualByComparingTo("2200");
        assertThat(jdbc.queryForObject("SELECT written_ref FROM customer_opening_dues WHERE customer_id = ?", String.class,
                ramesh.getId())).isEqualTo("R-7");
    }

    @Test
    void aTallyFile_isPreviewedAndImported_asBefore() throws Exception {
        JsonNode read = readOk(firmA, ImportTarget.CUSTOMERS, "Master.xml", tallyUtf16());
        JsonNode p = read.path("preview");
        assertThat(p.path("format").asString()).isEqualTo("TALLY_XML");
        assertThat(p.path("counts").path("rows").asInt()).isEqualTo(4);
        JsonNode done = started(firmA, read.path("uploadId").asString(), request());
        assertThat(done.path("imported").asInt()).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT details FROM audit_log WHERE shop_id = ? AND action = 'CUSTOMERS_IMPORTED' "
                + "ORDER BY id DESC LIMIT 1", String.class, firmA.getId())).isEqualTo("4 customers · from Tally XML");

        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(zip)) {
            z.putNextEntry(new ZipEntry("Tally Export/Master.xml"));
            z.write(tallyUtf16());
        }
        JsonNode zipped = readOk(firmA, ImportTarget.CUSTOMERS, "Master.zip", zip.toByteArray()).path("preview");
        assertThat(zipped.path("counts").path("duplicate").asInt()).as("a re-import adds nothing").isEqualTo(4);
        JsonNode products = readOk(firmA, ImportTarget.PRODUCTS, "Master.xml", tallyUtf16());
        int rows = products.path("preview").path("counts").path("rows").asInt();
        JsonNode added = started(firmA, products.path("uploadId").asString(), request("excludedRows", List.of(0)));
        assertThat(added.path("imported").asInt()).as("excluded row 0 left out").isEqualTo(rows - 1);
    }

    // ───────────────────────────────────────────────────── the old URLs

    @Test
    void theOldReadUrls_takeAnyFile_andAnswerTheirShapes() throws Exception {
        Customer gupta = customers.save(Customer.builder().name("Gupta General Store").shop(firmA).build());
        String dues = "Customer,Mobile,Bill no.,Amount due\nGupta General Store,,G-1,700\n";
        MvcResult r = mvc.perform(multipart("/api/v1/customers/opening-dues/read")
                .file(new MockMultipartFile("photos", "dues.csv", "text/csv", utf8(dues)))
                .cookie(cookie(owner)).header("X-Shop-Id", firmA.getId())).andReturn();
        assertStatus(r, 200);
        JsonNode read = body(r);
        assertThat(read.path("photos").get(0).path("lines").asInt()).isEqualTo(1);
        assertThat(read.path("photos").get(0).path("error").isNull()).isTrue();
        JsonNode line = read.path("lines").get(0);
        assertThat(line.path("customerId").asLong()).isEqualTo(gupta.getId());
        assertThat(line.path("matchedBy").asString()).isEqualTo("NAME");
        assertThat(line.path("writtenRef").asString()).isEqualTo("G-1");
        assertThat(line.path("amount").decimalValue()).isEqualByComparingTo("700");
        for (String field : List.of("photo", "line", "name", "nameInEnglish", "mobile", "date", "dateText", "readable", "text",
                "customerName", "customerPhone", "alreadyThere", "alreadyAs", "alreadyAmount", "suggestions", "markedPaid")) {
            assertThat(line.has(field)).as(field).isTrue();
        }

        long parle = product(firmA, "Parle-G Biscuit", 10, 0, null);
        String name = jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, parle);
        MvcResult bill = mvc.perform(multipart("/api/v1/bills/parse-image")
                .file(new MockMultipartFile("file", "bill.csv", "text/csv", utf8("Item name,Qty,Rate,Amount\n" + name + ",6,8,48\n")))
                .cookie(cookie(owner)).header("X-Shop-Id", firmA.getId())).andReturn();
        assertStatus(bill, 200);
        JsonNode item = body(bill).get(0);
        assertThat(item.path("parsedName").asString()).isEqualTo(name);
        assertThat(item.path("quantity").decimalValue()).isEqualByComparingTo("6");
        assertThat(item.path("unitPrice").decimalValue()).isEqualByComparingTo("8");
        assertThat(item.path("productId").asLong()).isEqualTo(parle);
        for (String field : List.of("matchedName", "suggestedUnitPrice", "sellingPrice")) assertThat(item.has(field)).as(field).isTrue();
    }

    // ───────────────────────────────────────────────────── firms, limits, permissions

    @Test
    void anUpload_isTheFirmsOwn_keptThirtyMinutes_andTwoAFirm() throws Exception {
        String csv = "Name,City\nRam Traders,Indore\n";
        String id = readOk(firmA, ImportTarget.CUSTOMERS, "a.csv", utf8(csv)).path("uploadId").asString();
        assertThat(preview(otherOwner, firmC, id, Map.of()).getResponse().getStatus()).as("another owner's firm").isEqualTo(404);
        assertThat(start(otherOwner, firmC, id, request()).getResponse().getStatus()).isEqualTo(404);
        assertThat(preview(owner, firmB, id, Map.of()).getResponse().getStatus()).as("the same owner's other firm").isEqualTo(404);
        assertThat(start(owner, firmB, id, request()).getResponse().getStatus()).isEqualTo(404);
        assertThat(count("SELECT COUNT(*) FROM customers WHERE shop_id IN (?, ?) AND name = 'Ram Traders'", firmB.getId(),
                firmC.getId())).isZero();
        assertStatus(preview(owner, firmA, id, Map.of()), 200);
        assertThat(preview(owner, firmA, "not-a-uuid", Map.of()).getResponse().getStatus()).isEqualTo(400);

        jdbc.update("UPDATE import_uploads SET created_at = now() - interval '31 minutes' WHERE id = ?::uuid", id);
        MvcResult expired = preview(owner, firmA, id, Map.of());
        assertStatus(expired, 410);
        assertThat(body(expired).path("error").asString()).contains("30 minutes");
        assertThat(preview(owner, firmA, id, Map.of()).getResponse().getStatus()).as("and then it's gone").isEqualTo(404);

        byte[] big = new byte[11 * 1024 * 1024];
        java.util.Arrays.fill(big, (byte) 'a');
        assertThat(read(owner, firmA, ImportTarget.CUSTOMERS, "big.csv", big).getResponse().getStatus()).isEqualTo(413);
        assertThat(count("SELECT COUNT(*) FROM import_uploads WHERE shop_id = ?", firmA.getId())).isZero();

        String first = readOk(firmA, ImportTarget.CUSTOMERS, "1.csv", utf8(csv)).path("uploadId").asString();
        String second = readOk(firmA, ImportTarget.CUSTOMERS, "2.csv", utf8(csv)).path("uploadId").asString();
        String third = readOk(firmA, ImportTarget.CUSTOMERS, "3.csv", utf8(csv)).path("uploadId").asString();
        assertThat(preview(owner, firmA, first, Map.of()).getResponse().getStatus()).as("the oldest replaced").isEqualTo(404);
        assertStatus(preview(owner, firmA, second, Map.of()), 200);
        assertStatus(preview(owner, firmA, third, Map.of()), 200);
        assertThat(count("SELECT COUNT(*) FROM import_uploads WHERE shop_id = ?", firmA.getId())).isEqualTo(2);
    }

    @Test
    void whoMayImport_isWhoMayAddToThatList() throws Exception {
        String csv = "Name,City\nRam Traders,Indore\n";
        for (ImportTarget t : List.of(ImportTarget.PRODUCTS, ImportTarget.CUSTOMERS, ImportTarget.SUPPLIERS, ImportTarget.DUES,
                ImportTarget.PURCHASE_LINES)) {
            assertThat(read(cashier, firmA, t, "a.csv", utf8(csv)).getResponse().getStatus()).as("a Cashier: " + t).isEqualTo(403);
        }
        String id = readOk(firmA, ImportTarget.CUSTOMERS, "a.csv", utf8(csv)).path("uploadId").asString();
        assertThat(preview(cashier, firmA, id, Map.of()).getResponse().getStatus()).isEqualTo(403);
        assertThat(start(cashier, firmA, id, request()).getResponse().getStatus()).isEqualTo(403);
        assertThat(count("SELECT COUNT(*) FROM customers WHERE shop_id = ? AND name = 'Ram Traders'", firmA.getId())).isZero();

        MvcResult manager = read(mixed, firmB, ImportTarget.PRODUCTS, "a.csv", utf8("Item name\nSugar 1kg\n"));
        assertThat(manager.getResponse().getStatus()).as("a Manager adds products (27 Oct 2026)").isEqualTo(200);
        MvcResult managerStart = start(mixed, firmB, body(manager).path("uploadId").asString(), request());
        assertStatus(managerStart, 201);
        assertThat(count("SELECT COUNT(*) FROM products WHERE shop_id = ? AND name = 'Sugar 1kg'", firmB.getId())).isEqualTo(1);
    }

    // ───────────────────────────────────────────────────── every format × every target

    /** Rows per target, as a table: the heading row, then two records named for this file ({@code tag}). */
    private static List<List<String>> table(ImportTarget target, String tag) {
        int n = tag.chars().sum() % 1000;
        String m1 = String.format("97%08d", n * 10 + 1), m2 = String.format("97%08d", n * 10 + 2);
        String d1 = String.format("96%08d", n * 10 + 1), d2 = String.format("96%08d", n * 10 + 2);
        return switch (target) {
            case PRODUCTS -> List.of(List.of("Item Name", "Unit", "Sale Price", "Opening Qty"),
                    List.of("Haldi Powder " + tag, "PC", "20", "12"), List.of("Jeera Whole " + tag, "PKT", "75", "4"));
            case DUES -> List.of(List.of("Customer", "Mobile", "Bill No", "Amount"),
                    List.of("Dues Sharma " + tag, d1, "S-1", "1500"), List.of("Dues Gupta " + tag, d2, "G-1", "700"));
            default -> List.of(List.of("Name", "Mobile", "City", "Balance"),
                    List.of("Sharma Kirana " + tag, m1, "Indore", "1500"), List.of("Gupta General " + tag, m2, "Ujjain", "700"));
        };
    }

    private static byte[] csv(List<List<String>> rows) {
        StringBuilder s = new StringBuilder();
        for (List<String> r : rows) s.append(String.join(",", r)).append('\n');
        return utf8(s.toString());
    }

    private static byte[] workbook(List<List<String>> rows, Workbook wb) throws Exception {
        try (wb) {
            Sheet sheet = wb.createSheet("Sheet1");
            for (int i = 0; i < rows.size(); i++) {
                Row row = sheet.createRow(i);
                for (int j = 0; j < rows.get(i).size(); j++) {
                    String v = rows.get(i).get(j);
                    if (i > 0 && v.matches("\\d+(\\.\\d+)?") && v.length() < 7) row.createCell(j).setCellValue(Double.parseDouble(v));
                    else row.createCell(j).setCellValue(v);
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] textPdf(List<List<String>> rows) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                float y = 720;
                for (List<String> r : rows) {
                    for (int j = 0; j < r.size(); j++) {
                        cs.beginText();
                        cs.setFont(font, 10);
                        cs.newLineAtOffset(50 + j * 130, y);
                        cs.showText(r.get(j));
                        cs.endText();
                    }
                    y -= 18;
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    /** A text PDF with each list of rows on its own page. */
    private static byte[] pagedPdf(List<List<List<String>>> pages) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (List<List<String>> rows : pages) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    float y = 720;
                    for (List<String> r : rows) {
                        for (int j = 0; j < r.size(); j++) {
                            cs.beginText();
                            cs.setFont(font, 10);
                            cs.newLineAtOffset(50 + j * 130, y);
                            cs.showText(r.get(j));
                            cs.endText();
                        }
                        y -= 18;
                    }
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] scannedPdf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            PDImageXObject img = JPEGFactory.createFromImage(doc, ImageIO.read(new java.io.ByteArrayInputStream(jpeg())));
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.drawImage(img, 0, 0, 600, 780);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] zipOf(String name, byte[] bytes) throws Exception {
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(zip)) {
            z.putNextEntry(new ZipEntry(name));
            z.write(bytes);
        }
        return zip.toByteArray();
    }

    /**
     * CSV, xlsx, xls, text PDF, a zip of a CSV, a scanned PDF and a photo, on the Products,
     * Customers, Suppliers and Dues imports: read, previewed, started, saved; and through the old
     * import buttons, which read every file (PDFs too) with the universal import since the cut-over.
     */
    @Test
    void everyFormat_onEveryTarget_isReadAndSaved() throws Exception {
        Shop firm = firmA;
        String[] tags = {"Csv", "Xlsx", "Xls", "Pdf", "Zip", "Scan", "Photo"};
        for (ImportTarget target : List.of(ImportTarget.PRODUCTS, ImportTarget.CUSTOMERS, ImportTarget.SUPPLIERS, ImportTarget.DUES)) {
            for (int t = 0; t < tags.length; t++) {
                String tag = tags[t];
                List<List<String>> rows = table(target, tag);
                byte[] bytes = switch (t) {
                    case 0 -> csv(rows);
                    case 1 -> workbook(rows, new XSSFWorkbook());
                    case 2 -> workbook(rows, new HSSFWorkbook());
                    case 3 -> textPdf(rows);
                    case 4 -> zipOf("list.csv", csv(rows));
                    case 5 -> scannedPdf();
                    default -> jpeg();
                };
                String file = new String[] {"list.csv", "list.xlsx", "list.xls", "list.pdf", "list.zip", "scan.pdf", "photo.jpg"}[t];
                Map.Entry<String, byte[]> f = Map.entry(file, bytes);
                List<Map<String, String>> visionLines = new ArrayList<>();
                for (List<String> r : rows.subList(1, rows.size())) {
                    Map<String, String> line = new LinkedHashMap<>();
                    List<String> keys = switch (target) {
                        case PRODUCTS -> List.of("name", "unit", "sale_price", "qty");
                        case DUES -> List.of("customer_name", "mobile", "reference", "amount");
                        default -> List.of("name", "mobile", "city", "balance");
                    };
                    for (int j = 0; j < keys.size(); j++) line.put(keys.get(j), r.get(j));
                    visionLines.add(line);
                }
                vision.lines.put(target, visionLines);
                if (target == ImportTarget.DUES) {
                    customers.save(Customer.builder().name("Dues Sharma " + tag).phone(rows.get(1).get(1)).shop(firm).build());
                    customers.save(Customer.builder().name("Dues Gupta " + tag).phone(rows.get(2).get(1)).shop(firm).build());
                }
                String what = target + " " + f.getKey();
                MvcResult r = read(owner, firm, target, f.getKey(), f.getValue());
                assertThat(r.getResponse().getStatus()).as(what + ": " + r.getResponse().getContentAsString()).isEqualTo(200);
                JsonNode p = body(r).path("preview");
                assertThat(p.path("canImport").asBoolean()).as(what + " " + p.path("mapping")).isTrue();
                assertThat(p.path("counts").path("ok").asInt() + p.path("counts").path("check").asInt())
                        .as(what + " " + p.path("counts") + " " + p.path("rows") + " " + p.path("mapping").path("columns")).isEqualTo(2);
                JsonNode done = started(firm, body(r).path("uploadId").asString(), request());
                assertThat(done.path("imported").asInt()).as(what + " " + done).isEqualTo(2);

            }
        }
    }

    /**
     * A 3-page PDF (one table a page to the reader): page 1 with the heading, page 2 repeating it,
     * page 3 a continuation with no heading. Every page's rows are read and imported, not only the
     * mapped page's.
     */
    @Test
    void aThreePagePdf_importsEveryRow() throws Exception {
        List<String> heading = List.of("Item Name", "Unit", "Sale Price", "Qty");
        List<List<String>> page1 = new ArrayList<>(List.of(heading));
        List<List<String>> page2 = new ArrayList<>(List.of(heading));
        List<List<String>> page3 = new ArrayList<>();
        for (int i = 1; i <= 4; i++) page1.add(List.of("Paged Item A" + i, "PCS", (100 + i) + ".00", String.valueOf(i)));
        for (int i = 1; i <= 4; i++) page2.add(List.of("Paged Item B" + i, "PCS", (200 + i) + ".00", String.valueOf(i)));
        for (int i = 1; i <= 4; i++) page3.add(List.of("Paged Item C" + i, "PCS", (300 + i) + ".00", String.valueOf(i)));
        byte[] pdf = pagedPdf(List.of(page1, page2, page3));

        JsonNode read = readOk(firmA, ImportTarget.PRODUCTS, "paged.pdf", pdf);
        JsonNode p = read.path("preview");
        assertThat(p.path("pages").asInt()).isEqualTo(3);
        assertThat(p.path("counts").path("ok").asInt() + p.path("counts").path("check").asInt())
                .as(p.path("counts") + " " + p.path("rows")).isEqualTo(12);
        java.util.Set<Integer> rowNumbers = new java.util.HashSet<>();
        java.util.Set<Integer> pages = new java.util.HashSet<>();
        for (JsonNode r : p.path("rows")) {
            rowNumbers.add(r.path("row").asInt());
            pages.add(r.path("page").asInt());
        }
        assertThat(rowNumbers).as("each row its own number across the pages").hasSize(p.path("rows").size());
        assertThat(pages).containsExactlyInAnyOrder(1, 2, 3);

        JsonNode done = started(firmA, read.path("uploadId").asString(), request());
        assertThat(done.path("imported").asInt()).as(done.toString()).isEqualTo(12);
        assertThat(count("SELECT COUNT(*) FROM products WHERE shop_id = ? AND name LIKE 'Paged Item %'", firmA.getId())).isEqualTo(12);
        assertThat(jdbc.queryForObject("SELECT selling_price FROM products WHERE shop_id = ? AND name = 'Paged Item C4'",
                java.math.BigDecimal.class, firmA.getId())).isEqualByComparingTo("304.00");

    }
}
