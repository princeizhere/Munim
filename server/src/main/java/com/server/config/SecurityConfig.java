package com.server.config;

import com.server.exception.BadRequestException;
import com.server.security.FirmHostResolver;
import com.server.security.JwtAuthFilter;
import jakarta.servlet.DispatcherType;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;

import java.nio.charset.StandardCharsets;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final FirmHostResolver hostResolver;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            // No API answer is ever shown inside another site's frame (frame-ancestors, and
            // X-Frame-Options for older browsers); over HTTPS, browsers keep to HTTPS for a year
            // (HSTS: sent only on secure requests, so local http is unaffected); a link followed
            // from an answer (a bill's PDF) tells other sites only Munim's address, never the path,
            // as the pages do. The app's pages get theirs from the edge (Caddy, or CloudFront's
            // response-headers policy), which leaves these alone on API answers.
            .headers(headers -> headers
                .frameOptions(frame -> frame.deny())
                .contentSecurityPolicy(csp -> csp.policyDirectives("frame-ancestors 'none'"))
                .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                .httpStrictTransportSecurity(hsts -> hsts.includeSubDomains(true).maxAgeInSeconds(31536000)))
            // Not signed in, or the session expired or was ended: 401, so the app goes back to
            // sign-in. Signed in without the permission (or the firm's plan expired) stays 403.
            .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .authorizeHttpRequests(auth -> auth
                // CORS preflights carry no cookie; let them through so cross-origin
                // (split-domain) deployments can make POST/PUT/PATCH/DELETE calls.
                .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                // The container's error page for an error that already happened keeps that error's
                // status: it isn't turned into the 401 above (which would send the app to sign-in).
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                .requestMatchers("/api/v1/auth/**").permitAll()
                .requestMatchers("/ws/**").permitAll()
                .requestMatchers("/swagger-ui/**", "/api-docs/**", "/swagger-ui.html").permitAll()
                // Public: the host check, sign-up and a bill's own link (no sign-in).
                .requestMatchers("/api/v1/public/**").permitAll()

                // ── Account routes: the person, not a firm (see RouteClass). ──
                // Platform admin console — cross-merchant, SUPER_ADMIN only, and with web
                // addresses on only on the admin host (JwtAuthFilter answers ADMIN_HOST_ONLY first).
                .requestMatchers("/api/v1/admin/**").access(AuthorizationManagers.allOf(
                        AuthorityAuthorizationManager.hasAuthority("PLATFORM_ADMIN"), adminHostOnly()))
                // Staff: the Owner across all their firms, a Manager in the firms where they're
                // Manager (STAFF_MANAGE; PeopleService keeps each to their own firms).
                .requestMatchers("/api/v1/people/**").hasAuthority("STAFF_MANAGE")
                // Your own profile photo.
                .requestMatchers("/api/v1/media/avatar").authenticated()

                // ── Firm routes. Firm permissions below exist only together with a
                // valid selected firm (JwtAuthFilter), so they imply FIRM_MEMBER. ──

                // Settings (firm details and logo, godowns) — shop Owner
                // only: the OWNER role AND SETTINGS_MANAGE (see ownerSettings).
                .requestMatchers("/api/v1/shop/**").access(ownerSettings())
                .requestMatchers("/api/v1/media/shop-logo").access(ownerSettings())

                // Bills & billing. Specific write paths first, then create, then reads.
                .requestMatchers(HttpMethod.POST, "/api/v1/bills/*/payments").hasAuthority("BILLS_MANAGE")
                .requestMatchers(HttpMethod.PATCH, "/api/v1/bills/*/cancel").hasAuthority("BILLS_MANAGE")
                .requestMatchers(HttpMethod.PATCH, "/api/v1/bills/*/columns").hasAuthority("BILLS_MANAGE")
                .requestMatchers(HttpMethod.POST, "/api/v1/bills/*/returns").hasAuthority("BILLS_MANAGE")
                .requestMatchers(HttpMethod.DELETE, "/api/v1/bills/*").hasAuthority("BILLS_DELETE")
                // Editing a bill: BILLS_MANAGE here, plus BILLING_CREATE via @PreAuthorize on the endpoint.
                .requestMatchers(HttpMethod.PUT, "/api/v1/bills/*").hasAuthority("BILLS_MANAGE")
                // Reading a bill: a supplier's (Update Inventory, purchases) or, with BILLING_CREATE
                // checked on the endpoint, a sale's (Add Bill).
                .requestMatchers(HttpMethod.POST, "/api/v1/bills/parse-image").hasAnyAuthority("BILLING_CREATE", "PURCHASES_MANAGE")
                .requestMatchers(HttpMethod.POST, "/api/v1/bills").hasAuthority("BILLING_CREATE")
                // Deleted bills (read from the activity log): whoever may delete bills, the Owner and
                // a Manager. Before the other reads, which need only BILLS_VIEW.
                .requestMatchers(HttpMethod.GET, "/api/v1/bills/deleted", "/api/v1/bills/deleted/**")
                        .hasAuthority("BILLS_DELETE")
                .requestMatchers(HttpMethod.GET, "/api/v1/bills/**").hasAuthority("BILLS_VIEW")
                // Any other bill sub-action (e.g. whatsapp/send) needs at least view access.
                .requestMatchers("/api/v1/bills/**").hasAuthority("BILLS_VIEW")

                // Voice parsing aids billing.
                .requestMatchers("/api/v1/voice/**").hasAuthority("BILLING_CREATE")

                // Products & categories (catalog): GET = view, writes = manage.
                .requestMatchers(HttpMethod.GET, "/api/v1/products/**").hasAuthority("PRODUCTS_VIEW")
                .requestMatchers("/api/v1/products/**").hasAuthority("PRODUCTS_MANAGE")
                .requestMatchers(HttpMethod.GET, "/api/v1/categories/**").hasAuthority("PRODUCTS_VIEW")
                .requestMatchers("/api/v1/categories/**").hasAuthority("PRODUCTS_MANAGE")

                // Warehouses: any member of the firm may list them (pickers); only the Owner configures them.
                .requestMatchers(HttpMethod.GET, "/api/v1/warehouses/**").hasAuthority("FIRM_MEMBER")
                .requestMatchers("/api/v1/warehouses/**").access(ownerSettings())

                // Inventory / stock.
                .requestMatchers(HttpMethod.GET, "/api/v1/inventory/**").hasAuthority("INVENTORY_VIEW")
                .requestMatchers("/api/v1/inventory/**").hasAuthority("INVENTORY_MANAGE")

                // Purchases & purchase plans.
                .requestMatchers(HttpMethod.GET, "/api/v1/purchases/**").hasAuthority("PURCHASES_VIEW")
                .requestMatchers("/api/v1/purchases/**").hasAuthority("PURCHASES_MANAGE")
                .requestMatchers(HttpMethod.GET, "/api/v1/purchase-plans/**").hasAuthority("PURCHASES_VIEW")
                .requestMatchers("/api/v1/purchase-plans/**").hasAuthority("PURCHASES_MANAGE")

                // Customers (incl. dues & payments). Correcting an opening due: Owner and Manager.
                .requestMatchers(HttpMethod.PUT, "/api/v1/customers/*/opening-dues/*").hasAuthority("DUES_CORRECT")
                .requestMatchers(HttpMethod.DELETE, "/api/v1/customers/*/opening-dues/*").hasAuthority("DUES_CORRECT")
                // A customer's Bill History: their bills need BILLS_VIEW too, not only CUSTOMERS_VIEW.
                .requestMatchers(HttpMethod.GET, "/api/v1/customers/*/bills", "/api/v1/customers/*/bills/*")
                        .access(AuthorizationManagers.allOf(
                                AuthorityAuthorizationManager.hasAuthority("CUSTOMERS_VIEW"),
                                AuthorityAuthorizationManager.hasAuthority("BILLS_VIEW")))
                .requestMatchers(HttpMethod.GET, "/api/v1/customers/**").hasAuthority("CUSTOMERS_VIEW")
                .requestMatchers("/api/v1/customers/**").hasAuthority("CUSTOMERS_MANAGE")

                // Suppliers (incl. dues & payments).
                // Deleting a supplier: the Owner alone (5 Nov 2026).
                .requestMatchers(HttpMethod.DELETE, "/api/v1/suppliers/*").hasRole("OWNER")
                .requestMatchers(HttpMethod.GET, "/api/v1/suppliers/**").hasAuthority("SUPPLIERS_VIEW")
                .requestMatchers("/api/v1/suppliers/**").hasAuthority("SUPPLIERS_MANAGE")

                // Settings → WhatsApp (the firm's own number) — Owner only. A bill's WhatsApp
                // (/bills/{id}/whatsapp) is under the bills rules above: BILLS_VIEW to see it; sending it
                // also needs BILLING_CREATE or BILLS_MANAGE (@PreAuthorize in BillWhatsAppController).
                .requestMatchers("/api/v1/whatsapp/**").access(ownerSettings())


                // Any other API path is a firm route and needs a valid selected firm.
                .requestMatchers("/api/v1/**").hasAuthority("FIRM_MEMBER")

                .anyRequest().authenticated()
            )
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    /**
     * Settings are the shop Owner's alone (decided 27 Oct 2026): the OWNER role in the selected
     * firm AND SETTINGS_MANAGE, so granting the permission to another role never opens them.
     */
    private static AuthorizationManager<RequestAuthorizationContext> ownerSettings() {
        return AuthorizationManagers.allOf(
                AuthorityAuthorizationManager.hasRole("OWNER"),
                AuthorityAuthorizationManager.hasAuthority("SETTINGS_MANAGE"));
    }

    /** The admin API's host rule, on the same matcher that grants it (see FirmHostResolver#adminApiAllowed). */
    private AuthorizationManager<RequestAuthorizationContext> adminHostOnly() {
        return (authentication, context) -> new AuthorizationDecision(hostResolver.adminApiAllowed(context.getRequest()));
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        // BCrypt reads only a password's first 72 bytes, and Spring Security refuses to save a
        // longer one: that's a 400 with a reason, not a 500. Signing in checks as it always did.
        return new BCryptPasswordEncoder() {
            @Override
            protected String encodeNonNullPassword(String rawPassword) {
                if (rawPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
                    throw new BadRequestException("Password is too long: use at most 72 characters.");
                }
                return super.encodeNonNullPassword(rawPassword);
            }
        };
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }
}
