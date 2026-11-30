package com.server.astra;

import com.server.exception.BadRequestException;
import com.server.model.FirmRole;
import com.server.model.User;
import com.server.security.SessionRevocations;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/**
 * Codex review of main (4 Nov), part 1-security-accounts, findings owned by A1. Each test asserts
 * the CORRECT behaviour: a failing test means the finding is true.
 */
class CodexReviewA1Test extends AstraTestBase {

    @Autowired SessionRevocations revocations;
    @Autowired PlatformTransactionManager txManager;

    /** 2 [P2]: two password changes or resets in one second must each move the cutoff forward. */
    @Test
    void f2_everyPasswordResetAdvancesTheSessionCutoff() {
        User staff = user("staff", User.Role.CASHIER, owner);
        TransactionTemplate tx = new TransactionTemplate(txManager);
        Instant first = tx.execute(s -> revocations.endAllSessions(users.findById(staff.getId()).orElseThrow()));
        Instant second = tx.execute(s -> revocations.endAllSessions(users.findById(staff.getId()).orElseThrow()));
        Instant stored = users.findById(staff.getId()).orElseThrow().getSessionsValidFrom();
        log("A1-2", "first cutoff=" + first + " second=" + second + " stored=" + stored);
        assertSoftly(s -> {
            s.assertThat(second).as("second cutoff").isAfter(first);
            s.assertThat(stored).as("stored cutoff").isEqualTo(second);
        });
    }

    /** 5 [P2]: an Inventory Manager (purchases, no billing) can read a supplier bill; a sales bill stays billing-only. */
    @Test
    void f5_purchaseStaffCanParseSupplierBills() throws Exception {
        User stock = user("inventory", User.Role.INVENTORY_MANAGER, owner);
        member(firmA, stock, FirmRole.INVENTORY_MANAGER);
        byte[] csv = "Item,Qty,Rate\nRice,2,50\n".getBytes(StandardCharsets.UTF_8);
        MvcResult purchase = parse(stock, csv, "PURCHASE_LINES");
        MvcResult sale = parse(stock, csv, "SALE_LINES");
        log("A1-5", "inventory manager parse-image PURCHASE_LINES -> HTTP " + status(purchase) + " "
                + purchase.getResponse().getContentAsString() + "; SALE_LINES -> HTTP " + status(sale));
        assertSoftly(s -> {
            s.assertThat(status(purchase)).as("PURCHASE_LINES by purchase staff").isNotEqualTo(403);
            s.assertThat(status(sale)).as("SALE_LINES by purchase staff").isEqualTo(403);
        });
    }

    private MvcResult parse(User u, byte[] bytes, String target) throws Exception {
        MockMultipartHttpServletRequestBuilder req = multipart("/api/v1/bills/parse-image")
                .file(new MockMultipartFile("file", "bill.csv", "text/csv", bytes));
        req.param("target", target);
        req.cookie(cookie(u));
        req.header("X-Shop-Id", firmA.getId());
        return mvc.perform(req).andReturn();
    }
}
