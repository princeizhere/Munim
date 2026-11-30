package com.server.multifirm;

import com.server.model.FirmRole;
import com.server.model.Shop;
import com.server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Staff with no firm to open still can't sign in, but are told why (owner, 30 Oct 2026): their firm
 * is paused by Munim, or the Munim team removed it; anyone else hears they have no firm.
 */
class NoFirmSignInTest extends MultiFirmTestBase {

    private MvcResult login(User u) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", u.getEmail(), "password", "secret123")))).andReturn();
    }

    private void refused(User u, String message) throws Exception {
        MvcResult r = login(u);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(r.getResponse().getContentAsString()).contains(message);
    }

    @Test
    void anyoneElseWithNoFirmHearsSo() throws Exception {
        refused(user("no-firm", User.Role.CASHIER, owner), "You don't have access to any firm. Ask the owner.");
    }

    @Test
    void staffWithAnOpenFirmStillSignIn() throws Exception {
        member(firmE, cashier, FirmRole.CASHIER);
        assertThat(login(cashier).getResponse().getStatus()).isEqualTo(200);
    }
}
