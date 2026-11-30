package com.server.astra;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.server.model.*;
import com.server.repository.*;
import com.server.security.JwtTokenProvider;
import com.server.service.StockService;
import com.server.service.SubdomainRules;
import com.server.service.SupabaseStorageService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Shared fixture for the checks of the 25 Oct "Astra" review (AS-n). A copy of
 * multifirm.MultiFirmTestBase + VerifyFixtures (those are package-private), plus the two
 * spies the race tests need. Every Astra class extends this, so they all share one Spring
 * context. Runs against the local munim_test database only (application-test.properties).
 * <p>
 * Every test gets fresh people and firms: owner O owns firms A and B; cashier S works in A.
 * <p>
 * Each test asserts the CORRECT behaviour: a failing test means the finding is true.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
abstract class AstraTestBase {

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected JwtTokenProvider tokens;
    @Autowired protected PasswordEncoder passwordEncoder;
    @Autowired protected UserRepository users;
    @Autowired protected ShopRepository shops;
    @Autowired protected ShopMemberRepository members;
    @Autowired protected CustomerRepository customers;

    /** Unstubbed it is the real thing; AS-1 holds an upload open with it. */
    @MockitoSpyBean protected SupabaseStorageService storage;
    /** Unstubbed it is the real thing; AS-20 holds two default changes after their read with it. */
    @MockitoSpyBean protected StockService stockService;

    protected User owner, cashier, superAdmin;
    protected Shop firmA, firmB;

    protected final String run = UUID.randomUUID().toString().substring(0, 8);
    private final AtomicInteger seq = new AtomicInteger();

    @BeforeEach
    void fixture() {
        owner = user("owner", User.Role.OWNER, null);
        firmA = shop("Astra A", owner, Shop.Status.ACTIVE);
        firmB = shop("Astra B", owner, Shop.Status.ACTIVE);
        cashier = user("cashier", User.Role.CASHIER, owner);
        member(firmA, cashier, FirmRole.CASHIER);
        // No account is made at startup any more: the first test on a fresh database makes it.
        superAdmin = users.findByEmail("superadmin@test.local").orElseGet(() -> users.save(User.builder()
                .name("Test Admin").email("superadmin@test.local")
                .passwordHash(passwordEncoder.encode("test-only-password"))
                .role(User.Role.SUPER_ADMIN).isActive(true).build()));
    }

    // ------------------------------------------------------------------ people/firms

    protected User user(String name, User.Role role, User ownerOf) {
        return users.save(User.builder()
                .name(name + " " + run)
                .email(name + "-" + run + "-" + seq() + "@astra.local")
                .passwordHash(passwordEncoder.encode("secret123"))
                .role(role)
                .owner(ownerOf)
                .isActive(true)
                .build());
    }

    protected Shop shop(String name, User ownerOf, Shop.Status status) {
        String full = name + " " + run + " " + seq();
        Shop shop = shops.save(Shop.builder().name(full)
                .subdomain(SubdomainRules.fromName(full))
                .owner(ownerOf).status(status).build());
        return shop;
    }

    protected void member(Shop shop, User user, FirmRole role) {
        members.save(ShopMember.builder().shop(shop).user(user).role(role).build());
    }

    protected int seq() {
        return seq.incrementAndGet();
    }

    // ------------------------------------------------------------------ HTTP

    protected Cookie cookie(User u) {
        return new Cookie("jwt", tokens.generateToken(u.getId(), u.getEmail(), null, null));
    }

    protected MockHttpServletRequestBuilder as(User u, Shop firm, MockHttpServletRequestBuilder req) {
        req.cookie(cookie(u));
        if (firm != null) req.header("X-Shop-Id", firm.getId());
        return req.contentType(MediaType.APPLICATION_JSON);
    }

    protected MvcResult call(User u, Shop firm, MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(as(u, firm, req)).andReturn();
    }

    protected MvcResult call(User u, Shop firm, MockHttpServletRequestBuilder req, Object body) throws Exception {
        return mvc.perform(as(u, firm, req).content(json.writeValueAsString(body))).andReturn();
    }

    /** A multipart upload of one file under the form field {@code file}. */
    protected MvcResult upload(User u, Shop firm, String url, String filename, String type, byte[] bytes) throws Exception {
        MockMultipartHttpServletRequestBuilder req = multipart(url)
                .file(new MockMultipartFile("file", filename, type, bytes));
        req.cookie(cookie(u));
        if (firm != null) req.header("X-Shop-Id", firm.getId());
        return mvc.perform(req).andReturn();
    }

    /**
     * A list page's import (the universal import): the file read for {@code target} ("PRODUCTS",
     * "CUSTOMERS", "SUPPLIERS"), then started as the review shows it. The start's answer, or the
     * read's when the read was refused.
     */
    protected MvcResult listImport(User u, Shop firm, String target, String filename, String type, byte[] bytes) throws Exception {
        MvcResult read = upload(u, firm, "/api/v1/imports/read?target=" + target, filename, type, bytes);
        if (read.getResponse().getStatus() != 200) return read;
        String id = json.readTree(read.getResponse().getContentAsString()).path("uploadId").asString();
        return call(u, firm, post("/api/v1/imports/" + id + "/start"), Map.of());
    }

    protected JsonNode body(MvcResult r) throws Exception {
        String s = r.getResponse().getContentAsString();
        return s.isEmpty() ? json.nullNode() : json.readTree(s);
    }

    protected static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    protected static void assertStatus(MvcResult r, int expected) throws Exception {
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(expected);
    }

    protected static void log(String finding, String line) {
        System.out.println("[ASTRA " + finding + "] " + line);
    }

    // ------------------------------------------------------------------ catalogue & documents

    protected long product(Shop firm, String name, Object sellingPrice, int stock) throws Exception {
        return product(firm, name, sellingPrice, stock, Map.of());
    }

    /** A product named exactly {@code name} (firms are fresh per test, so names don't clash). */
    protected long product(Shop firm, String name, Object sellingPrice, int stock, Map<String, Object> extra) throws Exception {
        Map<String, Object> req = new HashMap<>(extra);
        req.put("name", name);
        req.put("sellingPrice", sellingPrice);
        req.put("stockQuantity", stock);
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

    /** A bill of {@code qty} x product at its selling price, nothing paid. */
    protected JsonNode dueBill(Shop firm, Long customerId, long productId, int qty) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("customerId", customerId);
        req.put("items", List.of(Map.of("productId", productId, "quantity", qty)));
        req.put("paidAmount", 0);
        MvcResult r = call(owner, firm, post("/api/v1/bills"), req);
        assertStatus(r, 201);
        return body(r);
    }

    protected Map<String, Object> purchaseBody(long supplierId, long productId, int qty, long cost) {
        Map<String, Object> req = new HashMap<>();
        req.put("supplierId", supplierId);
        // An MRP on the line: since 13 Nov 2026 a bill's products need one (the product's own, or this).
        req.put("items", List.of(Map.of("productId", productId, "quantity", qty, "costPrice", cost, "mrp", cost * 2 + 1)));
        req.put("paidAmount", 0);
        return req;
    }

    // ------------------------------------------------------------------ warehouses

    /** The firm's default warehouse id (made on first use, as the app does). */
    protected long defaultWarehouseId(Shop firm) throws Exception {
        MvcResult r = call(owner, firm, get("/api/v1/warehouses"));
        assertStatus(r, 200);
        for (JsonNode w : body(r)) if (w.path("isDefault").asBoolean()) return w.path("id").asLong();
        throw new AssertionError("no default warehouse: " + r.getResponse().getContentAsString());
    }

    protected long warehouse(Shop firm, String name, boolean makeDefault) throws Exception {
        MvcResult r = call(owner, firm, post("/api/v1/warehouses"),
                Map.of("name", name + " " + seq(), "makeDefault", makeDefault));
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    // ------------------------------------------------------------------ raw reads

    protected int stock(long productId) {
        return jdbc.queryForObject("SELECT stock_quantity FROM products WHERE id = ?", Integer.class, productId);
    }

    protected int warehouseStock(long productId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM warehouse_stock WHERE product_id = ?",
                Integer.class, productId);
    }

    /** product's quantity in each warehouse that has a row for it: warehouseId -> quantity. */
    protected Map<Long, Integer> stockByWarehouse(long productId) {
        Map<Long, Integer> out = new HashMap<>();
        jdbc.query("SELECT warehouse_id, quantity FROM warehouse_stock WHERE product_id = ? ORDER BY warehouse_id",
                rs -> { out.put(rs.getLong(1), rs.getInt(2)); }, productId);
        return out;
    }

    protected BigDecimal supplierDue(long supplierId) {
        return jdbc.queryForObject("SELECT total_due FROM suppliers WHERE id = ?", BigDecimal.class, supplierId);
    }

    // ------------------------------------------------------------------ spies

    /**
     * The Mockito spy behind a {@link MockitoSpyBean} field: the field itself, or the target
     * under a Spring AOP proxy (@Transactional beans are proxied).
     */
    @SuppressWarnings("unchecked")
    protected static <T> T spyOf(T bean) {
        if (Mockito.mockingDetails(bean).isSpy()) return bean;
        Object target = AopTestUtils.getUltimateTargetObject(bean);
        if (Mockito.mockingDetails(target).isSpy()) return (T) target;
        throw new IllegalStateException("not a spy: " + bean.getClass());
    }
}
