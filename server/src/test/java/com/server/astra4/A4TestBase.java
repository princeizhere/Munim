package com.server.astra4;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.server.model.*;
import com.server.repository.*;
import com.server.security.JwtTokenProvider;
import com.server.service.SubdomainRules;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Shared fixture for the checks of the 27 Oct "Astra round 4" review (A4-n). A copy of
 * astra.AstraTestBase without its spy beans (that class is package-private there). Runs against
 * the local munim_test database only (application-test.properties), never Supabase.
 * <p>
 * Every test gets fresh people and firms: owner O owns firms A and B; cashier S works in A.
 * Public so the round-5 checks (astra5.A5TestBase) build on it.
 * <p>
 * Each test asserts the CORRECT, secure behaviour: a failing test means the finding is true.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class A4TestBase {

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected JwtTokenProvider tokens;
    @Autowired protected PasswordEncoder passwordEncoder;
    @Autowired protected UserRepository users;
    @Autowired protected ShopRepository shops;
    @Autowired protected ShopMemberRepository members;

    protected User owner, cashier;
    protected Shop firmA, firmB;

    protected final String run = UUID.randomUUID().toString().substring(0, 8);
    private final AtomicInteger seq = new AtomicInteger();

    @BeforeEach
    protected void a4Fixture() {
        owner = user("owner", User.Role.OWNER, null);
        firmA = shop("A4 A", owner);
        firmB = shop("A4 B", owner);
        cashier = staff("cashier", FirmRole.CASHIER);
    }

    // ------------------------------------------------------------------ people/firms

    protected User user(String name, User.Role role, User ownerOf) {
        return users.save(User.builder()
                .name(name + " " + run)
                .email(name + "-" + run + "-" + seq() + "@astra4.local")
                .passwordHash(passwordEncoder.encode("secret123"))
                .role(role)
                .owner(ownerOf)
                .isActive(true)
                .build());
    }

    /** A person working in firm A with this firm role (made the way the other fixtures do). */
    protected User staff(String name, FirmRole role) {
        User u = user(name, User.Role.CASHIER, owner);
        members.save(ShopMember.builder().shop(firmA).user(u).role(role).build());
        return u;
    }

    protected Shop shop(String name, User ownerOf) {
        String full = name + " " + run + " " + seq();
        Shop shop = shops.save(Shop.builder().name(full)
                .subdomain(SubdomainRules.fromName(full))
                .owner(ownerOf).status(Shop.Status.ACTIVE).build());
        return shop;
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
        System.out.println("[ASTRA4 " + finding + "] " + line);
    }

    // ------------------------------------------------------------------ catalogue

    /** A product named exactly {@code name}, made by the Owner. */
    protected long product(Shop firm, String name, Object sellingPrice, int stock) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("name", name);
        req.put("sellingPrice", sellingPrice);
        req.put("stockQuantity", stock);
        MvcResult r = call(owner, firm, post("/api/v1/products"), req);
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    // ------------------------------------------------------------------ raw reads

    protected BigDecimal stock(long productId) {
        return jdbc.queryForObject("SELECT stock_quantity FROM products WHERE id = ?", BigDecimal.class, productId);
    }

    protected BigDecimal warehouseStock(long productId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM warehouse_stock WHERE product_id = ?",
                BigDecimal.class, productId);
    }
}
