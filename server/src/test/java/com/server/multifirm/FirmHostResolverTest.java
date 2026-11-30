package com.server.multifirm;

import com.server.model.Shop;
import com.server.security.AccessCache;
import com.server.security.AccessChangedEvent;
import com.server.security.FirmHost;
import com.server.security.FirmHostResolver;
import com.server.security.FirmHostsChangedEvent;
import com.server.security.HostKind;
import com.server.service.SubdomainLookup;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.ForwardedHeaderFilter;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * How a host name is classified, without Spring or a database: the lookup is a fake
 * that counts its calls, so the tests also show when the database would be asked.
 */
class FirmHostResolverTest {

    /** Firms by name, and how often "the database" was asked. */
    private static class FakeLookup extends SubdomainLookup {
        final Map<String, Long> firms = new HashMap<>();
        int calls;
        Runnable duringLookup = () -> {};

        FakeLookup() {
            super(null);
        }

        @Override
        public Optional<Firm> firm(String subdomain) {
            calls++;
            duringLookup.run();
            Long id = firms.get(subdomain);
            return id == null ? Optional.empty() : Optional.of(new Firm(id, subdomain, subdomain, null, null, null,
                    Shop.Status.ACTIVE));
        }
    }

    /**
     * The access cache only matters for whether caching is on (the listener is connected),
     * and for how often the listener connected or dropped.
     */
    private static class FakeAccess extends AccessCache {
        private volatile boolean caching;
        private volatile long changes;

        FakeAccess(boolean caching) {
            super(null, true);
            this.caching = caching;
        }

        /** The listener drops (false) or reconnects (true), as AccessListener reports it. */
        void listener(boolean up) {
            caching = up;
            changes++;
        }

        @Override
        public boolean isCaching() {
            return caching;
        }

        @Override
        public long listenerChanges() {
            return changes;
        }
    }

    private final FakeLookup lookup = new FakeLookup();

    private FirmHostResolver resolver(String baseDomain, boolean caching) {
        return new FirmHostResolver(lookup, new FakeAccess(caching), baseDomain);
    }

    private static HostKind kind(FirmHostResolver r, String host) {
        return r.resolveName(host).kind();
    }

    // ────────────────────────────────────────────────────────── Base domain ──

    @Test
    void baseDomain_isNormalized() {
        assertThat(resolver(" HTTPS://XYZ.com:443/ ", true).baseDomain()).isEqualTo("xyz.com");
        assertThat(resolver("http://xyz.com/", true).baseDomain()).isEqualTo("xyz.com");
        assertThat(resolver(".xyz.com.", true).baseDomain()).isEqualTo("xyz.com");
        assertThat(resolver("shop.example.co.in", true).baseDomain()).isEqualTo("shop.example.co.in");
        // Trying it locally (application.properties).
        FirmHostResolver local = resolver("localhost", true);
        assertThat(local.enabled()).isTrue();
        assertThat(kind(local, "app.localhost:5173")).isEqualTo(HostKind.APP);
    }

    @Test
    void noOrABadBaseDomain_isOff() {
        for (String off : new String[]{null, "", "   ", "http://", "xyz .com", "xyz.com/app", "-xyz.com", "xyz..com",
                "127.0.0.1", "xyz.com:abc", "*.xyz.com"}) {
            FirmHostResolver r = resolver(off, true);
            assertThat(r.enabled()).as("[%s]", off).isFalse();
            assertThat(r.baseDomain()).as("[%s]", off).isNull();
            assertThat(kind(r, "giriraj.xyz.com")).as("[%s]", off).isEqualTo(HostKind.OFF);
            assertThat(kind(r, "localhost")).as("[%s]", off).isEqualTo(HostKind.OFF);
        }
        assertThat(lookup.calls).isZero();
    }

    // ──────────────────────────────────────────────────────── Classifying ──

    @Test
    void theAppsOwnHosts_andHostsOutsideTheDomain_needNoLookup() {
        FirmHostResolver r = resolver("xyz.com", true);
        assertThat(kind(r, "xyz.com")).isEqualTo(HostKind.APEX);
        assertThat(kind(r, "XYZ.COM:8080")).isEqualTo(HostKind.APEX);
        assertThat(kind(r, "xyz.com.")).isEqualTo(HostKind.APEX);
        assertThat(kind(r, "www.xyz.com")).isEqualTo(HostKind.WWW);
        assertThat(kind(r, "APP.xyz.com.")).isEqualTo(HostKind.APP);
        assertThat(kind(r, "admin.xyz.com:443")).isEqualTo(HostKind.ADMIN);
        assertThat(kind(r, "api.xyz.com")).isEqualTo(HostKind.API);
        assertThat(r.resolveName("app.xyz.com")).isEqualTo(new FirmHost(HostKind.APP, null, null));

        for (String foreign : new String[]{"localhost", "10.0.0.7", "evilxyz.com", "xyz.com.evil.net", "[::1]:8080",
                "my-alb-123.ap-south-1.elb.amazonaws.com", "", "  ", null}) {
            assertThat(kind(r, foreign)).as("[%s]", foreign).isEqualTo(HostKind.FOREIGN);
        }
        assertThat(lookup.calls).isZero();
    }

    @Test
    void reservedBadlyFormedAndDeepNames_areUnknown_withoutTheDatabase() {
        FirmHostResolver r = resolver("xyz.com", true);
        for (String unknown : new String[]{"support.xyz.com", "shop.xyz.com", "ab.xyz.com", "bad_name.xyz.com",
                "-giriraj.xyz.com", "xn--giriraj.xyz.com", "a.b.xyz.com", "giriraj.agency.xyz.com", ".xyz.com",
                "x".repeat(64) + ".xyz.com", "x".repeat(41) + ".xyz.com"}) {
            assertThat(r.resolveName(unknown)).as(unknown).isEqualTo(new FirmHost(HostKind.UNKNOWN, null, null));
        }
        assertThat(lookup.calls).isZero();
    }

    @Test
    void firms_andNamesNobodyHas() {
        lookup.firms.put("giriraj-agency", 7L);
        FirmHostResolver r = resolver("xyz.com", true);

        FirmHost firm = r.resolveName("Giriraj-Agency.xyz.com:5173");
        assertThat(firm).isEqualTo(new FirmHost(HostKind.FIRM, "giriraj-agency", 7L));
        assertThat(firm.isFirm()).isTrue();
        // A name that's no firm's is unknown: firms' addresses never change, so none leads elsewhere.
        assertThat(r.resolveName("giriraj.xyz.com")).isEqualTo(new FirmHost(HostKind.UNKNOWN, null, null));
        assertThat(r.resolveName("nobody-here.xyz.com")).isEqualTo(new FirmHost(HostKind.UNKNOWN, null, null));
    }

    // ──────────────────────────────────────────────────────────── Caching ──

    @Test
    void lookupsAreCached_andAnyChangeClearsThem() {
        lookup.firms.put("giriraj-agency", 7L);
        FirmHostResolver r = resolver("xyz.com", true);

        r.resolveName("giriraj-agency.xyz.com");
        r.resolveName("giriraj-agency.xyz.com");
        assertThat(lookup.calls).isEqualTo(1);
        // Not found: looked up once, then the answer is kept too.
        r.resolveName("nobody-here.xyz.com");
        r.resolveName("nobody-here.xyz.com");
        assertThat(lookup.calls).isEqualTo(2);

        // A name given, edited before its firm started or released here, or any access announcement: asked again.
        lookup.firms.put("nobody-here", 8L);
        r.onHostsChanged(new FirmHostsChangedEvent());
        assertThat(r.resolveName("nobody-here.xyz.com").shopId()).isEqualTo(8L);
        lookup.firms.remove("giriraj-agency");
        r.onAccessChanged(new AccessChangedEvent("s:7"));
        assertThat(kind(r, "giriraj-agency.xyz.com")).isEqualTo(HostKind.UNKNOWN);
        lookup.firms.put("giriraj-agency", 7L);
        r.onAccessChanged(new AccessChangedEvent("whatever"));
        assertThat(kind(r, "giriraj-agency.xyz.com")).isEqualTo(HostKind.FIRM);
    }

    @Test
    void whileTheListenerIsDown_everyLookupReadsTheDatabase() {
        lookup.firms.put("giriraj-agency", 7L);
        FakeAccess access = new FakeAccess(false);
        FirmHostResolver r = new FirmHostResolver(lookup, access, "xyz.com");
        r.resolveName("giriraj-agency.xyz.com");
        r.resolveName("giriraj-agency.xyz.com");
        assertThat(lookup.calls).isEqualTo(2);

        // Back up: cached again, from a clean start.
        access.listener(true);
        r.resolveName("giriraj-agency.xyz.com");
        r.resolveName("giriraj-agency.xyz.com");
        assertThat(lookup.calls).isEqualTo(3);

        // Down again: what was cached isn't trusted afterwards either (announcements may be missed).
        access.listener(false);
        lookup.firms.put("giriraj-agency", 9L);
        assertThat(r.resolveName("giriraj-agency.xyz.com").shopId()).isEqualTo(9L);
        lookup.firms.put("giriraj-agency", 10L);
        access.listener(true);
        assertThat(r.resolveName("giriraj-agency.xyz.com").shopId()).isEqualTo(10L);
    }

    @Test
    void aShortListenerOutage_withNoLookupInIt_stillClearsTheCaches() {
        lookup.firms.put("giriraj", 7L);
        FakeAccess access = new FakeAccess(true);
        FirmHostResolver r = new FirmHostResolver(lookup, access, "xyz.com");
        assertThat(r.resolveName("giriraj.xyz.com").shopId()).isEqualTo(7L);
        assertThat(kind(r, "giriraj-agency.xyz.com")).isEqualTo(HostKind.UNKNOWN);
        int calls = lookup.calls;

        // Dropped and reconnected (a one-second backoff) with no lookup in between; on another
        // server meanwhile, unannounced here, the firm was removed and a new firm took another name.
        access.listener(false);
        access.listener(true);
        lookup.firms.remove("giriraj");
        lookup.firms.put("giriraj-agency", 8L);

        assertThat(r.resolveName("giriraj.xyz.com")).isEqualTo(new FirmHost(HostKind.UNKNOWN, null, null));
        assertThat(r.resolveName("giriraj-agency.xyz.com").shopId()).isEqualTo(8L);
        assertThat(lookup.calls).isGreaterThan(calls);
        // And cached again afterwards.
        calls = lookup.calls;
        r.resolveName("giriraj-agency.xyz.com");
        assertThat(lookup.calls).isEqualTo(calls);
    }

    // ───────────────────────────────────────────────────── Request hosts ──

    @Test
    void theHostHeaderDecides_neverAForwardedHost() throws Exception {
        lookup.firms.put("giriraj", 7L);
        FirmHostResolver r = resolver("xyz.com", true);
        MockHttpServletRequest sent = new MockHttpServletRequest("GET", "/api/v1/admin/overview");
        sent.addHeader("Host", "giriraj.xyz.com");
        sent.addHeader("X-Forwarded-Host", "admin.xyz.com");
        // As the server sees it with server.forward-headers-strategy=framework.
        HttpServletRequest[] seen = new HttpServletRequest[1];
        new ForwardedHeaderFilter().doFilter(sent, new MockHttpServletResponse(),
                (req, res) -> seen[0] = (HttpServletRequest) req);
        assertThat(seen[0].getServerName()).isEqualTo("admin.xyz.com");

        assertThat(r.resolve(seen[0])).isEqualTo(new FirmHost(HostKind.FIRM, "giriraj", 7L));
        assertThat(r.adminApiAllowed(seen[0])).isFalse();
        // No Host header at all (HTTP/1.0): the server name.
        MockHttpServletRequest noHost = new MockHttpServletRequest();
        noHost.setServerName("admin.xyz.com");
        assertThat(r.resolve(noHost).kind()).isEqualTo(HostKind.ADMIN);
    }

    @Test
    void theAdminApi_answersOnTheAdminHost_andOutsideTheDomain_only() {
        lookup.firms.put("giriraj", 7L);
        FirmHostResolver r = resolver("xyz.com", true);
        for (String host : new String[]{"admin.xyz.com", "ADMIN.xyz.com:443", "localhost", "my-alb.elb.amazonaws.com"}) {
            assertThat(r.adminApiAllowed(onHost(host))).as(host).isTrue();
        }
        for (String host : new String[]{"giriraj.xyz.com", "app.xyz.com", "api.xyz.com", "www.xyz.com", "xyz.com",
                "nobody-here.xyz.com"}) {
            assertThat(r.adminApiAllowed(onHost(host))).as(host).isFalse();
        }
        // Web addresses off: one host, as before.
        assertThat(resolver("", true).adminApiAllowed(onHost("giriraj.xyz.com"))).isTrue();
    }

    private static MockHttpServletRequest onHost(String host) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/admin/overview");
        request.addHeader("Host", host);
        return request;
    }

    @Test
    void aLookupThatRacedAChange_answersButIsNotKept() {
        lookup.firms.put("giriraj-agency", 7L);
        FirmHostResolver r = resolver("xyz.com", true);
        // A change lands while the lookup is reading.
        lookup.duringLookup = r::evictAll;
        assertThat(r.resolveName("giriraj-agency.xyz.com").shopId()).isEqualTo(7L);
        lookup.duringLookup = () -> {};
        r.resolveName("giriraj-agency.xyz.com");
        assertThat(lookup.calls).isEqualTo(2);
        // The same for a name nobody has (one lookup each: no old names to look for).
        lookup.duringLookup = r::evictAll;
        r.resolveName("nobody-here.xyz.com");
        lookup.duringLookup = () -> {};
        r.resolveName("nobody-here.xyz.com");
        assertThat(lookup.calls).isEqualTo(4);
    }
}
