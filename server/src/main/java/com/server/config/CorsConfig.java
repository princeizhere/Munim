package com.server.config;

import com.server.security.FirmHostResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.util.List;

@Configuration
public class CorsConfig {

    private static final Logger log = LoggerFactory.getLogger(CorsConfig.class);

    /** Comma-separated origins (patterns allowed) from app.allowed-origins / APP_ALLOWED_ORIGINS. */
    @Value("${app.allowed-origins}")
    private List<String> allowedOrigins;

    /**
     * Before every filter of ours, so every answer carries the CORS headers, refusals included: the
     * 401 of a session that ended, the 403s of the firm checks (JwtAuthFilter), a 413 for a body too
     * large (RequestBodyLimitFilter, next). Behind Spring Security's filters instead, those went
     * out without them, and an app on another origin saw a CORS error, never the 401 that sends it
     * back to sign-in.
     * <p>
     * Only Spring's ForwardedHeaderFilter (server.forward-headers-strategy=framework, at
     * HIGHEST_PRECEDENCE) comes first: behind the edge, which talks plain http to the server, it
     * gives the request the browser's https and port, so the page's own calls count as same-origin
     * and need no APP_ALLOWED_ORIGINS entry (the production rules in application.properties). On
     * the same order as that filter, this one could run first and refuse a page's own sign-in as
     * "Invalid CORS request" on any address not listed.
     */
    @Bean
    public FilterRegistrationBean<CorsFilter> corsFilter(FirmHostResolver hostResolver) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(allowedOrigins.stream().map(String::trim).filter(o -> !o.isEmpty()).toList());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        // The app checks which firm the server actually used (JwtAuthFilter).
        config.setExposedHeaders(List.of("X-Shop-Id-Used"));
        config.setAllowCredentials(true);
        warnIfOwnHostsListed(config, hostResolver);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        FilterRegistrationBean<CorsFilter> registration = new FilterRegistrationBean<>(new CorsFilter(source));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
        return registration;
    }

    /**
     * With firm web addresses on, every call is same-origin. Listing the app's own hosts would let
     * a page on one firm's address call another firm's (or the admin console's) API with the shared
     * sign-in, so say so loudly. The voice WebSocket uses the same list.
     */
    private static void warnIfOwnHostsListed(CorsConfiguration config, FirmHostResolver hostResolver) {
        if (!hostResolver.enabled()) return;
        String base = hostResolver.baseDomain();
        for (String host : List.of(base, "app." + base, "admin." + base, "some-firm." + base)) {
            for (String scheme : List.of("https://", "http://")) {
                if (config.checkOrigin(scheme + host) != null) {
                    log.error("APP_ALLOWED_ORIGINS lets {} call the API cross-origin. With APP_BASE_DOMAIN set, "
                            + "don't list the app's own hosts (see the production rules in application.properties).",
                            scheme + host);
                    return;
                }
            }
        }
    }
}
