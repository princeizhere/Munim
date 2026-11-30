package com.server.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The visitor's IP for rate limits: the edge's own header when one is configured (it
 * holds a plain address), otherwise the connection's address; an IPv6 address counts as its /64.
 */
class ClientIpTest {

    private static final String HEADER = "CloudFront-Viewer-Address";
    private static final String CONNECTION = "10.0.0.7";

    private static MockHttpServletRequest request(String headerValue) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(CONNECTION);
        if (headerValue != null) request.addHeader(HEADER, headerValue);
        return request;
    }

    @Test
    void notConfigured_theConnectionsAddress_whateverTheHeadersSay() {
        for (String setting : new String[]{null, "", "  "}) {
            assertThat(new ClientIp(setting).of(request("198.51.100.10:46532"))).as("[%s]", setting).isEqualTo(CONNECTION);
        }
    }

    @Test
    void configured_theAddressTheEdgeSaw() {
        ClientIp ip = new ClientIp(HEADER);
        assertThat(ip.of(request("198.51.100.10:46532"))).isEqualTo("198.51.100.10");
        // IPv6, as CloudFront sends it (port after the last colon) and in brackets: its /64.
        assertThat(ip.of(request("2001:db8:85a3::8a2e:370:7334:46532"))).isEqualTo("2001:db8:85a3:0::/64");
        assertThat(ip.of(request("[2001:DB8::1]:443"))).isEqualTo("2001:db8:0:0::/64");
        // A bare IPv4 address, and spaces around it.
        assertThat(ip.of(request(" 198.51.100.10 "))).isEqualTo("198.51.100.10");
        // No header (a request that didn't come through the edge): the connection's address.
        assertThat(ip.of(request(null))).isEqualTo(CONNECTION);
    }

    @Test
    void everyAddressInOneIpv6Slash64_isOneVisitor() {
        ClientIp ip = new ClientIp(HEADER);
        assertThat(ip.of(request("[2001:db8:1:2:aaaa::1]:443"))).isEqualTo("2001:db8:1:2::/64")
                .isEqualTo(ip.of(request("[2001:db8:1:2:ffff:ffff:ffff:fffe]:443")));
        assertThat(ip.of(request("[2001:db8:1:3::1]:443"))).isEqualTo("2001:db8:1:3::/64");
        // An IPv4 address written as IPv6 is that IPv4 address.
        assertThat(ip.of(request("[::ffff:198.51.100.10]:443"))).isEqualTo("198.51.100.10");
        // The connection's own address too, when there's no header.
        MockHttpServletRequest direct = new MockHttpServletRequest();
        direct.setRemoteAddr("2001:db8:1:2:0:0:0:99");
        assertThat(new ClientIp(null).of(direct)).isEqualTo("2001:db8:1:2::/64");
    }

    @Test
    void frameworkForwardingWithoutTheHeader_refusesToStart() {
        assertThatThrownBy(() -> new ClientIp("", "framework")).isInstanceOf(IllegalStateException.class);
        assertThat(new ClientIp(HEADER, "framework").of(request("198.51.100.10:1"))).isEqualTo("198.51.100.10");
        assertThat(new ClientIp("", "none").of(request(null))).isEqualTo(CONNECTION);
    }

    @Test
    void anythingButAPlainAddress_isIgnored() {
        ClientIp ip = new ClientIp(HEADER);
        for (String junk : new String[]{"", "   ", "evil.example.com:443", "localhost:80", "example.com",
                "999.1.1.1:80", "1.2.3:80", "1.2.3.4.5:80", "1.2.3.4:http", "1.2.3.4:", "1.2.3.4:123456",
                "1.2.3.4, 5.6.7.8", "1.2.3.4:80:90", "[2001:db8::1", "[evil.example.com]:443", "2001:db8::g:443",
                "fe80::1%eth0:443", ".1:2:3", "::ffff:999.1.1.1:80", "1".repeat(100) + ":80", "x".repeat(5000)}) {
            assertThat(ip.of(request(junk))).as("[%s]", junk).isEqualTo(CONNECTION);
        }
    }

    @Test
    void theRateLimitKey_isFixedLength() {
        assertThat(ClientIp.hash("198.51.100.10")).hasSize(64).matches("[0-9a-f]+")
                .isEqualTo(ClientIp.hash("198.51.100.10")).isNotEqualTo(ClientIp.hash("198.51.100.11"));
        assertThat(ClientIp.hash("x".repeat(8000))).hasSize(64);
    }
}
