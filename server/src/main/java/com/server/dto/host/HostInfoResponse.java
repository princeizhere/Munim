package com.server.dto.host;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

/**
 * What the page's own host is ({@code GET /api/v1/public/host}). Public, so it
 * never carries a status, ids, owner details or emails.
 */
@Data
@AllArgsConstructor
@Builder
public class HostInfoResponse {
    /** False only when no base domain is configured (kind OFF). */
    private boolean enabled;
    /** e.g. xyz.com; null when not enabled. */
    private String baseDomain;
    /** OFF | APEX | WWW | APP | ADMIN | API | FIRM | UNKNOWN | FOREIGN */
    private String kind;
    /** The address's label, for FIRM; otherwise null. */
    private String subdomain;
    /** For FIRM, once the firm has been reviewed (active or suspended); otherwise null. */
    private Firm firm;
    /**
     * Whether the sign-in cookie is shared with this host (app.cookie.domain covers it), so
     * one sign-in on the base address works on every address. False when not enabled; otherwise the app hands
     * sign-ins over between addresses ({@code POST /auth/handoff}).
     */
    private boolean sharedSignIn;

    /** A firm's public face: on its own address, and on the sign-in page when the person goes there next. */
    @Data
    @AllArgsConstructor
    public static class Firm {
        private String name;
        private String logoUrl;
    }
}
