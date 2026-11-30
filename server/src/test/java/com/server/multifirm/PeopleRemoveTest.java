package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Deleting a staff member from the Staff page. */
class PeopleRemoveTest extends MultiFirmTestBase {

    @Test
    void deletedStaffCantWorkAndLeaveTheListButTheirRecordsStay() throws Exception {
        // Something the cashier recorded, so the account has history to keep.
        jdbc.update("INSERT INTO audit_log (action, entity_type, entity_id, shop_id, user_id, performed_at) "
                + "VALUES ('CUSTOMER_CREATED', 'CUSTOMER', ?, ?, ?, now())", customerA.getId(), firmA.getId(), cashier.getId());
        String email = cashier.getEmail();
        assertThat(call(cashier, firmA, get("/api/v1/customers")).getResponse().getStatus()).isEqualTo(200);

        MvcResult res = call(owner, null, delete("/api/v1/people/" + cashier.getId()));
        assertThat(res.getResponse().getStatus()).isEqualTo(204);

        // Can't work in the firm any more, from the very next request.
        assertThat(call(cashier, firmA, get("/api/v1/customers")).getResponse().getStatus()).isNotEqualTo(200);
        // Off the Staff list; the others are still there.
        List<Long> ids = new ArrayList<>();
        for (JsonNode p : body(call(owner, null, get("/api/v1/people")))) ids.add(p.path("id").asLong());
        assertThat(ids).doesNotContain(cashier.getId()).contains(mixed.getId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM shop_members WHERE user_id = ?", Long.class, cashier.getId())).isZero();
        // What they recorded is kept, still pointing at them.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE user_id = ?", Long.class, cashier.getId())).isGreaterThanOrEqualTo(1);
        // Their email can be added again.
        res = call(owner, null, post("/api/v1/people"), Map.of(
                "name", "Cashier again", "email", email, "password", "secret123",
                "firms", List.of(Map.of("shopId", firmA.getId(), "role", "CASHIER"))));
        assertThat(res.getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void onlyTheirOwnOwnerCanDeleteAStaffMember() throws Exception {
        assertThat(call(otherOwner, null, delete("/api/v1/people/" + mixed.getId())).getResponse().getStatus()).isEqualTo(404);
        assertThat(call(owner, null, delete("/api/v1/people/" + owner.getId())).getResponse().getStatus()).isEqualTo(404);
        assertThat(call(cashier, firmA, delete("/api/v1/people/" + mixed.getId())).getResponse().getStatus()).isEqualTo(403);
        assertThat(call(owner, null, get("/api/v1/people")).getResponse().getContentAsString()).contains("\"id\":" + mixed.getId());
    }
}
