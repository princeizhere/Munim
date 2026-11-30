package com.server.multifirm;

import com.server.model.User;
import com.server.security.JwtTokenProvider;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * A1 (Part A #1), part (c): does anything between the filter and the client catch the
 * ExpiredJwtException that pickToken throws at the expiry boundary?
 * <p>
 * The real JwtTokenProvider is spied: for the one boundary token, getSid first waits until
 * the token has really expired and then runs the real parse. So getIssuedAt sees a valid
 * token and getSid an expired one, exactly as two parses straddling the expiry second do.
 * <p>
 * Correct behaviour: the request is treated as signed out, i.e. answered like the same
 * request with an already-expired token.
 */
class VerifyJwtExpiryFilterTest extends MultiFirmTestBase {

    @MockitoSpyBean
    private JwtTokenProvider spyTokens;

    @LocalServerPort
    private int port;

    @Value("${app.jwt.secret}")
    private String secret;

    private final HttpClient http = HttpClient.newHttpClient();

    private String token(User u, Instant issuedAt, Instant expiresAt) {
        return Jwts.builder().subject(String.valueOf(u.getId()))
                .claim("email", u.getEmail()).claim("role", u.getRole().name())
                .claim("sid", "verify-" + UUID.randomUUID())
                .issuedAt(Date.from(issuedAt)).expiration(Date.from(expiresAt))
                .signWith(Keys.hmacShaKeyFor(Base64.getDecoder().decode(secret))).compact();
    }

    /** A token valid now that expires within 1-2 s; getSid on it waits for the expiry, then parses for real. */
    private String boundaryToken(User u) {
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(2).truncatedTo(ChronoUnit.SECONDS);
        String t = token(u, now.minus(Duration.ofMinutes(5)), expiresAt);
        org.mockito.stubbing.Answer<Object> waitThenParse = inv -> {
            if (t.equals(inv.getArgument(0))) {
                while (!Instant.now().isAfter(expiresAt.plusMillis(20))) Thread.sleep(10);
            }
            return inv.callRealMethod();
        };
        // Before the fix the second parse was getSid; after it, read() is the only parse.
        // Either way the parse sees the token just after it expired.
        Mockito.doAnswer(waitThenParse).when(spyTokens).getSid(Mockito.anyString());
        Mockito.doAnswer(waitThenParse).when(spyTokens).read(Mockito.anyString());
        return t;
    }

    private String expiredToken(User u) {
        Instant now = Instant.now();
        return token(u, now.minus(Duration.ofHours(2)), now.minus(Duration.ofHours(1)));
    }

    private HttpResponse<String> send(String method, String path, String jwt) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Shop-Id", String.valueOf(firmA.getId()))
                .header("Content-Type", "application/json")
                .method(method, method.equals("GET") ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString("{}"));
        if (jwt != null) b.header("Cookie", "jwt=" + jwt);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Real HTTP (embedded Tomcat, error page dispatch included), a firm route. */
    @Test
    void firmRouteAnswersLikeSignedOutWhenTheTokenExpiresMidRequest_realHttp() throws Exception {
        HttpResponse<String> expired = send("GET", "/api/v1/customers", expiredToken(owner));
        HttpResponse<String> boundary = send("GET", "/api/v1/customers", boundaryToken(owner));
        System.out.println("[VERIFY A1-c http /customers] expired token -> " + expired.statusCode() + " " + expired.body()
                + " | boundary token -> " + boundary.statusCode() + " " + boundary.body());
        assertThat(boundary.statusCode()).as("boundary token answered like an expired one").isEqualTo(expired.statusCode());
        assertThat(boundary.statusCode()).isNotEqualTo(500);
    }

    /** Real HTTP, an account route that answers 401 itself when nobody is signed in. */
    @Test
    void accountRouteAnswersLikeSignedOutWhenTheTokenExpiresMidRequest_realHttp() throws Exception {
        HttpResponse<String> expired = send("GET", "/api/v1/auth/me", expiredToken(owner));
        HttpResponse<String> boundary = send("GET", "/api/v1/auth/me", boundaryToken(owner));
        System.out.println("[VERIFY A1-c http /auth/me] expired token -> " + expired.statusCode() + " " + expired.body()
                + " | boundary token -> " + boundary.statusCode() + " " + boundary.body());
        assertThat(boundary.statusCode()).as("boundary token answered like an expired one").isEqualTo(expired.statusCode());
        assertThat(boundary.statusCode()).isNotEqualTo(500);
    }

    /** MockMvc (no container error page): shows whether the exception escapes the filter chain at all. */
    @Test
    void filterChainDoesNotLetTheExpiryExceptionEscape_mockMvc() throws Exception {
        MvcResult expired = mvc.perform(get("/api/v1/customers").cookie(new Cookie("jwt", expiredToken(owner)))
                .header("X-Shop-Id", firmA.getId())).andReturn();
        Throwable escaped = null;
        Integer status = null;
        try {
            status = mvc.perform(get("/api/v1/customers").cookie(new Cookie("jwt", boundaryToken(owner)))
                    .header("X-Shop-Id", firmA.getId())).andReturn().getResponse().getStatus();
        } catch (Throwable t) {
            escaped = t;
        }
        System.out.println("[VERIFY A1-c mockMvc] expired token -> " + expired.getResponse().getStatus()
                + " | boundary token -> " + (escaped != null
                ? "exception escaped the filter chain: " + escaped.getClass().getName() + ": " + escaped.getMessage()
                : "status " + status));
        assertThat(escaped).as("exception escaping the security filter chain").isNull();
        assertThat(status).isEqualTo(expired.getResponse().getStatus());
    }

    /**
     * Control: /error asked for directly falls under anyRequest().authenticated(), so an anonymous
     * request is refused as signed out (401). The container's own error dispatch, after an
     * exception, is let through and keeps that error's status.
     */
    @Test
    void control_errorPageIsRefusedToAnonymousRequests_realHttp() throws Exception {
        HttpResponse<String> error = send("GET", "/error", null);
        System.out.println("[VERIFY A1-c http /error anonymous] -> " + error.statusCode() + " " + error.body());
        assertThat(error.statusCode()).isEqualTo(401);
    }

    /** Control: logout catches it (endSession wraps currentToken in try/catch). */
    @Test
    void control_logoutStillSucceedsAtTheBoundary_realHttp() throws Exception {
        HttpResponse<String> boundary = send("POST", "/api/v1/auth/logout", boundaryToken(owner));
        System.out.println("[VERIFY A1-c http /auth/logout] boundary token -> " + boundary.statusCode());
        assertThat(boundary.statusCode()).isEqualTo(200);
    }
}
