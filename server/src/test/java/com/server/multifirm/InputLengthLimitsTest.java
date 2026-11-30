package com.server.multifirm;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Security checklist 31 Oct 2026, item 5 (sanitize input): the four request fields that had no length
 * limit have one now, the size of the column each is kept in (the login password, kept nowhere, gets a
 * generous one). Too long is a 400 naming the field, before anything is saved or checked.
 */
class InputLengthLimitsTest extends MultiFirmTestBase {

    private static String text(int length) {
        return "x".repeat(length);
    }

    @Test
    void aCustomLinesName_isAtMost200() throws Exception {
        MvcResult tooLong = call(owner, firmA, post("/api/v1/bills"), Map.of(
                "items", List.of(Map.of("customName", text(201), "quantity", 1, "unitPrice", 10)),
                "paidAmount", 10, "paymentMode", "CASH"));
        assertThat(tooLong.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(tooLong).path("error").asString()).isEqualTo("An item's name can be at most 200 characters");

        MvcResult fits = call(owner, firmA, post("/api/v1/bills"), Map.of(
                "items", List.of(Map.of("customName", text(200), "quantity", 1, "unitPrice", 10)),
                "paidAmount", 10, "paymentMode", "CASH"));
        assertThat(fits.getResponse().getStatus()).as(fits.getResponse().getContentAsString()).isEqualTo(201);
    }

    @Test
    void aSuppliersBillNumber_isAtMost64() throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/purchases"), Map.of(
                "supplierId", 1, "supplierReference", text(65),
                "items", List.of(Map.of("productId", 1, "quantity", 1, "costPrice", 10))));
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(r).path("details").path("supplierReference").asString())
                .isEqualTo("Supplier's bill no. can be at most 64 characters");
    }

    @Test
    void aStockAdjustmentsReason_isAtMost200() throws Exception {
        MvcResult r = call(owner, firmA, post("/api/v1/inventory/adjust"), Map.of(
                "productId", 1, "quantityChange", 1, "reason", text(201)));
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(r).path("details").path("reason").asString()).isEqualTo("Reason can be at most 200 characters");
    }

    @Test
    void aSignInPassword_isAtMost128() throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", owner.getEmail(), "password", text(129))))).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(body(r).path("error").asString()).isEqualTo("Password is too long");
    }
}
