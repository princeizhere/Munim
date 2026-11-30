package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.dto.voice.VoiceCommandResponse;
import com.server.model.Customer;
import com.server.security.AccessCache;
import com.server.service.CommandParserService;
import com.server.service.SarvamLlmParserService.ParsedItem;
import org.junit.jupiter.api.Test;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * The speed scan's non-speed bugs on the server (scan of 30 Oct 2026, section 9), each as it
 * should behave now.
 */
class ScanServerBugsTest extends VerifyFixtures {

    @Autowired private CommandParserService parser;
    @Autowired private AccessCache accessCache;
    @Autowired private DataSource dataSource;

    private void deleteProduct(long productId) throws Exception {
        assertStatus(call(owner, firmA, delete("/api/v1/products/" + productId)), 204);
    }

    private long entries(String action, long entityId) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = ? AND entity_id = ?", Long.class,
                action, entityId);
        return n != null ? n : 0;
    }

    // ── A purchase plan whose product was deleted: edited and dismissed, not a 500 ──

    @Test
    void aPlanWhoseProductWasDeleted_canStillBeEditedAndDismissed() throws Exception {
        long product = product(firmA, "Surf Excel", 99, 0, null);
        String name = jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, product);
        MvcResult made = call(owner, firmA, post("/api/v1/purchase-plans"), Map.of("productId", product, "quantity", 5));
        assertStatus(made, 201);
        long plan = body(made).path("id").asLong();
        deleteProduct(product);

        MvcResult edit = call(owner, firmA, put("/api/v1/purchase-plans/" + plan), Map.of("productId", product, "quantity", 7));
        assertStatus(edit, 200);
        assertThat(body(edit).path("quantity").decimalValue()).isEqualByComparingTo("7");
        assertThat(body(edit).path("productName").asString()).isEqualTo(name);
        assertThat(entries("PURCHASE_PLAN_EDITED", plan)).isEqualTo(1);

        assertStatus(call(owner, firmA, delete("/api/v1/purchase-plans/" + plan)), 204);
        assertThat(jdbc.queryForObject("SELECT status FROM purchase_plans WHERE id = ?", String.class, plan)).isEqualTo("DISMISSED");
        String removed = jdbc.queryForObject("SELECT details FROM audit_log WHERE action = 'PURCHASE_PLAN_REMOVED' AND entity_id = ?",
                String.class, plan);
        assertThat(removed).startsWith(name + " × 7");
    }

    // ── A pending order whose product was deleted: edited, not a 500 ──

    // ── A product edited while its stock moves: waits, then saves (no 500, no stock lost) ──

    @Test
    void aProductEditedWhileItsStockMoves_waitsAndKeepsTheNewStock() throws Exception {
        long product = product(firmA, "Fortune Oil", 150, 20, null);
        String name = jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, product);
        CompletableFuture<MvcResult> edit;
        try (Connection mover = dataSource.getConnection()) {
            mover.setAutoCommit(false);
            try (PreparedStatement lock = mover.prepareStatement("SELECT id FROM products WHERE id = ? FOR UPDATE")) {
                lock.setLong(1, product);
                lock.executeQuery().close();
            }
            // The edit starts while a stock move holds the product.
            edit = CompletableFuture.supplyAsync(() -> {
                try {
                    return call(owner, firmA, put("/api/v1/products/" + product), Map.of("name", name, "sellingPrice", 160));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            Thread.sleep(700);
            assertThat(edit).as("the edit waits for the stock move").isNotDone();
            try (PreparedStatement move = mover.prepareStatement(
                    "UPDATE products SET stock_quantity = stock_quantity - 5, version = version + 1 WHERE id = ?")) {
                move.setLong(1, product);
                move.executeUpdate();
            }
            mover.commit();
        }
        MvcResult saved = edit.get(20, TimeUnit.SECONDS);
        assertStatus(saved, 200);
        assertThat(jdbc.queryForObject("SELECT selling_price FROM products WHERE id = ?", BigDecimal.class, product))
                .isEqualByComparingTo("160");
        assertThat(stock(product)).as("the stock the move left").isEqualTo(15);
    }

    // ── A bill from an order with lines short of stock: one 409 naming every short line, nothing saved ──

    // ── A Return opened before an edit that kept the lines still works ──

    @Test
    void aReturnOpenedBeforeAnEdit_stillReturnsTheLine() throws Exception {
        long rice = product(firmA, "Rice", 60, 20, null);
        long dal = product(firmA, "Dal", 90, 20, null);
        Customer c = newCustomer(firmA, "Return after edit");
        MvcResult made = call(owner, firmA, post("/api/v1/bills"), Map.of("customerId", c.getId(), "paidAmount", 0,
                "items", List.of(Map.of("productId", rice, "quantity", 2), Map.of("productId", dal, "quantity", 3))));
        assertStatus(made, 201);
        long billId = body(made).path("id").asLong();
        long riceLine = 0;
        for (JsonNode i : body(made).path("items")) if (i.path("productId").asLong() == rice) riceLine = i.path("id").asLong();

        // The Return dialog has riceLine; the bill is edited meanwhile (more rice).
        assertStatus(call(owner, firmA, put("/api/v1/bills/" + billId), Map.of("customerId", c.getId(),
                "items", List.of(Map.of("productId", rice, "quantity", 4), Map.of("productId", dal, "quantity", 3)))), 200);
        MvcResult ret = call(owner, firmA, post("/api/v1/bills/" + billId + "/returns"),
                Map.of("items", List.of(Map.of("billItemId", riceLine, "quantity", 1)), "restock", true));
        assertThat(ret.getResponse().getStatus()).as(ret.getResponse().getContentAsString()).isIn(200, 201);
        assertThat(jdbc.queryForObject("SELECT returned_quantity FROM bill_items WHERE id = ?", BigDecimal.class, riceLine))
                .isEqualByComparingTo("1");
        assertThat(stock(rice)).isEqualTo(20 - 4 + 1);

        // A line id the bill no longer has: told the bill changed.
        MvcResult stale = call(owner, firmA, post("/api/v1/bills/" + billId + "/returns"),
                Map.of("items", List.of(Map.of("billItemId", riceLine + 1_000_000, "quantity", 1))));
        assertStatus(stale, 400);
        assertThat(body(stale).path("error").asString()).startsWith("This bill was changed after Return was opened.");
    }

    // ── No-op admin status and plan saves: no lock, no notice to every server ──

    private static List<String> notices(PGConnection pg) throws Exception {
        List<String> out = new ArrayList<>();
        PGNotification[] got = pg.getNotifications(500);
        if (got != null) for (PGNotification n : got) out.add(n.getParameter());
        return out;
    }

    // ── Two identical payments without a reference: the second is refused ──

    // ── The bill-photo matcher: an unknown name comes back unmatched ──

    @Test
    void aPhotoLineNoProductIsCloseTo_comesBackUnmatched() throws Exception {
        long toor = product(firmA, "Toor Dal 30kg", 3000, 5, null);
        product(firmA, "Badam Giri 250g", 400, 5, null);
        List<VoiceCommandResponse> rs = parser.matchPhotoLines(List.of(
                line("Toor Dal 30 kg bag"), line("Moong Dal Chilka"), line("Kesar Badam Kulfi")), firmA.getId());
        assertThat(rs.get(0).isMatched()).isTrue();
        assertThat(rs.get(0).getProductId()).isEqualTo(toor);
        for (VoiceCommandResponse r : rs.subList(1, 3)) {
            assertThat(r.isMatched()).as(r.getProductName()).isFalse();
            assertThat(r.getProductId()).isNull();
            assertThat(r.getMessage()).endsWith("(product not found)");
        }
        // Voice keeps its looser matching: a spoken "moong dal chilka" still finds a dal.
        assertThat(parser.matchProducts(List.of(line("Moong Dal Chilka")), firmA.getId()).get(0).isMatched()).isTrue();
    }

    private static ParsedItem line(String name) {
        ParsedItem i = new ParsedItem();
        i.setProduct(name);
        return i;
    }

    // ── Voice: the same words pick the same product when several have them ──

    @Test
    void severalProductsWithTheSaidName_theClosestIsPicked() throws Exception {
        product(firmA, "Maggi Masala Noodles 70g", 14, 10, null); // made first: the lower id
        long plain = product(firmA, "Maggi", 12, 10, null);
        for (int k = 0; k < 3; k++) {
            VoiceCommandResponse r = parser.matchProducts(List.of(line("maggi")), firmA.getId()).get(0);
            assertThat(r.getProductId()).isEqualTo(plain);
        }
    }

    // ── CORS headers on refusals ──

    @Test
    void aRefusal_carriesTheCorsHeadersForAnAllowedOrigin() throws Exception {
        MvcResult signedOut = mvc.perform(get("/api/v1/customers").header("Origin", "http://localhost:5173")).andReturn();
        assertThat(signedOut.getResponse().getStatus()).isEqualTo(401);
        assertThat(signedOut.getResponse().getHeader("Access-Control-Allow-Origin")).isEqualTo("http://localhost:5173");
        assertThat(signedOut.getResponse().getHeader("Access-Control-Allow-Credentials")).isEqualTo("true");

        MvcResult elsewhere = mvc.perform(get("/api/v1/customers").header("Origin", "https://evil.example")).andReturn();
        assertThat(elsewhere.getResponse().getHeader("Access-Control-Allow-Origin")).isNull();
    }

    // ── The access listener: up once its test notice arrived (a direct connection here) ──

    @Test
    void theAccessListener_comesUpOnADirectConnection() throws Exception {
        long until = System.currentTimeMillis() + 15_000;
        while (!accessCache.isCaching() && System.currentTimeMillis() < until) Thread.sleep(100);
        assertThat(accessCache.isCaching()).isTrue();
    }
}
