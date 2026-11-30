package com.server.multifirm;

import com.server.model.Shop;
import com.server.security.AccessCache;
import com.server.security.FirmHostResolver;
import com.server.security.JwtCookies;
import com.server.service.SignInHandoffService;
import com.server.service.SubdomainLookup;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * When a sign-in has to be handed over between addresses, without Spring or a database:
 * only with web addresses on, only to a firm's or the admin console's address, and never
 * where the shared cookie already reaches. And that production can't run that way by mistake.
 */
class SignInHandoffNeededTest {

    /** One firm ({@code giriraj}). */
    private static class FakeLookup extends SubdomainLookup {
        FakeLookup() {
            super(null);
        }

        @Override
        public Optional<Firm> firm(String subdomain) {
            return "giriraj".equals(subdomain)
                    ? Optional.of(new Firm(7L, subdomain, subdomain, null, null, null, Shop.Status.ACTIVE))
                    : Optional.empty();
        }
    }

    /** The listener is down: every lookup reads the (fake) database. */
    private static class NoCache extends AccessCache {
        NoCache() {
            super(null, true);
        }

        @Override
        public boolean isCaching() {
            return false;
        }
    }

    /** Hand-overs meant ({@code app.hosts.handoff-without-cookie-domain}): xyz.com may go without a cookie domain. */
    private static SignInHandoffService handoffs(String baseDomain, String cookieDomain) {
        return handoffs(baseDomain, cookieDomain, true);
    }

    private static SignInHandoffService handoffs(String baseDomain, String cookieDomain, boolean withoutCookieDomain) {
        FirmHostResolver hosts = new FirmHostResolver(new FakeLookup(), new NoCache(), baseDomain);
        return new SignInHandoffService(null, null, null, hosts, null, cookieDomain, withoutCookieDomain);
    }

    /** The addresses that take a code from the base address: a firm's, the app's and the admin console's. */
    private static final List<String> HANDED_OVER = List.of("giriraj.xyz.com", "Giriraj.XYZ.com:5173", "app.xyz.com",
            "APP.xyz.com:5173", "admin.xyz.com");

    /** The base address (where everyone signs in) and www. never redeem a code. */
    private static final List<String> NEVER_REDEEM = List.of("www.xyz.com", "xyz.com", "XYZ.com:5173");

    private static final List<String> NOT_OURS = List.of(
            "api.xyz.com", "old-giriraj.xyz.com", "nobody.xyz.com", "support.xyz.com", "deep.giriraj.xyz.com",
            "localhost", "10.0.0.7", "evilxyz.com", "xyz.com.evil.net", "", " ");

    @Test
    void withoutASharedCookie_firmAppAndAdminAddressesNeedIt() {
        for (String cookieDomain : new String[]{"", null}) {
            SignInHandoffService s = handoffs("xyz.com", cookieDomain);
            for (String host : HANDED_OVER) assertThat(s.needed(host)).as(host).isTrue();
            for (String host : NEVER_REDEEM) assertThat(s.needed(host)).as(host).isFalse();
            for (String host : NOT_OURS) assertThat(s.needed(host)).as(host).isFalse();
            assertThat(s.needed(null)).isFalse();
        }
    }

    @Test
    void aRealDomainWithoutACookieDomain_refusesToStart_unlessMeant() {
        for (String cookieDomain : new String[]{"", null, " "}) {
            assertThatThrownBy(() -> handoffs("xyz.com", cookieDomain, false))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("APP_COOKIE_DOMAIN=xyz.com");
        }
        assertThat(handoffs("xyz.com", "", true).needed("giriraj.xyz.com")).isTrue();
        assertThat(handoffs("xyz.com", "xyz.com", false).needed("giriraj.xyz.com")).isFalse();
        // Off (no base domain), or a domain only a developer's machine or a test uses: starts as before.
        assertThat(handoffs("", "", false).needed("giriraj.xyz.com")).isFalse();
        for (String local : List.of("localhost", "lvh.me", "shop.localhost", "dev.lvh.me", "munim.test", "mymac.local")) {
            assertThat(handoffs(local, "", false)).as(local).isNotNull();
        }
    }

    @Test
    void withTheSharedCookie_noneNeedsIt() {
        for (String cookieDomain : List.of("xyz.com", ".XYZ.com")) {
            SignInHandoffService s = handoffs("xyz.com", cookieDomain);
            for (String host : appAddresses()) {
                assertThat(JwtCookies.domainApplies(host, cookieDomain)).as(host).isTrue();
                assertThat(s.needed(host)).as(host).isFalse();
            }
            for (String host : NOT_OURS) assertThat(s.needed(host)).as(host).isFalse();
        }
    }

    @Test
    void aCookieDomainThatDoesntCoverTheBaseDomain_stillNeedsIt() {
        SignInHandoffService s = handoffs("xyz.com", "other.com");
        for (String host : HANDED_OVER) {
            assertThat(JwtCookies.domainApplies(host, "other.com")).as(host).isFalse();
            assertThat(s.needed(host)).as(host).isTrue();
        }
        // A cookie domain that covers one address only (a firm's own): that one is shared.
        SignInHandoffService one = handoffs("xyz.com", "giriraj.xyz.com");
        assertThat(one.needed("giriraj.xyz.com")).isFalse();
        assertThat(one.needed("admin.xyz.com")).isTrue();
    }

    @Test
    void withWebAddressesOff_neverNeeded() {
        for (String cookieDomain : new String[]{"", "xyz.com"}) {
            SignInHandoffService s = handoffs("", cookieDomain);
            for (String host : appAddresses()) assertThat(s.needed(host)).as(host).isFalse();
            assertThat(s.needed("localhost")).isFalse();
        }
    }

    private static List<String> appAddresses() {
        return java.util.stream.Stream.concat(HANDED_OVER.stream(), NEVER_REDEEM.stream()).toList();
    }
}
