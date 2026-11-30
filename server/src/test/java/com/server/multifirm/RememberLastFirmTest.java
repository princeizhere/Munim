package com.server.multifirm;

import com.server.controller.AuthController;
import com.server.dto.auth.UserResponse;
import com.server.security.FirmHostResolver;
import com.server.security.JwtAuthFilter;
import com.server.security.UserPrincipal;
import com.server.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.CannotCreateTransactionException;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code GET /auth/me} remembering the firm that opened as the person's last one, without
 * Spring or a database: only with web addresses on (on one host nothing reads it, so the
 * profile stays read-only), and a failed write never fails the profile.
 */
class RememberLastFirmTest {

    /** Writes that went through. */
    private final List<Long> remembered = new ArrayList<>();
    private RuntimeException writeFails;

    /** The profile is made for the firm asked for; the stored last firm is 3. */
    private final AuthService authService = new AuthService(null, null, null, null, null, null, null) {
        @Override
        public UserResponse getProfile(Long userId, Long requestedShopId) {
            return UserResponse.builder().id(userId).lastShopId(3L)
                    .selectedFirm(UserResponse.SelectedFirm.builder().id(requestedShopId).build()).build();
        }

        @Override
        public void rememberLastFirm(Long userId, Long shopId) {
            if (writeFails != null) throw writeFails;
            remembered.add(shopId);
        }
    };

    /** The tab (or the address) asks for firm 7. */
    private final JwtAuthFilter filter = new JwtAuthFilter(null, null, null, null) {
        @Override
        public Long requestedFirm(HttpServletRequest request) {
            return 7L;
        }
    };

    private UserResponse me(String baseDomain) {
        AuthController controller = new AuthController(authService, filter, new FirmHostResolver(null, null, baseDomain));
        ResponseEntity<UserResponse> res = controller.getProfile(new UserPrincipal(1L, null, null, true),
                new MockHttpServletRequest());
        assertThat(res.getStatusCode().value()).isEqualTo(200);
        return res.getBody();
    }

    @Test
    void oneHost_switchingFirmsWritesNothing() {
        UserResponse profile = me("");
        assertThat(profile.getSelectedFirm().getId()).isEqualTo(7L);
        assertThat(profile.getLastShopId()).isEqualTo(3L);
        assertThat(remembered).isEmpty();
    }

    @Test
    void withWebAddresses_theFirmThatOpenedIsRemembered() {
        assertThat(me("xyz.com").getLastShopId()).isEqualTo(7L);
        assertThat(remembered).containsExactly(7L);
    }

    @Test
    void aFailedWrite_neverFailsTheProfile() {
        // No pooled connection free when the write's transaction starts.
        writeFails = new CannotCreateTransactionException("Could not open JPA EntityManager for transaction");
        assertThat(me("xyz.com").getLastShopId()).isEqualTo(7L);
        writeFails = new DataAccessResourceFailureException("Connection lost");
        assertThat(me("xyz.com").getLastShopId()).isEqualTo(7L);
        assertThat(remembered).isEmpty();
    }
}
