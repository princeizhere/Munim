package com.server.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The visitor's network, for rate limits: an IPv4 address, or the /64 an IPv6 address is in
 * (one host usually has a whole /64, so each of its addresses must count as the same visitor).
 * <p>
 * Behind CloudFront, {@code app.client-ip-header} names a header the edge sets itself
 * ({@code CloudFront-Viewer-Address: ip:port}), so the visitor can't choose it. Under
 * server.forward-headers-strategy=framework, {@code getRemoteAddr()} is the first
 * X-Forwarded-For entry, which the visitor can: so that setting without the header refuses
 * to start. Without the header setting, or when the header doesn't hold a plain IP address,
 * it's {@code request.getRemoteAddr()}.
 */
@Component
public class ClientIp {

    private static final Pattern PORT = Pattern.compile("^[0-9]{1,5}$");
    private static final Pattern IPV4 = Pattern.compile("^([0-9]{1,3})\\.([0-9]{1,3})\\.([0-9]{1,3})\\.([0-9]{1,3})$");
    /** Hex digits and colons, with dots for an IPv4 tail, starting like an address: never a host name. */
    private static final Pattern IPV6 = Pattern.compile("^[0-9a-fA-F:][0-9a-fA-F:.]{1,44}$");

    /** The header to read, or null for the connection's address. */
    private final String header;

    @Autowired
    public ClientIp(@Value("${app.client-ip-header:}") String header,
                    @Value("${server.forward-headers-strategy:none}") String forwarding) {
        this(header);
        if (this.header == null && "framework".equalsIgnoreCase(forwarding.trim())) {
            throw new IllegalStateException("SERVER_FORWARD_HEADERS_STRATEGY=framework needs APP_CLIENT_IP_HEADER "
                    + "(CloudFront-Viewer-Address behind CloudFront): otherwise every rate limit counts "
                    + "the X-Forwarded-For address, which the visitor chooses.");
        }
    }

    ClientIp(String header) {
        this.header = header == null || header.isBlank() ? null : header.trim();
    }

    public String of(HttpServletRequest request) {
        String ip = header != null ? parse(request.getHeader(header)) : null;
        return network(ip != null ? ip : request.getRemoteAddr());
    }

    /** An IPv4 address as it is; an IPv6 address as its /64 ({@code 2001:db8:1:2::/64}). */
    static String network(String ip) {
        if (ip == null || ip.indexOf(':') < 0) return ip;
        try {
            // Has a colon, so it's parsed as an IPv6 literal, never looked up.
            InetAddress address = InetAddress.getByName(ip);
            if (!(address instanceof Inet6Address)) return address.getHostAddress(); // ::ffff:a.b.c.d
            byte[] b = address.getAddress();
            return String.format("%x:%x:%x:%x::/64", group(b, 0), group(b, 2), group(b, 4), group(b, 6));
        } catch (UnknownHostException e) {
            return ip;
        }
    }

    private static int group(byte[] b, int i) {
        return ((b[i] & 0xff) << 8) | (b[i + 1] & 0xff);
    }

    /**
     * A fixed-length stand-in for an address (SHA-256, hex), for rate-limit keys: an odd
     * value from a header can't make a long one.
     */
    public static String hash(String ip) {
        return Secrets.sha256Hex(String.valueOf(ip));
    }

    /**
     * The address in an {@code ip:port} value ({@code 198.51.100.10:46532},
     * {@code 2001:db8::1:46532} or {@code [2001:db8::1]:46532}) or a bare IPv4 address;
     * null unless it's a numeric IPv4 or IPv6 address. Never looks a name up.
     */
    static String parse(String value) {
        if (value == null) return null;
        String v = value.trim();
        if (v.isEmpty() || v.length() > 60) return null;
        // The port follows the last colon (IPv6 has colons of its own); no colon, no port.
        int colon = v.lastIndexOf(':');
        if (colon >= 0 && !PORT.matcher(v.substring(colon + 1)).matches()) return null;
        String ip = colon < 0 ? v : v.substring(0, colon);
        if (ip.startsWith("[") && ip.endsWith("]")) ip = ip.substring(1, ip.length() - 1);
        return ip.indexOf(':') < 0 ? ipv4(ip) : ipv6(ip);
    }

    private static String ipv4(String ip) {
        Matcher m = IPV4.matcher(ip);
        if (!m.matches()) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 4; i++) {
            int part = Integer.parseInt(m.group(i));
            if (part > 255) return null;
            sb.append(i > 1 ? "." : "").append(part);
        }
        return sb.toString();
    }

    private static String ipv6(String ip) {
        if (!IPV6.matcher(ip).matches()) return null;
        try {
            // Checked above: only an address literal gets here, which is parsed, never looked up.
            return InetAddress.getByName(ip).getHostAddress();
        } catch (UnknownHostException e) {
            return null;
        }
    }
}
