package com.server.smallchecks;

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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Fixture for the roadmap's "small checks" (27 Oct 2026), the same people and firms as
 * multifirm.MultiFirmTestBase (whose classes are package-private there): owner O owns firms A
 * and B, cashier S works only in A. Runs against the local {@code munim_test} database
 * (application-test.properties), never Supabase. Every test makes its own people and firms.
 * <p>
 * Each check asserts the CORRECT behaviour: a failing test means the problem is real.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
abstract class SmallChecksBase {

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected JwtTokenProvider tokens;
    @Autowired protected PasswordEncoder passwordEncoder;
    @Autowired protected UserRepository users;
    @Autowired protected ShopRepository shops;
    @Autowired protected ShopMemberRepository members;
    @Autowired protected CustomerRepository customers;

    protected User owner, cashier;
    protected Shop firmA, firmB;
    protected Customer customerA;

    protected final String run = UUID.randomUUID().toString().substring(0, 8);
    private final AtomicInteger seq = new AtomicInteger();

    @BeforeEach
    void smallChecksFixture() {
        owner = user("owner", User.Role.OWNER, null);
        firmA = shop("Small A", owner);
        firmB = shop("Small B", owner);
        cashier = user("cashier", User.Role.CASHIER, owner);
        members.save(ShopMember.builder().shop(firmA).user(cashier).role(FirmRole.CASHIER).build());
        customerA = customers.save(Customer.builder().name("Cust A " + run).shop(firmA).build());
    }

    protected int seq() {
        return seq.incrementAndGet();
    }

    protected User user(String name, User.Role role, User ownerOf) {
        return users.save(User.builder()
                .name(name + " " + run)
                .email(name + "-" + run + "@test.local")
                .passwordHash(passwordEncoder.encode("secret123"))
                .role(role)
                .owner(ownerOf)
                .isActive(true)
                .build());
    }

    protected Shop shop(String name, User ownerOf) {
        Shop shop = shops.save(Shop.builder().name(name + " " + run)
                .subdomain(SubdomainRules.fromName(name + " " + run))
                .owner(ownerOf).status(Shop.Status.ACTIVE).build());
        return shop;
    }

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

    /** Sends a raw JSON body, so a number can be written exactly as typed (1e15, 12345678901). */
    protected MvcResult callRaw(User u, Shop firm, MockHttpServletRequestBuilder req, String rawJson) throws Exception {
        return mvc.perform(as(u, firm, req).content(rawJson)).andReturn();
    }

    protected JsonNode body(MvcResult r) throws Exception {
        String s = r.getResponse().getContentAsString();
        if (s.isEmpty()) return json.nullNode();
        try {
            return json.readTree(s);
        } catch (Exception notJson) {
            return json.getNodeFactory().stringNode(s);
        }
    }

    protected static int status(MvcResult r) {
        return r.getResponse().getStatus();
    }

    protected static void assertStatus(MvcResult r, int... expected) throws Exception {
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString())
                .isIn((Object[]) java.util.Arrays.stream(expected).boxed().toArray(Integer[]::new));
    }

    protected long product(Shop firm, String name, long sellingPrice, int stock) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("name", name + " " + run + " " + seq());
        req.put("sellingPrice", sellingPrice);
        req.put("costPrice", Math.max(1, sellingPrice * 8 / 10));
        // Its MRP (the selling price): since 13 Nov 2026 a supplier's bill only takes products with one.
        req.put("mrp", Math.max(1, sellingPrice));
        req.put("stockQuantity", stock);
        MvcResult r = call(owner, firm, post("/api/v1/products"), req);
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    protected long supplier(Shop firm, String name) throws Exception {
        MvcResult r = call(owner, firm, post("/api/v1/suppliers"), Map.of("name", name + " " + run + " " + seq()));
        assertStatus(r, 200, 201);
        return body(r).path("id").asLong();
    }

    /** A bill of {@code qty} x product at its selling price, nothing paid (all of it due on the customer). */
    protected JsonNode dueBill(Shop firm, Long customerId, long productId, int qty) throws Exception {
        MvcResult r = call(owner, firm, post("/api/v1/bills"), Map.of(
                "customerId", customerId,
                "items", List.of(Map.of("productId", productId, "quantity", qty)),
                "paidAmount", 0));
        assertStatus(r, 201);
        return body(r);
    }
}
