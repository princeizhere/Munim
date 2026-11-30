package com.server.security;

import com.server.service.SubdomainLookup;
import com.server.service.SubdomainRules;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Which of the app's addresses a request came to, from its host name: the
 * base address ({@code xyz.com}: the marketing site and the sign-in; {@code www.}), the app
 * ({@code app.}: the firm chooser and the person's own pages), the admin console ({@code admin.}),
 * a firm ({@code <subdomain>.xyz.com}), or nothing of ours. The base domain is {@code app.hosts.base-domain};
 * without one every host is {@link HostKind#OFF} and the app runs on one host, as before.
 * <p>
 * The host only picks a firm. Whether the person may open it is checked as always
 * ({@link JwtAuthFilter}), so a faked {@code Host} header can never grant anything.
 * <p>
 * Firm lookups are cached the way {@link AccessCache} caches access:
 * <ul>
 *   <li>names that were found for 60 s, with what the firm's address shows anyone (its
 *       name, logo, and whether its catalogue answers: {@link #firm}); unknown names for 30 s
 *       in a map of their own, so made-up names can't push real ones out;</li>
 *   <li>a counter goes up on every eviction, and a lookup only stores its result if
 *       the counter didn't move;</li>
 *   <li>while the access listener is down (announcements can be missed) nothing is
 *       cached and every lookup reads the database, which is one indexed query;</li>
 *   <li>each time the listener drops or reconnects ({@link AccessCache#listenerChanges()})
 *       both maps are cleared, even if no lookup ran while it was down.</li>
 * </ul>
 * Any web address or access change clears both maps. So does a change to what a firm's address
 * shows (its name, logo or catalogue switch), which is announced like an access change.
 */
@Slf4j
@Component
public class FirmHostResolver {

    /** Labels of letters, digits and inner hyphens, at most 63 each; 253 in all. */
    private static final Pattern DOMAIN = Pattern.compile(
            "^(?=.{1,253}$)[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*$");
    private static final Pattern ALL_DIGITS = Pattern.compile("^[0-9]+$");
    private static final int MAX_LABEL = 63;

    /** The app's own hosts. Checked before the naming rules, which reserve these names for firms. */
    private static final Map<String, HostKind> OWN_HOSTS = Map.of(
            "www", HostKind.WWW, "app", HostKind.APP, "admin", HostKind.ADMIN, "api", HostKind.API);
    /** Where signing in answers with web addresses on (see {@link #signInAllowed}). */
    private static final Set<HostKind> SIGN_IN_HOSTS = EnumSet.of(HostKind.APEX, HostKind.ADMIN, HostKind.API,
            HostKind.FOREIGN);

    private static final long FOUND_TTL_MS = 60_000;
    private static final int MAX_FOUND = 10_000;
    private static final long NONE_TTL_MS = 30_000;
    private static final int MAX_NONE = 1_000;

    /** A label's firm, until when. */
    private record Cached(SubdomainLookup.Firm firm, long expiresAt) {}

    private final SubdomainLookup lookup;
    private final AccessCache accessCache;
    /** Normalized, or null when the feature is off. */
    private final String baseDomain;

    private final Map<String, Cached> found = new ConcurrentHashMap<>();
    /** Unknown labels, until when. */
    private final Map<String, Long> none = new ConcurrentHashMap<>();
    private final AtomicLong generation = new AtomicLong();
    /** The access listener's connects and drops as of the last lookup; any new one clears both maps. */
    private volatile long listenerChangesSeen;

    public FirmHostResolver(SubdomainLookup lookup, AccessCache accessCache,
                            @Value("${app.hosts.base-domain:}") String baseDomain) {
        this.lookup = lookup;
        this.accessCache = accessCache;
        String normalized = normalizeBaseDomain(baseDomain);
        if (baseDomain == null || baseDomain.isBlank()) {
            this.baseDomain = null;
        } else if (!isDomainName(normalized)) {
            log.error("app.hosts.base-domain \"{}\" is not a domain name; firm web addresses are off", baseDomain);
            this.baseDomain = null;
        } else {
            this.baseDomain = normalized;
            log.info("Firm web addresses on: <subdomain>.{}", normalized);
        }
    }

    /** Whether firm web addresses are on (a valid base domain is configured). */
    public boolean enabled() {
        return baseDomain != null;
    }

    /** The base domain (e.g. {@code xyz.com}), or null when the feature is off. */
    public String baseDomain() {
        return baseDomain;
    }

    /**
     * The host the browser asked for: the {@code Host} header (CloudFront passes the
     * browser's on), else the server name. Never {@code X-Forwarded-Host}: a visitor can
     * send that, and with server.forward-headers-strategy=framework getServerName()
     * follows it, so it could move a request to the admin host or another firm.
     */
    public FirmHost resolve(HttpServletRequest request) {
        return resolveName(requestHost(request));
    }

    /** The host part of {@link #resolve}, for other host decisions (e.g. the cookie domain). */
    public static String requestHost(HttpServletRequest request) {
        String host = request.getHeader(HttpHeaders.HOST);
        return host != null && !host.isBlank() ? host : request.getServerName();
    }

    /**
     * Whether the admin API answers on this request's host: always with web addresses
     * off; otherwise only on the admin host, or a host outside the base domain (such as
     * the load balancer's own name). Checked by JwtAuthFilter (for its ADMIN_HOST_ONLY
     * answer) and by the security rule on {@code /api/v1/admin/**}.
     */
    public boolean adminApiAllowed(HttpServletRequest request) {
        if (!enabled()) return true;
        HostKind kind = resolve(request).kind();
        return kind == HostKind.ADMIN || kind == HostKind.FOREIGN;
    }

    /**
     * Whether signing in with a password, or with a one-time password link, answers on this
     * request's host: always with web addresses off; otherwise on the base address (everyone's
     * sign-in, at {@code /login}), the admin console's (its own), and the API's host or one outside
     * the base domain (one host, as before). Never on a firm's address, {@code www.} or the app's
     * ({@code app.}): they take their sign-in from the base address's, through the shared cookie
     * or a hand-over.
     */
    public boolean signInAllowed(HttpServletRequest request) {
        return !enabled() || SIGN_IN_HOSTS.contains(resolve(request).kind());
    }

    public FirmHost resolveName(String hostname) {
        if (baseDomain == null) return FirmHost.of(HostKind.OFF);
        if (hostname == null || hostname.isBlank()) return FirmHost.of(HostKind.FOREIGN);
        String host = cleanHost(hostname);
        if (host.equals(baseDomain)) return FirmHost.of(HostKind.APEX);
        if (!host.endsWith("." + baseDomain)) return FirmHost.of(HostKind.FOREIGN);

        String label = host.substring(0, host.length() - baseDomain.length() - 1);
        if (label.contains(".") || label.length() > MAX_LABEL) return FirmHost.of(HostKind.UNKNOWN);
        HostKind own = OWN_HOSTS.get(label);
        if (own != null) return FirmHost.of(own);
        // Reserved and badly formed names are never a firm: answered without the database.
        if (SubdomainRules.formatProblem(label) != null) return FirmHost.of(HostKind.UNKNOWN);

        SubdomainLookup.Firm firm = find(label);
        return firm != null ? new FirmHost(HostKind.FIRM, label, firm.id()) : FirmHost.of(HostKind.UNKNOWN);
    }

    /**
     * The firm at a firm's address ({@link #resolve}), with what its address shows anyone. From the
     * cache the host was just resolved with, so usually no database read. Null for any other host.
     */
    public SubdomainLookup.Firm firm(FirmHost host) {
        if (!host.isFirm()) return null;
        SubdomainLookup.Firm firm = find(host.subdomain());
        return firm != null && firm.id().equals(host.shopId()) ? firm : null;
    }

    /**
     * The firm whose web address is {@code label} (lower case), cached as above, whether or not web
     * addresses are on (the online catalogue also answers at {@code /catalogue/<label>} on one host).
     * Null for a reserved or badly formed name, and for one no firm has.
     */
    public SubdomainLookup.Firm firmNamed(String label) {
        if (label == null || SubdomainRules.formatProblem(label) != null) return null;
        return find(label);
    }

    public void evictAll() {
        generation.incrementAndGet();
        found.clear();
        none.clear();
    }

    /** A firm's web address was given, edited before it started, or released on this server. */
    @EventListener
    public void onHostsChanged(FirmHostsChangedEvent event) {
        evictAll();
    }

    /**
     * Any access announcement, from this server or another. Every web address given,
     * edited or released comes with one ({@code s:<shopId>}); they're rare, so any payload clears everything,
     * except a sign-out ({@code x:<sid>}), which changes no address and is frequent.
     */
    @EventListener
    public void onAccessChanged(AccessChangedEvent event) {
        String p = event.payload();
        if (p != null && p.startsWith(SessionRevocations.PREFIX)) return;
        evictAll();
    }

    /** The firm at this label, or null. */
    private SubdomainLookup.Firm find(String label) {
        // The listener dropped or reconnected since the last lookup, even with no lookup
        // in between: announcements may have been missed. Read before isCaching().
        long changes = accessCache.listenerChanges();
        if (changes != listenerChangesSeen) {
            listenerChangesSeen = changes;
            evictAll();
        }
        if (!accessCache.isCaching()) return load(label);

        long now = System.currentTimeMillis();
        Cached hit = found.get(label);
        if (hit != null && hit.expiresAt() > now) return hit.firm();
        Long noneUntil = none.get(label);
        if (noneUntil != null && noneUntil > now) return null;

        long gen = generation.get();
        SubdomainLookup.Firm fresh = load(label);
        if (generation.get() == gen) {
            if (fresh != null) {
                if (found.size() >= MAX_FOUND) found.clear();
                Cached entry = new Cached(fresh, now + FOUND_TTL_MS);
                found.put(label, entry);
                // An eviction that landed between the check and the put must win.
                if (generation.get() != gen) found.remove(label, entry);
            } else {
                if (none.size() >= MAX_NONE) none.clear();
                Long until = now + NONE_TTL_MS;
                none.put(label, until);
                if (generation.get() != gen) none.remove(label, until);
            }
        }
        return fresh;
    }

    private SubdomainLookup.Firm load(String label) {
        return lookup.firm(label).orElse(null);
    }

    /** Lowercase, without {@code :port} or a trailing dot. */
    public static String cleanHost(String hostname) {
        String h = hostname.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[")) return h; // an IPv6 address: never one of ours
        int colon = h.indexOf(':');
        if (colon >= 0) h = h.substring(0, colon);
        if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        return h;
    }

    /** {@code "https://XYZ.com:443/"} and {@code ".xyz.com."} both give {@code xyz.com}. */
    private static String normalizeBaseDomain(String raw) {
        if (raw == null) return "";
        String d = raw.trim().toLowerCase(Locale.ROOT);
        if (d.startsWith("https://")) d = d.substring("https://".length());
        else if (d.startsWith("http://")) d = d.substring("http://".length());
        while (d.endsWith("/")) d = d.substring(0, d.length() - 1);
        d = d.replaceFirst(":[0-9]+$", "");
        while (d.startsWith(".")) d = d.substring(1);
        while (d.endsWith(".")) d = d.substring(0, d.length() - 1);
        return d;
    }

    /** A host name such as {@code xyz.com} or {@code localhost}; an IP address doesn't count. */
    private static boolean isDomainName(String d) {
        if (!DOMAIN.matcher(d).matches()) return false;
        return !ALL_DIGITS.matcher(d.substring(d.lastIndexOf('.') + 1)).matches();
    }
}
