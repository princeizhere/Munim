package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import com.server.model.Shop;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Helpers for the bug-verification tests (Verify*Test): products, bills, suppliers and
 * purchases made through the API as the owner, and raw reads of stock and dues straight
 * from the database (so a soft-deleted product's stock can still be read).
 */
abstract class VerifyFixtures extends MultiFirmTestBase {

    private final AtomicInteger seq = new AtomicInteger();

    protected int seq() {
        return seq.incrementAndGet();
    }

    protected static void assertStatus(MvcResult r, int expected) throws Exception {
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(expected);
    }

    protected long category(Shop firm, String name) throws Exception {
        MvcResult r = call(owner, firm, post("/api/v1/categories"), Map.of("name", name + " " + run + " " + seq()));
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    protected long product(Shop firm, String name, long sellingPrice, int stock, Long categoryId) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("name", name + " " + run + " " + seq());
        req.put("sellingPrice", sellingPrice);
        req.put("stockQuantity", stock);
        if (categoryId != null) req.put("categoryId", categoryId);
        MvcResult r = call(owner, firm, post("/api/v1/products"), req);
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    protected Customer newCustomer(Shop firm, String name) {
        return customers.save(Customer.builder().name(name + " " + run + " " + seq()).shop(firm).build());
    }

    protected long supplier(Shop firm, String name) throws Exception {
        MvcResult r = call(owner, firm, post("/api/v1/suppliers"), Map.of("name", name + " " + run + " " + seq()));
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isIn(200, 201);
        return body(r).path("id").asLong();
    }

    /** A bill of {@code qty} x product at its selling price, nothing paid (all of it due on the customer). */
    protected JsonNode dueBill(Shop firm, Long customerId, long productId, int qty) throws Exception {
        Map<String, Object> item = new HashMap<>();
        item.put("productId", productId);
        item.put("quantity", qty);
        Map<String, Object> req = new HashMap<>();
        req.put("customerId", customerId);
        req.put("items", List.of(item));
        req.put("paidAmount", 0);
        MvcResult r = call(owner, firm, post("/api/v1/bills"), req);
        assertStatus(r, 201);
        return body(r);
    }

    /**
     * A purchase of {@code qty} x product at {@code cost} each, nothing paid (all of it due to the supplier).
     * Its line has an MRP (cost x 2 + 1): since 13 Nov 2026 a bill's products need one.
     */
    protected JsonNode duePurchase(Shop firm, long supplierId, long productId, int qty, long cost) throws Exception {
        MvcResult r = call(owner, firm, post("/api/v1/purchases"), Map.of(
                "supplierId", supplierId,
                "items", List.of(Map.of("productId", productId, "quantity", qty, "costPrice", cost, "mrp", cost * 2 + 1)),
                "paidAmount", 0));
        assertStatus(r, 201);
        return body(r);
    }

    /** products.stock_quantity, read directly (ignores the is_active restriction). */
    protected int stock(long productId) {
        return jdbc.queryForObject("SELECT stock_quantity FROM products WHERE id = ?", Integer.class, productId);
    }

    /** Units of the product across all warehouses. */
    protected int warehouseStock(long productId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM warehouse_stock WHERE product_id = ?",
                Integer.class, productId);
    }

    protected BigDecimal customerDue(long customerId) {
        return jdbc.queryForObject("SELECT total_due FROM customers WHERE id = ?", BigDecimal.class, customerId);
    }

    protected BigDecimal supplierDue(long supplierId) {
        return jdbc.queryForObject("SELECT total_due FROM suppliers WHERE id = ?", BigDecimal.class, supplierId);
    }

    /** What the customer's active bills still have due: the balance should always equal this. */
    protected BigDecimal activeBillsDue(long customerId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(due_amount), 0) FROM bills WHERE customer_id = ? AND status = 'ACTIVE'",
                BigDecimal.class, customerId);
    }
}
