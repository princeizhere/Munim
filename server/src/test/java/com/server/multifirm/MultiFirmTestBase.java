package com.server.multifirm;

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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Shared fixture for the multiple-firms tests. Runs against the local
 * {@code munim_test} database (application-test.properties), never Supabase.
 * <p>
 * Every test gets fresh people and firms (unique emails), so tests don't depend
 * on each other:
 * <ul>
 *   <li>owner O owns firms A and B (active), D (pending) and E (suspended);</li>
 *   <li>owner P owns firm C;</li>
 *   <li>cashier S is a member of A only;</li>
 *   <li>M is a Cashier in A and a Manager in B.</li>
 * </ul>
 */
// A real (random-port) server: WebSocketConfig needs a servlet container.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
abstract class MultiFirmTestBase {

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected JwtTokenProvider tokens;
    @Autowired protected PasswordEncoder passwordEncoder;
    @Autowired protected UserRepository users;
    @Autowired protected ShopRepository shops;
    @Autowired protected ShopMemberRepository members;
    @Autowired protected CustomerRepository customers;

    /** pausedOwner: firm E's own owner, on hold because of it (a paused firm holds its owner's whole account). */
    protected User owner, otherOwner, pausedOwner, cashier, mixed, superAdmin;
    protected Shop firmA, firmB, firmC, firmD, firmE;
    protected Customer customerA, customerB;

    protected final String run = UUID.randomUUID().toString().substring(0, 8);

    @BeforeEach
    void fixture() {
        owner = user("owner", User.Role.OWNER, null);
        otherOwner = user("other-owner", User.Role.OWNER, null);
        pausedOwner = user("paused-owner", User.Role.OWNER, null);
        firmA = shop("Firm A", owner, Shop.Status.ACTIVE);
        firmB = shop("Firm B", owner, Shop.Status.ACTIVE);
        firmC = shop("Firm C", otherOwner, Shop.Status.ACTIVE);
        firmD = shop("Firm D", owner, Shop.Status.PENDING);
        firmE = shop("Firm E", pausedOwner, Shop.Status.SUSPENDED);

        cashier = user("cashier", User.Role.CASHIER, owner);
        member(firmA, cashier, FirmRole.CASHIER);
        mixed = user("mixed", User.Role.CASHIER, owner);
        member(firmA, mixed, FirmRole.CASHIER);
        member(firmB, mixed, FirmRole.MANAGER);

        // No account is made at startup any more: the first test on a fresh database makes it.
        superAdmin = users.findByEmail("superadmin@test.local").orElseGet(() -> users.save(User.builder()
                .name("Test Admin").email("superadmin@test.local")
                .passwordHash(passwordEncoder.encode("test-only-password"))
                .role(User.Role.SUPER_ADMIN).isActive(true).build()));

        customerA = customers.save(Customer.builder().name("Cust A " + run).shop(firmA).build());
        customerB = customers.save(Customer.builder().name("Cust B " + run).shop(firmB).build());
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

    /** A firm with a web address made from its name, so it's unique to this test (the database is kept between runs). */
    protected Shop shop(String name, User ownerOf, Shop.Status status) {
        Shop shop = shops.save(Shop.builder().name(name + " " + run)
                .subdomain(SubdomainRules.fromName(name + " " + run))
                .owner(ownerOf).status(status).build());
        return shop;
    }

    protected void member(Shop shop, User user, FirmRole role) {
        members.save(ShopMember.builder().shop(shop).user(user).role(role).build());
    }

    protected Cookie cookie(User u) {
        return new Cookie("jwt", tokens.generateToken(u.getId(), u.getEmail(), null, null));
    }

    /** A request signed in as {@code u}, working in {@code firm} (null = no header). */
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

    /**
     * A list page's import (the universal import): the file read for {@code list} ("products",
     * "customers", "suppliers"), then started as the review shows it, the server waiting up to
     * {@code wait} seconds (null: its default). The start's answer, or the read's when it was refused.
     */
    protected MvcResult listImport(User u, Shop firm, String list, String name, String type, byte[] bytes, String wait) throws Exception {
        MvcResult read = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/v1/imports/read")
                .file(new org.springframework.mock.web.MockMultipartFile("file", name, type, bytes))
                .param("target", list.toUpperCase(java.util.Locale.ROOT))
                .cookie(cookie(u)).header("X-Shop-Id", firm.getId())).andReturn();
        if (read.getResponse().getStatus() != 200) return read;
        String id = json.readTree(read.getResponse().getContentAsString()).path("uploadId").asString();
        MockHttpServletRequestBuilder start = post("/api/v1/imports/" + id + "/start");
        if (wait != null) start.param("wait", wait);
        return call(u, firm, start, java.util.Map.of());
    }

    protected JsonNode body(MvcResult r) throws Exception {
        String s = r.getResponse().getContentAsString();
        return s.isEmpty() ? json.nullNode() : json.readTree(s);
    }

    protected static MockHttpServletRequestBuilder GET(String url, Object... vars) {
        return get(url, vars);
    }

    protected static BigDecimal rs(long v) {
        return BigDecimal.valueOf(v);
    }
}
