package com.server.astra;

import tools.jackson.databind.JsonNode;
import com.server.model.Bill;
import com.server.model.BillItem;
import com.server.model.Payment;
import com.server.model.Shop;
import com.server.service.BillPdfService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Codex review of main (4 Nov), part 2 (billing, stock, ledger): the A2b findings. */
class CodexReviewA2bTest extends AstraTestBase {

    /** 3. Two purchases making the same names never deadlock: name locks are taken in name order, not line order. */
    @Test
    void purchaseTakesNewProductNameLocksInNameOrder() throws Exception {
        long supplier = supplier(firmA, "Lock Order Supplier");
        String rice = "product-name:" + firmA.getId() + ":rice a2b";
        String salt = "product-name:" + firmA.getId() + ":salt a2b";
        Map<String, Object> body = new HashMap<>();
        body.put("supplierId", supplier);
        body.put("paidAmount", 0);
        body.put("items", List.of(made("Salt A2b"), made("Rice A2b")));

        try (Connection holder = jdbc.getDataSource().getConnection(); Connection probe = jdbc.getDataSource().getConnection()) {
            holder.setAutoCommit(false);
            advisory(holder, "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rice);
            CompletableFuture<MvcResult> purchase = CompletableFuture.supplyAsync(() -> {
                try {
                    return call(owner, firmA, post("/api/v1/purchases"), body);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            boolean waiting = false;
            for (int i = 0; i < 100 && !waiting; i++) {
                Thread.sleep(100);
                waiting = jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted"
                        + " AND database = (SELECT oid FROM pg_database WHERE datname = current_database())", Integer.class) > 0;
            }
            assertThat(waiting).as("the purchase waits for the Rice name lock").isTrue();
            // Waiting for Rice, the purchase must not be holding Salt (taken first in line order, it would be).
            boolean saltFree = advisory(probe, "SELECT pg_try_advisory_lock(hashtextextended(?, 0))", salt);
            if (saltFree) advisory(probe, "SELECT pg_advisory_unlock(hashtextextended(?, 0))", salt);
            holder.rollback();
            MvcResult done = purchase.get(30, TimeUnit.SECONDS);
            assertStatus(done, 201);
            assertThat(saltFree).as("Salt's name lock is free while the purchase waits for Rice's").isTrue();
        }
    }

    private static Map<String, Object> made(String name) {
        return Map.of("newProduct", Map.of("name", name, "unit", "KG", "sellingPrice", 12), "quantity", 1, "costPrice", 10, "mrp", 15);
    }

    private static boolean advisory(Connection c, String sql, String key) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                Object v = rs.getObject(1);
                return !(v instanceof Boolean b) || b;
            }
        }
    }

    /** 4. ₹100 paid in full, ₹20 returned and given back in cash: the PDF shows the refund, so it adds up to ₹0 due. */
    @Test
    void billPdfShowsCashRefundedForAReturn() throws Exception {
        Shop shop = Shop.builder().name("Giriraj Agency").address("Indore").phone("9876543210").build();
        BillItem item = BillItem.builder().productName("Atta").quantity(BigDecimal.TEN).unitPrice(BigDecimal.TEN)
                .totalPrice(BigDecimal.valueOf(100)).returnedQuantity(BigDecimal.valueOf(2)).build();
        Bill bill = Bill.builder().id(9L).billNumber("26-11-04-0001").shop(shop).items(new ArrayList<>(List.of(item)))
                .subtotal(BigDecimal.valueOf(100)).totalAmount(BigDecimal.valueOf(100)).discountAmount(BigDecimal.ZERO)
                .paidAmount(BigDecimal.valueOf(100)).returnedAmount(BigDecimal.valueOf(20)).refundedAmount(BigDecimal.valueOf(20))
                .dueAmount(BigDecimal.ZERO).status(Bill.BillStatus.ACTIVE).createdAt(Instant.parse("2026-11-04T08:30:00Z")).build();
        bill.getPayments().add(Payment.builder().amount(BigDecimal.valueOf(100)).paymentMode(Payment.PaymentMode.CASH)
                .paidAt(Instant.parse("2026-11-04T08:31:00Z")).build());

        String text;
        try (PDDocument doc = Loader.loadPDF(new BillPdfService().render(bill))) {
            text = new PDFTextStripper().getText(doc).replaceAll("\\s+", " ");
        }
        log("A2b-4", text);
        assertThat(text).contains("Returned − ₹20.00", "Paid", "Refunded + ₹20.00");
    }


    @Autowired EntityManagerFactory emf;

}
